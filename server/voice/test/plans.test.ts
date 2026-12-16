import { describe, expect, it } from "vitest";
import { LIMITS } from "../src/config";
import { PlanError, nextMonth, resolvePlan } from "../src/plans";
import { appTransaction, subscription } from "./helpers/chain";

const NOW = new Date("2026-12-16T10:00:00Z");
const DAY = 86_400_000;
const INSTALL = "5f0c1a2e-8b7d-4c3f-9a1e-2d4b6c8e0f13";
const sub = (over: Record<string, unknown> = {}) => subscription({ expiresDate: NOW.getTime() + 3 * DAY, ...over });

function reason(f: () => unknown): string {
  try {
    f();
  } catch (e) {
    if (e instanceof PlanError) return e.reason;
    throw e;
  }
  return "ok";
}

describe("resolvePlan: subscriptions (Production)", () => {
  it("weekly: 50 min per renewal, key sub:<transactionId>, period p", () => {
    const p = resolvePlan(sub(), INSTALL, NOW);
    expect(p).toEqual({
      plan: "weekly",
      key: "sub:2000000800000002",
      period: "p",
      limitSeconds: 50 * 60,
      periodEnds: new Date(NOW.getTime() + 3 * DAY).toISOString(),
    });
  });

  it("monthly: 200 min per renewal, key sub:<transactionId>, period p", () => {
    const p = resolvePlan(sub({ productId: "com.devuap.vikey.ios.voice.monthly" }), INSTALL, NOW);
    expect(p).toMatchObject({ plan: "monthly", key: "sub:2000000800000002", period: "p", limitSeconds: 200 * 60 });
  });

  it("a renewal (new transactionId) gets a fresh counter", () => {
    const a = resolvePlan(sub({ transactionId: "111" }), INSTALL, NOW);
    const b = resolvePlan(sub({ transactionId: "222" }), INSTALL, NOW);
    expect(a.key).not.toBe(b.key);
  });

  it("yearly: 200 min per UTC calendar month, key sub:<originalTransactionId>", () => {
    const p = resolvePlan(sub({ productId: "com.devuap.vikey.ios.voice.yearly", expiresDate: NOW.getTime() + 200 * DAY }), INSTALL, NOW);
    expect(p).toEqual({
      plan: "yearly",
      key: "sub:2000000800000001",
      period: "2026-12",
      limitSeconds: 200 * 60,
      periodEnds: "2027-01-01T00:00:00.000Z",
    });
  });

  it("unknown product in Production is refused", () => {
    expect(reason(() => resolvePlan(sub({ productId: "com.devuap.vikey.ios.pro" }), INSTALL, NOW))).toBe("unknown_product");
  });

  it("expired (expiresDate <= now) and revoked are refused", () => {
    expect(reason(() => resolvePlan(sub({ expiresDate: NOW.getTime() }), INSTALL, NOW))).toBe("expired");
    expect(reason(() => resolvePlan(sub({ expiresDate: NOW.getTime() - 1 }), INSTALL, NOW))).toBe("expired");
    expect(reason(() => resolvePlan(sub({ revocationDate: NOW.getTime() - DAY }), INSTALL, NOW))).toBe("revoked");
  });

  it("a transaction without expiresDate (not a subscription) is refused", () => {
    expect(reason(() => resolvePlan(sub({ expiresDate: undefined, type: "Non-Consumable" }), INSTALL, NOW))).toBe(
      "not_a_subscription",
    );
    expect(reason(() => resolvePlan(sub({ transactionId: undefined }), INSTALL, NOW))).toBe("not_a_subscription");
  });

  it("wrong bundle is refused", () => {
    expect(reason(() => resolvePlan(sub({ bundleId: "com.devuap.vikey" }), INSTALL, NOW))).toBe("wrong_bundle");
    expect(reason(() => resolvePlan(appTransaction({ bundleId: undefined }), INSTALL, NOW))).toBe("wrong_bundle");
  });
});

describe("resolvePlan: Sandbox subscriptions", () => {
  for (const productId of [
    "com.devuap.vikey.ios.voice.weekly",
    "com.devuap.vikey.ios.voice.monthly",
    "com.devuap.vikey.ios.voice.yearly",
    "com.devuap.vikey.ios.anything",
  ]) {
    it(`${productId}: 30 min per UTC month, key sandbox:<originalTransactionId>`, () => {
      const p = resolvePlan(sub({ productId, environment: "Sandbox" }), INSTALL, NOW);
      expect(p).toEqual({
        plan: "sandbox",
        key: "sandbox:2000000800000001",
        period: "2026-12",
        limitSeconds: 30 * 60,
        periodEnds: "2027-01-01T00:00:00.000Z",
      });
    });
  }

  it("an expired sandbox subscription is still refused", () => {
    expect(reason(() => resolvePlan(sub({ environment: "Sandbox", expiresDate: NOW.getTime() - 1 }), INSTALL, NOW))).toBe(
      "expired",
    );
  });
});

describe("resolvePlan: AppTransaction (free)", () => {
  it("30 min lifetime, key free:<appTransactionId>", () => {
    expect(resolvePlan(appTransaction(), INSTALL, NOW)).toEqual({
      plan: "free",
      key: "free:705000000000000001",
      period: "lifetime",
      limitSeconds: 30 * 60,
      periodEnds: null,
    });
  });

  it("Sandbox AppTransaction gets the same free allowance", () => {
    expect(resolvePlan(appTransaction({ receiptType: "Sandbox" }), INSTALL, NOW)).toMatchObject({
      plan: "free",
      key: "free:705000000000000001",
    });
  });

  it("without appTransactionId (iOS < 18.4): key free:install:<X-Vikey-Install>", () => {
    const p = resolvePlan(appTransaction({ appTransactionId: undefined }), INSTALL, NOW);
    expect(p).toMatchObject({ plan: "free", key: `free:install:${INSTALL}`, period: "lifetime" });
  });

  it("without appTransactionId and without a usable install id: refused", () => {
    const a = appTransaction({ appTransactionId: undefined });
    expect(reason(() => resolvePlan(a, null, NOW))).toBe("missing_install_id");
    expect(reason(() => resolvePlan(a, "short", NOW))).toBe("missing_install_id");
    expect(reason(() => resolvePlan(a, "has spaces and:colons-xxxxxxxx", NOW))).toBe("missing_install_id");
  });

  it("other Apple-signed payloads without productId are not AppTransactions", () => {
    expect(reason(() => resolvePlan({ bundleId: "com.devuap.vikey.ios", notificationType: "TEST" }, INSTALL, NOW))).toBe(
      "not_an_app_transaction",
    );
  });
});

describe("limits config", () => {
  it("has every product in one place", () => {
    expect(Object.keys(LIMITS.products).sort()).toEqual([
      "com.devuap.vikey.ios.voice.monthly",
      "com.devuap.vikey.ios.voice.weekly",
      "com.devuap.vikey.ios.voice.yearly",
    ]);
    expect(LIMITS.sessionSeconds).toBe(600);
  });

  it("nextMonth rolls over the year", () => {
    expect(nextMonth(new Date("2026-12-31T23:59:59Z"))).toBe("2027-01-01T00:00:00.000Z");
    expect(nextMonth(new Date("2027-01-01T00:00:00Z"))).toBe("2027-02-01T00:00:00.000Z");
  });
});
