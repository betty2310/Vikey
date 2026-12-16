// Real end-to-end check of the relay against OpenAI, LOCALLY: starts `wrangler dev` with test/e2e/wrangler.toml
// (trusts a self-made root, never deployed), signs a StoreKit-like JWS with that root, streams a 24 kHz PCM16
// WAV through ws://localhost/v1/realtime, prints the transcription, and checks the metering.
//
//   say -o x.aiff "xin chào" && afconvert -f WAVE -d LEI16@24000 -c 1 x.aiff x.wav
//   OPENAI_API_KEY=sk-... npm run e2e -- x.wav
import { spawn } from "node:child_process";
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import WebSocket from "ws";
import { TEST_NONCE, appTransaction, deviceVerificationFor, makeChain, signJws, subscription } from "../helpers/chain";

const here = dirname(fileURLToPath(import.meta.url));
const PORT = 8799;
const BASE = `http://127.0.0.1:${PORT}`;
const DEVICE_ID = crypto.randomUUID().toUpperCase(); // stands in for AppStore.deviceVerificationID

function pcmFromWav(path: string): Buffer {
  const b = readFileSync(path);
  if (b.toString("ascii", 0, 4) !== "RIFF" || b.toString("ascii", 8, 12) !== "WAVE") throw new Error("not a WAV file");
  let off = 12;
  let fmtOk = false;
  while (off + 8 <= b.length) {
    const id = b.toString("ascii", off, off + 4);
    const size = b.readUInt32LE(off + 4);
    if (id === "fmt ") {
      const [format, channels, rate, bits] = [b.readUInt16LE(off + 8), b.readUInt16LE(off + 10), b.readUInt32LE(off + 12), b.readUInt16LE(off + 22)];
      fmtOk = format === 1 && channels === 1 && rate === 24000 && bits === 16;
    }
    if (id === "data") {
      if (!fmtOk) throw new Error("need PCM16 mono 24 kHz (afconvert -f WAVE -d LEI16@24000 -c 1)");
      return b.subarray(off + 8, off + 8 + size);
    }
    off += 8 + size + (size % 2);
  }
  throw new Error("no data chunk");
}

async function waitForServer(): Promise<void> {
  for (let i = 0; i < 120; i++) {
    try {
      const r = await fetch(`${BASE}/v1/usage`);
      if (r.status === 401) return;
    } catch {}
    await new Promise((r) => setTimeout(r, 500));
  }
  throw new Error("wrangler dev did not start");
}

async function usage(jws: string) {
  const r = await fetch(`${BASE}/v1/usage`, { headers: { Authorization: `Bearer ${jws}`, "X-Vikey-Install": DEVICE_ID } });
  return { status: r.status, body: await r.json() };
}

function dictate(jws: string, pcm: Buffer): Promise<{ events: any[]; transcript: string }> {
  return new Promise((resolve, reject) => {
    const ws = new WebSocket(`ws://127.0.0.1:${PORT}/v1/realtime`, {
      headers: { Authorization: `Bearer ${jws}`, "X-Vikey-Install": DEVICE_ID },
    });
    const events: any[] = [];
    let transcript = "";
    const timer = setTimeout(() => {
      ws.close();
      reject(new Error("no final transcript within 30 s"));
    }, 30_000);
    ws.on("unexpected-response", (_req, res) => reject(new Error(`upgrade refused: HTTP ${res.statusCode}`)));
    ws.on("error", reject);
    ws.on("open", async () => {
      // What a malicious client would try: pick another model. The relay must drop it.
      ws.send(JSON.stringify({ type: "session.update", session: { type: "transcription", audio: { input: { transcription: { model: "gpt-4o-transcribe" } } } } }));
      await new Promise((r) => setTimeout(r, 50));
      const chunk = 4800; // 0.1 s
      for (let i = 0; i < pcm.length; i += chunk) {
        ws.send(JSON.stringify({ type: "input_audio_buffer.append", audio: pcm.subarray(i, i + chunk).toString("base64") }));
        await new Promise((r) => setTimeout(r, 25)); // 4x real time
      }
      ws.send(JSON.stringify({ type: "input_audio_buffer.commit" }));
    });
    ws.on("message", (data) => {
      const e = JSON.parse(String(data));
      events.push(e);
      if (e.type === "conversation.item.input_audio_transcription.delta") process.stdout.write(`  delta: ${JSON.stringify(e.delta)}\n`);
      else console.log(`  event: ${e.type}${e.type === "error" ? " " + JSON.stringify(e.error) : ""}`);
      if (e.type === "conversation.item.input_audio_transcription.completed") {
        transcript = e.transcript;
        clearTimeout(timer);
        ws.close(1000);
      }
    });
    ws.on("close", () => resolve({ events, transcript }));
  });
}

async function main() {
  const wav = process.argv[2];
  const key = process.env.OPENAI_API_KEY;
  if (!wav || !key) throw new Error("usage: OPENAI_API_KEY=... npm run e2e -- clip.wav");
  const pcm = pcmFromWav(wav);
  const seconds = pcm.length / 48_000;

  const chain = await makeChain({ tag: "E2E" });
  const sandboxSub = await signJws(subscription({ environment: "Sandbox", originalTransactionId: `e2e-${Date.now()}` }), chain);
  const free = await signJws(
    appTransaction({ appTransactionId: undefined, deviceVerificationNonce: TEST_NONCE, deviceVerification: await deviceVerificationFor(TEST_NONCE, DEVICE_ID) }),
    chain,
  );

  const tmp = mkdtempSync(join(tmpdir(), "vikey-voice-e2e-"));
  const envFile = join(tmp, ".env");
  writeFileSync(envFile, `OPENAI_API_KEY=${key}\nTEST_ROOT_FP=${chain.rootFingerprint}\n`, { mode: 0o600 });
  const dev = spawn(
    "npx",
    ["wrangler", "dev", "-c", join(here, "wrangler.toml"), "--port", String(PORT), "--env-file", envFile, "--persist-to", join(tmp, "state"), "--local"],
    { cwd: join(here, "..", ".."), stdio: ["ignore", "pipe", "pipe"], env: { ...process.env, OPENAI_API_KEY: "" } },
  );
  let log = "";
  dev.stdout.on("data", (d) => (log += d));
  dev.stderr.on("data", (d) => (log += d));
  let failed = false;
  const check = (ok: boolean, what: string) => {
    console.log(`${ok ? "PASS" : "FAIL"} ${what}`);
    if (!ok) failed = true;
  };
  try {
    await waitForServer();
    console.log(`wrangler dev up on ${BASE}; clip ${seconds.toFixed(2)} s`);

    check((await fetch(`${BASE}/v1/usage`)).status === 401, "usage without auth → 401");
    check((await usage("a.b.c")).status === 401, "garbage JWS → 401");

    const before = await usage(sandboxSub);
    check(before.status === 200 && before.body.plan === "sandbox" && before.body.used_seconds === 0, `usage before: ${JSON.stringify(before.body)}`);

    console.log("dictating (sandbox subscription):");
    const { events, transcript } = await dictate(sandboxSub, pcm);
    check(events[0]?.type === "vikey.usage", "first event is vikey.usage");
    const updated = events.find((e) => e.type === "session.updated");
    const model = updated?.session?.audio?.input?.transcription?.model;
    check(model === "gpt-live-transcribe", `OpenAI session uses our config (model ${model}), not the client's`);
    check(events.some((e) => e.type === "conversation.item.input_audio_transcription.delta"), "got transcription deltas");
    check(transcript.length > 0, `final transcript: ${JSON.stringify(transcript)}`);

    await new Promise((r) => setTimeout(r, 1000));
    const after = await usage(sandboxSub);
    check(Math.abs(after.body.used_seconds - Math.round(seconds * 10) / 10) <= 0.1, `usage after: ${JSON.stringify(after.body)} (clip ${seconds.toFixed(2)} s)`);

    const f = await usage(free);
    check(f.status === 200 && f.body.plan === "free" && f.body.limit_seconds === 1800, `free plan, own device: ${JSON.stringify(f.body)}`);
    const replay = await fetch(`${BASE}/v1/usage`, { headers: { Authorization: `Bearer ${free}`, "X-Vikey-Install": crypto.randomUUID() } });
    const rb = (await replay.json()) as { reason?: string };
    check(replay.status === 401 && rb.reason === "device_mismatch", `free JWS replayed with another install id → ${replay.status} ${rb.reason}`);
  } catch (e) {
    failed = true;
    console.error(e);
    console.error(log.slice(-3000));
  } finally {
    dev.kill("SIGTERM");
    rmSync(tmp, { recursive: true, force: true });
  }
  process.exit(failed ? 1 : 0);
}

main();
