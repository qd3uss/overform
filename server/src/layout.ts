// A list collected from the screen → a tidy table. The model only sorts it into columns, the values are checked by code.
import { models } from "./config.ts";
import { flat } from "./ledger.ts";
import { callJson, type Usage } from "./llm.ts";
import { LAYOUT, LAYOUT_SCHEMA, MAPPING, MAPPING_SCHEMA } from "./prompts.ts";

export interface Laid { rows: { n: number; cells: string[] }[]; skipped: number[] }
const PACK = 20;

// A time, a date and a sum are compared whole: "04:09" out of "04:38 → 05:09" is already an invention.
const digits = (s: string): string[] => (flat(s).match(/\d+(?:[:.,/]\d+)*/g) ?? []).map((x) => x.replace(/,/g, ".").replace(/^0(?=\d)/, ""));

/** A row is good if every number in it comes from the source line and something is filled in at all. */
export function honest(cells: string[], raw: string, width: number): boolean {
  if (cells.length !== width || !cells.some((c) => c.trim())) return false;
  const have = digits(raw), used = cells.flatMap(digits);
  for (const d of used) { const i = have.indexOf(d); if (i < 0) return false; have.splice(i, 1); }
  return true;
}

/** Checked rows in their original order. A lost line is shown as it is, never hidden. */
export function assemble(raw: string[], columns: string[], laid: Laid): string[] | undefined {
  const by = new Map(laid.rows.map((r) => [r.n, r.cells.map((c) => c.replace(/\s*\|\s*/g, ", ").trim())]));
  const skip = new Set(laid.skipped), out: string[] = [];
  let bad = 0;
  raw.forEach((line, i) => {
    const c = by.get(i + 1);
    if (c && honest(c, line, columns.length)) return void out.push(c.join(" | "));
    // Headings and scraps of neighbouring lines may be skipped, but not an entry with numbers of its own.
    const own = digits(line), near = [raw[i - 2], raw[i - 1], raw[i + 1], raw[i + 2]].filter((x) => x !== undefined);
    if (!c && skip.has(i + 1) && (!own.length || (own.length < 2 && !line.includes(" · ")) || near.some((x) => { const h = digits(x); return x.length > line.length && own.every((d) => h.includes(d)); }))) return;
    bad++; out.push(line);
  });
  // If the model laid it out badly, it is more honest to show the list without columns.
  return out.length && bad <= Math.max(1, out.length * 0.1) ? out : undefined;
}

const split = (r: string) => r.split(" · ");
const most = <T extends string | number>(xs: T[]): [T, number] => { const m = new Map<T, number>(); let best = xs[0]!, top = 0; for (const x of xs) { const k = (m.get(x) ?? 0) + 1; m.set(x, k); if (k > top) { top = k; best = x; } } return [best, top]; };
/** The shape of a value without words: "04:38" and "05:09" are the same, "31 min" is different. */
const form = (c: string) => c.replace(/\d+/g, "9").replace(/\p{L}+/gu, "").replace(/\s+/g, "");

/** Lines built the same way: as many parts, and values of the same shape in the same places. Numbers start from one. */
export function regular(raw: string[]): number[] {
  if (raw.length < 6) return [];
  const rows = raw.map(split), [len, n] = most(rows.map((r) => r.length));
  if (len < 2 || n < raw.length * 0.6) return [];
  const same = rows.flatMap((r, i) => (r.length === len ? [i] : []));
  const want = Array.from({ length: len }, (_, k) => { const [f, c] = most(same.map((i) => form(rows[i]![k]!))); return c >= same.length * 0.8 ? f : undefined; });
  const good = same.filter((i) => want.every((f, k) => f === undefined || form(rows[i]![k]!) === f));
  return good.length >= raw.length * 0.5 ? good.map((i) => i + 1) : [];
}

/** Which part of a line goes to which column. Asked once for all lists built the same way. */
export type Mappings = Map<string, Promise<number[] | undefined>>;
function mapping(raw: string[], good: number[], columns: string[], known: Mappings, spend: (u: Usage) => void, signal: AbortSignal) {
  const cells = split(raw[good[0]! - 1]!), key = JSON.stringify([cells.map(form), columns]);
  let m = known.get(key);
  if (!m) {
    const some = [0, 1, Math.floor(good.length / 2), good.length - 1].map((k) => split(raw[good[k]! - 1]!).map((c, i) => `[${i + 1}] ${c}`).join("  "));
    m = callJson<{ parts: number[] }>(models.picker, [{ role: "system", content: MAPPING }, { role: "user", content: `Columns: ${columns.join(" | ")}\n\n${some.join("\n")}` }], MAPPING_SCHEMA, { maxTokens: 300, signal, firstTokenMs: 8_000 })
      .then(({ value, usage }) => { spend(usage); return value.parts.length === columns.length && new Set(value.parts).size === columns.length && value.parts.every((p) => p >= 1 && p <= cells.length) ? value.parts : undefined; })
      .catch((e) => { if (signal.aborted) throw e; return undefined; });
    known.set(key, m);
  }
  return m;
}

export async function layout(raw: string[], columns: string[], spend: (u: Usage) => void, signal: AbortSignal, known: Mappings = new Map()): Promise<string[] | undefined> {
  // An even list is laid out by code, the model only says what is where. It gets the lines that stand out.
  const good = regular(raw), parts = good.length ? await mapping(raw, good, columns, known, spend, signal) : undefined;
  const easy = parts ? good.map((n) => { const c = split(raw[n - 1]!); return { n, cells: parts.map((p) => c[p - 1]!) }; }) : [];
  const done = new Set(easy.map((r) => r.n)), rest = raw.flatMap((r, i) => (done.has(i + 1) ? [] : [`${i + 1}. ${r}`]));
  const packs: Promise<Laid>[] = [];
  for (let i = 0; i < rest.length; i += PACK) {
    const part = rest.slice(i, i + PACK).join("\n");
    packs.push(callJson<Laid>(models.layout, [{ role: "system", content: LAYOUT }, { role: "user", content: `Columns: ${columns.join(" | ")}\n\n${part}` }], LAYOUT_SCHEMA, { maxTokens: 6000, signal, firstTokenMs: 15_000 })
      .then(({ value, usage }) => { spend(usage); return value; }));
  }
  const all = await Promise.all(packs);
  return assemble(raw, columns, { rows: [...easy, ...all.flatMap((a) => a.rows.filter((r) => !done.has(r.n)))], skipped: all.flatMap((a) => a.skipped) });
}
