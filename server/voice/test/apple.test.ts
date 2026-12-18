import { beforeAll, describe, expect, it } from "vitest";
import { APPLE_ROOT_CA_G3_SHA256, JwsError, verifyAppleJws } from "../src/apple";
import { authenticate } from "../src/handler";
import { appTransaction, b64url, makeChain, signJws, subscription, type TestChain } from "./helpers/chain";

let chain: TestChain;
let other: TestChain;
beforeAll(async () => {
  chain = await makeChain();
  other = await makeChain({ tag: "Other" });
});

const now = () => new Date();

async function reason(p: Promise<unknown>): Promise<string> {
  try {
    await p;
  } catch (e) {
    if (e instanceof JwsError) return e.reason;
    throw e;
  }
  return "ok";
}

describe("verifyAppleJws", () => {
  it("accepts a good chain and returns the payload", async () => {
    const jws = await signJws(subscription(), chain);
    const payload = await verifyAppleJws(jws, { rootFingerprint: chain.rootFingerprint, now: now() });
    expect(payload.productId).toBe("com.devuap.vikey.ios.voice.weekly");
    expect(payload.bundleId).toBe("com.devuap.vikey.ios");
  });

  it("refuses a chain whose root is not the pinned one", async () => {
    const jws = await signJws(subscription(), other);
    expect(await reason(verifyAppleJws(jws, { rootFingerprint: chain.rootFingerprint, now: now() }))).toBe("untrusted_root");
  });

  it("refuses any self-made chain when Apple's root is pinned (production)", async () => {
    const jws = await signJws(subscription(), chain);
    expect(await reason(verifyAppleJws(jws, { rootFingerprint: APPLE_ROOT_CA_G3_SHA256, now: now() }))).toBe("untrusted_root");
  });

  it("refuses a tampered payload", async () => {
    const jws = await signJws(subscription({ productId: "com.devuap.vikey.ios.voice.weekly" }), chain);
    const [h, , s] = jws.split(".");
    const forged = b64url(new TextEncoder().encode(JSON.stringify(subscription({ productId: "com.devuap.vikey.ios.voice.yearly" }))));
    expect(await reason(verifyAppleJws(`${h}.${forged}.${s}`, { rootFingerprint: chain.rootFingerprint, now: now() }))).toBe(
      "bad_signature",
    );
  });

  it("refuses a payload signed by a key that isn't the leaf's", async () => {
    // Header carries the good chain, signature made by the other chain's leaf key.
    const jws = await signJws(subscription(), { x5c: chain.x5c, leafKey: other.leafKey });
    expect(await reason(verifyAppleJws(jws, { rootFingerprint: chain.rootFingerprint, now: now() }))).toBe("bad_signature");
  });

  it("refuses an intermediate the root didn't sign", async () => {
    const bad = await makeChain({ intermediateSignedByStranger: true });
    const jws = await signJws(subscription(), bad);
    expect(await reason(verifyAppleJws(jws, { rootFingerprint: bad.rootFingerprint, now: now() }))).toBe("bad_chain");
  });

  it("refuses a leaf from another chain (not signed by this intermediate)", async () => {
    const mixed = { x5c: [other.x5c[0], chain.x5c[1], chain.x5c[2]], leafKey: other.leafKey };
    const jws = await signJws(subscription(), mixed);
    expect(await reason(verifyAppleJws(jws, { rootFingerprint: chain.rootFingerprint, now: now() }))).toBe("bad_chain");
  });

  it("requires Apple's marker OIDs on leaf and intermediate", async () => {
    for (const opts of [{ leafOid: false }, { intermediateOid: false }]) {
      const c = await makeChain(opts);
      const jws = await signJws(subscription(), c);
      expect(await reason(verifyAppleJws(jws, { rootFingerprint: c.rootFingerprint, now: now() }))).toBe("bad_chain");
    }
  });

  it("requires the intermediate to be a CA", async () => {
    const c = await makeChain({ intermediateCa: false });
    const jws = await signJws(subscription(), c);
    expect(await reason(verifyAppleJws(jws, { rootFingerprint: c.rootFingerprint, now: now() }))).toBe("bad_chain");
  });

  it("checks certificate validity dates at signing time (signedDate)", async () => {
    const day = 86_400_000;
    const t = Date.now();
    // Leaf expired before the payload was signed: refused.
    const expired = await makeChain({ leafNotAfter: new Date(t - 1000) });
    const jws = await signJws(subscription({ signedDate: t }), expired);
    expect(await reason(verifyAppleJws(jws, { rootFingerprint: expired.rootFingerprint, now: now() }))).toBe("cert_not_valid");
    // Leaf not yet valid when signed: refused.
    const future = await makeChain({ leafNotBefore: new Date(t + 60_000) });
    const jws2 = await signJws(subscription({ signedDate: t }), future);
    expect(await reason(verifyAppleJws(jws2, { rootFingerprint: future.rootFingerprint, now: now() }))).toBe("cert_not_valid");
    // Signed 30 days ago while the leaf was valid; the leaf has expired since: accepted (Apple rotates leaves,
    // a subscription's JWS can be months old).
    const rotated = await makeChain({ leafNotBefore: new Date(t - 400 * day), leafNotAfter: new Date(t - 10 * day) });
    const old = await signJws(subscription({ signedDate: t - 30 * day }), rotated);
    expect(await reason(verifyAppleJws(old, { rootFingerprint: rotated.rootFingerprint, now: now() }))).toBe("ok");
    // A signedDate in the future is refused.
    const ahead = await signJws(subscription({ signedDate: t + day }), chain);
    expect(await reason(verifyAppleJws(ahead, { rootFingerprint: chain.rootFingerprint, now: now() }))).toBe("cert_not_valid");
    // No signedDate: checked at now.
    const noDate = await signJws(subscription({ signedDate: undefined }), expired);
    expect(await reason(verifyAppleJws(noDate, { rootFingerprint: expired.rootFingerprint, now: now() }))).toBe("cert_not_valid");
  });

  it("requires alg ES256 and a 3-certificate x5c", async () => {
    const none = await signJws(subscription(), chain, { alg: "none" });
    expect(await reason(verifyAppleJws(none, { rootFingerprint: chain.rootFingerprint, now: now() }))).toBe("bad_alg");
    const short = await signJws(subscription(), { x5c: chain.x5c.slice(0, 2), leafKey: chain.leafKey });
    expect(await reason(verifyAppleJws(short, { rootFingerprint: chain.rootFingerprint, now: now() }))).toBe("bad_chain");
    const junk = await signJws(subscription(), { x5c: ["AAAA", chain.x5c[1], chain.x5c[2]], leafKey: chain.leafKey });
    expect(await reason(verifyAppleJws(junk, { rootFingerprint: chain.rootFingerprint, now: now() }))).toBe("bad_chain");
  });

  it("refuses garbage", async () => {
    for (const s of ["", "abc", "a.b", "a.b.c", "!!.??.**", "x".repeat(40_000)]) {
      expect(await reason(verifyAppleJws(s, { rootFingerprint: chain.rootFingerprint, now: now() }))).toBe("malformed");
    }
  });
});

describe("authenticate (JWS + plan)", () => {
  const req = (jws: string | null, install: string | null = "5f0c1a2e-8b7d-4c3f-9a1e-2d4b6c8e0f13") =>
    new Request("https://voice.vikey.app/v1/usage", {
      headers: {
        ...(jws ? { Authorization: `Bearer ${jws}` } : {}),
        ...(install ? { "X-Vikey-Install": install } : {}),
      },
    });

  it("accepts a valid subscription", async () => {
    const r = await authenticate(req(await signJws(subscription(), chain)), chain.rootFingerprint, now());
    expect(r).toMatchObject({ ok: true, plan: { plan: "weekly", key: "sub:2000000800000002" } });
  });

  it("refuses a wrong bundle", async () => {
    const r = await authenticate(req(await signJws(subscription({ bundleId: "com.example.other" }), chain)), chain.rootFingerprint, now());
    expect(r).toEqual({ ok: false, reason: "wrong_bundle" });
  });

  it("refuses an expired subscription", async () => {
    const jws = await signJws(subscription({ expiresDate: Date.now() - 1 }), chain);
    expect(await authenticate(req(jws), chain.rootFingerprint, now())).toEqual({ ok: false, reason: "expired" });
  });

  it("refuses a revoked subscription", async () => {
    const jws = await signJws(subscription({ revocationDate: Date.now() - 1000, revocationReason: 1 }), chain);
    expect(await authenticate(req(jws), chain.rootFingerprint, now())).toEqual({ ok: false, reason: "revoked" });
  });

  it("refuses a missing or non-Bearer token", async () => {
    expect(await authenticate(req(null), chain.rootFingerprint, now())).toEqual({ ok: false, reason: "missing_token" });
    const basic = new Request("https://voice.vikey.app/v1/usage", { headers: { Authorization: "Basic abc" } });
    expect(await authenticate(basic, chain.rootFingerprint, now())).toEqual({ ok: false, reason: "missing_token" });
  });

  it("accepts an AppTransaction (free plan)", async () => {
    const r = await authenticate(req(await signJws(appTransaction(), chain)), chain.rootFingerprint, now());
    expect(r).toMatchObject({ ok: true, plan: { plan: "free", key: "free:705000000000000001" } });
  });
});
