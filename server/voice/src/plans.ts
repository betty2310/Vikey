// Who the user is and what they're allowed, from a verified StoreKit payload (see apple.ts).
import { base64Decode } from "./apple";
import type { SubscriptionRef } from "./appstore";
import { BUNDLE_ID, LIMITS } from "./config";

export type PlanName = "weekly" | "monthly" | "yearly" | "sandbox" | "free";

export interface Plan {
  plan: PlanName;
  /** usage.key in D1 */
  key: string;
  /** usage.period in D1: "p" (one renewal period), "YYYY-MM" (UTC month) or "lifetime" */
  period: string;
  limitSeconds: number;
  /** When the allowance resets (ISO), or null for the lifetime free allowance. */
  periodEnds: string | null;
}

export type PlanFailure =
  | "wrong_bundle"
  | "expired"
  | "revoked"
  | "upgraded"
  | "unknown_product"
  | "not_a_subscription"
  | "not_an_app_transaction"
  | "missing_install_id"
  | "device_mismatch";

export class PlanError extends Error {
  constructor(readonly reason: PlanFailure) {
    super(reason);
  }
}

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/** Maps a verified payload to a plan, or throws PlanError (→ 401). `installId` is the X-Vikey-Install header:
 *  the app's AppStore.deviceVerificationID (required for the free plan only). */
export async function resolvePlan(payload: Record<string, unknown>, installId: string | null, now: Date): Promise<Plan> {
  if (payload.bundleId !== BUNDLE_ID) throw new PlanError("wrong_bundle");
  return "productId" in payload ? subscriptionPlan(payload, now) : freePlan(payload, installId);
}

/** A subscription Transaction: productId, expiresDate, transactionId, originalTransactionId, environment. */
function subscriptionPlan(t: Record<string, unknown>, now: Date): Plan {
  const productId = t.productId;
  const transactionId = id(t.transactionId);
  const originalTransactionId = id(t.originalTransactionId);
  if (typeof productId !== "string" || !transactionId || !originalTransactionId || typeof t.expiresDate !== "number") {
    throw new PlanError("not_a_subscription"); // e.g. a one-time purchase: no expiresDate
  }
  if (t.revocationDate != null) throw new PlanError("revoked");
  if (t.expiresDate <= now.getTime()) throw new PlanError("expired");
  // Moved to another plan in the group: the replacement transaction carries the entitlement, not this one.
  if (t.isUpgraded === true) throw new PlanError("upgraded");

  // Sandbox covers TestFlight and sandbox Apple accounts: renewals are accelerated and free, so one small
  // monthly allowance whatever the product (keeps the public TestFlight link from costing money).
  if (t.environment !== "Production") {
    return {
      plan: "sandbox",
      key: `sandbox:${originalTransactionId}`,
      period: month(now),
      limitSeconds: LIMITS.sandbox.seconds,
      periodEnds: nextMonth(now),
    };
  }

  const product = LIMITS.products[productId];
  if (!product) throw new PlanError("unknown_product");
  if (product.per === "renewal") {
    // Each renewal is a new transactionId, so the counter starts over every period.
    return {
      plan: product.plan,
      key: `sub:${transactionId}`,
      period: "p",
      limitSeconds: product.seconds,
      periodEnds: new Date(t.expiresDate).toISOString(),
    };
  }
  return {
    plan: product.plan,
    key: `sub:${originalTransactionId}`,
    period: month(now),
    limitSeconds: product.seconds,
    periodEnds: nextMonth(now),
  };
}

/** The ids Apple's App Store Server API is asked about, for a payload resolvePlan took as a subscription. */
export function subscriptionRef(payload: Record<string, unknown>): SubscriptionRef | null {
  if (!("productId" in payload)) return null;
  const transactionId = id(payload.transactionId);
  const originalTransactionId = id(payload.originalTransactionId);
  if (!transactionId || !originalTransactionId) return null;
  return { transactionId, originalTransactionId, environment: String(payload.environment) };
}

/** An AppTransaction (no subscription): the free allowance, per Apple account when we can tell, else per device.
 *  The AppTransaction must belong to the device in X-Vikey-Install (see deviceMatches), so one JWS can't be
 *  replayed with made-up install ids to get fresh free minutes. */
async function freePlan(a: Record<string, unknown>, installId: string | null): Promise<Plan> {
  // Transactions always carry a transactionId; AppTransactions carry receiptType / originalApplicationVersion.
  if ("transactionId" in a || (typeof a.receiptType !== "string" && typeof a.originalApplicationVersion !== "string")) {
    throw new PlanError("not_an_app_transaction");
  }
  if (!installId || !UUID.test(installId)) throw new PlanError("missing_install_id");
  if (!(await deviceMatches(a, installId))) throw new PlanError("device_mismatch");
  const appTransactionId = id(a.appTransactionId); // iOS 18.4+
  const key = appTransactionId ? `free:${appTransactionId}` : `free:device:${installId.toLowerCase()}`;
  return { plan: "free", key, period: "lifetime", limitSeconds: LIMITS.free.seconds, periodEnds: null };
}

/** Apple's device check for a signed payload (https://developer.apple.com/documentation/storekit/appstore/deviceverificationid):
 *  SHA-384 of the UTF-8 string  lowercase(deviceVerificationNonce UUID string) + lowercase(deviceVerificationID UUID
 *  string)  must equal the payload's deviceVerification (base64 in the JWS). Only that form is accepted. */
export async function deviceMatches(payload: Record<string, unknown>, deviceId: string): Promise<boolean> {
  const nonce = payload.deviceVerificationNonce;
  const expected = payload.deviceVerification;
  if (typeof nonce !== "string" || !UUID.test(nonce) || typeof expected !== "string" || !UUID.test(deviceId)) return false;
  let want: Uint8Array;
  try {
    want = base64Decode(expected);
  } catch {
    return false;
  }
  if (want.length !== 48) return false;
  const text = new TextEncoder().encode(nonce.toLowerCase() + deviceId.toLowerCase());
  const got = new Uint8Array(await crypto.subtle.digest("SHA-384", text));
  let diff = 0;
  for (let i = 0; i < 48; i++) diff |= got[i] ^ want[i];
  return diff === 0;
}

function id(v: unknown): string | null {
  if (typeof v === "string" && v.length > 0 && v.length <= 64) return v;
  if (typeof v === "number" && Number.isSafeInteger(v)) return String(v);
  return null;
}

/** "YYYY-MM" of `d` in UTC. */
export function month(d: Date): string {
  return d.toISOString().slice(0, 7);
}

/** Start of the next UTC month, ISO. */
export function nextMonth(d: Date): string {
  return new Date(Date.UTC(d.getUTCFullYear(), d.getUTCMonth() + 1, 1)).toISOString();
}
