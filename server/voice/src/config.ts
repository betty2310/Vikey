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
  /** Write usage to D1 at least every this many seconds of audio (and always on close). */
  persistEverySeconds: 10,
};

/** PCM16 mono at 24 kHz. */
export const AUDIO_BYTES_PER_SECOND = 48_000;

/** Workers open outbound WebSockets with fetch + `Upgrade: websocket`, so the scheme is https (= wss). */
export const OPENAI_REALTIME_URL = "https://api.openai.com/v1/realtime?intent=transcription";

/** Sent by the relay as soon as OpenAI is connected. The client's own session.update is never forwarded,
 *  so a client can't pick another model, language set or audio format. */
export const SESSION_UPDATE =
  '{"type":"session.update","session":{"type":"transcription","audio":{"input":{"format":{"type":"audio/pcm","rate":24000},"transcription":{"model":"gpt-live-transcribe","languages":["vi","en"]},"turn_detection":null}}}}';

export interface Env {
  DB: D1Database;
  OPENAI_API_KEY: string;
}
