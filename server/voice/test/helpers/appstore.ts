// A made-up App Store Server API key and a fake Apple, for the subscription status checks.
import type { AppStoreKey } from "../../src/appstore";
import { b64 } from "./chain";

export interface TestAppleKey {
  key: AppStoreKey;
  publicKey: CryptoKey;
}

export async function makeAppleKey(): Promise<TestAppleKey> {
  const kp = (await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"])) as CryptoKeyPair;
  const der = new Uint8Array((await crypto.subtle.exportKey("pkcs8", kp.privateKey)) as ArrayBuffer);
  const pem = `-----BEGIN PRIVATE KEY-----\n${b64(der).match(/.{1,64}/g)!.join("\n")}\n-----END PRIVATE KEY-----\n`;
  return { key: { keyId: "TESTKEY123", issuerId: "00000000-1111-2222-3333-444444444444", privateKey: pem }, publicKey: kp.publicKey };
}

/** Apple's Get All Subscription Statuses answer with one subscription in it. */
export function statusAnswer(originalTransactionId: string, status: number): Response {
  return new Response(
    JSON.stringify({
      environment: "Production",
      bundleId: "com.devuap.vikey.ios",
      appAppleId: 6740000000,
      data: [
        {
          subscriptionGroupIdentifier: "22711704",
          lastTransactions: [{ originalTransactionId, status, signedTransactionInfo: "x.y.z", signedRenewalInfo: "x.y.z" }],
        },
      ],
    }),
    { status: 200, headers: { "Content-Type": "application/json" } },
  );
}

/** A fetch that records each request and answers with `answer(request)`. */
export function fakeApple(answer: (req: Request) => Response | Promise<Response>): { fetch: typeof fetch; requests: Request[] } {
  const requests: Request[] = [];
  const f = (async (input: RequestInfo | URL, init?: RequestInit) => {
    const req = new Request(input as any, init as any);
    requests.push(req);
    return answer(req);
  }) as unknown as typeof fetch;
  return { fetch: f, requests };
}
