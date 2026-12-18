import { describe, expect, it } from "vitest";
import { LIMITS } from "../src/config";
import { PlanError, deviceMatches, nextMonth, resolvePlan, subscriptionRef } from "../src/plans";
import {
  TEST_DEVICE_ID,
  TEST_DEVICE_VERIFICATION,
  TEST_NONCE,
  appTransaction,
  b64,
  deviceVerificationFor,
  subscription,
} from "./helpers/chain";

const NOW = new Date("2026-12-16T10:00:00Z");
const DAY = 86_400_000;
const INSTALL = "5f0c1a2e-8b7d-4c3f-9a1e-2d4b6c8e0f13";
const sub = (over: Record<string, unknown> = {}) => subscription({ expiresDate: NOW.getTime() + 3 * DAY, ...over });

async function reason(f: () => Promise<unknown>): Promise<string> {
  try {
    await f();
  } catch (e) {
    if (e instanceof PlanError) return e.reason;
    throw e;
  }
  return "ok";
}

describe("resolvePlan: subscriptions (Production)", () => {
  it("weekly: 50 min per renewal, key sub:<transactionId>, period p", async () => {
    const p = await resolvePlan(sub(), INSTALL, NOW);
    expect(p).toEqual({
      plan: "weekly",
      key: "sub:2000000800000002",
      period: "p",
      limitSeconds: 50 * 60,
      periodEnds: new Date(NOW.getTime() + 3 * DAY).toISOString(),
    });
  });

  it("monthly: 200 min per renewal, key sub:<transactionId>, period p", async () => {
    const p = await resolvePlan(sub({ productId: "com.devuap.vikey.ios.voice.monthly" }), INSTALL, NOW);
    expect(p).toMatchObject({ plan: "monthly", key: "sub:2000000800000002", period: "p", limitSeconds: 200 * 60 });
  });

  it("a renewal (new transactionId) gets a fresh counter", async () => {
    const a = await resolvePlan(sub({ transactionId: "111" }), INSTALL, NOW);
    const b = await resolvePlan(sub({ transactionId: "222" }), INSTALL, NOW);
    expect(a.key).not.toBe(b.key);
  });

  it("yearly: 200 min per UTC calendar month, key sub:<originalTransactionId>", async () => {
    const p = await resolvePlan(sub({ productId: "com.devuap.vikey.ios.voice.yearly", expiresDate: NOW.getTime() + 200 * DAY }), INSTALL, NOW);
    expect(p).toEqual({
      plan: "yearly",
      key: "sub:2000000800000001",
      period: "2026-12",
      limitSeconds: 200 * 60,
      periodEnds: "2027-01-01T00:00:00.000Z",
    });
  });

  it("unknown product in Production is refused", async () => {
    expect(await reason(() => resolvePlan(sub({ productId: "com.devuap.vikey.ios.pro" }), INSTALL, NOW))).toBe("unknown_product");
  });

  it("expired (expiresDate <= now) and revoked are refused", async () => {
    expect(await reason(() => resolvePlan(sub({ expiresDate: NOW.getTime() }), INSTALL, NOW))).toBe("expired");
    expect(await reason(() => resolvePlan(sub({ expiresDate: NOW.getTime() - 1 }), INSTALL, NOW))).toBe("expired");
    expect(await reason(() => resolvePlan(sub({ revocationDate: NOW.getTime() - DAY }), INSTALL, NOW))).toBe("revoked");
  });

  it("an upgraded transaction (isUpgraded) is refused, in Production and Sandbox; its replacement is accepted", async () => {
    expect(await reason(() => resolvePlan(sub({ isUpgraded: true }), INSTALL, NOW))).toBe("upgraded");
    expect(await reason(() => resolvePlan(sub({ isUpgraded: true, environment: "Sandbox" }), INSTALL, NOW))).toBe("upgraded");
    const replacement = sub({ productId: "com.devuap.vikey.ios.voice.yearly", transactionId: "333", expiresDate: NOW.getTime() + 300 * DAY });
    expect(await resolvePlan(replacement, INSTALL, NOW)).toMatchObject({ plan: "yearly", key: "sub:2000000800000001" });
    expect(await resolvePlan(sub({ isUpgraded: false }), INSTALL, NOW)).toMatchObject({ plan: "weekly" });
  });

  it("a transaction without expiresDate (not a subscription) is refused", async () => {
    expect(await reason(() => resolvePlan(sub({ expiresDate: undefined, type: "Non-Consumable" }), INSTALL, NOW))).toBe(
      "not_a_subscription",
    );
    expect(await reason(() => resolvePlan(sub({ transactionId: undefined }), INSTALL, NOW))).toBe("not_a_subscription");
  });

  it("wrong bundle is refused", async () => {
    expect(await reason(() => resolvePlan(sub({ bundleId: "com.devuap.vikey" }), INSTALL, NOW))).toBe("wrong_bundle");
    expect(await reason(() => resolvePlan(appTransaction({ bundleId: undefined }), INSTALL, NOW))).toBe("wrong_bundle");
  });
});

describe("resolvePlan: Sandbox subscriptions", () => {
  for (const productId of [
    "com.devuap.vikey.ios.voice.weekly",
    "com.devuap.vikey.ios.voice.monthly",
    "com.devuap.vikey.ios.voice.yearly",
    "com.devuap.vikey.ios.anything",
  ]) {
    it(`${productId}: 30 min per UTC month, key sandbox:<originalTransactionId>`, async () => {
      const p = await resolvePlan(sub({ productId, environment: "Sandbox" }), INSTALL, NOW);
      expect(p).toEqual({
        plan: "sandbox",
        key: "sandbox:2000000800000001",
        period: "2026-12",
        limitSeconds: 30 * 60,
        periodEnds: "2027-01-01T00:00:00.000Z",
      });
    });
  }

  it("an expired sandbox subscription is still refused", async () => {
    expect(await reason(() => resolvePlan(sub({ environment: "Sandbox", expiresDate: NOW.getTime() - 1 }), INSTALL, NOW))).toBe(
      "expired",
    );
  });
});

describe("resolvePlan: AppTransaction (free)", () => {
  it("30 min lifetime, key free:<appTransactionId>", async () => {
    expect(await resolvePlan(appTransaction(), INSTALL, NOW)).toEqual({
      plan: "free",
      key: "free:705000000000000001",
      period: "lifetime",
      limitSeconds: 30 * 60,
      periodEnds: null,
    });
  });

  it("Sandbox AppTransaction gets the same free allowance", async () => {
    expect(await resolvePlan(appTransaction({ receiptType: "Sandbox" }), INSTALL, NOW)).toMatchObject({
      plan: "free",
      key: "free:705000000000000001",
    });
  });

  it("without appTransactionId (iOS < 18.4): key free:device:<X-Vikey-Install, lowercased>", async () => {
    const p = await resolvePlan(appTransaction({ appTransactionId: undefined }), TEST_DEVICE_ID, NOW);
    expect(p).toMatchObject({ plan: "free", key: `free:device:${TEST_DEVICE_ID.toLowerCase()}`, period: "lifetime" });
  });

  it("requires X-Vikey-Install, as a UUID, for the free plan", async () => {
    for (const a of [appTransaction(), appTransaction({ appTransactionId: undefined })]) {
      expect(await reason(() => resolvePlan(a, null, NOW))).toBe("missing_install_id");
      expect(await reason(() => resolvePlan(a, "", NOW))).toBe("missing_install_id");
      expect(await reason(() => resolvePlan(a, "e2e-install-0001", NOW))).toBe("missing_install_id");
      expect(await reason(() => resolvePlan(a, `${INSTALL}x`, NOW))).toBe("missing_install_id");
    }
  });

  it("subscriptions don't need X-Vikey-Install", async () => {
    expect(await resolvePlan(sub(), null, NOW)).toMatchObject({ plan: "weekly" });
    expect(await resolvePlan(sub({ environment: "Sandbox" }), null, NOW)).toMatchObject({ plan: "sandbox" });
  });
});

describe("device binding (AppTransaction.deviceVerification)", () => {
  it("known-answer vector: base64(SHA-384(lower(nonce) + lower(deviceVerificationID)))", async () => {
    expect(await deviceVerificationFor(TEST_NONCE, TEST_DEVICE_ID)).toBe(TEST_DEVICE_VERIFICATION);
    const payload = { deviceVerificationNonce: TEST_NONCE, deviceVerification: TEST_DEVICE_VERIFICATION };
    expect(await deviceMatches(payload, TEST_DEVICE_ID)).toBe(true);
    expect(await deviceMatches(payload, TEST_DEVICE_ID.toLowerCase())).toBe(true);
    expect(await deviceMatches({ ...payload, deviceVerificationNonce: TEST_NONCE.toUpperCase() }, TEST_DEVICE_ID)).toBe(true);
  });

  it("match: the JWS's own device gets in", async () => {
    const other = "0b9c6e2a-3d41-4f8e-a7b2-91c5d4e6f708";
    const a = appTransaction({ deviceVerification: await deviceVerificationFor(TEST_NONCE, other) });
    expect(await resolvePlan(a, other, NOW)).toMatchObject({ plan: "free", key: "free:705000000000000001" });
  });

  it("mismatch: the same JWS with another install id is refused (no farming with fresh ids)", async () => {
    for (const id of ["0b9c6e2a-3d41-4f8e-a7b2-91c5d4e6f708", "00000000-0000-0000-0000-000000000000"]) {
      expect(await reason(() => resolvePlan(appTransaction(), id, NOW))).toBe("device_mismatch");
      expect(await reason(() => resolvePlan(appTransaction({ appTransactionId: undefined }), id, NOW))).toBe("device_mismatch");
    }
  });

  it("only the documented form counts (not raw UUID bytes, not uppercase strings, not other hashes)", async () => {
    const hexToBytes = (h: string) => new Uint8Array(h.match(/../g)!.map((x) => parseInt(x, 16)));
    const rawBytes = new Uint8Array([...hexToBytes(TEST_NONCE.replace(/-/g, "")), ...hexToBytes(TEST_DEVICE_ID.replace(/-/g, ""))]);
    const digest = async (alg: string, data: Uint8Array) => b64(new Uint8Array(await crypto.subtle.digest(alg, data)));
    const enc = (t: string) => new TextEncoder().encode(t);
    for (const wrong of [
      await digest("SHA-384", rawBytes), // 16-byte UUIDs instead of strings
      await digest("SHA-384", enc(TEST_NONCE.toUpperCase() + TEST_DEVICE_ID.toUpperCase())), // not lowercased
      await digest("SHA-384", enc(TEST_DEVICE_ID.toLowerCase() + TEST_NONCE)), // wrong order
      await digest("SHA-256", enc(TEST_NONCE + TEST_DEVICE_ID.toLowerCase())), // wrong hash
    ]) {
      expect(await deviceMatches({ deviceVerificationNonce: TEST_NONCE, deviceVerification: wrong }, TEST_DEVICE_ID)).toBe(false);
    }
  });

  it("missing or malformed deviceVerification / nonce → device_mismatch", async () => {
    for (const over of [
      { deviceVerification: undefined },
      { deviceVerificationNonce: undefined },
      { deviceVerification: "not base64!" },
      { deviceVerification: "dGVzdA==" },
      { deviceVerificationNonce: "not-a-uuid" },
    ]) {
      expect(await reason(() => resolvePlan(appTransaction(over), TEST_DEVICE_ID, NOW))).toBe("device_mismatch");
    }
  });
});

describe("subscriptionRef (what Apple is asked about)", () => {
  it("ids and environment of a subscription; null for an AppTransaction", async () => {
    expect(subscriptionRef(sub())).toEqual({ transactionId: "2000000800000002", originalTransactionId: "2000000800000001", environment: "Production" });
    expect(subscriptionRef(sub({ transactionId: 7, environment: "Sandbox" }))).toMatchObject({ transactionId: "7", environment: "Sandbox" });
    expect(subscriptionRef(appTransaction())).toBeNull();
  });
});

describe("resolvePlan: other payloads", () => {
  it("other Apple-signed payloads without productId are not AppTransactions", async () => {
    expect(await reason(() => resolvePlan({ bundleId: "com.devuap.vikey.ios", notificationType: "TEST" }, INSTALL, NOW))).toBe(
      "not_an_app_transaction",
    );
  });
});

describe("limits config", () => {
  it("has every product in one place", async () => {
    expect(Object.keys(LIMITS.products).sort()).toEqual([
      "com.devuap.vikey.ios.voice.monthly",
      "com.devuap.vikey.ios.voice.weekly",
      "com.devuap.vikey.ios.voice.yearly",
    ]);
    expect(LIMITS.sessionSeconds).toBe(600);
  });

  it("nextMonth rolls over the year", async () => {
    expect(nextMonth(new Date("2026-12-31T23:59:59Z"))).toBe("2027-01-01T00:00:00.000Z");
    expect(nextMonth(new Date("2027-01-01T00:00:00Z"))).toBe("2027-02-01T00:00:00.000Z");
  });
});
