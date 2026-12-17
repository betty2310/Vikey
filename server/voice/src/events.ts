// What a client may send to OpenAI through the relay, and how much audio it is.
import { AUDIO_BYTES_PER_SECOND } from "./config";

/** The only client events that reach OpenAI. Everything else (session.update included) is dropped. */
export const ALLOWED_CLIENT_EVENTS = [
  "input_audio_buffer.append",
  "input_audio_buffer.commit",
  "input_audio_buffer.clear",
] as const;

export type ClientEvent =
  | { kind: "append"; json: string; bytes: number }
  | { kind: "commit"; json: string; eventId: string | null }
  | { kind: "clear"; json: string };

/** Bigger messages are dropped (the app sends ~0.1 s chunks, ~6 KB of base64). 1 MiB ≈ 16 s of audio. */
export const MAX_CLIENT_MESSAGE = 1 << 20;

const BASE64 = /^[A-Za-z0-9+/]*={0,2}$/;

/** Parses one client WebSocket message. Returns the event to forward, rebuilt from the fields we allow (so no
 *  extra fields ride along), or null to drop it. */
export function parseClientEvent(data: unknown): ClientEvent | null {
  if (typeof data !== "string" || data.length > MAX_CLIENT_MESSAGE) return null;
  let o: unknown;
  try {
    o = JSON.parse(data);
  } catch {
    return null;
  }
  if (!o || typeof o !== "object" || Array.isArray(o)) return null;
  const e = o as Record<string, unknown>;
  const extra = typeof e.event_id === "string" && e.event_id.length <= 64 ? { event_id: e.event_id } : {};
  switch (e.type) {
    case "input_audio_buffer.append": {
      const audio = e.audio;
      if (typeof audio !== "string" || audio.length === 0 || !BASE64.test(audio)) return null;
      const bytes = base64DecodedLength(audio);
      if (bytes === 0) return null;
      return { kind: "append", json: JSON.stringify({ type: e.type, audio, ...extra }), bytes };
    }
    case "input_audio_buffer.commit":
      return { kind: "commit", json: JSON.stringify({ type: e.type, ...extra }), eventId: extra.event_id ?? null };
    case "input_audio_buffer.clear":
      return { kind: "clear", json: JSON.stringify({ type: e.type, ...extra }) };
    default:
      return null;
  }
}

/** Decoded byte count of a base64 string (already checked against BASE64), without decoding it. */
export function base64DecodedLength(b64: string): number {
  let n = b64.length;
  while (n > 0 && b64.charCodeAt(n - 1) === 61 /* = */) n--;
  return Math.floor((n * 3) / 4);
}

/** Seconds of PCM16 mono 24 kHz audio in `bytes`. */
export function audioSeconds(bytes: number): number {
  return bytes / AUDIO_BYTES_PER_SECOND;
}
