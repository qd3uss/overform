import { createHash, timingSafeEqual } from "node:crypto";
import { readFileSync } from "node:fs";
import { createServer } from "node:https";
import { WebSocketServer } from "ws";
import type { Down, Up } from "./protocol.ts";
import { Session } from "./session.ts";
import { Store } from "./store.ts";

const env = process.env;
const dir = env.DATA ?? "./data";
const port = Number(env.PORT ?? 29443);
const sha = (s: string) => createHash("sha256").update(s).digest();
const token = sha(env.DEVICE_TOKEN ?? (() => { throw new Error("DEVICE_TOKEN is not set"); })());

const store = new Store(dir);
const session = new Session(store);
const http = createServer({ cert: readFileSync(env.CERT ?? `${dir}/cert.pem`), key: readFileSync(env.KEY ?? `${dir}/key.pem`), minVersion: "TLSv1.3" }, (_q, r) => { r.writeHead(404).end(); });
const wss = new WebSocketServer({ server: http, maxPayload: 8 << 20, perMessageDeflate: { threshold: 2048 } });

wss.on("connection", (ws, req) => {
  // Without the device key a connection lives five seconds and gets nothing.
  let ok = false, alive = true;
  const out = (m: Down) => { if (ws.readyState === ws.OPEN) ws.send(JSON.stringify(m)); };
  const guard = setTimeout(() => ws.close(4001), 5000);
  const beat = setInterval(() => { if (!alive) return ws.terminate(); alive = false; ws.ping(); }, 20_000);
  req.socket.setNoDelay(true);
  ws.on("pong", () => { alive = true; });
  ws.on("message", (data, binary) => {
    alive = true;
    if (binary) { if (ok && session.owns(out)) session.audio(data as Buffer); return; }
    let m: Up;
    try { m = JSON.parse(String(data)); } catch { return; }
    if (!ok) {
      if (m?.t !== "hello" || typeof m.token !== "string" || !timingSafeEqual(sha(m.token), token)) { out({ t: "denied" }); return ws.close(4003); }
      ok = true; clearTimeout(guard);
      return session.attach(out, m);
    }
    if (!m || typeof m !== "object" || !session.owns(out)) return;
    session.on(m).catch((e) => console.error("message", m.t, (e as Error).stack));
  });
  ws.on("close", () => { clearTimeout(guard); clearInterval(beat); session.detach(out); });
  ws.on("error", () => {});
});

setInterval(() => store.sweep(), 6 * 3600_000).unref();
process.on("unhandledRejection", (e) => console.error("unhandled", e));
http.listen(port, () => console.log(`Overform is listening on ${port}`));
