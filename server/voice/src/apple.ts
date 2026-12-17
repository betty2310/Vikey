// Verifies StoreKit 2 JWS (Transaction.jwsRepresentation / AppTransaction.jwsRepresentation). This is the
// security boundary: only a payload signed by Apple's App Store chain gets past here.
//
// JWS header: alg ES256, x5c = [leaf, intermediate, root] (base64 DER). We check that the root is exactly Apple
// Root CA - G3 (pinned by SHA-256 of its DER), intermediate signed by root (and a CA), leaf signed by
// intermediate, Apple's marker OIDs on leaf and intermediate, the JWS signature with the leaf key, then that all
// three certificates were valid when the payload was signed (signedDate, not in the future).
import "./reflect";
import * as x509 from "@peculiar/x509";

x509.cryptoProvider.set(crypto);

/** SHA-256 of the DER of https://www.apple.com/certificateauthority/AppleRootCA-G3.cer (checked 2026-12-16). */
export const APPLE_ROOT_CA_G3_SHA256 = "63343abfb89a6a03ebb57e9b3f5fa7be7c4f5c756f3017b3a8c488c3653e9179";

/** Marker OIDs Apple puts on the App Store receipt-signing leaf and on the WWDR intermediate. */
export const OID_APPLE_LEAF = "1.2.840.113635.100.6.11.1";
export const OID_APPLE_INTERMEDIATE = "1.2.840.113635.100.6.2.1";

const MAX_JWS_LENGTH = 32_000;
const MAX_CLOCK_SKEW_MS = 5 * 60_000;

export type JwsFailure =
  | "malformed"
  | "bad_alg"
  | "bad_chain"
  | "untrusted_root"
  | "cert_not_valid"
  | "bad_signature";

export class JwsError extends Error {
  constructor(readonly reason: JwsFailure) {
    super(reason);
  }
}

export interface VerifyOptions {
  /** Hex SHA-256 of the trusted root's DER. Production always uses APPLE_ROOT_CA_G3_SHA256; tests pass their own. */
  rootFingerprint: string;
  now: Date;
}

/** Returns the verified payload, or throws JwsError. Does not look at what the payload says (see plans.ts). */
export async function verifyAppleJws(jws: string, opts: VerifyOptions): Promise<Record<string, unknown>> {
  if (jws.length > MAX_JWS_LENGTH) throw new JwsError("malformed");
  const parts = jws.split(".");
  if (parts.length !== 3 || !parts.every((p) => /^[A-Za-z0-9_-]+$/.test(p))) throw new JwsError("malformed");
  const [h, p, s] = parts;

  const header = parseJson(base64UrlDecode(h));
  if (header.alg !== "ES256") throw new JwsError("bad_alg");
  const x5c = header.x5c;
  if (!Array.isArray(x5c) || x5c.length !== 3 || !x5c.every((c) => typeof c === "string")) throw new JwsError("bad_chain");

  let leaf: x509.X509Certificate, intermediate: x509.X509Certificate, root: x509.X509Certificate;
  try {
    [leaf, intermediate, root] = (x5c as string[]).map((c) => new x509.X509Certificate(base64Decode(c)));
  } catch {
    throw new JwsError("bad_chain");
  }

  // The root must be the pinned one, byte for byte.
  const rootFp = toHex(await root.getThumbprint("SHA-256"));
  if (rootFp !== opts.rootFingerprint.toLowerCase()) throw new JwsError("untrusted_root");

  // Chain: names line up, the intermediate is a CA, each certificate is signed by the next one up.
  if (leaf.issuer !== intermediate.subject || intermediate.issuer !== root.subject) throw new JwsError("bad_chain");
  const bc = intermediate.getExtension(x509.BasicConstraintsExtension);
  if (!bc || !bc.ca) throw new JwsError("bad_chain");
  if (!(await verifiedBy(intermediate, root)) || !(await verifiedBy(leaf, intermediate))) throw new JwsError("bad_chain");
  if (!leaf.getExtension(OID_APPLE_LEAF) || !intermediate.getExtension(OID_APPLE_INTERMEDIATE)) throw new JwsError("bad_chain");

  // ES256 = ECDSA P-256 + SHA-256, signature is raw r||s (64 bytes), which is what WebCrypto takes.
  const alg = leaf.publicKey.algorithm as { name: string; namedCurve?: string };
  if (alg.name !== "ECDSA" || alg.namedCurve !== "P-256") throw new JwsError("bad_chain");
  const signature = base64UrlDecode(s);
  if (signature.length !== 64) throw new JwsError("bad_signature");
  let key: CryptoKey;
  try {
    key = await leaf.publicKey.export({ name: "ECDSA", namedCurve: "P-256" }, ["verify"]);
  } catch {
    throw new JwsError("bad_chain");
  }
  const ok = await crypto.subtle.verify(
    { name: "ECDSA", hash: "SHA-256" },
    key,
    signature,
    new TextEncoder().encode(`${h}.${p}`),
  );
  if (!ok) throw new JwsError("bad_signature");

  const payload = parseJson(base64UrlDecode(p));

  // Validity dates, checked at the moment Apple signed (signedDate), as Apple's App Store Server Library does
  // without online (OCSP) checks: a subscription's JWS can be months old, and Apple rotates its leaf
  // certificates, so "valid right now" would refuse genuine long-lived transactions. A signedDate in the future
  // is refused; with no signedDate we check at `now`.
  const signedMs = typeof payload.signedDate === "number" ? payload.signedDate : opts.now.getTime();
  if (signedMs > opts.now.getTime() + MAX_CLOCK_SKEW_MS) throw new JwsError("cert_not_valid");
  const at = new Date(signedMs);
  for (const c of [leaf, intermediate, root]) {
    if (at < c.notBefore || at > c.notAfter) throw new JwsError("cert_not_valid");
  }

  return payload;
}

async function verifiedBy(cert: x509.X509Certificate, issuer: x509.X509Certificate): Promise<boolean> {
  try {
    return await cert.verify({ publicKey: issuer, signatureOnly: true });
  } catch {
    return false;
  }
}

function parseJson(bytes: Uint8Array): Record<string, unknown> {
  let v: unknown;
  try {
    v = JSON.parse(new TextDecoder("utf-8", { fatal: true, ignoreBOM: false }).decode(bytes));
  } catch {
    throw new JwsError("malformed");
  }
  if (!v || typeof v !== "object" || Array.isArray(v)) throw new JwsError("malformed");
  return v as Record<string, unknown>;
}

export function base64UrlDecode(s: string): Uint8Array {
  return base64Decode(s.replace(/-/g, "+").replace(/_/g, "/"));
}

export function base64Decode(s: string): Uint8Array {
  let bin: string;
  try {
    bin = atob(s.padEnd(s.length + ((4 - (s.length % 4)) % 4), "="));
  } catch {
    throw new JwsError("malformed");
  }
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}

function toHex(buf: ArrayBuffer): string {
  return [...new Uint8Array(buf)].map((b) => b.toString(16).padStart(2, "0")).join("");
}
