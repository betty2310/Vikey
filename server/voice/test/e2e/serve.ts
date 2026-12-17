// Keeps the LOCAL relay (test/e2e/wrangler.toml) running for a manual check of the iOS app in the simulator, and
// prints the launch arguments that point a Debug build at it: a free-plan JWS signed by the self-made root, bound to
// a made-up install id. Never deployed.
//
//   OPENAI_API_KEY=sk-... npx tsx test/e2e/serve.ts
//   xcrun simctl launch <sim> com.devuap.vikey.ios <printed arguments>
//   curl -X POST <base>/__fill <printed headers>   # use up the free minutes
import { spawn } from "node:child_process";
import { mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { TEST_NONCE, appTransaction, deviceVerificationFor, makeChain, signJws } from "../helpers/chain";

const here = dirname(fileURLToPath(import.meta.url));
const PORT = 8799;
const key = process.env.OPENAI_API_KEY;
if (!key) throw new Error("OPENAI_API_KEY not set");
const install = crypto.randomUUID().toUpperCase();
const chain = await makeChain({ tag: "SIM" });
const free = await signJws(
  appTransaction({ appTransactionId: undefined, deviceVerificationNonce: TEST_NONCE, deviceVerification: await deviceVerificationFor(TEST_NONCE, install) }),
  chain,
);
const tmp = mkdtempSync(join(tmpdir(), "vikey-voice-serve-"));
const envFile = join(tmp, ".env");
writeFileSync(envFile, `OPENAI_API_KEY=${key}\nTEST_ROOT_FP=${chain.rootFingerprint}\n`, { mode: 0o600 });
const dev = spawn(
  "npx",
  ["wrangler", "dev", "-c", join(here, "wrangler.toml"), "--port", String(PORT), "--ip", "127.0.0.1", "--env-file", envFile, "--persist-to", join(tmp, "state"), "--local"],
  { cwd: join(here, "..", ".."), stdio: ["ignore", "inherit", "inherit"], env: { ...process.env, OPENAI_API_KEY: "" } },
);
console.log(`BASE=http://127.0.0.1:${PORT}`);
console.log(`INSTALL=${install}`);
console.log(`JWS=${free}`);
// The temp folder holds the OpenAI key (.env): remove it on Ctrl-C / SIGTERM, or when wrangler exits.
const cleanup = () => rmSync(tmp, { recursive: true, force: true });
for (const sig of ["SIGINT", "SIGTERM"] as const) {
  process.on(sig, () => {
    dev.kill("SIGTERM");
    cleanup();
    process.exit(0);
  });
}
dev.on("exit", () => {
  cleanup();
  process.exit(0);
});
