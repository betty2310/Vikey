// Asks Apple whether a subscription still stands (App Store Server API, Get All Subscription Statuses), so a refunded
// or revoked subscription stops working even with a transaction JWS saved from before the refund. Used on paid
// handshakes (/v1/realtime); answers are kept in D1 (apple_status) for APPLE_STATUS_TTL_MS.
//
// When Apple can't be reached (network, timeout, HTTP error, rate limit, an answer without this subscription), the
// last answer Apple gave for the transaction stands, however old. With none, the handshake goes on with the signed
// transaction alone (fail-open): an Apple outage must not stop every subscriber, and that transaction is still
// Apple-signed, unexpired and not revoked as of its signing, and its minutes are still metered. Failures are logged
// (apple_status_failed).
import { base64Decode } from "./apple";
import { APPLE_STATUS_TTL_MS, BUNDLE_ID, type Env } from "./config";

export type SubscriptionVerdict = "active" | "expired" | "revoked" | "unknown";

/** The subscription transaction a handshake presented. */
export interface SubscriptionRef {
  transactionId: string;
  originalTransactionId: string;
  /** "Production" or "Sandbox" (from the signed payload): which App Store Server API to ask. */
  environment: string;
}

export interface SubscriptionChecker {
  check(t: SubscriptionRef): Promise<SubscriptionVerdict>;
}

/** An App Store Server API (In-App Purchase) key: its id, the issuer id, and the .p8 file's text (PKCS#8 PEM). */
export interface AppStoreKey {
  keyId: string;
  issuerId: string;
  privateKey: string;
}

export interface AppStoreOptions {
  fetch?: typeof fetch;
  now?: () => Date;
  ttlMs?: number;
  timeoutMs?: number;
  log?: (msg: string, data?: Record<string, unknown>) => void;
}

export const APPLE_HOSTS: Record<string, string> = {
  Production: "https://api.storekit.itunes.apple.com",
  Sandbox: "https://api.storekit-sandbox.itunes.apple.com",
};

/** Apple's subscription status: 1 active, 2 expired, 3 billing retry, 4 grace period, 5 revoked. */
export function verdict(status: number): SubscriptionVerdict {
  switch (status) {
    case 1:
    case 4:
      return "active";
    case 2:
    case 3:
      return "expired";
    case 5:
      return "revoked";
    default:
      return "unknown";
  }
}

/** The checker for the Worker's APPSTORE_* secrets, or null if any is missing. */
export function appStoreFromEnv(env: Env, o: AppStoreOptions = {}): SubscriptionChecker | null {
  if (!env.APPSTORE_KEY_ID || !env.APPSTORE_ISSUER_ID || !env.APPSTORE_PRIVATE_KEY) return null;
  return new AppStoreStatus(
    { keyId: env.APPSTORE_KEY_ID, issuerId: env.APPSTORE_ISSUER_ID, privateKey: env.APPSTORE_PRIVATE_KEY },
    env.DB,
    o,
  );
}

export class AppStoreStatus implements SubscriptionChecker {
  private readonly log: (msg: string, data?: Record<string, unknown>) => void;

  constructor(
    private readonly key: AppStoreKey,
    private readonly db: D1Database,
    private readonly o: AppStoreOptions = {},
  ) {
    this.log = o.log ?? ((msg, data) => console.log(JSON.stringify({ msg, ...data })));
  }

  async check(t: SubscriptionRef): Promise<SubscriptionVerdict> {
    const now = (this.o.now?.() ?? new Date()).getTime();
    const cached = await this.cached(t.transactionId);
    if (cached && now - cached.checkedAt < (this.o.ttlMs ?? APPLE_STATUS_TTL_MS)) return verdict(cached.status);
    const status = await this.ask(t, now);
    if (status !== null) {
      await this.remember(t.transactionId, status, now);
      return verdict(status);
    }
    return cached ? verdict(cached.status) : "unknown";
  }

  /** Apple's status for the presented transaction's subscription, or null if Apple gave no usable answer. */
  private async ask(t: SubscriptionRef, now: number): Promise<number | null> {
    const host = APPLE_HOSTS[t.environment];
    if (!host) return null;
    let res: Response;
    try {
      res = await (this.o.fetch ?? fetch)(`${host}/inApps/v1/subscriptions/${encodeURIComponent(t.transactionId)}`, {
        headers: { Authorization: `Bearer ${await this.token(now)}` },
        signal: AbortSignal.timeout(this.o.timeoutMs ?? 3_000),
      });
    } catch (err) {
      this.log("apple_status_failed", { error: String(err) });
      return null;
    }
    if (!res.ok) {
      this.log("apple_status_failed", { status: res.status });
      await res.body?.cancel();
      return null;
    }
    let body: { data?: Array<{ lastTransactions?: Array<{ originalTransactionId?: unknown; status?: unknown }> }> };
    try {
      body = await res.json();
    } catch {
      this.log("apple_status_failed", { error: "bad JSON" });
      return null;
    }
    for (const group of Array.isArray(body?.data) ? body.data : []) {
      for (const last of Array.isArray(group?.lastTransactions) ? group.lastTransactions : []) {
        if (String(last?.originalTransactionId) === t.originalTransactionId && typeof last.status === "number") return last.status;
      }
    }
    this.log("apple_status_failed", { error: "subscription not in the answer" });
    return null;
  }

  private async cached(transactionId: string): Promise<{ status: number; checkedAt: number } | null> {
    try {
      const r = await this.db
        .prepare("SELECT status, checked_at FROM apple_status WHERE transaction_id = ?1")
        .bind(transactionId)
        .first<{ status: number; checked_at: number }>();
      return r ? { status: r.status, checkedAt: r.checked_at } : null;
    } catch (err) {
      this.log("apple_status_cache_failed", { error: String(err) });
      return null;
    }
  }

  private async remember(transactionId: string, status: number, now: number): Promise<void> {
    try {
      await this.db
        .prepare(
          "INSERT INTO apple_status (transaction_id, status, checked_at) VALUES (?1, ?2, ?3) " +
            "ON CONFLICT (transaction_id) DO UPDATE SET status = excluded.status, checked_at = excluded.checked_at",
        )
        .bind(transactionId, status, now)
        .run();
    } catch (err) {
      this.log("apple_status_cache_failed", { error: String(err) });
    }
  }

  /** The API's bearer token: an ES256 JWT signed with the key, reused for up to 15 of its 20 minutes. */
  private async token(now: number): Promise<string> {
    const iat = Math.floor(now / 1000);
    const k = this.key;
    const c = tokenCache;
    if (c && c.keyId === k.keyId && c.issuerId === k.issuerId && c.privateKey === k.privateKey && iat >= c.iat && iat < c.iat + 15 * 60) {
      return c.value;
    }
    const der = base64Decode(k.privateKey.replace(/-----(BEGIN|END) PRIVATE KEY-----|\\n|\s/g, ""));
    const signer = await crypto.subtle.importKey("pkcs8", der, { name: "ECDSA", namedCurve: "P-256" }, false, ["sign"]);
    const enc = (o: unknown) => b64url(new TextEncoder().encode(JSON.stringify(o)));
    const input = `${enc({ alg: "ES256", kid: k.keyId, typ: "JWT" })}.${enc({
      iss: k.issuerId,
      iat,
      exp: iat + 20 * 60,
      aud: "appstoreconnect-v1",
      bid: BUNDLE_ID,
    })}`;
    const sig = await crypto.subtle.sign({ name: "ECDSA", hash: "SHA-256" }, signer, new TextEncoder().encode(input));
    const value = `${input}.${b64url(new Uint8Array(sig))}`;
    tokenCache = { ...k, iat, value };
    return value;
  }
}

/** Per isolate. */
let tokenCache: (AppStoreKey & { iat: number; value: string }) | null = null;

function b64url(bytes: Uint8Array): string {
  let s = "";
  for (const b of bytes) s += String.fromCharCode(b);
  return btoa(s).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}
