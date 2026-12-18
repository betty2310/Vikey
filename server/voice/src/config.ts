// Everything the relay's rules depend on, in one place.

export const BUNDLE_ID = "com.devuap.vikey.ios";

const MIN = 60;

/** Allowances, in seconds of audio sent to OpenAI. */
export const LIMITS = {
  /** Production subscriptions by product id. `per`: "renewal" = one renewal period (resets with each new
   *  transactionId), "month" = calendar month (UTC), keyed on originalTransactionId. */
  products: {
    "com.devuap.vikey.ios.voice.weekly": { plan: "weekly", seconds: 50 * MIN, per: "renewal" },
    "com.devuap.vikey.ios.voice.monthly": { plan: "monthly", seconds: 200 * MIN, per: "renewal" },
    "com.devuap.vikey.ios.voice.yearly": { plan: "yearly", seconds: 200 * MIN, per: "month" },
  } as Record<string, { plan: "weekly" | "monthly" | "yearly"; seconds: number; per: "renewal" | "month" }>,
  /** Any Sandbox (TestFlight / sandbox account) subscription, whatever the product: per calendar month (UTC). */
  sandbox: { seconds: 30 * MIN },
  /** No subscription (AppTransaction): once per Apple account (appTransactionId) or install. */
  free: { seconds: 30 * MIN },
  /** Hard cap on one WebSocket session, whatever is left. */
  sessionSeconds: 10 * MIN,
  /** And on how long one WebSocket session stays open, audio or not (the app streams the mic while it records, so
   *  it meets the audio cap first). Ends the authority a socket got at its handshake. */
  sessionWallSeconds: 15 * MIN,
  /** A session reserves its audio in D1 this many seconds at a time, ahead of forwarding it (see usage.ts). */
  holdSeconds: 10,
};

/** The LIMITS one relay session goes by. */
export type SessionLimits = Pick<typeof LIMITS, "sessionSeconds" | "sessionWallSeconds" | "holdSeconds">;

/** PCM16 mono at 24 kHz. */
export const AUDIO_BYTES_PER_SECOND = 48_000;

/** Workers open outbound WebSockets with fetch + `Upgrade: websocket`, so the scheme is https (= wss). */
export const OPENAI_REALTIME_URL = "https://api.openai.com/v1/realtime?intent=transcription";

/** Sent by the relay as soon as OpenAI is connected. The client's own session.update is never forwarded,
 *  so a client can't pick another model, language set or audio format. */
export const SESSION_UPDATE =
  '{"type":"session.update","session":{"type":"transcription","audio":{"input":{"format":{"type":"audio/pcm","rate":24000},"transcription":{"model":"gpt-live-transcribe","languages":["vi","en"]},"turn_detection":null}}}}';

/** Subscription statuses from Apple are reused for this long before asking again (see appstore.ts). */
export const APPLE_STATUS_TTL_MS = 10 * 60_000;

export interface Env {
  DB: D1Database;
  OPENAI_API_KEY: string;
  /** App Store Server API key (In-App Purchase key): its id, the issuer id, and the .p8 file's text. Secrets. With
   *  any of them missing, paid handshakes are not checked with Apple (only the signed transaction counts). */
  APPSTORE_KEY_ID?: string;
  APPSTORE_ISSUER_ID?: string;
  APPSTORE_PRIVATE_KEY?: string;
}
