import { env } from "cloudflare:test";
import { beforeAll, describe, expect, it } from "vitest";
import { base64UrlDecode } from "../src/apple";
import { AppStoreStatus, appStoreFromEnv, verdict, type SubscriptionRef } from "../src/appstore";
import { APPLE_STATUS_TTL_MS } from "../src/config";
import { fakeApple, makeAppleKey, statusAnswer, type TestAppleKey } from "./helpers/appstore";

let apple: TestAppleKey;
beforeAll(async () => {
  apple = await makeAppleKey();
});

let n = 0;
const ref = (environment = "Production"): SubscriptionRef => {
  n++;
  return { transactionId: `t-${n}-${Date.now()}`, originalTransactionId: `o-${n}`, environment };
};

function checker(f: typeof fetch, now = () => new Date()) {
  return new AppStoreStatus(apple.key, env.DB, { fetch: f, now, log: () => {} });
}

const json = (part: string) => JSON.parse(new TextDecoder().decode(base64UrlDecode(part)));

describe("App Store Server API subscription status", () => {
  it("maps Apple's statuses: active / grace period pass, expired / billing retry / revoked don't", () => {
    expect([1, 2, 3, 4, 5, 9].map(verdict)).toEqual(["active", "expired", "expired", "active", "revoked", "unknown"]);
  });

  it("asks the environment's host about the presented transaction, with an ES256 token for our key and bundle", async () => {
    const t = ref();
    const a = fakeApple(() => statusAnswer(t.originalTransactionId, 1));
    expect(await checker(a.fetch).check(t)).toBe("active");
    const req = a.requests[0];
    expect(req.url).toBe(`https://api.storekit.itunes.apple.com/inApps/v1/subscriptions/${t.transactionId}`);
    const token = /^Bearer (.+)$/.exec(req.headers.get("Authorization") ?? "")![1];
    const [h, p, s] = token.split(".");
    expect(json(h)).toEqual({ alg: "ES256", kid: "TESTKEY123", typ: "JWT" });
    const claims = json(p);
    expect(claims).toMatchObject({ iss: apple.key.issuerId, aud: "appstoreconnect-v1", bid: "com.devuap.vikey.ios" });
    expect(claims.exp - claims.iat).toBeLessThanOrEqual(3600);
    const ok = await crypto.subtle.verify(
      { name: "ECDSA", hash: "SHA-256" },
      apple.publicKey,
      base64UrlDecode(s),
      new TextEncoder().encode(`${h}.${p}`),
    );
    expect(ok).toBe(true);

    const sb = ref("Sandbox");
    const b = fakeApple(() => statusAnswer(sb.originalTransactionId, 1));
    await checker(b.fetch).check(sb);
    expect(new URL(b.requests[0].url).host).toBe("api.storekit-sandbox.itunes.apple.com");
  });

  it("finds the presented subscription among several in the answer", async () => {
    const t = ref();
    const a = fakeApple(
      () =>
        new Response(
          JSON.stringify({
            data: [
              { subscriptionGroupIdentifier: "other", lastTransactions: [{ originalTransactionId: "someone-else", status: 1 }] },
              { subscriptionGroupIdentifier: "22711704", lastTransactions: [{ originalTransactionId: t.originalTransactionId, status: 5 }] },
            ],
          }),
        ),
    );
    expect(await checker(a.fetch).check(t)).toBe("revoked");
  });

  it("keeps Apple's answer for a while: no second call within the TTL, a fresh one after", async () => {
    const t = ref();
    let status = 1;
    const a = fakeApple(() => statusAnswer(t.originalTransactionId, status));
    let now = Date.now();
    const c = checker(a.fetch, () => new Date(now));
    expect(await c.check(t)).toBe("active");
    status = 5; // refunded meanwhile
    expect(await c.check(t)).toBe("active");
    expect(a.requests).toHaveLength(1);
    now += APPLE_STATUS_TTL_MS + 1;
    expect(await c.check(t)).toBe("revoked");
    expect(a.requests).toHaveLength(2);
  });

  it("Apple unreachable and nothing known: unknown (the handshake goes on with the signed transaction)", async () => {
    for (const answer of [
      () => Promise.reject(new Error("network down")),
      () => new Response("oops", { status: 500 }),
      () => new Response("slow down", { status: 429 }),
      () => new Response("not json"),
      () => statusAnswer("another-subscription", 5),
    ]) {
      const a = fakeApple(answer as () => Response);
      expect(await checker(a.fetch).check(ref())).toBe("unknown");
    }
  });

  it("Apple unreachable later: the last answer it gave stands, however old", async () => {
    for (const [status, expected] of [
      [5, "revoked"],
      [1, "active"],
    ] as const) {
      const t = ref();
      let up = true;
      const a = fakeApple(() => (up ? statusAnswer(t.originalTransactionId, status) : new Response("", { status: 503 })));
      let now = Date.now();
      const c = checker(a.fetch, () => new Date(now));
      expect(await c.check(t)).toBe(expected);
      up = false;
      now += 30 * APPLE_STATUS_TTL_MS;
      expect(await c.check(t)).toBe(expected);
      expect(a.requests).toHaveLength(2);
    }
  });

  it("no checker without all three APPSTORE_* secrets", () => {
    const base = { DB: env.DB, OPENAI_API_KEY: "x" };
    expect(appStoreFromEnv(base)).toBeNull();
    expect(appStoreFromEnv({ ...base, APPSTORE_KEY_ID: "k", APPSTORE_ISSUER_ID: "i" })).toBeNull();
    expect(appStoreFromEnv({ ...base, APPSTORE_KEY_ID: "k", APPSTORE_ISSUER_ID: "i", APPSTORE_PRIVATE_KEY: "p" })).not.toBeNull();
  });
});
