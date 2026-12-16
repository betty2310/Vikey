// Routes: GET /v1/usage, WebSocket /v1/realtime. Everything else 404.
import { JwsError, verifyAppleJws } from "./apple";
import type { Env } from "./config";
import { PlanError, resolvePlan, type Plan } from "./plans";
import { Relay, errorEvent, usageBody, QUOTA_MESSAGE, type RelayOptions } from "./relay";
import { D1UsageStore, type UsageStore } from "./usage";

export interface Deps {
  /** Hex SHA-256 of the trusted root certificate. Production: Apple Root CA - G3 (index.ts). */
  rootFingerprint: string;
  connectUpstream: (env: Env) => Promise<WebSocket>;
  now?: () => Date;
  store?: (env: Env) => UsageStore;
  relay?: Partial<Pick<RelayOptions, "limits" | "connectTimeoutMs" | "drainTimeoutMs" | "log">>;
}

export function createHandler(deps: Deps): ExportedHandler<Env> {
  const now = deps.now ?? (() => new Date());
  const storeFor = deps.store ?? ((env: Env) => new D1UsageStore(env.DB));

  return {
    async fetch(request, env, ctx): Promise<Response> {
      const { pathname } = new URL(request.url);
      if (pathname !== "/v1/usage" && pathname !== "/v1/realtime") return json({ error: "not_found" }, 404);
      if (request.method !== "GET") return json({ error: "method_not_allowed" }, 405, { Allow: "GET" });
      const isSocket = pathname === "/v1/realtime";
      if (isSocket && request.headers.get("Upgrade")?.toLowerCase() !== "websocket") {
        return json({ error: "websocket_required" }, 426, { Upgrade: "websocket" });
      }

      const auth = await authenticate(request, deps.rootFingerprint, now());
      if (!auth.ok) return json({ error: "unauthorized", reason: auth.reason }, 401, { "WWW-Authenticate": "Bearer" });
      const plan = auth.plan;

      const store = storeFor(env);
      let used: number;
      try {
        used = await store.get(plan.key, plan.period);
      } catch (err) {
        console.error(JSON.stringify({ msg: "usage_read_failed", error: String(err) }));
        return json({ error: "unavailable" }, 503);
      }

      if (!isSocket) return json(usageBody(plan, used), 200);

      const [client, server] = Object.values(new WebSocketPair());
      server.accept();
      if (plan.limitSeconds - used <= 0) {
        server.send(errorEvent({ code: "vikey_quota", message: QUOTA_MESSAGE }));
        server.close(1000, "quota");
        return new Response(null, { status: 101, webSocket: client });
      }
      new Relay({
        client: server,
        connectUpstream: () => deps.connectUpstream(env),
        store,
        plan,
        usedSeconds: used,
        waitUntil: (p) => ctx.waitUntil(p),
        ...deps.relay,
      }).start();
      return new Response(null, { status: 101, webSocket: client });
    },
  };
}

type Auth = { ok: true; plan: Plan } | { ok: false; reason: string };

/** Authorization: Bearer <StoreKit JWS> (+ X-Vikey-Install) → plan, or the reason it's refused. */
export async function authenticate(request: Request, rootFingerprint: string, now: Date): Promise<Auth> {
  const m = /^Bearer\s+(\S+)$/i.exec(request.headers.get("Authorization") ?? "");
  if (!m) return { ok: false, reason: "missing_token" };
  try {
    const payload = await verifyAppleJws(m[1], { rootFingerprint, now });
    return { ok: true, plan: await resolvePlan(payload, request.headers.get("X-Vikey-Install"), now) };
  } catch (err) {
    if (err instanceof JwsError || err instanceof PlanError) return { ok: false, reason: err.reason };
    console.error(JSON.stringify({ msg: "auth_error", error: String(err) }));
    return { ok: false, reason: "malformed" };
  }
}

function json(body: unknown, status: number, headers: Record<string, string> = {}): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json", "Cache-Control": "no-store", ...headers },
  });
}
