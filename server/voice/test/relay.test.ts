import { env } from "cloudflare:test";
import { beforeEach, describe, expect, it } from "vitest";
import { SESSION_UPDATE } from "../src/config";
import type { Plan } from "../src/plans";
import { Relay, type RelayOptions } from "../src/relay";
import { D1UsageStore, type UsageStore } from "../src/usage";
import { pcmBase64 } from "./helpers/chain";
import { pair, waitFor, tick, type Peer } from "./helpers/sockets";

const append = (seconds: number) => JSON.stringify({ type: "input_audio_buffer.append", audio: pcmBase64(seconds) });
const COMMIT = '{"type":"input_audio_buffer.commit"}';

let n = 0;
function plan(limitSeconds = 1800): Plan {
  return { plan: "sandbox", key: `test:${++n}:${Date.now()}`, period: "2026-12", limitSeconds, periodEnds: "2027-01-01T00:00:00.000Z" };
}

/** D1 store that records every add, to prove each second is written exactly once. */
class SpyStore implements UsageStore {
  adds: number[] = [];
  inner = new D1UsageStore(env.DB);
  get(k: string, p: string) {
    return this.inner.get(k, p);
  }
  add(k: string, p: string, s: number) {
    this.adds.push(s);
    return this.inner.add(k, p, s);
  }
}

interface Session {
  relay: Relay;
  client: Peer;
  upstream: Peer;
  store: SpyStore;
  plan: Plan;
  /** Upstream messages after our session.update, parsed. */
  forwarded(): Array<Record<string, any>>;
  appendedSeconds(): number;
}

function start(o: { plan?: Plan; used?: number; connect?: (up: WebSocket) => Promise<WebSocket>; opts?: Partial<RelayOptions> } = {}): Session {
  const c = pair();
  const u = pair();
  const store = new SpyStore();
  const p = o.plan ?? plan();
  const relay = new Relay({
    client: c.relaySide,
    connectUpstream: () => (o.connect ? o.connect(u.relaySide) : Promise.resolve(u.relaySide)),
    store,
    plan: p,
    usedSeconds: o.used ?? 0,
    waitUntil: () => {},
    drainTimeoutMs: 300,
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

describe("relay", () => {
  let s: Session;
  beforeEach(() => {
    n++;
  });

  it("sends vikey.usage first, then our exact session.update upstream", async () => {
    s = start({ used: 125.04 });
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
    s = start();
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
    s = start({ connect: async (up) => (await gate, up) });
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
    s = start();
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

  it("meters forwarded audio and writes it at least every 10 s and on close, exactly once", async () => {
    s = start();
    for (let i = 0; i < 50; i++) s.client.ws.send(append(0.5)); // 25 s
    await waitFor(() => s.forwarded().length >= 50);
    await waitFor(() => s.store.adds.length >= 2, "two periodic writes");
    expect(s.store.adds.slice(0, 2)).toEqual([10, 10]);
    s.client.ws.close(1000);
    await ended(s);
    expect(s.store.adds.reduce((a, b) => a + b, 0)).toBeCloseTo(25, 6);
    expect(await dbSeconds(s.plan)).toBeCloseTo(25, 6);
    expect(s.upstream.closed).not.toBeNull(); // client closed → upstream closed
  });

  it("closes the client and writes usage when OpenAI closes", async () => {
    s = start();
    s.client.ws.send(append(1.5));
    await waitFor(() => s.forwarded().length >= 1);
    s.upstream.ws.close(1000, "bye");
    await ended(s);
    await waitFor(() => s.client.closed !== null);
    expect(await dbSeconds(s.plan)).toBeCloseTo(1.5, 6);
  });

  it("cuts off at the quota: lets OpenAI finish the last words, then vikey_quota and close both", async () => {
    s = start({ plan: plan(10), used: 8 }); // 2 s left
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
    expect(await dbSeconds(s.plan)).toBeCloseTo(2, 6);
  });

  it("cuts off right away when nothing is waiting, and after the drain timeout otherwise", async () => {
    s = start({ plan: plan(10), used: 10 - 0.05 }); // less than one chunk left: nothing forwarded
    s.client.ws.send(append(0.1));
    await ended(s);
    expect(s.appendedSeconds()).toBe(0);
    expect(s.client.json().at(-1)!.error.code).toBe("vikey_quota");

    const t = start({ plan: plan(10), used: 9 }); // OpenAI never answers the commit
    for (let i = 0; i < 3; i++) t.client.ws.send(append(0.5));
    await ended(t);
    expect(t.client.json().at(-1)!.error.code).toBe("vikey_quota");
    expect(t.appendedSeconds()).toBeCloseTo(1, 6);
    expect(await dbSeconds(t.plan)).toBeCloseTo(1, 6); // only this session's seconds are written
  });

  it("drops client audio after the cut-off", async () => {
    s = start({ plan: plan(10), used: 9.5 });
    s.client.ws.send(append(0.5));
    await waitFor(() => s.relay.state === "draining");
    s.client.ws.send(append(0.5));
    s.client.ws.send(append(0.5));
    await ended(s);
    expect(s.appendedSeconds()).toBeCloseTo(0.5, 6);
  });

  it("sees other sessions' usage at each write and stops there", async () => {
    s = start({ plan: plan(30), used: 0 });
    // Another device spends 15 s on the same key while this session runs.
    await new D1UsageStore(env.DB).add(s.plan.key, s.plan.period, 15);
    for (let i = 0; i < 20; i++) s.client.ws.send(append(0.5)); // 10 s → first write
    await waitFor(() => s.store.adds.length >= 1);
    await tick(30);
    for (let i = 0; i < 20; i++) s.client.ws.send(append(0.5)); // offers 10 s more
    await ended(s);
    // First write at 10 s returns total 25 → 5 s left; stops at 15 s for this session.
    expect(s.appendedSeconds()).toBeCloseTo(15, 6);
    expect(s.client.json().at(-1)!.error.code).toBe("vikey_quota");
    expect(await dbSeconds(s.plan)).toBeCloseTo(30, 6);
  });

  it("caps one session at 10 minutes of audio (vikey_session_limit)", async () => {
    s = start({ plan: plan(100_000), used: 0 });
    const chunk = append(15); // 720 kB of PCM → ~960 kB of base64, under the 1 MiB message cap
    for (let i = 0; i < 41; i++) s.client.ws.send(chunk); // 615 s offered
    await ended(s);
    expect(s.appendedSeconds()).toBeCloseTo(600, 6);
    expect(s.client.json().at(-1)!.error.code).toBe("vikey_session_limit");
    expect(await dbSeconds(s.plan)).toBeCloseTo(600, 6);
  });

  it("a failed upstream connect → vikey_upstream error and close, nothing metered", async () => {
    s = start({ connect: () => Promise.reject(new Error("HTTP 401")) });
    s.client.ws.send(append(0.5));
    await ended(s);
    await waitFor(() => s.client.closed !== null);
    const last = s.client.json().at(-1)!;
    expect(last.type).toBe("error");
    expect(last.error.code).toBe("vikey_upstream");
    expect(s.store.adds).toEqual([]);
  });

  it("a hanging upstream connect times out", async () => {
    s = start({ connect: () => new Promise(() => {}), opts: { connectTimeoutMs: 50 } });
    await ended(s);
    expect(s.client.json().at(-1)!.error.code).toBe("vikey_upstream");
  });

  it("the client leaving while connecting closes the late upstream", async () => {
    let release!: () => void;
    const gate = new Promise<void>((r) => (release = r));
    s = start({ connect: async (up) => (await gate, up) });
    s.client.ws.send(append(0.5));
    await tick(10);
    s.client.ws.close(1000);
    await ended(s);
    release();
    await waitFor(() => s.upstream.closed !== null, "late upstream closed");
    expect(s.store.adds).toEqual([]);
  });
});
