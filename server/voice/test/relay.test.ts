import { env } from "cloudflare:test";
import { beforeEach, describe, expect, it } from "vitest";
import { LIMITS, SESSION_UPDATE } from "../src/config";
import type { Plan } from "../src/plans";
import { Relay, type RelayOptions } from "../src/relay";
import { D1UsageStore, type HoldState, type UsageStore } from "../src/usage";
import { pcmBase64 } from "./helpers/chain";
import { pair, waitFor, tick, type Peer } from "./helpers/sockets";

const append = (seconds: number) => JSON.stringify({ type: "input_audio_buffer.append", audio: pcmBase64(seconds) });
const COMMIT = '{"type":"input_audio_buffer.commit"}';

let n = 0;
function plan(limitSeconds = 1800): Plan {
  return { plan: "sandbox", key: `test:${++n}:${Date.now()}`, period: "2026-12", limitSeconds, periodEnds: "2027-01-01T00:00:00.000Z" };
}

/** D1 store that records every call, and can be told to fail some. */
class SpyStore implements UsageStore {
  inner = new D1UsageStore(env.DB);
  extends: number[] = []; // targets asked
  settles: number[] = []; // seconds charged (each try)
  failSettles = 0; // the next this-many settle calls throw before reaching D1
  failExtends = 0;
  get(k: string, p: string) {
    return this.inner.get(k, p);
  }
  open(id: string, k: string, p: string, limit: number, s: number) {
    return this.inner.open(id, k, p, limit, s);
  }
  async extend(id: string, k: string, p: string, limit: number, target: number): Promise<HoldState> {
    this.extends.push(target);
    if (this.failExtends > 0) {
      this.failExtends--;
      throw new Error("D1_ERROR: extend failed (test)");
    }
    return this.inner.extend(id, k, p, limit, target);
  }
  async settle(id: string, s: number): Promise<void> {
    this.settles.push(s);
    if (this.failSettles > 0) {
      this.failSettles--;
      throw new Error("D1_ERROR: settle failed (test)");
    }
    return this.inner.settle(id, s);
  }
}

interface Session {
  relay: Relay;
  client: Peer;
  upstream: Peer;
  store: SpyStore;
  plan: Plan;
  holdId: string;
  /** Upstream messages after our session.update, parsed. */
  forwarded(): Array<Record<string, any>>;
  appendedSeconds(): number;
}

interface StartOptions {
  plan?: Plan;
  /** Seconds already in usage for the plan's key before the session opens. */
  used?: number;
  connect?: (up: WebSocket) => Promise<WebSocket>;
  store?: SpyStore;
  opts?: Partial<RelayOptions>;
}

/** Opens a hold the way the handler does, then starts a relay on it. */
async function start(o: StartOptions = {}): Promise<Session> {
  const c = pair();
  const u = pair();
  const store = o.store ?? new SpyStore();
  const p = o.plan ?? plan();
  if (o.used) await store.inner.add(p.key, p.period, o.used);
  const id = crypto.randomUUID();
  const limits = o.opts?.limits ?? LIMITS;
  const hold = await store.open(id, p.key, p.period, p.limitSeconds, Math.min(limits.holdSeconds, limits.sessionSeconds));
  expect(hold.granted).toBeGreaterThan(0);
  const relay = new Relay({
    client: c.relaySide,
    connectUpstream: () => (o.connect ? o.connect(u.relaySide) : Promise.resolve(u.relaySide)),
    store,
    plan: p,
    hold: { id, ...hold },
    waitUntil: () => {},
    drainTimeoutMs: 300,
    settleRetryMs: [5, 5],
    log: () => {},
    ...o.opts,
  });
  relay.start();
  const s: Session = {
    relay,
    client: c.test,
    upstream: u.test,
    store,
    plan: p,
    holdId: id,
    forwarded: () => u.test.json().slice(1),
    appendedSeconds: () =>
      s.forwarded().filter((e) => e.type === "input_audio_buffer.append").reduce((t, e) => t + atob(e.audio).length / 48_000, 0),
  };
  return s;
}

/** The session is over and the client has everything we sent it. */
async function ended(s: Session): Promise<void> {
  await s.relay.done;
  await waitFor(() => s.client.closed !== null, "client closed");
}

const dbSeconds = (p: Plan) => new D1UsageStore(env.DB).get(p.key, p.period);
const holdsLeft = async (p: Plan) =>
  (await env.DB.prepare("SELECT COUNT(*) AS n FROM holds WHERE key = ?1").bind(p.key).first<number>("n")) ?? 0;

describe("relay", () => {
  let s: Session;
  beforeEach(() => {
    n++;
  });

  it("sends vikey.usage first, then our exact session.update upstream", async () => {
    s = await start({ used: 125.04 });
    await waitFor(() => s.client.messages.length >= 1 && s.upstream.messages.length >= 1);
    expect(s.client.json()[0]).toEqual({
      type: "vikey.usage",
      plan: "sandbox",
      used_seconds: 125,
      limit_seconds: 1800,
      period_ends: "2027-01-01T00:00:00.000Z",
    });
    expect(s.upstream.messages[0]).toBe(SESSION_UPDATE);
  });

  it("never forwards the client's session.update (or anything not allowed)", async () => {
    s = await start();
    s.client.ws.send('{"type":"session.update","session":{"type":"transcription","audio":{"input":{"transcription":{"model":"gpt-4o-transcribe"}}}}}');
    s.client.ws.send('{"type":"response.create"}');
    s.client.ws.send("garbage");
    s.client.ws.send(append(0.1));
    s.client.ws.send(COMMIT);
    await waitFor(() => s.forwarded().length >= 2);
    await tick(20);
    expect(s.upstream.messages.filter((m) => m.includes("session.update"))).toEqual([SESSION_UPDATE]);
    expect(s.forwarded().map((e) => e.type)).toEqual(["input_audio_buffer.append", "input_audio_buffer.commit"]);
  });

  it("queues client events until OpenAI is connected, in order", async () => {
    let release!: () => void;
    const gate = new Promise<void>((r) => (release = r));
    s = await start({ connect: async (up) => (await gate, up) });
    s.client.ws.send(JSON.stringify({ type: "input_audio_buffer.append", audio: pcmBase64(0.1), event_id: "a1" }));
    s.client.ws.send(JSON.stringify({ type: "input_audio_buffer.append", audio: pcmBase64(0.2), event_id: "a2" }));
    s.client.ws.send(JSON.stringify({ type: "input_audio_buffer.commit", event_id: "c1" }));
    await tick(30);
    expect(s.upstream.messages).toEqual([]);
    release();
    await waitFor(() => s.upstream.messages.length >= 4);
    expect(s.upstream.messages[0]).toBe(SESSION_UPDATE);
    expect(s.forwarded().map((e) => e.event_id)).toEqual(["a1", "a2", "c1"]);
  });

  it("forwards every upstream event to the client unchanged", async () => {
    s = await start();
    await waitFor(() => s.upstream.messages.length >= 1);
    const events = [
      '{"type":"session.updated","session":{"type":"transcription"}}',
      '{"type":"conversation.item.input_audio_transcription.delta","item_id":"i1","delta":" xin"}',
      '{"type":"error","error":{"type":"invalid_request_error","code":"x","message":"y"}}',
      '{"type":"something.new","weird":[1,2,3]}',
    ];
    for (const e of events) s.upstream.ws.send(e);
    await waitFor(() => s.client.messages.length >= 1 + events.length);
    expect(s.client.messages.slice(1)).toEqual(events);
  });

  it("reserves ahead in 10 s steps, never forwards past the hold, and charges what was forwarded once on close", async () => {
    s = await start();
    const holdNow = () => env.DB.prepare("SELECT seconds FROM holds WHERE id = ?1").bind(s.holdId).first<number>("seconds");
    for (let i = 0; i < 50; i++) s.client.ws.send(append(0.5)); // 25 s
    await waitFor(() => s.forwarded().length >= 50);
    // Opened with 10; asked for the next step each time less than 5 s was left.
    expect(s.store.extends).toEqual([20, 30]);
    expect(await holdNow()).toBe(30);
    expect(await dbSeconds(s.plan)).toBe(30); // while open: the hold counts in full
    s.client.ws.close(1000);
    await ended(s);
    expect(s.store.settles).toEqual([25]);
    expect(await dbSeconds(s.plan)).toBeCloseTo(25, 6);
    expect(await holdsLeft(s.plan)).toBe(0);
    expect(s.upstream.closed).not.toBeNull(); // client closed → upstream closed
  });

  it("closes the client and writes usage when OpenAI closes", async () => {
    s = await start();
    s.client.ws.send(append(1.5));
    await waitFor(() => s.forwarded().length >= 1);
    s.upstream.ws.close(1000, "bye");
    await ended(s);
    await waitFor(() => s.client.closed !== null);
    expect(await dbSeconds(s.plan)).toBeCloseTo(1.5, 6);
  });

  it("cuts off at the quota: lets OpenAI finish the last words, then vikey_quota and close both", async () => {
    s = await start({ plan: plan(10), used: 8 }); // 2 s left
    for (let i = 0; i < 6; i++) s.client.ws.send(append(0.5)); // 3 s offered
    await waitFor(() => s.forwarded().some((e) => e.type === "input_audio_buffer.commit"), "relay commit");
    expect(s.appendedSeconds()).toBeCloseTo(2, 6);
    expect(s.relay.state).toBe("draining");
    // OpenAI finishes the turn; its final text must reach the client before the error.
    s.upstream.ws.send('{"type":"input_audio_buffer.committed","item_id":"it1"}');
    s.upstream.ws.send('{"type":"conversation.item.input_audio_transcription.completed","item_id":"it1","transcript":"xin chào"}');
    await ended(s);
    await waitFor(() => s.client.closed !== null && s.upstream.closed !== null);
    const types = s.client.types();
    expect(types.slice(-2)).toEqual(["conversation.item.input_audio_transcription.completed", "error"]);
    expect(s.client.json().at(-1)!.error.code).toBe("vikey_quota");
    expect(await dbSeconds(s.plan)).toBeCloseTo(10, 6);
  });

  it("cuts off right away when nothing is waiting, and after the drain timeout otherwise", async () => {
    s = await start({ plan: plan(10), used: 10 - 0.05 }); // less than one chunk left: nothing forwarded
    s.client.ws.send(append(0.1));
    await ended(s);
    expect(s.appendedSeconds()).toBe(0);
    expect(s.client.json().at(-1)!.error.code).toBe("vikey_quota");

    const t = await start({ plan: plan(10), used: 9 }); // OpenAI never answers the commit
    for (let i = 0; i < 3; i++) t.client.ws.send(append(0.5));
    await ended(t);
    expect(t.client.json().at(-1)!.error.code).toBe("vikey_quota");
    expect(t.appendedSeconds()).toBeCloseTo(1, 6);
    expect(await dbSeconds(t.plan)).toBeCloseTo(10, 6); // 9 before + this session's 1
  });

  it("drops client audio after the cut-off", async () => {
    s = await start({ plan: plan(10), used: 9.5 });
    s.client.ws.send(append(0.5));
    await waitFor(() => s.relay.state === "draining");
    s.client.ws.send(append(0.5));
    s.client.ws.send(append(0.5));
    await ended(s);
    expect(s.appendedSeconds()).toBeCloseTo(0.5, 6);
  });

  it("sees other sessions' usage when it grows its hold, and stops there", async () => {
    s = await start({ plan: plan(30), used: 0 });
    // Another device spends 15 s on the same key while this session runs (its first 10 s are already held).
    await new D1UsageStore(env.DB).add(s.plan.key, s.plan.period, 15);
    for (let i = 0; i < 20; i++) s.client.ws.send(append(0.5)); // 10 s → asks for more, gets 5
    await waitFor(() => s.relay.used() === 25, "hold answer applied");
    for (let i = 0; i < 20; i++) s.client.ws.send(append(0.5)); // offers 10 s more
    await ended(s);
    expect(s.appendedSeconds()).toBeCloseTo(15, 6);
    expect(s.client.json().at(-1)!.error.code).toBe("vikey_quota");
    expect(await dbSeconds(s.plan)).toBeCloseTo(30, 6);
  });

  it("concurrent sessions on one key share what's left: together never past the limit", async () => {
    const p = plan(30);
    const a = await start({ plan: p, used: 15 }); // holds 10 of the 15 left
    const b = await start({ plan: p }); // holds the other 5
    for (let i = 0; i < 20; i++) {
      a.client.ws.send(append(0.5)); // each offers 10 s
      b.client.ws.send(append(0.5));
    }
    await Promise.all([ended(a), ended(b)]);
    expect(a.appendedSeconds() + b.appendedSeconds()).toBeCloseTo(15, 6);
    expect(a.client.json().at(-1)!.error.code).toBe("vikey_quota");
    expect(b.client.json().at(-1)!.error.code).toBe("vikey_quota");
    expect(await dbSeconds(p)).toBeCloseTo(30, 6);
    expect(await holdsLeft(p)).toBe(0);
  });

  it("a final usage write that fails is retried and counted once", async () => {
    s = await start();
    s.store.failSettles = 1;
    for (let i = 0; i < 7; i++) s.client.ws.send(append(0.5));
    await waitFor(() => s.forwarded().length >= 7);
    s.client.ws.close(1000);
    await ended(s);
    expect(s.store.settles).toEqual([3.5, 3.5]);
    expect(await dbSeconds(s.plan)).toBeCloseTo(3.5, 6);
    expect(await holdsLeft(s.plan)).toBe(0);
    // Settling again (a retry of a write that went through) changes nothing.
    await s.store.inner.settle(s.holdId, 3.5);
    expect(await dbSeconds(s.plan)).toBeCloseTo(3.5, 6);
  });

  it("if the final write never lands, the hold keeps counting in full (never less than was forwarded)", async () => {
    s = await start();
    s.store.failSettles = 99;
    for (let i = 0; i < 7; i++) s.client.ws.send(append(0.5));
    await waitFor(() => s.forwarded().length >= 7);
    s.client.ws.close(1000);
    await ended(s);
    expect(s.store.settles.length).toBe(3); // first try + 2 retries
    const counted = await dbSeconds(s.plan);
    expect(counted).toBeGreaterThanOrEqual(3.5);
    expect(counted).toBeLessThanOrEqual(3.5 + 2 * LIMITS.holdSeconds);
  });

  it("a hold request that fails is tried again; if D1 stays down, the session stops at its hold (vikey_upstream)", async () => {
    s = await start();
    s.store.failExtends = 1;
    for (let i = 0; i < 30; i++) s.client.ws.send(append(0.5)); // 15 s: needs more than the first 10
    await waitFor(() => s.forwarded().length >= 30, "all forwarded after the retry");
    s.client.ws.close(1000);
    await ended(s);
    expect(await dbSeconds(s.plan)).toBeCloseTo(15, 6);

    const t = await start();
    t.store.failExtends = 99;
    for (let i = 0; i < 30; i++) t.client.ws.send(append(0.5));
    await ended(t);
    expect(t.appendedSeconds()).toBeCloseTo(10, 6);
    expect(t.client.json().at(-1)!.error.code).toBe("vikey_upstream");
    expect(await dbSeconds(t.plan)).toBeCloseTo(10, 6);
  });

  it("gives client commits without an event_id one, so errors can be matched to them", async () => {
    s = await start();
    s.client.ws.send(append(0.2));
    s.client.ws.send(COMMIT);
    s.client.ws.send(JSON.stringify({ type: "input_audio_buffer.commit", event_id: "mine" }));
    await waitFor(() => s.forwarded().length >= 3);
    const ids = s.forwarded().slice(1).map((e) => e.event_id);
    expect(ids[0]).toMatch(/^vikey_/);
    expect(ids[1]).toBe("mine");
  });

  it("an upstream error that isn't about a commit doesn't end the drain early", async () => {
    s = await start({ plan: plan(10), used: 8 });
    for (let i = 0; i < 6; i++) s.client.ws.send(append(0.5));
    await waitFor(() => s.forwarded().some((e) => e.type === "input_audio_buffer.commit"), "relay commit");
    s.upstream.ws.send('{"type":"error","error":{"type":"invalid_request_error","code":"x","message":"about an append","event_id":"evt_1"}}');
    s.upstream.ws.send('{"type":"error","error":{"type":"server_error","message":"no event_id"}}');
    await tick(50);
    expect(s.relay.state).toBe("draining"); // still waiting for the cut-off commit's text
    s.upstream.ws.send('{"type":"input_audio_buffer.committed","item_id":"it1"}');
    s.upstream.ws.send('{"type":"conversation.item.input_audio_transcription.completed","item_id":"it1","transcript":"chào"}');
    await ended(s);
    expect(s.client.types().slice(-2)).toEqual(["conversation.item.input_audio_transcription.completed", "error"]);
  });

  it("an error answering the cut-off commit (its event_id) ends the drain right away", async () => {
    s = await start({ plan: plan(10), used: 8, opts: { drainTimeoutMs: 60_000 } });
    for (let i = 0; i < 6; i++) s.client.ws.send(append(0.5));
    await waitFor(() => s.forwarded().some((e) => e.type === "input_audio_buffer.commit"), "relay commit");
    const commitId = s.forwarded().find((e) => e.type === "input_audio_buffer.commit")!.event_id;
    expect(typeof commitId).toBe("string");
    s.upstream.ws.send(JSON.stringify({ type: "error", error: { type: "invalid_request_error", code: "input_audio_buffer_commit_empty", event_id: commitId } }));
    await ended(s); // without the match this would wait the full 60 s drain timeout
    expect(s.client.json().at(-1)!.error.code).toBe("vikey_quota");
  });

  it("caps one session at 10 minutes of audio (vikey_session_limit)", async () => {
    // One hold covers the whole session, so the 15 s chunks (sent all at once) don't wait in the queue for D1.
    s = await start({ plan: plan(100_000), used: 0, opts: { limits: { ...LIMITS, holdSeconds: 600 } } });
    const chunk = append(15); // 720 kB of PCM → ~960 kB of base64, under the 1 MiB message cap
    for (let i = 0; i < 41; i++) s.client.ws.send(chunk); // 615 s offered
    await ended(s);
    expect(s.appendedSeconds()).toBeCloseTo(600, 6);
    expect(s.client.json().at(-1)!.error.code).toBe("vikey_session_limit");
    expect(await dbSeconds(s.plan)).toBeCloseTo(600, 6);
  });

  it("caps how long one session stays open, audio or not (vikey_session_limit)", async () => {
    s = await start({ opts: { limits: { ...LIMITS, sessionWallSeconds: 0.1 } } });
    s.client.ws.send(append(0.5));
    await ended(s);
    expect(s.client.json().at(-1)!.error.code).toBe("vikey_session_limit");
    expect(await dbSeconds(s.plan)).toBeCloseTo(0.5, 6);
  });

  it("a failed upstream connect → vikey_upstream error and close, nothing metered", async () => {
    s = await start({ connect: () => Promise.reject(new Error("HTTP 401")) });
    s.client.ws.send(append(0.5));
    await ended(s);
    await waitFor(() => s.client.closed !== null);
    const last = s.client.json().at(-1)!;
    expect(last.type).toBe("error");
    expect(last.error.code).toBe("vikey_upstream");
    expect(s.store.settles).toEqual([0]);
    expect(await dbSeconds(s.plan)).toBe(0);
    expect(await holdsLeft(s.plan)).toBe(0);
  });

  it("a hanging upstream connect times out", async () => {
    s = await start({ connect: () => new Promise(() => {}), opts: { connectTimeoutMs: 50 } });
    await ended(s);
    expect(s.client.json().at(-1)!.error.code).toBe("vikey_upstream");
  });

  it("the client leaving while connecting closes the late upstream", async () => {
    let release!: () => void;
    const gate = new Promise<void>((r) => (release = r));
    s = await start({ connect: async (up) => (await gate, up) });
    s.client.ws.send(append(0.5));
    await tick(10);
    s.client.ws.close(1000);
    await ended(s);
    release();
    await waitFor(() => s.upstream.closed !== null, "late upstream closed");
    expect(await dbSeconds(s.plan)).toBe(0);
  });
});
