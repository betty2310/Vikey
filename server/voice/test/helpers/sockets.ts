// WebSocket helpers for tests running in workerd.

export interface Peer {
  ws: WebSocket;
  messages: string[];
  closed: { code: number; reason: string } | null;
  json(): Array<Record<string, any>>;
  types(): string[];
}

/** Accepts `ws` and records everything it receives. */
export function peer(ws: WebSocket): Peer {
  const p: Peer = {
    ws,
    messages: [],
    closed: null,
    json: () => p.messages.map((m) => JSON.parse(m)),
    types: () => p.json().map((m) => m.type),
  };
  ws.accept();
  ws.addEventListener("message", (e) => {
    p.messages.push(typeof e.data === "string" ? e.data : "<binary>");
  });
  ws.addEventListener("close", (e) => {
    p.closed = { code: e.code, reason: e.reason };
    try {
      ws.close(1000);
    } catch {}
  });
  return p;
}

/** A WebSocketPair: `relaySide` goes to the code under test (accepted), `test` is ours. */
export function pair(): { relaySide: WebSocket; test: Peer } {
  const [a, b] = Object.values(new WebSocketPair());
  b.accept();
  return { relaySide: b, test: peer(a) };
}

export const tick = (ms = 2) => new Promise((r) => setTimeout(r, ms));

export async function waitFor(cond: () => boolean, what = "condition", tries = 500): Promise<void> {
  for (let i = 0; i < tries; i++) {
    if (cond()) return;
    await tick();
  }
  throw new Error(`timed out waiting for ${what}`);
}
