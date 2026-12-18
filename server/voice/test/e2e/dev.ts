// LOCAL ONLY entry for `wrangler dev` (see test/e2e/wrangler.toml): the real handler and the real OpenAI relay,
// but trusting the self-made root that e2e.ts passes as TEST_ROOT_FP. Never deployed; src/index.ts pins Apple.
import type { Env } from "../../src/config";
import { authenticate, createHandler } from "../../src/handler";
import { D1UsageStore } from "../../src/usage";
import { connectOpenAI } from "../../src/upstream";

// migrations/ (usage + holds; no Apple status check here: the APPSTORE_* secrets aren't set), one statement a line.
const SCHEMA = [
  "CREATE TABLE IF NOT EXISTS usage (key TEXT NOT NULL, period TEXT NOT NULL, seconds REAL NOT NULL DEFAULT 0, updated_at TEXT NOT NULL, PRIMARY KEY (key, period));",
  "CREATE TABLE IF NOT EXISTS holds (id TEXT PRIMARY KEY, key TEXT NOT NULL, period TEXT NOT NULL, seconds REAL NOT NULL, created_at TEXT NOT NULL);",
  "CREATE INDEX IF NOT EXISTS holds_key_period ON holds (key, period);",
].join("\n");

export default {
  async fetch(request: Request, env: Env & { TEST_ROOT_FP?: string }, ctx: ExecutionContext): Promise<Response> {
    if (!env.TEST_ROOT_FP) return new Response("TEST_ROOT_FP not set", { status: 500 });
    await env.DB.exec(SCHEMA);
    // Test-only: POST /__fill uses up the caller's minutes (same auth as /v1/usage), to try the out-of-minutes path.
    if (new URL(request.url).pathname === "/__fill" && request.method === "POST") {
      const auth = await authenticate(request, env.TEST_ROOT_FP, new Date());
      if (!auth.ok) return new Response(auth.reason, { status: 401 });
      const store = new D1UsageStore(env.DB);
      const used = await store.get(auth.plan.key, auth.plan.period);
      await store.add(auth.plan.key, auth.plan.period, auth.plan.limitSeconds - used);
      return new Response("filled");
    }
    return createHandler({ rootFingerprint: env.TEST_ROOT_FP, connectUpstream: connectOpenAI }).fetch!(request as any, env, ctx);
  },
};
