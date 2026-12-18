// Routes: GET /v1/usage, WebSocket /v1/realtime. Everything else 404.
import { JwsError, verifyAppleJws } from "./apple";
import { appStoreFromEnv, type SubscriptionChecker, type SubscriptionRef } from "./appstore";
import { LIMITS, type Env } from "./config";
import { PlanError, resolvePlan, subscriptionRef, type Plan } from "./plans";
import { Relay, errorEvent, usageBody, QUOTA_MESSAGE, type RelayOptions } from "./relay";
import { D1UsageStore, type HoldState, type UsageStore } from "./usage";

export interface Deps {
  /** Hex SHA-256 of the trusted root certificate. Production: Apple Root CA - G3 (index.ts). */
  rootFingerprint: string;
  connectUpstream: (env: Env) => Promise<WebSocket>;
  now?: () => Date;
  store?: (env: Env) => UsageStore;
  /** Asks Apple about a subscription on a paid handshake. Default: from the APPSTORE_* secrets, none if unset. */
  appStore?: (env: Env) => SubscriptionChecker | null;
  relay?: Partial<Pick<RelayOptions, "limits" | "connectTimeoutMs" | "drainTimeoutMs" | "settleRetryMs" | "log">>;
}

let warnedNoAppStore = false;

export function createHandler(deps: Deps): ExportedHandler<Env> {
  const now = deps.now ?? (() => new Date());
  const storeFor = deps.store ?? ((env: Env) => new D1UsageStore(env.DB));
  const appStoreFor = deps.appStore ?? ((env: Env) => appStoreFromEnv(env));
  const limits = deps.relay?.limits ?? LIMITS;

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
      if (!auth.ok) return unauthorized(auth.reason);
      const plan = auth.plan;
      const store = storeFor(env);

      if (!isSocket) {
        try {
          return json(usageBody(plan, await store.get(plan.key, plan.period)), 200);
        } catch (err) {
          console.error(JSON.stringify({ msg: "usage_read_failed", error: String(err) }));
          return json({ error: "unavailable" }, 503);
        }
      }

      // A paid handshake: the subscription must still stand with Apple (a refund doesn't change a saved JWS).
      if (auth.subscription) {
        const appStore = appStoreFor(env);
        if (appStore) {
          const v = await appStore.check(auth.subscription);
          if (v === "revoked" || v === "expired") return unauthorized(v);
        } else if (!warnedNoAppStore) {
          warnedNoAppStore = true;
          console.warn(JSON.stringify({ msg: "apple_status_unconfigured" }));
        }
      }

      // Reserve the first seconds before any audio moves (usage.ts): concurrent sessions share what's left.
      const id = crypto.randomUUID();
      let hold: HoldState;
      try {
        hold = await store.open(id, plan.key, plan.period, plan.limitSeconds, Math.min(limits.holdSeconds, limits.sessionSeconds));
      } catch (err) {
        console.error(JSON.stringify({ msg: "hold_open_failed", error: String(err) }));
        return json({ error: "unavailable" }, 503);
      }

      const [client, server] = Object.values(new WebSocketPair());
      server.accept();
      if (hold.granted <= 0) {
        server.send(errorEvent({ code: "vikey_quota", message: QUOTA_MESSAGE }));
        server.close(1000, "quota");
        return new Response(null, { status: 101, webSocket: client });
      }
      new Relay({
        client: server,
        connectUpstream: () => deps.connectUpstream(env),
        store,
        plan,
        hold: { id, ...hold },
        waitUntil: (p) => ctx.waitUntil(p),
        ...deps.relay,
      }).start();
      return new Response(null, { status: 101, webSocket: client });
    },
  };
}

type Auth = { ok: true; plan: Plan; subscription: SubscriptionRef | null } | { ok: false; reason: string };

/** Authorization: Bearer <StoreKit JWS> (+ X-Vikey-Install) → plan, or the reason it's refused. */
export async function authenticate(request: Request, rootFingerprint: string, now: Date): Promise<Auth> {
  const m = /^Bearer\s+(\S+)$/i.exec(request.headers.get("Authorization") ?? "");
  if (!m) return { ok: false, reason: "missing_token" };
  try {
    const payload = await verifyAppleJws(m[1], { rootFingerprint, now });
    const plan = await resolvePlan(payload, request.headers.get("X-Vikey-Install"), now);
    return { ok: true, plan, subscription: subscriptionRef(payload) };
  } catch (err) {
    if (err instanceof JwsError || err instanceof PlanError) return { ok: false, reason: err.reason };
    console.error(JSON.stringify({ msg: "auth_error", error: String(err) }));
    return { ok: false, reason: "malformed" };
  }
}

function unauthorized(reason: string): Response {
  return json({ error: "unauthorized", reason }, 401, { "WWW-Authenticate": "Bearer" });
}

function json(body: unknown, status: number, headers: Record<string, string> = {}): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json", "Cache-Control": "no-store", ...headers },
  });
}
