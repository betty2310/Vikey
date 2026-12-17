// One dictation session: client WebSocket <-> OpenAI realtime transcription WebSocket.
//
// - Sends the client {"type":"vikey.usage",...} first, then connects upstream and sends our own session.update.
// - Client -> OpenAI: only input_audio_buffer.append / commit / clear (rebuilt, see events.ts); the rest is
//   dropped. Client events wait in a queue, in order, until OpenAI is connected, and while the session waits for D1
//   to reserve more seconds.
// - OpenAI -> client: every event, unchanged.
// - Metering: each forwarded append is bytes / 48000 seconds. Audio is only forwarded within the session's hold in D1
//   (usage.ts), which the relay grows LIMITS.holdSeconds at a time, ahead of the audio, while the allowance has room.
//   On close (any close path) the seconds forwarded are charged and the hold is dropped, in one transaction, retried
//   if D1 fails; until that write lands the hold keeps counting in full.
// - When the allowance (or a per-session cap) runs out: stop taking audio, commit what OpenAI has so its final text
//   still reaches the client (bounded wait), then send the error event and close both sides.
import { LIMITS, SESSION_UPDATE, type SessionLimits } from "./config";
import { audioSeconds, parseClientEvent, type ClientEvent } from "./events";
import type { Plan } from "./plans";
import type { HoldState, UsageStore } from "./usage";

export type VikeyErrorCode = "vikey_quota" | "vikey_session_limit" | "vikey_upstream";
export interface VikeyError {
  code: VikeyErrorCode;
  message: string;
}

export const QUOTA_MESSAGE = "No voice minutes left in this period.";
export const SESSION_LIMIT_MESSAGE = "This recording reached the 10-minute limit.";

const QUOTA: VikeyError = { code: "vikey_quota", message: QUOTA_MESSAGE };
const SESSION_LIMIT: VikeyError = { code: "vikey_session_limit", message: SESSION_LIMIT_MESSAGE };
const METER_FAILED: VikeyError = { code: "vikey_upstream", message: "Could not check the voice minutes. Try again." };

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

/** OpenAI won't commit less than 100 ms of audio. */
const MIN_COMMIT_SECONDS = 0.1;
/** Cap on what waits in the queue (≈ 80 s of audio). */
const MAX_QUEUED_CHARS = 8 << 20;
/** Failed tries to grow the hold, in a row, before a session that needs more is cut off. */
const MAX_HOLD_FAILURES = 3;
const EPS = 1e-9;

export interface RelayOptions {
  /** Our end of the client's socket, already accepted. */
  client: WebSocket;
  /** Opens (and accepts) the OpenAI socket; throws if it can't. */
  connectUpstream: () => Promise<WebSocket>;
  store: UsageStore;
  plan: Plan;
  /** This session's hold, already opened in the store (granted > 0). */
  hold: { id: string } & HoldState;
  waitUntil: (p: Promise<unknown>) => void;
  limits?: SessionLimits;
  connectTimeoutMs?: number;
  /** How long to wait for OpenAI's final text after a cut-off. */
  drainTimeoutMs?: number;
  /** Waits between tries of the final usage write. */
  settleRetryMs?: number[];
  log?: (msg: string, data?: Record<string, unknown>) => void;
}

export class Relay {
  state: "connecting" | "open" | "draining" | "closed" = "connecting";
  /** Seconds of audio forwarded to OpenAI in this session. */
  sessionSeconds = 0;
  /** Resolves once the session is closed and its usage written (or given up on: the hold then stays). */
  readonly done: Promise<void>;

  private granted: number; // seconds this session may forward in total: its hold in D1
  private others: number; // seconds used or held by everything else on the key, as of the last D1 answer
  private exhausted = false; // D1 gave less than asked: the allowance has no more room
  private holding = false; // a request to grow the hold is on its way
  private holdFailures = 0;
  private settled = false;
  private uncommitted = 0; // seconds appended since the last commit / clear
  private commits: string[] = []; // event_ids of commits OpenAI hasn't answered yet, oldest first
  private commitSeq = 0;
  private pendingItems = new Set<string>(); // committed, final text not seen yet
  private finishedItems = new Set<string>();
  private queue: ClientEvent[] = [];
  private queuedChars = 0;
  private upstream: WebSocket | null = null;
  private storeOps: Promise<unknown> = Promise.resolve(); // D1 calls, one at a time, in order
  private cutoffError: VikeyError | null = null;
  private timers = new Set<ReturnType<typeof setTimeout>>();
  private resolveDone!: () => void;
  private readonly limits: SessionLimits;
  private readonly log: (msg: string, data?: Record<string, unknown>) => void;

  constructor(private readonly o: RelayOptions) {
    this.granted = o.hold.granted;
    this.others = o.hold.used;
    this.limits = o.limits ?? LIMITS;
    this.log = o.log ?? ((msg, data) => console.log(JSON.stringify({ msg, ...data })));
    this.done = new Promise((r) => (this.resolveDone = r));
  }

  start(): void {
    const { client } = this.o;
    client.addEventListener("message", (e) => this.onClientMessage(e.data));
    client.addEventListener("close", (e) => this.finish(null, e.code, e.reason));
    client.addEventListener("error", () => this.finish(null, 1011));
    client.send(JSON.stringify({ type: "vikey.usage", ...usageBody(this.o.plan, this.o.hold.used) }));
    // The authority this socket got at its handshake ends after a while, audio or not.
    this.later(this.limits.sessionWallSeconds * 1000, () => this.cutoff(SESSION_LIMIT));
    void this.connect();
  }

  /** Seconds this user has used, this session included (everything else as of the last D1 answer, holds included). */
  used(): number {
    return this.others + this.sessionSeconds;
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
    this.pump();
  }

  private onClientMessage(data: unknown): void {
    if (this.state === "draining" || this.state === "closed") return;
    const ev = parseClientEvent(data);
    if (!ev) return; // not allowed: dropped silently
    this.queuedChars += ev.json.length;
    if (this.queuedChars > MAX_QUEUED_CHARS) {
      this.finish({ code: "vikey_upstream", message: "The transcription service did not answer in time." }, 1011);
      return;
    }
    this.queue.push(ev);
    this.pump();
  }

  /** Forwards queued client events, in order, while OpenAI is connected and the hold covers the audio. */
  private pump(): void {
    while (this.state === "open" && this.queue.length > 0) {
      const ev = this.queue[0];
      if (!this.forward(ev)) return; // waits for a bigger hold
      if (this.queue[0] === ev) {
        this.queue.shift();
        this.queuedChars -= ev.json.length;
      }
    }
    // The hold is used up and D1 said there's no more: end now, not at the next chunk.
    if (this.state === "open" && this.exhausted && this.granted - this.sessionSeconds <= EPS) this.cutoff(QUOTA);
  }

  /** Sends one client event upstream. false: an append the hold doesn't cover yet (a bigger hold is on its way). */
  private forward(ev: ClientEvent): boolean {
    const up = this.upstream!;
    if (ev.kind === "commit") {
      // Every commit carries an event_id (ours if the client sent none), so an error can be matched to it.
      const id = ev.eventId ?? `vikey_commit_${++this.commitSeq}`;
      if (!safeSend(up, ev.eventId ? ev.json : JSON.stringify({ type: "input_audio_buffer.commit", event_id: id }))) return true;
      this.commits.push(id);
      this.uncommitted = 0;
      return true;
    }
    if (ev.kind === "clear") {
      if (safeSend(up, ev.json)) this.uncommitted = 0;
      return true;
    }
    const seconds = audioSeconds(ev.bytes);
    const after = this.sessionSeconds + seconds;
    if (after > this.granted + EPS && this.exhausted) {
      this.cutoff(QUOTA); // this chunk would go past the allowance: it isn't sent
      return true;
    }
    if (after > this.limits.sessionSeconds + EPS) {
      this.cutoff(SESSION_LIMIT);
      return true;
    }
    if (after > this.granted + EPS) {
      if (this.holdFailures >= MAX_HOLD_FAILURES) {
        this.cutoff(METER_FAILED);
        return true;
      }
      this.grow(seconds);
      return false;
    }
    if (!safeSend(up, ev.json)) return true;
    this.sessionSeconds = after;
    this.uncommitted += seconds;
    if (this.exhausted && this.granted - this.sessionSeconds <= EPS) this.cutoff(QUOTA);
    else if (this.limits.sessionSeconds - this.sessionSeconds <= EPS) this.cutoff(SESSION_LIMIT);
    else if (this.granted - this.sessionSeconds < this.limits.holdSeconds / 2) this.grow(0); // ask ahead
    return true;
  }

  /** Asks D1 to grow the hold so it covers `need` more seconds plus a step ahead (up to the session cap). */
  private grow(need: number): void {
    if (this.holding || this.exhausted || this.state === "closed") return;
    const target = Math.min(this.limits.sessionSeconds, Math.max(this.granted, this.sessionSeconds + need) + this.limits.holdSeconds);
    if (target <= this.granted + EPS) return;
    this.holding = true;
    const { key, period, limitSeconds } = this.o.plan;
    this.storeCall(() => this.o.store.extend(this.o.hold.id, key, period, limitSeconds, target)).then(
      (r) => {
        this.holding = false;
        this.holdFailures = 0;
        this.others = r.used;
        this.granted = Math.max(this.granted, r.granted);
        if (r.granted < target - EPS) this.exhausted = true;
        this.pump();
      },
      (err) => {
        this.holding = false;
        this.holdFailures++;
        this.log("hold_extend_failed", { error: String(err), attempt: this.holdFailures });
        if (this.state !== "closed") this.later(100 * this.holdFailures, () => this.pump()); // a waiting chunk tries again (or gives up)
      },
    );
  }

  private onUpstreamMessage(data: unknown): void {
    if (this.state === "closed") return;
    safeSend(this.o.client, data as string | ArrayBuffer); // unchanged
    if (typeof data === "string") this.track(data);
    if (this.state === "draining" && this.drained()) this.finish(this.cutoffError);
  }

  /** Follows commits and final transcripts, so a cut-off can wait for the last sentence's text. */
  private track(data: string): void {
    let e: { type?: unknown; item_id?: unknown; error?: { event_id?: unknown } | null };
    try {
      e = JSON.parse(data);
    } catch {
      return;
    }
    const item = typeof e?.item_id === "string" ? e.item_id : null;
    switch (e?.type) {
      case "input_audio_buffer.committed":
        this.commits.shift(); // OpenAI answers commits in order
        if (item && !this.finishedItems.delete(item)) this.pendingItems.add(item);
        break;
      case "conversation.item.input_audio_transcription.completed":
      case "conversation.item.input_audio_transcription.failed":
        if (item && !this.pendingItems.delete(item)) this.finishedItems.add(item);
        break;
      case "error": {
        // Only an error about one of our commits (e.g. an empty buffer) answers it; error.event_id names the
        // client event that failed. Any other error leaves the drain waiting (or its timer).
        const id = e.error?.event_id;
        const i = typeof id === "string" ? this.commits.indexOf(id) : -1;
        if (i >= 0) this.commits.splice(i, 1);
        break;
      }
    }
  }

  private drained(): boolean {
    return this.commits.length === 0 && this.pendingItems.size === 0;
  }

  /** Out of minutes (or at a session cap): take no more audio, let OpenAI finish, then error + close. */
  private cutoff(error: VikeyError): void {
    if (this.state !== "open") return;
    this.state = "draining";
    this.cutoffError = error;
    if (this.uncommitted >= MIN_COMMIT_SECONDS) {
      const id = `vikey_cutoff_${++this.commitSeq}`;
      if (safeSend(this.upstream!, JSON.stringify({ type: "input_audio_buffer.commit", event_id: id }))) {
        this.commits.push(id);
        this.uncommitted = 0;
      }
    }
    if (this.drained()) {
      this.finish(error);
      return;
    }
    this.later(this.o.drainTimeoutMs ?? 3_000, () => this.finish(this.cutoffError));
  }

  /** The one way a session ends. Idempotent. */
  private finish(error: VikeyError | null, code = 1000, reason = ""): void {
    if (this.state === "closed") return;
    this.state = "closed";
    for (const t of this.timers) clearTimeout(t);
    this.timers.clear();
    this.queue = [];
    this.queuedChars = 0;
    if (error) safeSend(this.o.client, errorEvent(error));
    safeClose(this.o.client, code, reason);
    if (this.upstream) safeClose(this.upstream, 1000);
    // The client doesn't wait for this write: until it lands, the hold (>= what was forwarded) counts in its place.
    const settled = this.storeCall(() => this.settle());
    this.o.waitUntil(settled);
    void settled.then(() => {
      this.log("session_end", {
        plan: this.o.plan.plan,
        seconds: Math.round(this.sessionSeconds * 10) / 10,
        used: Math.round(this.used() * 10) / 10,
        limit: this.o.plan.limitSeconds,
        settled: this.settled,
        error: error?.code ?? null,
      });
      this.resolveDone();
    });
  }

  /** Charges what this session forwarded and drops its hold, in one transaction (a retry after it went through
   *  does nothing). If D1 never takes it, the hold stays and keeps counting in full: at most a few seconds more than
   *  was forwarded, never less. */
  private async settle(): Promise<void> {
    const waits = this.o.settleRetryMs ?? [250, 1000, 4000];
    for (let attempt = 0; ; attempt++) {
      try {
        await this.o.store.settle(this.o.hold.id, this.sessionSeconds);
        this.settled = true;
        return;
      } catch (err) {
        this.log("usage_write_failed", { error: String(err), seconds: this.sessionSeconds, attempt: attempt + 1 });
        if (attempt >= waits.length) return;
        await new Promise((r) => setTimeout(r, waits[attempt]));
      }
    }
  }

  /** Runs D1 calls one after another, in the order asked (so the final write comes after any hold request). */
  private storeCall<T>(f: () => Promise<T>): Promise<T> {
    const p = this.storeOps.then(f);
    this.storeOps = p.catch(() => {});
    return p;
  }

  private later(ms: number, f: () => void): void {
    const t = setTimeout(() => {
      this.timers.delete(t);
      f();
    }, ms);
    this.timers.add(t);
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
