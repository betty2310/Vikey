// Builds a self-made App-Store-like certificate chain (root P-384 → intermediate P-384 → leaf P-256, with Apple's
// marker OIDs) and signs StoreKit-like JWS with it. Used by the tests and the local end-to-end script; the
// production worker only trusts Apple Root CA - G3, so these never work against it.
import "../../src/reflect";
import * as x509 from "@peculiar/x509";
import { OID_APPLE_INTERMEDIATE, OID_APPLE_LEAF } from "../../src/apple";

x509.cryptoProvider.set(crypto);

const EC384 = { name: "ECDSA", namedCurve: "P-384" } as const;
const EC256 = { name: "ECDSA", namedCurve: "P-256" } as const;
const SIGN384 = { name: "ECDSA", hash: "SHA-384" } as const;
const NULL_DER = new Uint8Array([0x05, 0x00]); // Apple's marker extensions carry an ASN.1 NULL

export interface TestChain {
  x5c: string[];
  leafKey: CryptoKey;
  rootFingerprint: string;
  certs: { root: x509.X509Certificate; intermediate: x509.X509Certificate; leaf: x509.X509Certificate };
}

export interface ChainOptions {
  leafOid?: boolean;
  intermediateOid?: boolean;
  intermediateCa?: boolean;
  /** Sign the intermediate with a key that isn't the root's (same names). */
  intermediateSignedByStranger?: boolean;
  leafNotBefore?: Date;
  leafNotAfter?: Date;
  tag?: string;
}

const gen = (alg: { name: string; namedCurve: string }) => crypto.subtle.generateKey(alg, true, ["sign", "verify"]) as Promise<CryptoKeyPair>;

export async function makeChain(o: ChainOptions = {}): Promise<TestChain> {
  const tag = o.tag ?? "Test";
  const now = Date.now();
  const year = 365 * 24 * 3600 * 1000;
  const rootKeys = await gen(EC384);
  const intKeys = await gen(EC384);
  const leafKeys = await gen(EC256);

  const rootName = `CN=${tag} Root CA - G3, O=Vikey Test, C=VN`;
  const intName = `CN=${tag} WWDR CA G6, O=Vikey Test, C=VN`;
  const leafName = `CN=${tag} Store Receipt Signing, O=Vikey Test, C=VN`;

  const root = await x509.X509CertificateGenerator.createSelfSigned({
    name: rootName,
    keys: rootKeys,
    notBefore: new Date(now - year),
    notAfter: new Date(now + 10 * year),
    signingAlgorithm: SIGN384,
    extensions: [new x509.BasicConstraintsExtension(true, undefined, true)],
  });

  const intSigner = o.intermediateSignedByStranger ? (await gen(EC384)).privateKey : rootKeys.privateKey;
  const intExt: x509.Extension[] = [new x509.BasicConstraintsExtension(o.intermediateCa ?? true, 0, true)];
  if (o.intermediateOid ?? true) intExt.push(new x509.Extension(OID_APPLE_INTERMEDIATE, false, NULL_DER));
  const intermediate = await x509.X509CertificateGenerator.create({
    subject: intName,
    issuer: rootName,
    publicKey: intKeys.publicKey,
    signingKey: intSigner,
    notBefore: new Date(now - year),
    notAfter: new Date(now + 5 * year),
    signingAlgorithm: SIGN384,
    extensions: intExt,
  });

  const leafExt: x509.Extension[] = [new x509.BasicConstraintsExtension(false)];
  if (o.leafOid ?? true) leafExt.push(new x509.Extension(OID_APPLE_LEAF, false, NULL_DER));
  const leaf = await x509.X509CertificateGenerator.create({
    subject: leafName,
    issuer: intName,
    publicKey: leafKeys.publicKey,
    signingKey: intKeys.privateKey,
    notBefore: o.leafNotBefore ?? new Date(now - year),
    notAfter: o.leafNotAfter ?? new Date(now + 2 * year),
    signingAlgorithm: SIGN384,
    extensions: leafExt,
  });

  return {
    x5c: [leaf, intermediate, root].map((c) => b64(new Uint8Array(c.rawData))),
    leafKey: leafKeys.privateKey,
    rootFingerprint: hex(await root.getThumbprint("SHA-256")),
    certs: { root, intermediate, leaf },
  };
}

/** A compact JWS like StoreKit's jwsRepresentation, signed by the chain's leaf. */
export async function signJws(
  payload: Record<string, unknown>,
  chain: Pick<TestChain, "x5c" | "leafKey">,
  header: Record<string, unknown> = {},
): Promise<string> {
  const h = b64url(new TextEncoder().encode(JSON.stringify({ alg: "ES256", x5c: chain.x5c, ...header })));
  const p = b64url(new TextEncoder().encode(JSON.stringify(payload)));
  const sig = await crypto.subtle.sign({ name: "ECDSA", hash: "SHA-256" }, chain.leafKey, new TextEncoder().encode(`${h}.${p}`));
  return `${h}.${p}.${b64url(new Uint8Array(sig))}`;
}

const DAY = 24 * 3600 * 1000;

/** A StoreKit 2 subscription Transaction payload (Production weekly unless overridden). */
export function subscription(over: Record<string, unknown> = {}): Record<string, unknown> {
  const now = Date.now();
  return {
    transactionId: "2000000800000002",
    originalTransactionId: "2000000800000001",
    bundleId: "com.devuap.vikey.ios",
    productId: "com.devuap.vikey.ios.voice.weekly",
    purchaseDate: now - DAY,
    originalPurchaseDate: now - 30 * DAY,
    expiresDate: now + 6 * DAY,
    quantity: 1,
    type: "Auto-Renewable Subscription",
    inAppOwnershipType: "PURCHASED",
    signedDate: now,
    environment: "Production",
    transactionReason: "RENEWAL",
    storefront: "VNM",
    ...over,
  };
}

/** Known-answer device check vector (computed independently with Python hashlib):
 *  base64(SHA-384(utf8(lower(nonce) + lower(deviceVerificationID)))). */
export const TEST_DEVICE_ID = "5F0C1A2E-8B7D-4C3F-9A1E-2D4B6C8E0F13";
export const TEST_NONCE = "6a1f0b1e-62a5-4b7c-9d1c-0d5a3d6f8e2b";
export const TEST_DEVICE_VERIFICATION = "PUyQJyN+6s4nwauIbT3htvdxgpbx/OCsaXOkRk9dyEHMGWEbG3dRqo+KJNMM3Slz";

/** deviceVerification for a nonce + device id, as Apple computes it. */
export async function deviceVerificationFor(nonce: string, deviceId: string): Promise<string> {
  const d = await crypto.subtle.digest("SHA-384", new TextEncoder().encode(nonce.toLowerCase() + deviceId.toLowerCase()));
  return b64(new Uint8Array(d));
}

/** A StoreKit 2 AppTransaction payload, bound to TEST_DEVICE_ID unless overridden. */
export function appTransaction(over: Record<string, unknown> = {}): Record<string, unknown> {
  const now = Date.now();
  return {
    receiptType: "Production",
    appAppleId: 6740000000,
    bundleId: "com.devuap.vikey.ios",
    applicationVersion: "80",
    receiptCreationDate: now - DAY,
    requestDate: now,
    originalApplicationVersion: "1",
    originalPurchaseDate: now - 100 * DAY,
    deviceVerification: TEST_DEVICE_VERIFICATION,
    deviceVerificationNonce: TEST_NONCE,
    appTransactionId: "705000000000000001",
    originalPlatform: "iOS",
    signedDate: now,
    ...over,
  };
}

export function b64(bytes: Uint8Array): string {
  let s = "";
  for (const b of bytes) s += String.fromCharCode(b);
  return btoa(s);
}

export function b64url(bytes: Uint8Array): string {
  return b64(bytes).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

function hex(buf: ArrayBuffer): string {
  return [...new Uint8Array(buf)].map((b) => b.toString(16).padStart(2, "0")).join("");
}

/** base64 of `seconds` of silent PCM16 mono 24 kHz. */
export function pcmBase64(seconds: number): string {
  return b64(new Uint8Array(Math.round(seconds * 48_000)));
}
