// Who the user is and what they're allowed, from a verified StoreKit payload (see apple.ts).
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
  | "unknown_product"
  | "not_a_subscription"
  | "not_an_app_transaction"
  | "missing_install_id";

export class PlanError extends Error {
  constructor(readonly reason: PlanFailure) {
    super(reason);
  }
}

const INSTALL_ID = /^[A-Za-z0-9-]{8,64}$/;

/** Maps a verified payload to a plan, or throws PlanError (→ 401). `installId` is the X-Vikey-Install header. */
export function resolvePlan(payload: Record<string, unknown>, installId: string | null, now: Date): Plan {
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

/** An AppTransaction (no subscription): the free allowance, per Apple account when we can tell, else per install. */
function freePlan(a: Record<string, unknown>, installId: string | null): Plan {
  // Transactions always carry a transactionId; AppTransactions carry receiptType / originalApplicationVersion.
  if ("transactionId" in a || (typeof a.receiptType !== "string" && typeof a.originalApplicationVersion !== "string")) {
    throw new PlanError("not_an_app_transaction");
  }
  const appTransactionId = id(a.appTransactionId); // iOS 18.4+
  let key: string;
  if (appTransactionId) key = `free:${appTransactionId}`;
  else if (installId && INSTALL_ID.test(installId)) key = `free:install:${installId}`;
  else throw new PlanError("missing_install_id");
  return { plan: "free", key, period: "lifetime", limitSeconds: LIMITS.free.seconds, periodEnds: null };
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
