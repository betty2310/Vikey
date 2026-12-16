// One dictation session: client WebSocket <-> OpenAI realtime transcription WebSocket.
//
// - Sends the client {"type":"vikey.usage",...} first, then connects upstream and sends our own session.update.
// - Client -> OpenAI: only input_audio_buffer.append / commit / clear (rebuilt, see events.ts); the rest is
//   dropped. Messages that arrive before OpenAI is connected wait in a queue, in order.
// - OpenAI -> client: every event, unchanged.
// - Metering: each forwarded append is bytes / 48000 seconds. Written to D1 every LIMITS.persistEverySeconds
//   of audio and once more on close (any close path), each second exactly once.
// - When the allowance (or the per-session cap) runs out: stop taking audio, commit what OpenAI has so its
//   final text still reaches the client (bounded wait), then send the error event and close both sides.
import { LIMITS, SESSION_UPDATE } from "./config";
import { audioSeconds, parseClientEvent, type ClientEvent } from "./events";
import type { Plan } from "./plans";
import type { UsageStore } from "./usage";

export type VikeyErrorCode = "vikey_quota" | "vikey_session_limit" | "vikey_upstream";
export interface VikeyError {
  code: VikeyErrorCode;
  message: string;
}

export const QUOTA_MESSAGE = "No voice minutes left in this period.";
export const SESSION_LIMIT_MESSAGE = "This recording reached the 10-minute limit.";

export function errorEvent(e: VikeyError): string {
  return JSON.stringify({ type: "error", error: { code: e.code, message: e.message } });
}

/** Body of GET /v1/usage, and of the vikey.usage event. */
export function usageBody(plan: Plan, usedSeconds: number) {
  return {
    plan: plan.plan,
    used_seconds: Math.round(usedSeconds * 10) / 10,
    limit_seconds: plan.limitSeconds,
    period_ends: plan.periodEnds,
  };
}

const COMMIT = '{"type":"input_audio_buffer.commit"}';
/** OpenAI won't commit less than 100 ms of audio. */
const MIN_COMMIT_SECONDS = 0.1;
/** Cap on what waits for the upstream connection (≈ 80 s of audio). */
const MAX_QUEUED_CHARS = 8 << 20;
const EPS = 1e-9;

export interface RelayOptions {
  /** Our end of the client's socket, already accepted. */
  client: WebSocket;
  /** Opens (and accepts) the OpenAI socket; throws if it can't. */
  connectUpstream: () => Promise<WebSocket>;
  store: UsageStore;
  plan: Plan;
  /** Seconds already used in this plan period, read just before the session started. */
  usedSeconds: number;
  waitUntil: (p: Promise<unknown>) => void;
  limits?: Pick<typeof LIMITS, "sessionSeconds" | "persistEverySeconds">;
  connectTimeoutMs?: number;
  /** How long to wait for OpenAI's final text after a cut-off. */
  drainTimeoutMs?: number;
  log?: (msg: string, data?: Record<string, unknown>) => void;
}

export class Relay {
  state: "connecting" | "open" | "draining" | "closed" = "connecting";
  /** Seconds of audio forwarded to OpenAI in this session. */
  sessionSeconds = 0;
  /** Resolves once the session is closed and its usage is written. */
  readonly done: Promise<void>;

  private persisted = 0; // part of sessionSeconds handed to the store
  private inflight = 0; // part of `persisted` the store hasn't confirmed yet
  private dbUsed: number; // last total the store reported (other sessions included)
  private uncommitted = 0; // seconds appended since the last commit / clear
  private commitsInFlight = 0;
  private pendingItems = new Set<string>(); // committed, final text not seen yet
  private finishedItems = new Set<string>();
  private queue: ClientEvent[] = [];
  private queuedChars = 0;
  private upstream: WebSocket | null = null;
  private writes: Promise<void> = Promise.resolve();
  private cutoffError: VikeyError | null = null;
  private drainTimer: ReturnType<typeof setTimeout> | null = null;
  private resolveDone!: () => void;
  private readonly limits: Pick<typeof LIMITS, "sessionSeconds" | "persistEverySeconds">;
  private readonly log: (msg: string, data?: Record<string, unknown>) => void;

  constructor(private readonly o: RelayOptions) {
    this.dbUsed = o.usedSeconds;
    this.limits = o.limits ?? LIMITS;
    this.log = o.log ?? ((msg, data) => console.log(JSON.stringify({ msg, ...data })));
    this.done = new Promise((r) => (this.resolveDone = r));
  }

  start(): void {
    const { client } = this.o;
    client.addEventListener("message", (e) => this.onClientMessage(e.data));
    client.addEventListener("close", (e) => this.finish(null, e.code, e.reason));
    client.addEventListener("error", () => this.finish(null, 1011));
    client.send(JSON.stringify({ type: "vikey.usage", ...usageBody(this.o.plan, this.o.usedSeconds) }));
    void this.connect();
  }

  /** Seconds this user has used, this session included (other sessions as of our last write). */
  used(): number {
    return this.dbUsed + this.inflight + (this.sessionSeconds - this.persisted);
  }

  private quotaLeft(): number {
    return this.o.plan.limitSeconds - this.used();
  }

  private sessionLeft(): number {
    return this.limits.sessionSeconds - this.sessionSeconds;
  }

  private async connect(): Promise<void> {
    let ws: WebSocket;
    try {
      ws = await withTimeout(this.o.connectUpstream(), this.o.connectTimeoutMs ?? 10_000, (late) => safeClose(late, 1000));
    } catch (err) {
      this.log("upstream_connect_failed", { error: String(err) });
      this.finish({ code: "vikey_upstream", message: `Could not reach the transcription service (${errorText(err)}).` }, 1011);
      return;
    }
    if (this.state !== "connecting") {
      safeClose(ws, 1000); // the client left while we were connecting
      return;
    }
    this.upstream = ws;
    ws.addEventListener("message", (e) => this.onUpstreamMessage(e.data));
    ws.addEventListener("close", (e) => this.finish(this.cutoffError, e.code, e.reason));
    ws.addEventListener("error", () =>
      this.finish(this.cutoffError ?? { code: "vikey_upstream", message: "The transcription service connection failed." }, 1011),
    );
    if (!safeSend(ws, SESSION_UPDATE)) {
      this.finish({ code: "vikey_upstream", message: "The transcription service connection failed." }, 1011);
      return;
    }
    this.state = "open";
    const queued = this.queue;
    this.queue = [];
    this.queuedChars = 0;
    for (const ev of queued) {
      if (this.state !== "open") break;
      this.forward(ev);
    }
  }

  private onClientMessage(data: unknown): void {
    if (this.state === "draining" || this.state === "closed") return;
    const ev = parseClientEvent(data);
    if (!ev) return; // not allowed: dropped silently
    if (this.state === "connecting") {
      this.queuedChars += ev.json.length;
      if (this.queuedChars > MAX_QUEUED_CHARS) {
        this.finish({ code: "vikey_upstream", message: "The transcription service did not answer in time." }, 1011);
        return;
      }
      this.queue.push(ev);
      return;
    }
    this.forward(ev);
  }

  private forward(ev: ClientEvent): void {
    const up = this.upstream!;
    if (ev.kind !== "append") {
      if (!safeSend(up, ev.json)) return;
      if (ev.kind === "commit") this.commitsInFlight++;
      this.uncommitted = 0;
      return;
    }
    const seconds = audioSeconds(ev.bytes);
    if (seconds > Math.min(this.quotaLeft(), this.sessionLeft()) + EPS) {
      this.cutoff(); // this chunk would go past the limit: it isn't sent
      return;
    }
    if (!safeSend(up, ev.json)) return;
    this.sessionSeconds += seconds;
    this.uncommitted += seconds;
    if (this.sessionSeconds - this.persisted >= this.limits.persistEverySeconds) void this.flush();
    if (Math.min(this.quotaLeft(), this.sessionLeft()) <= EPS) this.cutoff();
  }

  private onUpstreamMessage(data: unknown): void {
    if (this.state === "closed") return;
    safeSend(this.o.client, data as string | ArrayBuffer); // unchanged
    if (typeof data === "string") this.track(data);
    if (this.state === "draining" && this.drained()) this.finish(this.cutoffError);
  }

  /** Follows commits and final transcripts, so a cut-off can wait for the last sentence's text. */
  private track(data: string): void {
    let e: { type?: unknown; item_id?: unknown };
    try {
      e = JSON.parse(data);
    } catch {
      return;
    }
    const item = typeof e?.item_id === "string" ? e.item_id : null;
    switch (e?.type) {
      case "input_audio_buffer.committed":
        this.commitsInFlight = Math.max(0, this.commitsInFlight - 1);
        if (item && !this.finishedItems.delete(item)) this.pendingItems.add(item);
        break;
      case "conversation.item.input_audio_transcription.completed":
      case "conversation.item.input_audio_transcription.failed":
        if (item && !this.pendingItems.delete(item)) this.finishedItems.add(item);
        break;
      case "error": // e.g. a commit of an empty buffer
        this.commitsInFlight = Math.max(0, this.commitsInFlight - 1);
        break;
    }
  }

  private drained(): boolean {
    return this.commitsInFlight === 0 && this.pendingItems.size === 0;
  }

  /** Out of minutes (or at the session cap): take no more audio, let OpenAI finish, then error + close. */
  private cutoff(): void {
    if (this.state !== "open") return;
    this.state = "draining";
    this.cutoffError =
      this.quotaLeft() <= this.sessionLeft()
        ? { code: "vikey_quota", message: QUOTA_MESSAGE }
        : { code: "vikey_session_limit", message: SESSION_LIMIT_MESSAGE };
    if (this.uncommitted >= MIN_COMMIT_SECONDS && safeSend(this.upstream!, COMMIT)) {
      this.commitsInFlight++;
      this.uncommitted = 0;
    }
    if (this.drained()) {
      this.finish(this.cutoffError);
      return;
    }
    this.drainTimer = setTimeout(() => this.finish(this.cutoffError), this.o.drainTimeoutMs ?? 3_000);
  }

  /** The one way a session ends. Idempotent. */
  private finish(error: VikeyError | null, code = 1000, reason = ""): void {
    if (this.state === "closed") return;
    this.state = "closed";
    if (this.drainTimer) clearTimeout(this.drainTimer);
    this.queue = [];
    if (error) safeSend(this.o.client, errorEvent(error));
    safeClose(this.o.client, code, reason);
    if (this.upstream) safeClose(this.upstream, 1000);
    const written = this.flush();
    this.o.waitUntil(written);
    void written.then(() => {
      this.log("session_end", {
        plan: this.o.plan.plan,
        seconds: Math.round(this.sessionSeconds * 10) / 10,
        used: Math.round(this.used() * 10) / 10,
        limit: this.o.plan.limitSeconds,
        error: error?.code ?? null,
      });
      this.resolveDone();
    });
  }

  /** Writes the seconds not yet written. Writes are chained, so each second is added exactly once. */
  private flush(): Promise<void> {
    const delta = this.sessionSeconds - this.persisted;
    if (delta > 0) {
      this.persisted = this.sessionSeconds;
      this.inflight += delta;
      const { key, period } = this.o.plan;
      this.writes = this.writes
        .then(() => this.o.store.add(key, period, delta))
        .then(
          (total) => {
            this.dbUsed = total;
            this.inflight -= delta;
          },
          (err) => {
            this.dbUsed += delta; // keep enforcing it in this session; not retried, to never count twice
            this.inflight -= delta;
            this.log("usage_write_failed", { error: String(err), seconds: delta });
          },
        );
      this.o.waitUntil(this.writes);
    }
    return this.writes;
  }
}

function safeSend(ws: WebSocket, data: string | ArrayBuffer): boolean {
  try {
    ws.send(data);
    return true;
  } catch {
    return false;
  }
}

function safeClose(ws: WebSocket, code: number, reason = ""): void {
  const c = code === 1000 || code === 1011 || (code >= 3000 && code <= 4999) ? code : 1000;
  try {
    ws.close(c, reason.slice(0, 60));
  } catch {
    // already closed
  }
}

function errorText(err: unknown): string {
  return err instanceof Error ? err.message : String(err);
}

function withTimeout<T>(p: Promise<T>, ms: number, onLate: (v: T) => void): Promise<T> {
  return new Promise((resolve, reject) => {
    let timedOut = false;
    const t = setTimeout(() => {
      timedOut = true;
      reject(new Error("timed out"));
    }, ms);
    p.then(
      (v) => {
        if (timedOut) onLate(v);
        else {
          clearTimeout(t);
          resolve(v);
        }
      },
      (e) => {
        if (!timedOut) {
          clearTimeout(t);
          reject(e);
        }
      },
    );
  });
}
