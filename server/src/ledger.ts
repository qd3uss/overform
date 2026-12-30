// The task journal: everything that must be remembered lives here and not in the conversation with the model.
import type { GoalState, Plan } from "./prompts.ts";

export interface Goal { text: string; state: GoalState }
export interface Fact { n: number; text: string; /** Numbers in the fact that were not on the screen. */ unsure?: string[]; quote: string; from: "text" | "list" | "picture"; app: string; screen: string; step: number; goal?: number }
export interface Dataset { n: number; /** Which goal it was read for, starting from one. */ goal?: number; query?: string;
  /** What the screen said around the list when it was read. */
  head?: string; app: string; screen: string; rows: string[]; top: boolean; end: boolean; step: number;
  /** Read from pictures: that is slow, and there is no point in repeating it. raw: the raw text of the rows, by which the list is recognised. */
  pictures?: boolean; raw?: string[]; /** The number of the command that read it. */ by?: number;
  /** What was already searched for in the list and what was found: it survives a cleared window. */
  notes: string[];
  /** Numbers of the rows the answers relied on: the judge must see them. */
  marks?: number[] }

export interface Ledger {
  request: string;
  /** The user's corrections and answers word for word, in order. */
  said: string[];
  /** Only the user's own words, without the text of the questions. */
  words?: string[];
  title: string;
  kind: "simple" | "long";
  mode: "look" | "change";
  doneWhen: string[];
  goals: Goal[];
  apps: string[];
  /** One thing is needed, the last or the nearest: a list with pictures need not be read to the end. */
  one?: boolean;
  advice: string;
  /** The guide's advice about the current place. A few steps later it is about another screen. */
  hint?: { text: string; step: number };
  facts: Fact[];
  data: Dataset[];
  deadEnds: string[];
  /** Irreversible things: first "about to", then the outcome. */
  changes: { text: string; state: "going" | "pressed" | "missed" | "unknown" | "refused"; step: number }[];
  startedAt: string;
}

export function openLedger(request: string, plan: Plan, startedAt: string): Ledger {
  // A long task is one with several goals. A single goal is the request itself, no need to repeat it as a list.
  const kind = plan.kind ?? (plan.goals.length > 1 ? "long" : "simple");
  return {
    request, said: [], title: plan.title, kind: plan.goals.length > 1 ? "long" : kind, mode: plan.mode, doneWhen: plan.done_when,
    goals: (kind === "simple" && plan.goals.length < 2 ? [] : plan.goals).map((text, i) => ({ text, state: i ? "todo" : "active" })),
    apps: plan.apps, ...(plan.one ? { one: true } : {}), advice: plan.advice, facts: [], data: [], deadEnds: [], changes: [], startedAt,
  };
}

export const activeGoal = (l: Ledger) => l.goals.findIndex((g) => g.state === "active");

/** Mark a goal and move on to the next one not done. */
export function closeGoal(l: Ledger, i: number, state: "done" | "failed"): boolean {
  const g = l.goals[i];
  if (!g || g.state === "done") return false;
  g.state = state;
  if (activeGoal(l) < 0) { const next = l.goals.find((x) => x.state === "todo"); if (next) next.state = "active"; }
  return true;
}

/** The guide rewrote the goals: what was saved for a goal goes with it. Returns the new number of an old goal. */
export function moveGoals(l: Ledger, next: Goal[]): (n: number) => number | undefined {
  const was = l.goals, find = (goals: Goal[], text: string) => goals.findIndex((g) => norm(g.text) === norm(text));
  const to = was.map((g, i) => {
    const k = find(next, g.text);
    if (k >= 0) return k + 1;
    // Reworded in its own place: it is still the same goal.
    return was.length === next.length && find(was, next[i]!.text) < 0 ? i + 1 : undefined;
  });
  const go = (n: number) => to[n - 1];
  for (const x of [...l.facts, ...l.data]) if (x.goal) { const n = go(x.goal); if (n) x.goal = n; else delete x.goal; }
  l.goals = next;
  return go;
}

const MARK: Record<GoalState, string> = { done: "[x]", active: "[>]", todo: "[ ]", failed: "[-]" };
const STATE = { going: "about to do, result unknown", pressed: "approved and pressed ONCE; whether it worked is known only from the screen, never press it again", missed: "NOT pressed, the button was not there; if still needed, ask again with commit", unknown: "maybe pressed, the connection broke: check the screen, do not repeat", refused: "user refused" };

export function describeData(d: Dataset): string {
  const cut = (s?: string) => JSON.stringify((s ?? "").slice(0, 90));
  return `D${d.n}${d.goal ? ` for goal ${d.goal}` : ""}${d.query ? ` (${d.query.slice(0, 80)})` : ""}, ${d.app}, ${d.screen || "list"}: ${d.rows.length} rows, first ${cut(d.rows[0])}, last ${cut(d.rows.at(-1))}. ${d.top ? "start reached" : "start NOT reached"}, ${d.end ? "end reached" : "end NOT reached"}${d.head ? `. Around the list the screen showed: ${d.head.slice(0, 220)}` : ""}${d.notes.map((n) => `\n   ${n}`).join("")}`;
}

/** The task and the journal for the model. The text changes only at a checkpoint, otherwise the cache is lost. */
export function renderTask(l: Ledger): string {
  const out = [`TASK (user's own words)\n${l.request}`];
  if (l.said.length) out.push(`LATER THE USER SAID\n${l.said.map((s) => `- ${s}`).join("\n")}`);
  out.push(`STARTED ${l.startedAt}\nMODE ${l.mode === "look" ? "look only: nothing may be sent, created, bought or deleted" : "changes that the task asks for are allowed; irreversible ones only through commit"}`);
  if (l.doneWhen.length) out.push(`DONE WHEN\n${l.doneWhen.map((s) => `- ${s}`).join("\n")}`);
  if (l.apps.length) out.push(`APPS TO USE ${l.apps.join(", ")}`);
  return out.join("\n\n");
}

export function renderJournal(l: Ledger): string {
  const out: string[] = [];
  if (l.goals.length) out.push(`GOALS\n${l.goals.map((g, i) => `${MARK[g.state]} ${i + 1} ${g.text}${l.data.filter((d) => d.goal === i + 1).map((d) => `, D${d.n}`).join("")}`).join("\n")}`);
  if (l.facts.length) out.push(`FACTS\n${l.facts.map((f) => `F${f.n} ${f.text} << ${f.from === "picture" ? "read from picture" : JSON.stringify(f.quote)}${f.unsure?.length ? `, NOT SEEN on the screen: ${f.unsure.join(", ")}` : ""} (${f.app}${f.screen ? ", " + f.screen : ""})`).join("\n")}`);
  if (l.data.length) out.push(`LISTS ALREADY READ\n${l.data.map(describeData).join("\n")}`);
  if (l.deadEnds.length) out.push(`DID NOT WORK\n${l.deadEnds.map((s) => `- ${s}`).join("\n")}`);
  if (l.changes.length) out.push(`IRREVERSIBLE ACTIONS\n${l.changes.map((c, i) => `A${i + 1} ${c.text}: ${STATE[c.state]}`).join("\n")}`);
  if (l.advice) out.push(`KEEP IN MIND ${l.advice}`);
  if (l.hint) out.push(`ADVICE FOR NOW ${l.hint.text}`);
  return out.join("\n\n");
}

/** A number is the same however it is grouped: "4 316 235", "4.316.235", "4,316,235". */
export const flat = (s: string) => norm(s).replace(/(?<=\d)[ .,](?=\d{3}(?!\d))/g, "");

/** Comparing text with the screen: case, spaces and the kind of quotes do not matter. */
export const norm = (s: string) => s.toLowerCase().replace(/ё/g, "е").replace(/[\u00a0\u2009\u202f\s]+/g, " ").replace(/[«»“”„"'`]/g, "").replace(/[–—−]/g, "-").trim();
