// LOCAL ONLY entry for `wrangler dev` (see test/e2e/wrangler.toml): the real handler and the real OpenAI relay,
// but trusting the self-made root that e2e.ts passes as TEST_ROOT_FP. Never deployed; src/index.ts pins Apple.
import type { Env } from "../../src/config";
import { createHandler } from "../../src/handler";
import { connectOpenAI } from "../../src/upstream";

const SCHEMA =
  "CREATE TABLE IF NOT EXISTS usage (key TEXT NOT NULL, period TEXT NOT NULL, seconds REAL NOT NULL DEFAULT 0, updated_at TEXT NOT NULL, PRIMARY KEY (key, period));";

export default {
  async fetch(request: Request, env: Env & { TEST_ROOT_FP?: string }, ctx: ExecutionContext): Promise<Response> {
    if (!env.TEST_ROOT_FP) return new Response("TEST_ROOT_FP not set", { status: 500 });
    await env.DB.exec(SCHEMA);
    return createHandler({ rootFingerprint: env.TEST_ROOT_FP, connectUpstream: connectOpenAI }).fetch!(request as any, env, ctx);
  },
};
