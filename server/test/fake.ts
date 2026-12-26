// A fake model: answers by a script with the same stream as the real one.
import { createServer, type Server } from "node:http";
import type { AddressInfo } from "node:net";

export interface Asked { model: string; messages: any[]; json: boolean; system: string }
type Reply = string | { text: string; delayMs?: number; chunkMs?: number; status?: number; drop?: true; cut?: true };
export const asked: Asked[] = [];
let script: (a: Asked) => Reply = () => "> ok";
let speech: () => string = () => "";
/** Small checks along the way: everything adds up unless the script says otherwise. */
let aside: { gap: () => string; enough: () => boolean; verify: (rows: number) => number[] };
export const asides = (o: Partial<typeof aside> = {}) => { aside = { gap: () => "", enough: () => false, verify: (n) => Array.from({ length: n }, (_, i) => i + 1), ...o }; };
export const answer = (f: (a: Asked) => Reply, o?: Partial<typeof aside>) => { script = f; asides(o); asked.length = 0; };
export const say = (f: () => string) => { speech = f; };

export async function startModel(): Promise<Server> {
  const srv = createServer((q, r) => {
    let body = "";
    q.on("data", (c) => (body += c));
    q.on("end", async () => {
      if (q.url!.endsWith("/audio/transcriptions")) { r.setHeader("content-type", "application/json"); return r.end(JSON.stringify({ text: speech(), usage: { cost: 0.0001 } })); }
      if (!body) return r.end("{}");
      const b = JSON.parse(body), sys = b.messages[0].content;
      const a: Asked = { model: b.model, messages: b.messages, json: !!b.response_format, system: typeof sys === "string" ? sys : sys[0].text };
      // The "is it answered already" check runs on the side and may come at any moment: it does not change the order of the other questions.
      if (who(a) !== "enough") asked.push(a);
      const small = who(a) === "enough" ? JSON.stringify({ why: "saved", enough: aside.enough() }) : who(a) === "gap" ? JSON.stringify({ missing: aside.gap() }) : who(a) === "verify" ? JSON.stringify({ rows: aside.verify((a.messages[1].content.match(/^\d+\. /gm) ?? []).length), note: "" }) : undefined;
      const x = small ?? script(a), rep = typeof x === "string" ? { text: x } : x;
      if (rep.status) { r.statusCode = rep.status; return r.end("nope"); }
      r.setHeader("content-type", "text/event-stream");
      if (rep.delayMs) await new Promise((d) => setTimeout(d, rep.delayMs));
      for (const piece of rep.text.match(/[\s\S]{1,12}/g) ?? []) {
        if (r.destroyed) return;
        r.write(`data: ${JSON.stringify({ provider: "fake", choices: [{ delta: { content: piece } }] })}\n\n`);
        if (rep.chunkMs) await new Promise((d) => setTimeout(d, rep.chunkMs));
      }
      if (rep.drop) return void setTimeout(() => r.destroy(), 30);
      if (rep.cut) r.write(`data: ${JSON.stringify({ choices: [{ delta: {}, finish_reason: "length" }] })}\n\n`);
      r.end(`data: ${JSON.stringify({ choices: [], usage: { prompt_tokens: 100, completion_tokens: 10, cost: 0.001, prompt_tokens_details: { cached_tokens: 50 } } })}\n\ndata: [DONE]\n\n`);
    });
  });
  await new Promise<void>((d) => srv.listen(0, "127.0.0.1", d));
  process.env.LLM_BASE = `http://127.0.0.1:${(srv.address() as AddressInfo).port}`;
  process.env.OVERFORM_KEY = "test";
  process.env.PATIENCE = "5";
  return srv;
}

export const who = (a: Asked) => /^You operate/.test(a.system) ? "driver" : /^You plan/.test(a.system) ? "planner" : /^You supervise/.test(a.system) ? "guide" : /^You check/.test(a.system) ? "judge" : /^You turn/.test(a.system) ? "viewer" : /^An agent looks/.test(a.system) ? "enough" : /^An agent collects/.test(a.system) ? "gap" : /^You search/.test(a.system) && /Rows, each with several goods/.test(String(a.messages[1]?.content)) ? "verify" : "picker";
export const tick = (ms = 30) => new Promise((r) => setTimeout(r, ms));
export async function until(f: () => unknown, ms = 3000) { const t = Date.now(); while (!f()) { if (Date.now() - t > ms) throw new Error("timed out waiting for: " + f); await tick(5); } }
