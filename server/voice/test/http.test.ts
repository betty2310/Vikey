import { createExecutionContext, env, waitOnExecutionContext } from "cloudflare:test";
import { beforeAll, describe, expect, it } from "vitest";
import { SESSION_UPDATE } from "../src/config";
import { createHandler } from "../src/handler";
import { D1UsageStore } from "../src/usage";
import { appTransaction, makeChain, pcmBase64, signJws, subscription, type TestChain } from "./helpers/chain";
import { pair, peer, waitFor } from "./helpers/sockets";

let chain: TestChain;
beforeAll(async () => {
  chain = await makeChain();
});

const INSTALL = "5f0c1a2e-8b7d-4c3f-9a1e-2d4b6c8e0f13";

async function call(path: string, init: RequestInit & { upstream?: WebSocket } = {}) {
  const worker = createHandler({
    rootFingerprint: chain.rootFingerprint,
    connectUpstream: async () => init.upstream ?? Promise.reject(new Error("no upstream in this test")),
    relay: { log: () => {} },
  });
  const ctx = createExecutionContext();
  const res = await worker.fetch!(new Request(`https://voice.vikey.app${path}`, init) as any, env, ctx);
  return { res, ctx };
}

const auth = (jws: string) => ({ Authorization: `Bearer ${jws}`, "X-Vikey-Install": INSTALL });
const ws = { Upgrade: "websocket" };

describe("routes", () => {
  it("404 for other paths, 405 for other methods, 426 for a non-upgrade realtime request", async () => {
    expect((await call("/")).res.status).toBe(404);
    expect((await call("/v1/usage/x")).res.status).toBe(404);
    expect((await call("/v1/realtime2")).res.status).toBe(404);
    expect((await call("/v1/usage", { method: "POST" })).res.status).toBe(405);
    expect((await call("/v1/realtime")).res.status).toBe(426);
  });

  it("/v1/usage: 401 without a token, with garbage, with a wrong bundle", async () => {
    const r1 = (await call("/v1/usage")).res;
    expect(r1.status).toBe(401);
    expect(await r1.json()).toEqual({ error: "unauthorized", reason: "missing_token" });
    expect((await call("/v1/usage", { headers: { Authorization: "Bearer abc.def.ghi" } })).res.status).toBe(401);
    const wrong = await signJws(subscription({ bundleId: "com.example" }), chain);
    expect((await call("/v1/usage", { headers: auth(wrong) })).res.status).toBe(401);
  });

  it("/v1/usage: plan, used, limit and period end", async () => {
    const jws = await signJws(subscription({ productId: "com.devuap.vikey.ios.voice.monthly", transactionId: "http-1" }), chain);
    await new D1UsageStore(env.DB).add("sub:http-1", "p", 61.26);
    const { res } = await call("/v1/usage", { headers: auth(jws) });
    expect(res.status).toBe(200);
    const body = (await res.json()) as Record<string, unknown>;
    expect(body).toMatchObject({ plan: "monthly", used_seconds: 61.3, limit_seconds: 12000 });
    expect(typeof body.period_ends).toBe("string");

    const free = await call("/v1/usage", { headers: auth(await signJws(appTransaction({ appTransactionId: "http-free" }), chain)) });
    expect(await free.res.json()).toEqual({ plan: "free", used_seconds: 0, limit_seconds: 1800, period_ends: null });
  });

  it("free plan is bound to the device: missing header / other device → 401, own device → 200", async () => {
    const jws = await signJws(appTransaction({ appTransactionId: undefined }), chain);
    const noHeader = (await call("/v1/usage", { headers: { Authorization: `Bearer ${jws}` } })).res;
    expect(noHeader.status).toBe(401);
    expect(await noHeader.json()).toEqual({ error: "unauthorized", reason: "missing_install_id" });
    const other = (await call("/v1/usage", { headers: { Authorization: `Bearer ${jws}`, "X-Vikey-Install": "0b9c6e2a-3d41-4f8e-a7b2-91c5d4e6f708" } })).res;
    expect(other.status).toBe(401);
    expect(await other.json()).toEqual({ error: "unauthorized", reason: "device_mismatch" });
    const ws401 = (await call("/v1/realtime", { headers: { ...ws, Authorization: `Bearer ${jws}`, "X-Vikey-Install": "0b9c6e2a-3d41-4f8e-a7b2-91c5d4e6f708" } })).res;
    expect(ws401.status).toBe(401);
    const own = (await call("/v1/usage", { headers: auth(jws) })).res;
    expect(own.status).toBe(200);
    expect(await own.json()).toMatchObject({ plan: "free", limit_seconds: 1800 });
  });

  it("/v1/realtime: refuses the upgrade with 401 without a valid JWS", async () => {
    const r1 = (await call("/v1/realtime", { headers: ws })).res;
    expect(r1.status).toBe(401);
    expect(r1.webSocket).toBeNull();
    const r2 = (await call("/v1/realtime", { headers: { ...ws, Authorization: "Bearer x.y.z" } })).res;
    expect(r2.status).toBe(401);
    const expired = await signJws(subscription({ expiresDate: Date.now() - 1000 }), chain);
    expect((await call("/v1/realtime", { headers: { ...ws, ...auth(expired) } })).res.status).toBe(401);
  });

  it("/v1/realtime: no minutes left → accepts, sends vikey_quota, closes; OpenAI never contacted", async () => {
    const jws = await signJws(appTransaction({ appTransactionId: "http-spent" }), chain);
    await new D1UsageStore(env.DB).add("free:http-spent", "lifetime", 1800);
    const { res } = await call("/v1/realtime", { headers: { ...ws, ...auth(jws) } });
    expect(res.status).toBe(101);
    const client = peer(res.webSocket!);
    await waitFor(() => client.closed !== null);
    expect(client.json()).toEqual([{ type: "error", error: { code: "vikey_quota", message: expect.any(String) } }]);
  });

  it("/v1/realtime: end to end through the handler with a fake OpenAI", async () => {
    const jws = await signJws(subscription({ environment: "Sandbox", originalTransactionId: "http-e2e" }), chain);
    const up = pair();
    const { res, ctx } = await call("/v1/realtime", { headers: { ...ws, ...auth(jws) }, upstream: up.relaySide });
    expect(res.status).toBe(101);
    const client = peer(res.webSocket!);
    client.ws.send('{"type":"session.update","session":{"type":"realtime"}}');
    client.ws.send(JSON.stringify({ type: "input_audio_buffer.append", audio: pcmBase64(1.2) }));
    client.ws.send('{"type":"input_audio_buffer.commit"}');
    await waitFor(() => up.test.messages.length >= 3);
    expect(up.test.messages[0]).toBe(SESSION_UPDATE);
    expect(up.test.types()).toEqual(["session.update", "input_audio_buffer.append", "input_audio_buffer.commit"]);
    up.test.ws.send('{"type":"conversation.item.input_audio_transcription.delta","item_id":"i","delta":" xin chào"}');
    await waitFor(() => client.messages.length >= 2);
    expect(client.json()[0]).toMatchObject({ type: "vikey.usage", plan: "sandbox", used_seconds: 0, limit_seconds: 1800 });
    expect(client.json()[1].delta).toBe(" xin chào");
    client.ws.close(1000);
    await waitFor(() => up.test.closed !== null);
    await waitOnExecutionContext(ctx);
    const month = new Date().toISOString().slice(0, 7);
    expect(await new D1UsageStore(env.DB).get("sandbox:http-e2e", month)).toBeCloseTo(1.2, 6);
  });
});
