// Disk: append only. The detailed trace piles up in memory and is written in one piece at the end of the task.
import { appendFileSync, existsSync, mkdirSync, readdirSync, readFileSync, renameSync, rmSync, statSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import type { Dataset, Ledger } from "./ledger.ts";
import type { Waiting } from "./task.ts";
import type { Outcome } from "./protocol.ts";

export interface Saved { led: Ledger; n: number; steps: number; cost: number; outcome?: Outcome; waiting?: Waiting; options?: string[]; lang?: string; wrapUp?: boolean }

export class Store {
  readonly dir: string;
  private traces = new Map<string, string[]>();
  constructor(dir: string) { this.dir = dir; mkdirSync(join(dir, "tasks"), { recursive: true }); mkdirSync(join(dir, "traces"), { recursive: true }); this.sweep(); }

  /** The first record after a start begins on a new line: the previous one may have been cut off and would spoil its neighbour. */
  private begun = new Set<string>();
  save(id: string, event: object) {
    const f = this.file(id), gap = !this.begun.has(id) && existsSync(f) ? "\n" : "";
    this.begun.add(id);
    appendFileSync(f, gap + JSON.stringify({ at: Date.now(), ...event }) + "\n");
  }

  load(id: string): Saved | undefined {
    if (!existsSync(this.file(id))) return;
    let out: Saved | undefined;
    const lists: Dataset[] = [];
    for (const l of readFileSync(this.file(id), "utf8").split("\n")) {
      if (!l) continue;
      try { const e = JSON.parse(l); if (!e.led) continue;
        for (const d of e.data ?? []) lists[d.n - 1] = d;
        out = { led: e.led, n: e.n ?? 0, steps: e.steps ?? 0, cost: e.cost ?? 0, ...(e.outcome ? { outcome: e.outcome } : {}), ...(e.waiting ? { waiting: e.waiting, options: e.options } : {}), ...(typeof e.lang === "string" ? { lang: e.lang } : {}), ...(e.wrapUp ? { wrapUp: true } : {}) }; } catch { /* the last line was cut off */ }
    }
    if (out) out.led.data = lists;
    return out;
  }

  trace(id: string, event: object) {
    const t = this.traces.get(id) ?? [];
    t.push(JSON.stringify({ at: Date.now(), ...event }));
    if (t.length > 4000) t.splice(0, 1000);
    this.traces.set(id, t);
  }
  flush(id: string) {
    const t = this.traces.get(id);
    if (t?.length) appendFileSync(join(this.dir, "traces", `${id}.jsonl`), t.join("\n") + "\n");
    this.traces.delete(id);
  }

  prefs(): string[] { try { return JSON.parse(readFileSync(join(this.dir, "prefs.json"), "utf8")); } catch { return []; } }
  remember(lines: string[]) {
    const old = this.prefs(), next = [...new Set([...old, ...lines.map((l) => l.trim()).filter(Boolean)])].slice(-40);
    if (next.length === old.length && next.every((x, i) => x === old[i])) return;
    this.write(next);
  }
  forget(line: string) { this.write(this.prefs().filter((x) => x !== line)); }
  private write(next: string[]) {
    const f = join(this.dir, "prefs.json");
    writeFileSync(f + ".new", JSON.stringify(next, null, 1)); renameSync(f + ".new", f);
  }

  /** Older than 14 days or beyond 300 MB: the oldest goes first. */
  sweep() {
    const all = ["tasks", "traces"].flatMap((d) => readdirSync(join(this.dir, d)).map((f) => { const p = join(this.dir, d, f), s = statSync(p); return { p, at: s.mtimeMs, size: s.size }; })).sort((a, b) => b.at - a.at);
    let sum = 0;
    for (const f of all) { sum += f.size; if (Date.now() - f.at > 14 * 864e5 || sum > 300e6) rmSync(f.p, { force: true }); }
  }

  private file(id: string) { if (!/^[\w-]{4,64}$/.test(id)) throw new Error("bad id"); return join(this.dir, "tasks", `${id}.jsonl`); }
}
