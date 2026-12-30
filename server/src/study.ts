// Reading a list from pictures: pages are worked through in packs while the phone is still scrolling.
import { models } from "./config.ts";
import { norm } from "./ledger.ts";
import { callWithFallback, type Part, type Usage } from "./llm.ts";
import { VIEWER } from "./prompts.ts";

interface Seen { entries: string[]; found: number[]; /** After how many entries the list itself ended and the pictures went on with something else: recommendations, ads. */ over?: number }
export type Look = (content: Part[], signal: AbortSignal) => Promise<{ value: Seen; usage: Usage }>;

// When looking for the first match, it matters more to learn about it early.
const PACK = 4, QUICK = 2;
// The model puts the mark at the entry itself and after its description: it counts numbers badly, and a mark before the description is guessing.
const look: Look = async (content, signal) => {
  const { text, usage } = await callWithFallback(models.viewer, [{ role: "system", content: VIEWER }, { role: "user", content }], { maxTokens: 5000, signal, firstTokenMs: 20_000 });
  return { value: readSeen(text), usage };
};

/** "entry => yes", "entry => no", "OTHER". Line by line is shorter than JSON and does not break on quotes in names. */
export function readSeen(text: string): Seen {
  const entries: string[] = [], found: number[] = [];
  let over: number | undefined;
  for (const raw of text.split("\n")) {
    const l = raw.trim().replace(/^(?:[-+*•]\s+)+/, "");
    if (/^OTHER\b/.test(l)) { over ??= entries.length; continue; }
    const m = /^(.+?)\s*=>\s*(yes|no)\b/i.exec(l);
    // An entry without a mark is still an entry: only the answer to the question is lost, not a row of the list.
    if (m || l.includes(" | ")) { entries.push(m ? m[1]! : l); if (m && /yes/i.test(m[2]!)) found.push(entries.length); }
  }
  return { entries, found, ...(over !== undefined ? { over } : {}) };
}
/** Only what comes before the end of the list. */
const until = (s: Seen): Seen => ({ entries: s.entries.slice(0, s.over), found: s.found.filter((i) => i <= s.over!) });

export class Study {
  private pages: { img: string; rows: string[] }[] = [];
  private packs: Promise<Seen>[] = [];
  private ctl = new AbortController();
  private taken = 0;
  private settled: (Seen | undefined)[] = [];
  private told = false;
  /** Pages that could not be photographed. */
  blind = 0;
  private o: { /** A second look at what was marked: which of these entries really fit. */ verify?: (entries: string[], signal: AbortSignal) => Promise<number[]>; task?: string; query: string; up: boolean; first: boolean; enough: () => void; spend: (u: Usage) => void; look?: Look };

  constructor(o: Study["o"]) { this.o = o; }

  stop() { this.ctl.abort(new Error("stop")); }

  add(i: number, img: string, rows: string[]) {
    this.pages[i] = { img, rows };
    if (!img) this.blind++;
    if (this.pages.length - this.taken >= (this.o.first ? QUICK : PACK)) this.pack();
  }

  private pack() {
    // Neighbouring packs share one page: an entry cut by the edge is whole in one of them.
    const part = this.pages.slice(Math.max(0, this.taken - 1)).filter(Boolean);
    this.taken = this.pages.length;
    if (this.o.up) part.reverse();
    const k = this.packs.length;
    const text = [...new Set(part.flatMap((p) => p.rows))].join("\n").slice(0, 5000);
    const content: Part[] = [
      { type: "text", text: `${this.o.task && this.o.task !== this.o.query ? `TASK: ${this.o.task}\n` : ""}QUESTION: ${this.o.query}\n\nText that the phone could read in this part, for exact dates and prices:\n${text}` },
      ...part.filter((p) => p.img).map((p): Part => ({ type: "image_url", image_url: { url: `data:image/${p.img.startsWith("/9j") ? "jpeg" : "webp"};base64,${p.img}` } })),
    ];
    const p = (this.o.look ?? look)(content, this.ctl.signal).then(async ({ value, usage }) => {
      this.o.spend(usage);
      if (!value.found.length || !this.o.verify) return value;
      // A sharp-eyed model sees the wanted thing even where it is not. Stopping the reading by mistake is worse than half a second of checking.
      const real = await this.o.verify(value.found.map((i) => value.entries[i - 1]!), this.ctl.signal).catch(() => undefined);
      return real ? { ...value, found: value.found.filter((_, k) => real.includes(k + 1)) } : value;
    });
    this.packs.push(p);
    p.then((v) => { this.settled[k] = v; this.check(); }, () => {});
  }

  /** The list ended before the screen stopped scrolling. */
  over = false;

  /** An ad in the middle of a list looks like its end. Believed only if the next pictures add nothing to the list either. */
  private ended(all: (Seen | undefined)[], k: number): boolean {
    const s = all[k], next = all[k + 1];
    if (!s || s.over === undefined || this.o.up) return false;
    if (!next) return this.complete && k === all.length - 1;
    return next.over !== undefined && until(next).entries.every((e) => s.entries.some((x) => same(x, e)));
  }
  private complete = false;

  /** The first match counts only if everything before it has been looked at. */
  private check() {
    if (this.told) return;
    for (let k = 0; k < this.packs.length; k++) {
      const s = this.settled[k];
      if (!s) return;
      // What stands after the end of the list may be an ad: not a reason to stop.
      if (this.o.first && (s.over === undefined ? s : until(s)).found.length) { this.told = true; this.o.enough(); return; }
      if (this.ended(this.settled, k)) { this.told = this.over = true; this.o.enough(); return; }
    }
  }

  /** All entries in list order and the numbers of the fitting ones, starting from one. */
  async done(): Promise<Seen> {
    if (this.pages.length > this.taken && !this.told) this.pack();
    // One failed pack must not lose the whole list: it counts as not looked at.
    let all = (await Promise.allSettled(this.packs)).map((r): Seen => { if (r.status === "fulfilled") return r.value; this.blind += PACK; return { entries: [], found: [] }; });
    this.complete = true;
    const last = all.findIndex((_, k) => this.ended(all, k));
    if (last >= 0) { this.over = true; all = all.slice(0, last + 1); all[last] = until(all[last]!); }
    if (this.o.up) all.reverse();
    return join(all);
  }
}

const words = (s: string) => new Set(norm(s).split(/[^\p{L}\p{N}]+/u).filter((w) => w.length > 1));
/** The same entry described twice: most of the words match. */
export function same(a: string, b: string): boolean {
  if (norm(a) === norm(b)) return true;
  const [ha = "", ...ta] = a.split("|"), [hb = "", ...tb] = b.split("|");
  if (norm(ha) !== norm(hb)) return false;
  // Neighbouring orders have the same date and status, an entry is recognised by the product itself.
  const x = words(ta.join(" ")), y = words(tb.join(" ")), small = Math.min(x.size, y.size);
  return small > 0 && [...x].filter((w) => y.has(w)).length / small >= 0.7;
}

export function join(parts: Seen[]): Seen {
  const entries: string[] = [], hit = new Set<number>();
  for (const p of parts) {
    const base = Math.max(0, entries.length - 8);
    let from = base;
    p.entries.forEach((e, i) => {
      let at = entries.findIndex((x, j) => j >= from && same(x, e));
      if (at >= 0) { if (e.length > entries[at]!.length) entries[at] = e; from = at + 1; }
      else { at = entries.push(e) - 1; from = entries.length; }
      if (p.found.includes(i + 1)) hit.add(at);
    });
  }
  return { entries, found: [...hit].sort((a, b) => a - b).map((i) => i + 1) };
}
