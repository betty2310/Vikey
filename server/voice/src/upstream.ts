// The real upstream: OpenAI's realtime transcription WebSocket, with our key.
import { OPENAI_REALTIME_URL, type Env } from "./config";

export async function connectOpenAI(env: Env): Promise<WebSocket> {
  if (!env.OPENAI_API_KEY) throw new Error("no OpenAI key configured");
  const res = await fetch(OPENAI_REALTIME_URL, {
    headers: { Upgrade: "websocket", Authorization: `Bearer ${env.OPENAI_API_KEY}` },
  });
  const ws = res.webSocket;
  if (!ws) {
    await res.body?.cancel();
    throw new Error(`HTTP ${res.status}`);
  }
  ws.accept();
  return ws;
}
