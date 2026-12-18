import { describe, expect, it } from "vitest";
import { ALLOWED_CLIENT_EVENTS, MAX_CLIENT_MESSAGE, audioSeconds, base64DecodedLength, parseClientEvent } from "../src/events";
import { b64, pcmBase64 } from "./helpers/chain";

describe("client event allowlist", () => {
  it("lets through exactly append, commit and clear", () => {
    expect([...ALLOWED_CLIENT_EVENTS]).toEqual([
      "input_audio_buffer.append",
      "input_audio_buffer.commit",
      "input_audio_buffer.clear",
    ]);
    const audio = pcmBase64(0.1);
    expect(parseClientEvent(JSON.stringify({ type: "input_audio_buffer.append", audio }))).toEqual({
      kind: "append",
      json: JSON.stringify({ type: "input_audio_buffer.append", audio }),
      bytes: 4800,
    });
    expect(parseClientEvent('{"type":"input_audio_buffer.commit"}')).toEqual({
      kind: "commit",
      json: '{"type":"input_audio_buffer.commit"}',
      eventId: null,
    });
    expect(parseClientEvent('{"type":"input_audio_buffer.commit","event_id":"c1"}')).toMatchObject({ kind: "commit", eventId: "c1" });
    expect(parseClientEvent('{"type":"input_audio_buffer.clear"}')).toEqual({ kind: "clear", json: '{"type":"input_audio_buffer.clear"}' });
  });

  it("drops session.update and every other event type", () => {
    for (const type of [
      "session.update",
      "transcription_session.update",
      "response.create",
      "response.cancel",
      "conversation.item.create",
      "conversation.item.delete",
      "output_audio_buffer.clear",
      "input_audio_buffer.append ",
      "INPUT_AUDIO_BUFFER.APPEND",
      "",
    ]) {
      expect(parseClientEvent(JSON.stringify({ type, audio: "AAAA", session: { type: "realtime" } }))).toBeNull();
    }
    const appSessionUpdate =
      '{"type":"session.update","session":{"type":"transcription","audio":{"input":{"format":{"type":"audio/pcm","rate":24000},"transcription":{"model":"gpt-4o-transcribe"}}}}}';
    expect(parseClientEvent(appSessionUpdate)).toBeNull();
  });

  it("drops non-JSON, non-objects, binary frames and oversize messages", () => {
    expect(parseClientEvent("not json")).toBeNull();
    expect(parseClientEvent("[]")).toBeNull();
    expect(parseClientEvent("null")).toBeNull();
    expect(parseClientEvent('"input_audio_buffer.commit"')).toBeNull();
    expect(parseClientEvent(new ArrayBuffer(8))).toBeNull();
    const big = JSON.stringify({ type: "input_audio_buffer.append", audio: "A".repeat(MAX_CLIENT_MESSAGE) });
    expect(parseClientEvent(big)).toBeNull();
  });

  it("drops appends without valid base64 audio", () => {
    for (const audio of [undefined, 42, "", "@@@@", "AA AA", "AAAA====", "==", { a: 1 }]) {
      expect(parseClientEvent(JSON.stringify({ type: "input_audio_buffer.append", audio }))).toBeNull();
    }
  });

  it("rebuilds events so extra fields can't ride along (event_id kept)", () => {
    const ev = parseClientEvent(
      JSON.stringify({ type: "input_audio_buffer.append", audio: "AAAA", event_id: "e1", session: { model: "x" }, item: {} }),
    );
    expect(JSON.parse(ev!.json)).toEqual({ type: "input_audio_buffer.append", audio: "AAAA", event_id: "e1" });
    const c = parseClientEvent(JSON.stringify({ type: "input_audio_buffer.commit", response: { modalities: ["audio"] } }));
    expect(JSON.parse(c!.json)).toEqual({ type: "input_audio_buffer.commit" });
  });
});

describe("metering math", () => {
  it("decoded length matches real base64 decoding, padded or not", () => {
    for (const n of [0, 1, 2, 3, 4, 5, 4800, 4801, 4802, 48_000]) {
      const s = b64(new Uint8Array(n));
      expect(base64DecodedLength(s)).toBe(n);
      expect(base64DecodedLength(s.replace(/=+$/, ""))).toBe(n);
    }
  });

  it("seconds = decoded bytes / 48000 (PCM16 mono 24 kHz)", () => {
    expect(audioSeconds(48_000)).toBe(1);
    expect(audioSeconds(4_800)).toBeCloseTo(0.1, 10);
    const ev = parseClientEvent(JSON.stringify({ type: "input_audio_buffer.append", audio: pcmBase64(2.5) }));
    expect(ev?.kind === "append" && audioSeconds(ev.bytes)).toBe(2.5);
  });
});
