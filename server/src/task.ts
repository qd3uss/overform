// One task from request to result. Reacts to the phone's messages and waits for nothing by itself.
import { parseLine, show, type Line } from "./actions.ts";
import { limits, models } from "./config.ts";
import { activeGoal, closeGoal, flat, moveGoals, norm, openLedger, renderJournal, renderTask, type Dataset, type Ledger } from "./ledger.ts";
import { layout, type Mappings } from "./layout.ts";
import { Study } from "./study.ts";
import { callJson, callWithFallback, type Msg, type Part, type Usage } from "./llm.ts";
import { DRIVER, GUIDE, GUIDE_SCHEMA, JUDGE, JUDGE_SCHEMA, ENOUGH, ENOUGH_SCHEMA, GAP, GAP_SCHEMA, PICKER, PICK_SCHEMA, type Guide, type Plan, type Verdict, NATIVE, NATIVE_SCHEMA } from "./prompts.ts";
import type { Act, AppInfo, Down, Outcome, Result, Screen, Table, Target } from "./protocol.ts";
import { danger, near } from "./safety.ts";
import { nonLatin, sayIn, type Say } from "./say.ts";

export interface Host {
  send(m: Down): void;
  /** Append a line to the task file. Called only at checkpoints. */
  save(event: object): void;
  trace(event: object): void;
  remember(lines: string[]): void;
}

interface Turn { a: string; r: string }
interface Sent { act: Act; label: string; /** The place "@x,y" when the label is not the only one on the screen. */ spot?: string; hash: string; query?: string; change?: number; study?: Study; /** The goal the list is read for, and whether to close it once the list is read. */ goal?: number; closes?: boolean }
export type Waiting =
  | { kind: "question"; ask: string; text: string; wrap?: string }
  | { kind: "confirm"; ask: string; act: Act; label: string; text: string; /** Where the press goes and what will be sent: the card must show this after a restart too. */ app?: string; body?: string }
  | { kind: "hand"; ask: string; text: string };

export type State = "planning" | "running" | "waiting" | "paused" | "over";

const clip = (s: string, n: number, end = "…") => (s.length > n ? s.slice(0, n - 1) + end : s);

export class Task {
  readonly id: string;
  led!: Ledger;
  state: State = "planning";
  epoch = 0;
  outcome?: Outcome;
  steps = 0;
  cost = 0;
  usage: Usage[] = [];

  private host: Host;
  private apps: AppInfo[];
  private n = 0;
  private turns: Turn[] = [];
  /** The journal as it was at the checkpoint: it changes only together with the window. */
  private brief = "";
  private window = "";
  private sent = new Map<number, Sent>();
  private waiting?: Waiting;
  private screen?: Screen;
  private crops: { label: string; img: string }[] = [];
  private ctl?: AbortController;
  private activeMs = 0;
  private runningSince = 0;

  private seen = new Set<string>();
  /** The last screens without pictures: a quote from the screen before last is just as real. */
  private views: Screen[] = [];
  private repeats = new Map<string, number>();
  private read?: { complete: boolean; n: number; of: string };
  private listKey(a: Act, s: Screen) { return `${s.pkg}|${s.title}|${"at" in a && a.at && "id" in a.at ? a.at.id : ""}|${"pictures" in a && a.pictures ? "p" : ""}`; }
  private idle = 0;
  /** Presses in a row that the app did not answer. */
  private deafs = 0;
  private gain = 0;
  private gainAt = 0;
  /** Successful typing is progress too: a long job made of similar steps must not look like marking time. */
  private typed = new Set<string>();
  private typing = new Map<number, string>();
  private gainAtGuide = 0;
  /** Up to which step the driver thinks before answering. */
  private carefulTill = 0;
  private badRow = 0;
  private lastGuide = -99;
  private rescues = 0;
  private rejections = 0;
  /** What the judge has already demanded: the second time it looks only at this. */
  private demanded: string[] = [];
  private reworkTill = 0;
  private softTold = false;
  private leftTold = "";
  private summed = false;
  private guideReason = "";
  /** The guide is called by the user's correction: only that changes requirements and permissions. */
  private byUser = false;

  /** The language of the phone and the server's own texts in it. */
  private lang: string;
  private say: Say;

  constructor(id: string, host: Host, apps: AppInfo[], lang = "") { this.id = id; this.host = host; this.apps = apps; this.lang = lang; this.say = sayIn(lang); }

  // ——— Life of the task ———

  begin(request: string, plan: Plan, now: string) {
    this.led = openLedger(request, plan, now);
    this.run();
    this.compact(0);
    this.live();
    this.host.save({ e: "start", ...this.snap() });
  }

  static restore(id: string, host: Host, apps: AppInfo[], saved: { led: Ledger; n: number; steps: number; cost: number; waiting?: Waiting; options?: string[]; lang?: string; wrapUp?: boolean }): Task {
    const t = new Task(id, host, apps, saved.lang);
    t.led = saved.led; t.n = saved.n + 1000; t.steps = saved.steps; t.cost = saved.cost;
    for (const c of t.led.changes) if (c.state === "going") c.state = "unknown";
    t.state = saved.waiting ? "waiting" : "paused";
    if (saved.waiting) { t.waiting = saved.waiting; t.options = saved.options ?? []; }
    t.wrapUp = !!saved.wrapUp;
    t.compact(0);
    return t;
  }

  private run() { this.state = "running"; this.runningSince ||= Date.now(); }
  private rest(state: State) {
    this.state = state;
    if (this.runningSince) { this.activeMs += Date.now() - this.runningSince; this.runningSince = 0; }
  }
  get ms() { return this.activeMs + (this.runningSince ? Date.now() - this.runningSince : 0); }

  live(note?: string) {
    const i = activeGoal(this.led), g = this.led.goals;
    this.host.send({ t: "live", id: this.id, title: this.led.title, ...(note ? { goal: note } : g[i] ? { goal: g[i].text } : {}), ...(g.length > 1 && i >= 0 ? { at: i + 1, of: g.length } : {}) });
  }

  refuse(why: string) { this.finish({ status: "failed", headline: why, details: [], tables: [], changes: [], proof: "" }); }
  firstQuestion(text: string, options: string[]) { this.ask({ kind: "question", ask: this.key(), text }, options); }

  pause(epoch: number) {
    this.epoch = epoch;
    this.ctl?.abort(new Error("pause"));
    if (this.state === "running" || this.state === "planning") this.rest("paused");
    this.settleUnknown();
    this.checkpoint();
  }

  /** Go on after a stop. The user's words are recorded in any state: the pause may not have reached us. */
  resume(epoch: number, say?: string, did?: string[]) {
    this.ctl?.abort(new Error("resume"));
    this.settleUnknown();
    this.epoch = epoch;
    const what = (did ?? []).map((x) => clip(String(x), 80)).slice(0, 10).join(", ");
    if (this.waiting && !say && !what) { this.rest("waiting"); return this.sendAsk(); }
    // The question came while the user was helping, and the screen it was about is gone: let the driver look afresh.
    if (this.waiting && !say) this.addNote(`The user has not seen your question "${clip(this.waiting.text, 200)}". Ask it again only if it is still needed on the new screen.`);
    delete this.waiting;
    if (say) {
      this.told(`The user stopped the agent and said: ${say}`, say);
      // A new wish gets its own time: the haste and the demands belonged to the old one.
      this.wrapUp = false; this.rejections = 0; this.demanded = []; this.reworkTill = 0; this.rescues = 0; this.summed = false;
    }
    this.guideReason = say ? "the user corrected the task" : ""; this.byUser = !!say; delete this.read;
    this.run();
    // After help the job goes on from the same place: no need to rewrite the memory and lose the cache.
    const helped = !say && did;
    if (!helped) this.compact(3);
    this.live();
    if (helped) {
      this.deafs = 0; this.idle = 0; this.repeats.clear();
      this.carefulTill = Math.max(this.carefulTill, this.steps + 1);
      this.addNote(`THE USER HELPED BY HAND just now${what ? ` and did this: ${what}` : ""}. This is the user's own will: do not undo it and do not repeat it. See on the new screen what it changed and go on with the task from here.`);
    } else if (what) this.addNote(`Before saying it the user did this by hand: ${what}. Do not undo it.`);
    else if (!say) this.addNote("The user paused the agent and may have changed the screen by hand. Look at it afresh.");
    this.checkpoint();
    this.host.send({ t: "look", id: this.id, epoch });
  }

  /** An addition after the result: the same task, its memory is in place. */
  more(epoch: number, text: string) {
    this.epoch = epoch;
    delete this.outcome;
    this.told(`After the result the user added: ${text}`, text);
    this.guideReason = "the user added to the finished task"; this.byUser = true; this.summed = false; delete this.read;
    this.unsated = false; delete this.sated;
    this.rejections = 0; this.demanded = []; this.reworkTill = 0; this.softTold = false; this.rescues = 0;
    this.from = { steps: this.steps, ms: this.ms, cost: this.cost };
    this.run();
    this.compact(3);
    this.live();
    this.checkpoint();
    this.host.send({ t: "look", id: this.id, epoch });
  }

  cancel() {
    // There was a result already, the phone just did not wait for it.
    if (this.outcome) return void this.host.send({ t: "over", id: this.id, outcome: this.outcome });
    this.ctl?.abort(new Error("cancel"));
    this.settleUnknown();
    const l = this.led;
    this.finish({
      status: "stopped", headline: this.say.stopped, proof: "",
      // The user stopped it: show what makes sense to them, not the working notes.
      tables: l.data.filter((d) => d.top && !d.pictures && d.rows.length > 1).slice(-8).map((d) => ({ title: (d.goal && l.goals[d.goal - 1]?.text) || d.screen || d.app, ...(d.top && d.end ? {} : { note: this.say.partRead }), rows: d.rows })),
      // The driver sometimes writes facts in English. That shows only next to a request in another script: with a Latin one they cannot be told apart, so all are kept.
      details: l.facts.map((f) => f.text).filter((t) => !nonLatin(l.request) || nonLatin(t)), changes: l.changes.filter((c) => c.state === "pressed" || c.state === "unknown").map((c) => this.say.pressed(c.text)),
    });
  }

  answer(epoch: number, ask: string, text: string) {
    const w = this.waiting;
    // An answer to a question that is gone: do not guess, show what is really going on.
    if (!w || w.ask !== ask) { if (epoch > this.epoch) this.reattach(epoch); return; }
    this.epoch = epoch;
    delete this.waiting; delete this.read;
    this.run();
    this.live();
    if (w.kind === "question" && w.wrap === text) {
      this.wrapUp = true;
    } else if (w.kind === "question") {
      this.told(`Question: ${w.text} Answer: ${text}`, text);
      this.addNote(`The user answered "${text}" to "${w.text}".`);
    } else if (w.kind === "hand") {
      this.addNote(`You asked the user: "${clip(w.text, 200)}". They have just done it by hand and gave the screen back${text ? `, saying: ${text}` : ""}. The screen below is AFTER that. Whatever is new on it is their doing, the very thing you asked for: use it, do not clear or undo it. If it looks like before, take it as done all the same and go on. Ask again only if the task clearly cannot go on.`);
      if (text) this.told(text);
    } else if (text === "yes" || YES.test(text)) {
      this.led.changes.push({ text: w.text, state: "going", step: this.steps });
      this.checkpoint(); // The "about to" record must appear before the press.
      this.emit("at" in w.act && w.act.op !== "scroll" && w.act.op !== "read" && w.act.op !== "look" ? { ...w.act, sure: true } : w.act, w.label, { change: this.led.changes.length - 1 });
      this.host.send({ t: "go", id: this.id, epoch });
      return;
    } else {
      this.led.changes.push({ text: w.text, state: "refused", step: this.steps });
      this.addNote(`The user REFUSED: ${w.text}.${text && text !== "no" ? ` They said: ${text}` : ""} Do not do it. Continue with the rest or finish.`);
      if (text && text !== "no") this.told(text);
    }
    if (w.kind === "question" && w.wrap && !this.wrapUp) this.guideReason = "the user answered whether to go on";
    this.checkpoint();
    this.host.send({ t: "look", id: this.id, epoch });
  }

  /** The phone has reconnected: unfinished commands are not repeated, it is asked to show the screen. */
  reattach(epoch: number) {
    this.epoch = epoch;
    if (this.outcome) return this.host.send({ t: "over", id: this.id, outcome: this.outcome });
    if (this.waiting) { this.rest("waiting"); return this.sendAsk(); }
    if (this.state === "paused") return this.resume(epoch);
    this.ctl?.abort(new Error("reattach"));
    this.settleUnknown();
    this.live();
    this.host.send({ t: "look", id: this.id, epoch });
  }

  /** A page of the list being read: worked through at once, without waiting for the scrolling to end. */
  page(epoch: number, n: number, i: number, img: string, rows: string[]) {
    if (epoch === this.epoch && this.state === "running") this.sent.get(n)?.study?.add(i, img, rows);
  }

  // ——— Step ———

  async turn(epoch: number, results: Result[], screen: Screen) {
    if (epoch < this.epoch || this.state !== "running") return;
    this.epoch = epoch;
    this.ctl?.abort(new Error("newer turn"));
    const ctl = (this.ctl = new AbortController());
    try {
      if (this.screen) this.views = [...this.views, { ...this.screen, img: "" }].slice(-6);
      this.screen = screen;
      await this.digest(results, screen, ctl.signal);
      // The model may be silent for a minute: wait for it ourselves and call the user only after that.
      for (const pause of [2, 5, 12, 25, 0]) {
        try { await this.think(ctl.signal); break; } catch (e) {
          if (ctl.signal.aborted || !pause) throw e;
          this.host.trace({ e: "wait", pause, message: String((e as Error).message) });
          this.live(this.say.silent);
          await new Promise((r) => setTimeout(r, pause * (limits.patience ?? 1000)));
          if (ctl.signal.aborted) throw e;
          this.live();
        }
      }
    } catch (e) {
      if (ctl.signal.aborted) return;
      this.host.trace({ e: "error", message: String((e as Error).stack ?? e) });
      this.rest("paused");
      this.checkpoint();
      this.host.send({ t: "trouble", id: this.id, text: this.say.down });
    }
  }

  private async digest(results: Result[], screen: Screen, signal: AbortSignal) {
    const out: string[] = [];
    if (results.length) this.crops = [];
    // The same commands and the same screen as before: not a failure but the phone's real answer.
    const chain = results.map((r) => this.sent.get(r.n)).filter((s) => s && s.act.op !== "wait").map((s) => this.wrote(s!)).join(" ");
    let progress = !this.seen.has(screen.hash);
    this.seen.add(screen.hash);
    for (const r of results) {
      const s = this.sent.get(r.n);
      if (!s) continue;
      this.sent.delete(r.n);
      let line = `${this.wrote(s)}: ${r.ok ? "" : "FAILED, "}${r.note}`;
      if (r.ok && r.changed !== false && !["wait", "look"].includes(s.act.op)) this.way.push(show(this.named(s)));
      if (s.change !== undefined) {
        const c = this.led.changes[s.change]!;
        c.state = r.pressed === false ? "missed" : r.pressed ? "pressed" : "unknown";
      }
      const old = r.was ? this.led.data.find((x) => x.by === r.was) : undefined;
      if (old) {
        this.reread.add(old.n);
        out.push(this.already(old));
        progress = true;
        continue;
      }
      if (r.rows) {
        const d: Dataset = { n: this.led.data.length + 1, app: screen.app, screen: screen.title, rows: tidy(r.rows), by: r.n, top: !!r.top, end: !!r.end, step: this.steps, notes: [], ...(s.goal ? { goal: s.goal } : {}), ...(s.query ? { query: s.query } : {}), ...(r.head ? { head: r.head } : {}) };
        let hits: number[] | undefined;
        if (s.study && r.pages) {
          this.live(this.say.viewing);
          const study = s.study, drop = () => study.stop();
          signal.addEventListener("abort", drop, { once: true });
          const seen = await study.done().finally(() => signal.removeEventListener("abort", drop));
          if (signal.aborted) throw signal.reason;
          if (study.blind) d.notes.push(`${study.blind} of ${r.pages} screens could not be photographed: something may be missing there`);
          this.live();
          if (seen.entries.length) { d.raw = d.rows.map((x) => clip(x, 160)); d.pictures = true; d.rows = seen.entries; hits = seen.found; }
          if (study.over) {
            d.end = true;
            r.note = seen.entries.length ? "The list is over there: below it are only goods or posts that do not belong to it" : "THIS IS NOT THE LIST: only recommended goods are here. If the list exists, it is above or on another tab or screen";
            if (!seen.entries.length) d.notes.push("only recommendations, not the list itself");
          }
        }
        const query = s.query ?? this.led.request, act = s.act as Extract<Act, { op: "read" }>;
        // Two days can have the same timetable: a repeat is only the same list for the same goal.
        const twin = this.led.data.find((x) => x.app === d.app && x.goal === d.goal && x.head === d.head && x.rows.length === d.rows.length && x.rows.every((row, i) => row === d.rows[i]));
        if (twin) {
          twin.top ||= d.top; twin.end ||= d.end;
          out.push(`${show(act)}: exactly the same ${d.rows.length} rows as D${twin.n}, nothing new. ${r.note}. Do not read it again: use find D${twin.n} "what you need", or open another screen`);
          continue;
        }
        this.led.data.push(d);
        this.read = { complete: d.top && d.end, n: d.n, of: this.listKey(act, screen) };
        // A conclusion must be drawn from what was read: that is worth some thinking. If the match is already marked in the pictures, there is nothing to think about.
        if ((act.first || this.led.kind === "simple") && !hits) this.carefulTill = Math.max(this.carefulTill, this.steps + 1);
        progress = true;
        // A calendar is opened for every new day: with a new list, repeating commands is no longer going in circles.
        this.repeats.clear();
        const g = s.goal ? this.led.goals[s.goal - 1] : undefined;
        const whole = r.ok && d.rows.length > 0 && d.top && d.end && !act.first && !s.study?.blind;
        if (s.closes && s.goal && whole) this.check(s.goal, true);
        const all = d.rows.map((x, i) => `${i + 1}. ${x}`);
        let answer = "", order = "";
        // "Nothing fits" judged by photos is too bold a conclusion for one quick look: the entries are reread through another model's eyes.
        if (hits && !hits.length) {
          d.notes.push("rows were written from pictures of the list, products are recognised by their photos");
          answer = await this.pick(d, query, signal).catch((e) => { if (signal.aborted) throw e; return "looked at every row, nothing fits"; });
        } else if (hits) {
          const up = act.dir === "up", place = up ? hits.at(-1) : hits[0];
          order = !place ? "" : up ? (place < d.rows.length ? `The match nearest to the end of the list is row ${place}; the rows after it do not match.` : "The very last row matches.") : place > 1 ? `The match nearest to the start of the list is row ${place}; rows 1-${place - 1} above it were looked at one by one and do not match.` : "The very first row matches.";
          d.notes.push("rows were written from pictures of the list, products are recognised by their photos");
          d.notes.push(clip(`checked for ${JSON.stringify(query)}: ${hits.slice(0, 8).map((i) => all[i - 1]).join("; ")}. ${order}`, 1000));
          answer = d.notes.at(-1)!;
          d.marks = hits;
        }
        const head = `Stored whole as D${d.n}, no need to copy it into facts: ${d.rows.length} rows, ${d.top ? "start reached" : "start NOT reached"}, ${d.end ? "end reached" : "end NOT reached"}. ${r.note}.${g ? ` It belongs to goal ${s.goal} "${g.text}"${g.state === "done" ? ", which is now done" : `: if it is all you need for it, add check ${s.goal}`}.` : ""}${d.head ? `\nAround this list the screen showed: ${d.head}. If that is a different date, place or tab than you wanted, open the right one and read again.` : ""}${/back at its start/.test(r.note) ? "" : `\nTo open one of its rows: tap "its date line or title exactly as on the screen", wherever the list is scrolled now, the phone finds the row by itself`}`;
        const body = all.join("\n");
        // First the answer, then the details about the list: in a long header the fast model does not notice it.
        const fits = hits?.length ? `FOUND, fits ${JSON.stringify(clip(query, 100))}:\n${hits.slice(0, 8).map((i) => all[i - 1]).join("\n")}\n${order}` : answer;
        // "Nothing found" in a long list: let it be seen what list it was. The user's own things are usually at the top, the shop's offers below.
        // The eyes miss rows that are written in words anyway. A short list is shown as text too.
        const words = hits && d.raw && d.raw.length <= 30 && d.raw.join("").length < 3000 ? `The same list as the phone read it without pictures, look here for what is missing above:\n${d.raw.join("\n")}` : "";
        const top = words ? "" : hits && !hits.length && all.length > 3 ? `It begins with:\n${all.slice(0, 6).map((x) => clip(x, 170)).join("\n")}` : "";
        const brief = s.closes && g?.state === "done" && all.length > 8, long = body.length > (hits?.length ? 1200 : 4500);
        const picked = brief || hits || !long ? "" : s.query ? await this.pick(d, s.query, signal).catch((e) => { if (signal.aborted) throw e; return `The search in the list failed. Ask again with: find D${d.n} "what you need"`; }) : `Too long to show. Ask with: find D${d.n} "what you need"`;
        line = [`${show(act)}:`, fits || picked, head, brief ? `First and last rows:\n${[...all.slice(0, 3), "…", ...all.slice(-2)].join("\n")}` : long ? top : `All rows:\n${body}`, brief ? "" : words].filter(Boolean).join("\n");
      }
      if (r.crop) this.crops.push({ label: s.label || show(s.act), img: r.crop });
      if (r.ok && r.changed === false && s.act.op !== "read" && s.act.op !== "look" && s.act.op !== "wait") {
        const key = `${this.wrote(s)}|${s.hash}`, k = (this.repeats.get(key) ?? 0) + 1;
        this.repeats.set(key, k);
        if (k >= 2) line += `. This exact step already did nothing ${k} times here: choose another way`;
        if (k >= 3) this.guideReason ||= "the same step keeps doing nothing";
      }
      if (s.act.op === "tap" || s.act.op === "hold") {
        this.deafs = r.ok && r.changed === false ? this.deafs + 1 : r.ok ? 0 : this.deafs;
        if (this.deafs === 3) line += `. THE APP IGNORES YOUR PRESSES here, ${this.deafs} in a row. If there is no other way to the same thing, do not go on pressing: use hand and name what the user should press. They press it, and you go on by yourself at once`;
      }
      // A misfire: the next step is worth thinking over, otherwise the fast driver repeats it or presses at random nearby.
      if (!r.ok && !/^skipped/.test(r.note) || r.ok && r.changed === false && (s.act.op === "tap" || s.act.op === "hold")) this.carefulTill = Math.max(this.carefulTill, this.steps + 1);
      if (!r.ok && !/^skipped/.test(r.note)) {
        const key = `${this.wrote(s)}|failed`, k = (this.repeats.get(key) ?? 0) + 1;
        this.repeats.set(key, k);
        if (k >= 3) this.guideReason ||= "the same command keeps failing";
      }
      out.push(line);
    }
    if (chain && results.every((r) => r.ok)) {
      const key = `${chain} => ${screen.hash}`, k = (this.repeats.get(key) ?? 0) + 1;
      this.repeats.set(key, k);
      if (k >= 2) {
        out.push(`SAME COMMANDS, SAME SCREEN as ${k - 1} time${k > 2 ? "s" : ""} before. The commands work and this screen is their real result. Do not send them again: use what is shown here or do something different.`);
        this.carefulTill = Math.max(this.carefulTill, this.steps + 1);
        if (k >= 4) this.guideReason ||= "the same commands lead to the same screen again and again";
      }
    }
    if (out.length) this.addNote(out.join("\n"));
    this.idle = progress ? 0 : this.idle + 1;
    // New screens are not success by themselves: what matters is whether there are more facts.
    for (const x of results) { const w = this.typing.get(x.n); this.typing.delete(x.n); if (x.ok && w) this.typed.add(w); }
    const gain = this.led.facts.length + this.led.data.length + this.led.goals.filter((g) => g.state === "done").length + this.led.changes.filter((c) => c.state === "pressed").length + this.typed.size;
    if (gain > this.gain) { this.gain = gain; this.gainAt = this.steps; if (results.length) this.checkpoint(); }
    else if (this.steps - Math.max(this.gainAt, this.lastGuide) >= 10) this.guideReason ||= `${this.steps - this.gainAt} steps without a saved fact, a read list or a reached goal`;
    if (this.idle >= 8) this.guideReason ||= `${this.idle} steps without anything new: going in circles`;
  }

  private wrapUp = false;

  private async think(signal: AbortSignal): Promise<void> {
    // The wish holds until the result is there: a break or a silent model must not turn it into more work.
    if (this.wrapUp) { await this.judge("The user asked to stop here and show what was found.", signal, true); this.wrapUp = false; return; }
    if (this.screen!.blocked === "locked") { this.ask({ kind: "hand", ask: this.key(), text: this.say.unlock }); return; }
    this.checkLimits();
    if (this.state !== "running") return;
    if (this.guideReason && (this.steps - this.lastGuide >= 4 || this.byUser)) {
      if (await this.guide(signal)) return;
    }
    // Rework after the check gets a limited allowance: beyond it, showing what was found is more honest than wandering.
    if (this.reworkTill && this.steps >= this.reworkTill && this.steps - this.gainAt >= 4) { await this.judge("What was missing could not be found quickly.", signal, true); this.reworkTill = 0; return; }
    // The answer is already there: sum up instead of going further. If the judge disagrees, there is no more hurrying.
    if (this.sated) {
      const why = this.sated; delete this.sated; this.unsated = true;
      if (await this.judge(`The user's question is already answered by the saved facts (${why}). The goals that remain were not needed for it.`, signal).catch((e) => { this.unsated = false; this.sated = why; throw e; })) return;
    }
    for (let inner = 0; inner < 5; inner++) {
      // All goals are reached: the judge sums up by the evidence, one more round of the driver would add nothing.
      const g = this.led.goals;
      if (g.length > 1 && !this.summed && !this.guideReason && g.every((x) => x.state === "done" || x.state === "failed")) {
        this.summed = true;
        if (await this.judge("All goals are reached.", signal).catch((e) => { this.summed = false; throw e; })) return;
      }
      const again = await this.step(signal);
      if (!again) return;
    }
    // Five answers in a row without a single action: the driver is lost.
    this.guideReason = "the agent keeps answering without acting";
    if (await this.guide(signal)) return;
    for (let k = 0; k < 3; k++) if (!(await this.step(signal))) return;
    // Every turn must end in something: the phone is waiting for us and will not remind us of itself.
    this.ask({ kind: "question", ask: this.key(), text: this.say.lost(this.screen!.title || this.screen!.app), wrap: this.say.showFound }, [this.say.tryAgain, this.say.showFound]);
  }

  /** One answer of the driver. true: nothing was sent to the phone, it has to think again. */
  private async step(signal: AbortSignal): Promise<boolean> {
    const screen = this.screen!, epoch = this.epoch;
    this.steps++;
    const said: string[] = [], notes: string[] = [];
    const checked: number[] = [], before = this.led.facts.length, goal = activeGoal(this.led) + 1;
    // loose: a check with neither a fact nor an action behind it yet. The list read right after it is its proof.
    let bound = before, loose = 0, blind = 0;
    let acts = 0, was = "", stop: (() => Promise<boolean> | boolean) | undefined, buf = "", closed = false;

    const line = (l: Line | undefined) => {
      if (!l || closed) return;
      // A line that is just a button label ("C") is a press without the word tap, not a second thought.
      if (l.kind === "think" && said.length && l.text.length < 40 && buttons(screen, l.text) === 1) l = { kind: "act", act: { op: "tap", at: { text: l.text } } };
      if (l.kind === "think") { if (said.length < 3) said.push(`> ${clip(l.text, 220)}`); return; }
      if (l.kind === "bad") { notes.push(`NOT UNDERSTOOD: ${l.raw} (${l.why})`); this.badRow++; closed = true; return; }
      if (l.kind === "mind") {
        const m = l.mind;
        if (m.op === "fact") { said.push(`fact ${JSON.stringify(m.text)} << ${m.quote ? JSON.stringify(m.quote) : "pic"}`); const no = this.fact(m.text, m.quote, screen); if (no) notes.push(no); return; }
        // Counted at the end of the answer: next to it there may be a fact or a read that proves the check.
        if (m.op === "check") {
          said.push(`check ${m.goal}`);
          const own = this.led.facts.slice(bound); bound = this.led.facts.length;
          for (const f of own) f.goal = m.goal;
          loose = own.length ? 0 : m.goal;
          blind = acts && loose ? m.goal : 0;
          if (!acts || this.led.mode === "look") checked.push(m.goal); else notes.push(`check ${m.goal} was ignored: it came after commands whose result you had not seen. Look at the screen now and repeat check ${m.goal} if it is true`);
          return;
        }
        // Below are the commands after which the chain ends.
        if (acts) { closed = true; notes.push(`"${m.op}" was ignored: look at the result of the previous command first`); return; }
        closed = true;
        said.push(m.op === "ask" ? `ask ${[m.text, ...m.options].map((x) => JSON.stringify(x)).join(" ")}` : m.op === "find" ? `find D${m.data} ${JSON.stringify(m.text)}` : `${m.op} ${JSON.stringify(m.text)}`);
        if (m.op === "ask") stop = async () => {
          // All goals are closed, there is nothing left to ask: first the check, it will tell whether what was found is enough.
          if (this.led.goals.length > 1 && !this.summed && this.led.goals.every((g) => g.state === "done" || g.state === "failed")) return true;
          // In the middle of long work the fast driver gives up early: the guide looks first, the user is called if the guide does not know either.
          if (this.led.kind === "long" && this.steps > 4 && this.steps - this.lastGuide > 2) { this.guideReason = `the agent is about to stop and ask: ${JSON.stringify(clip(m.text, 300))}. If the journal or the phone can answer it, or the job can go on without the answer, say how. Verdict "ask" only when nothing on the phone can tell`; return !(await this.guide(signal)); }
          const [text = m.text, ...options] = await this.native([m.text, ...m.options], signal);
          return this.ask({ kind: "question", ask: this.key(), text }, options);
        };
        else if (m.op === "hand") stop = async () => this.ask({ kind: "hand", ask: this.key(), text: (await this.native([m.text], signal))[0]! });
        else if (m.op === "help") stop = async () => { this.guideReason = `the agent asks for help: ${m.text}`; return !(await this.guide(signal)); };
        else if (m.op === "finish") stop = async () => {
          // Goals not reached are visible without the judge: remind once, that is faster and cheaper.
          const left = this.led.goals.flatMap((g, i) => g.state === "active" || g.state === "todo" ? [`${i + 1} ${g.text}`] : []).join("; ");
          if (left && left !== this.leftTold) { this.leftTold = left; this.addNote(`NOT FINISHED: these goals are not reached yet: ${left}. Go on with them. If one is already covered, or it turned out that there is nothing there, add its check; if it is impossible, finish again and say why.`); return true; }
          return !(await this.judge(m.text, signal));
        };
        else if (m.op === "find") stop = async () => {
          const d = this.led.data[m.data - 1];
          this.addNote(d ? await this.pick(d, m.text, signal) : `There is no list D${m.data}`);
          return true;
        };
        return;
      }
      // A check without a single record: too early to leave this screen, what is needed is only here.
      const bare = acts ? undefined : checked.find((n) => !this.led.facts.slice(before).some((f) => f.goal === n) && this.led.facts.length === bound && this.unproven(n));
      if (bare && !["read", "look", "scroll", "wait"].includes(l.act.op)) { closed = true; notes.push(`${show(this.named({ act: l.act, label: "" }))} was not run: you are leaving a screen from which nothing is saved for goal ${bare}. Save a fact with its value (or that it is not there), then repeat`); return; }
      // An action by hand.
      const at = "at" in l.act ? l.act.at : undefined;
      // A list number from the previous screen means nothing now, but what to read is clear anyway: the main list of the new screen.
      if (acts && l.act.op === "read") delete l.act.at;
      // An app may open anywhere: reading what has not been seen yet is half a minute of somebody else's feed.
      if (l.act.op === "read" && was === "open") { closed = true; notes.push(`read was not run: first see which screen has opened`); return; }
      if (acts && l.act.op === "look") { closed = true; notes.push(`"look" was not run: element numbers belong to the previous screen`); return; }
      if (l.act.op === "read" && this.read?.complete && this.read.of === this.listKey(l.act, screen)) { closed = true; notes.push(`This list is already read completely as D${this.read.n}. Use find D${this.read.n} "what you need" or go on.`); return; }
      const again = !acts && l.act.op === "read" ? this.seenList(l.act, screen) : undefined;
      if (again) { this.reread.add(again.n); closed = true; notes.push(this.already(again)); return; }
      if (l.act.op === "read" && this.led.data.some((d) => d.app === (acts ? d.app : screen.app) && this.reread.has(d.n))) l.act.again = true;
      if (!["read", "scroll", "look", "wait"].includes(l.act.op)) delete this.read;
      const el = at && "id" in at ? screenLine(screen, at.id) : undefined;
      if (at && "id" in at && !el) { closed = true; notes.push(`There is no element ${at.id} on this screen`); this.badRow++; return; }
      // Named by a part of its caption: the user must be asked about the whole one.
      const label = l.act.op === "link" ? l.act.url : el?.label ?? (at && "text" in at ? caption(screen, at.text) ?? at.text : "");
      // Nothing of this screen was shown: any press here would be blind.
      if (!acts && screen.blocked && !screen.text && !["back", "home", "open", "wait", "link"].includes(l.act.op)) { closed = true; notes.push(`${l.act.op} was not run: this screen is hidden from you. Leave it with back or home, or use hand if the task needs it`); return; }
      if (l.act.op === "open") {
        const app = this.appByName(l.act.app);
        if (!app) { closed = true; notes.push(`App "${l.act.app}" is not installed. Similar: ${this.similar(l.act.app).join(", ") || this.led.apps.filter((a) => this.appByName(a)).join(", ") || "none"}`); return; }
        l.act.app = app.name;
      }
      const risk = danger(l.act, label, near(screen.text, label)) ?? (l.act.op === "link" && !this.known(l.act.url, screen) ? "open" : undefined);
      if (l.why !== undefined || risk) {
        closed = true;
        said.push(l.why !== undefined ? `commit ${JSON.stringify(label || show(l.act))} ${JSON.stringify(l.why)}` : this.wrote({ act: l.act, label }));
        if (this.led.mode === "look" && risk !== "open") { notes.push(`BLOCKED: the task is look-only, ${JSON.stringify(label)} looks irreversible. Reach the goal without it or ask the user.`); return; }
        if (acts) { notes.push("An irreversible step must be alone in the answer, after you see that everything before it is right. Send it again."); return; }
        const text = l.why || this.say.about(this.say.danger[risk!], label);
        stop = async () => this.ask({ kind: "confirm", ask: this.key(), act: l.act, label, text: (await this.native([text], signal))[0]!, app: [screen.app, screen.title].filter(Boolean).join(", "), body: l.act.op === "type" ? l.act.text : filled(screen) });
        return;
      }
      const by = at && "text" in at ? at.near : undefined, spot = el?.spot ?? (by ? `@${by.x},${by.y}` : undefined);
      said.push(this.wrote({ act: l.act, label, ...(spot ? { spot } : {}) }));
      acts++; was = l.act.op;
      this.badRow = 0;
      // When something has to be done and not collected, nobody reads the whole shop window: it will read further if it asks.
      if (l.act.op === "read" && this.led.mode === "change" && !l.act.first) l.act.max = Math.min(l.act.max, 6);
      if (l.act.op === "read") {
        // "Check the third day and read the list" means: this list is the third day.
        const own = loose && checked.at(-1) === loose && this.led.facts.length === bound ? checked.pop() : undefined;
        // Checked what was done, moved on and now reading: the list is for the next goal, not for the checked one.
        const next = this.led.goals.findIndex((g, i) => (g.state === "active" || g.state === "todo") && !checked.includes(i + 1)) + 1;
        const of = own ?? (next || goal);
        this.emit(l.act, label, { ...(l.query ? { query: l.query } : {}), ...(of ? { goal: of } : {}), ...(own ? { closes: true } : {}) });
      } else this.emit(l.act, label, spot ? { spot } : {});
      loose = 0; blind = 0;
      // After these commands the screen is certainly different, going on blindly is not allowed.
      if (l.act.op === "read" || l.act.op === "look" || l.act.op === "back") closed = true;
    };

    const careful = this.steps <= this.carefulTill;
    const asked = this.messages();
    if (process.env.FULL) this.host.trace({ e: "ask", step: this.steps, messages: asked });
    let broken = false;
    const { usage } = await callWithFallback(careful ? models.careful : models.driver, asked, {
      maxTokens: careful ? 1500 : 600, session: this.id, signal, firstTokenMs: 9_000,
      onRetry: (e) => this.host.trace({ e: "retry", message: e.message }),
      // Only a thought made it through: ask again from a clean slate.
      restart: () => { if (acts || stop || said.some((x) => !x.startsWith(">"))) return false; said.length = 0; notes.length = 0; buf = ""; closed = false; return true; },
      onText: (c) => { buf += c; let i; while ((i = lineEnd(buf)) >= 0) { line(parseLine(buf.slice(0, i))); buf = buf.slice(i + 1); } },
    }).catch((e) => {
      // Some commands are already out: the phone will do them and show the screen, that is safer than a retry.
      if (acts && !signal.aborted) { broken = true; return { usage: undefined }; }
      throw e;
    });
    // An unfinished line is dangerous: "tap 1" could be the beginning of "tap 12".
    if (!broken && !usage?.cut) line(parseLine(buf));
    else if (usage?.cut) notes.push("Your answer was too long and was cut. Be brief: one short thought, then commands.");
    if (signal.aborted) throw signal.reason;
    if (usage) this.spend(usage, "driver");
    // "Open the order, goal done": it has not seen the order itself yet.
    if (blind && checked.at(-1) === blind) { checked.pop(); notes.push(`check ${blind} was ignored: it came after a command whose result you had not seen. Look at the screen now, save what the goal asks for with fact and then check it`); }
    const fresh = this.led.facts.slice(before);
    const last = checked.at(-1), bare = last && !fresh.some((f) => f.goal === last) ? last : 0;
    for (const f of fresh) if (!f.goal && (bare || goal)) f.goal = bare || goal;
    if (fresh.length) this.enough();
    for (const n of checked) {
      const no = await this.gap(n, signal) ?? this.check(n, fresh.some((f) => f.goal === n));
      if (no) notes.push(no);
    }
    this.crops = [];
    this.turns.push({ a: said.join("\n") || "> (nothing)", r: "" });
    if (notes.length) this.addNote(notes.join("\n"));
    this.host.trace({ e: "step", step: this.steps, said, notes, usage, app: screen.app });
    if (this.badRow >= 3) { this.guideReason ||= "three commands in a row were rejected"; this.badRow = 0; }

    if (acts) { this.host.send({ t: "go", id: this.id, epoch }); return false; }
    if (stop) return stop();
    if (!notes.length && !said.some((s) => /^(fact|check)/.test(s))) this.addNote("Your answer had no command. Give at least one command.");
    return true;
  }

  private emit(act: Act, label: string, more: { spot?: string; query?: string; change?: number; goal?: number; closes?: boolean }) {
    const n = ++this.n, epoch = this.epoch;
    const study = act.op !== "read" ? undefined : new Study({
      task: this.led.request, query: more.query ?? this.led.request, up: act.dir === "up", first: !!act.first || !!this.led.one && !act.until && act.dir !== "up",
      // On its own signal: the phone's next message does not make this check unnecessary.
      verify: async (entries, signal) => {
        const { value, usage } = await callJson<{ rows: number[] }>(models.picker, [{ role: "system", content: PICKER }, { role: "user", content: `Task: ${this.led.request}\n\nRows, each with several goods:\n${entries.map((e, i) => `${i + 1}. ${e}`).join("\n")}\n\nQuestion: in which rows is ${JSON.stringify(more.query ?? this.led.request)} really among the goods? A row written as doubtful ("shampoo/foam") does not count if the brand is known to be another kind of product.` }], PICK_SCHEMA, { maxTokens: 400, signal });
        this.spend(usage, "picker");
        return value.rows;
      },
      enough: () => { if (epoch === this.epoch) this.host.send({ t: "enough", id: this.id, epoch, n }); }, spend: (u) => this.spend(u, "viewer"),
    });
    if (act.op === "type") this.typing.set(n, `${norm(label)}|${norm(act.text)}`);
    this.sent.set(n, { act, label, hash: this.screen?.hash ?? "", ...more, ...(study ? { study } : {}) });
    this.host.send({ t: "do", id: this.id, epoch: this.epoch, n, act: label && "at" in act && act.op !== "scroll" && act.op !== "read" && act.op !== "look" ? { ...act, label: clip(label, 60) } as Act : act });
  }

  // ——— Memory ———

  private fact(text: string, quote: string, screen: Screen): string | undefined {
    if (this.led.facts.some((f) => norm(f.text) === norm(text))) return;
    let from: "text" | "list" | "picture" = "picture", source = screen;
    if (quote && !/^pic(ture)?$/i.test(quote.trim())) {
      const plain = (t: string) => flat(t).replace(/\s*·\s*/g, " "), q = plain(quote), parts = flat(quote).split(/\s*(?:·|\||\.\.\.|…)\s*/).filter((x) => x.length > 1);
      const inText = (t: string) => /[\p{L}\p{N}]/u.test(q) && t.includes(q) || (parts.length > 1 && parts.every((x) => t.includes(x)));
      if (inText(plain(screen.text))) from = "text";
      else if (this.led.data.some((d) => d.rows.some((r) => inText(plain(r))))) from = "list";
      // Seen on the previous screen, written down on this one: the words are real, no need to go back for them.
      else if ((source = this.views.findLast((v) => inText(plain(v.text))) ?? screen) !== screen) from = "text";
      // A product card: the name is in the text, the price only in the picture. Most of the words are real and stand together, the rest can be seen in the snapshot.
      else if (screen.img && together(flat(screen.text), flat(quote)) >= 0.6) quote = "";
      else return `FACT REJECTED: ${JSON.stringify(quote)} is not in the element list or a stored list. Quote the exact words, or use << pic if you read it from the picture.`;
    }
    // The quote is real, but a number may have been made up: it is marked so that the judge does not take it on trust.
    if (from === "picture" && !screen.img) return `FACT REJECTED: there is no picture on this step. Quote the exact words from the element list or a stored list.`;
    const nums = (t: string): string[] => flat(t).match(/\d+/g) ?? [], seen = new Set(nums([quote, source.text, screen.now, this.led.request, ...this.led.said, ...this.led.goals.filter((g) => !this.demanded.includes(g.text)).map((g) => g.text), ...this.led.data.flatMap((d) => d.rows)].join(" ")));
    const unsure = from === "picture" ? [] : [...new Set(nums(text))].filter((x) => !seen.has(x) && !seen.has(x.padStart(2, "0")) && !seen.has(x.replace(/^0/, "")));
    this.led.facts.push({ ...(unsure.length ? { unsure } : {}), n: this.led.facts.length + 1, text, quote: from === "picture" ? "" : quote, from, app: source.app, screen: source.title, step: this.steps });
    this.idle = 0;
  }

  /** A list with pictures that has been read already: the screen shows its very rows. A driver that insists is believed the second time. */
  private reread = new Set<number>();
  private already(d: Dataset): string {
    const hits = (d.marks ?? []).slice(0, 6).map((i) => `${i}. ${d.rows[i - 1]}`).join("\n");
    return `This is the list you have already read as D${d.n}, ${d.rows.length} rows with their pictures, so it was not read again.${hits ? ` What fitted then:\n${clip(hits, 1200)}\n` : " "}To open a row, tap "its date line exactly as on the screen", the phone finds it by itself. To search: find D${d.n} "what you need"${d.end ? "" : ". To go on below its last row: read down"}. If it must be read again, repeat the same read`;
  }
  private seenList(act: Extract<Act, { op: "read" }>, screen: Screen): Dataset | undefined {
    if (act.dir === "down" || act.dir === "up") return;
    const text = norm(screen.text);
    return this.led.data.findLast((d) => {
      if (!d.pictures || d.app !== screen.app || !d.top || this.reread.has(d.n)) return false;
      const rows = (d.raw ?? []).filter((r) => r.length > 5 && /\d/.test(r) && norm(r).split(/\s*·\s*/).every((x) => text.includes(x)));
      return new Set(rows).size >= 4;
    });
  }

  private unproven(goal: number): boolean {
    const g = this.led.goals[goal - 1];
    return !!g && this.led.mode === "look" && g.state !== "done" && !this.doubted.has(goal) && ![...this.led.facts, ...this.led.data].some((x) => x.goal === goal);
  }

  /**
   * A new fact is saved. Is it already the answer to the user's question? A fast model is asked on the side while the phone does the next thing:
   * the driver itself gets carried away and goes on to check the rest.
   */
  private sated?: string;
  private asking = 0;
  /** Grows with every word of the user: the answer to the earlier question is no longer an answer. */
  private era = 0;
  private unsated = false;
  private enough() {
    const l = this.led, mine = ++this.asking, era = this.era;
    if (l.mode !== "look" || this.unsated || this.summed || !l.facts.length) return;
    const saved = [...l.facts.slice(-30).map((f) => `- ${f.text}${f.quote ? ` << ${JSON.stringify(clip(f.quote, 160))}` : ""} (${f.app})`), ...l.data.map((d) => `- the whole list "${d.screen || d.app}", ${d.rows.length} rows${d.goal ? `, for "${l.goals[d.goal - 1]?.text}"` : ""}`)].join("\n");
    // The goal at hand counts too while nothing is saved for it.
    const rest = l.goals.filter((g, i) => g.state === "todo" || g.state === "active" && ![...l.facts, ...l.data].some((x) => x.goal === i + 1)).map((g) => g.text).join("; ") || "nothing else is planned";
    callJson<{ why: string; enough: boolean }>(models.enough, [{ role: "system", content: ENOUGH }, { role: "user", content: `USER: ${[l.request, ...l.said].join("\n")}\nSAVED SO FAR\n${saved}\nNOT LOOKED AT YET: ${rest}` }], ENOUGH_SCHEMA, { maxTokens: 300, firstTokenMs: 6_000 }).then((r) => {
      this.spend(r.usage, "enough");
      if (era !== this.era || this.outcome) return;
      this.host.trace({ e: "enough", ...r.value });
      // Something else was saved while asking: the answer about the earlier state still holds if it is "yes".
      if (r.value.enough) this.sated = r.value.why; else if (mine === this.asking) delete this.sated;
    }).catch(() => {});
  }

  /** A goal is being closed while half of what is needed is absent: cheaper to say so now, on the same screen, than to come back later. */
  private gaps = new Set<number>();
  private async gap(goal: number, signal: AbortSignal): Promise<string | undefined> {
    const g = this.led.goals[goal - 1], l = this.led;
    if (!g || g.state === "done" || l.kind !== "long" || l.mode !== "look" || this.gaps.has(goal)) return;
    const facts = l.facts.filter((f) => f.goal === goal), lists = l.data.filter((d) => d.goal === goal);
    // The list was collected whole: it is the answer itself, and its completeness is visible without a model.
    if (!facts.length && !lists.some((d) => d.marks?.length) || lists.some((d) => d.top && d.end && !d.pictures && !l.one)) return;
    this.gaps.add(goal);
    const saved = [...facts.map((f) => `- ${f.text}${f.quote ? ` << ${JSON.stringify(f.quote)}` : ""} (${f.app}, ${f.screen})`), ...lists.flatMap((d) => (d.marks ?? []).slice(0, 4).map((i) => `- list row: ${d.rows[i - 1]}`))].join("\n");
    const r = await callJson<{ missing: string }>(models.picker, [{ role: "system", content: GAP }, { role: "user", content: `REQUEST: ${l.request}\nIT IS DONE WHEN: ${l.doneWhen.join("; ")}\nGOAL: ${g.text}\nOTHER GOALS: ${l.goals.filter((x) => x !== g).map((x) => x.text).join("; ")}\nSAVED FOR THIS GOAL\n${saved}` }], GAP_SCHEMA, { maxTokens: 300, signal }).catch((e) => { if (signal.aborted) throw e; return undefined; });
    if (!r) return;
    this.spend(r.usage, "gap");
    this.host.trace({ e: "gap", goal, saved, missing: r.value.missing });
    if (r.value.missing.trim().length > 3) return `check ${goal} is not accepted yet, something is still not saved: ${clip(r.value.missing, 120)}. Find it here, for example by opening the item itself, and save it. If it is nowhere, say so and repeat check ${goal}`;
  }

  private check(goal: number, proven = false): string | undefined {
    const g = this.led.goals[goal - 1];
    if (!g) return this.led.goals.length ? `There is no goal ${goal}` : undefined;
    // One cannot learn something and save nothing. The second time it is believed: a goal can be an intermediate one.
    if (!proven && this.unproven(goal)) {
      this.doubted.add(goal);
      return `check ${goal} is not accepted yet: nothing is saved for "${g.text}". Is this screen really about it? Read its list or save a fact first`;
    }
    if (!closeGoal(this.led, goal - 1, "done")) return;
    if (this.way.length > 1 && this.way.length < 6) this.trod = this.way.join("; ");
    this.way = [];
    this.idle = 0; this.rescues = 0;
    delete this.led.hint;
    this.live();
  }
  private doubted = new Set<number>();
  /** The way the previous goal was reached. The driver may take similar goals the same way in one chain, it decides for itself. */
  private way: string[] = [];
  private trod = "";

  private async pick(d: Dataset, query: string, signal: AbortSignal): Promise<string> {
    const list = d.rows.map((r, i) => `${i + 1}. ${r}`).join("\n");
    const { value: p, usage } = await callJson<{ rows: number[]; note: string }>(models.picker, [
      { role: "system", content: PICKER },
      { role: "user", content: `Task: ${this.led.request}\n\nList D${d.n} (${d.app}, ${d.screen}):\n${list}\n\nQuestion: ${query}` },
    ], PICK_SCHEMA, { maxTokens: 1500, signal });
    this.spend(usage, "picker");
    const rows = [...new Set(p.rows)].filter((i) => d.rows[i - 1] !== undefined).sort((a, b) => a - b);
    d.marks = [...new Set([...(d.marks ?? []), ...rows])].slice(-60);
    d.notes.push(clip(`searched ${JSON.stringify(query)}: ${rows.length ? `${rows.length} rows, ${rows.slice(0, 4).map((i) => d.rows[i - 1]).join("; ")}` : "nothing"}. ${p.note}`, 500));
    const shown = rows.slice(0, 40).map((i) => `${i}. ${d.rows[i - 1]}`).join("\n");
    return `D${d.n} ${JSON.stringify(query)}: ${rows.length ? `${rows.length} matching rows\n${clip(shown, 5000)}` : "nothing found"}${p.note ? `\nNote: ${p.note}` : ""}`;
  }

  /** raw: only what the user said, without the text of the question. The memory about the user is taken from it. */
  private told(s: string, raw = s) { this.era++; this.unsated = false; delete this.sated; this.led.said.push(s); (this.led.words ??= []).push(raw); }
  private addNote(s: string) {
    const t = this.turns.at(-1);
    if (t) t.r = t.r ? `${t.r}\n${s}` : s;
    else this.turns.push({ a: "> starting", r: s });
  }

  /** A cleared window: the journal anew plus the last few steps word for word. */
  private compact(keep: number) {
    if (this.led.hint && this.steps - this.led.hint.step > 8) delete this.led.hint;
    this.brief = renderTask(this.led);
    this.window = renderJournal(this.led);
    this.turns = keep ? this.turns.slice(-keep).map((t, i, l) => ({ a: t.a, r: i === l.length - 1 ? t.r : clip(t.r, 1500, "… (cut here, the whole list is stored: use find)") })) : [];
  }

  /** Lists are large and do not change: each goes to disk once, after that only the journal is written. */
  private kept = new Map<number, number>();
  private snap() {
    const data = this.led.data.filter((d) => this.kept.get(d.n) !== d.notes.length);
    for (const d of data) this.kept.set(d.n, d.notes.length);
    return { id: this.id, lang: this.lang, led: { ...this.led, data: [] }, data, n: this.n, steps: this.steps, cost: this.cost, ...(this.waiting ? { waiting: this.waiting, options: this.options } : {}), ...(this.wrapUp ? { wrapUp: true } : {}) };
  }
  private checkpoint() { this.host.save({ e: "point", ...this.snap() }); }

  private settleUnknown() {
    for (const s of this.sent.values()) if (s.change !== undefined && this.led.changes[s.change]!.state === "going") this.led.changes[s.change]!.state = "unknown";
    for (const s of this.sent.values()) s.study?.stop();
    this.sent.clear();
  }

  // ——— Request to the driver ———

  messages(): Msg[] {
    const size = this.turns.reduce((s, t) => s + t.a.length + t.r.length, 0);
    if (size > limits.windowChars) { this.compact(limits.tail); this.checkpoint(); }

    const explicit = models.driver[0]!.explicitCache;
    const mark = (t: string): Part => ({ type: "text", text: t, ...(explicit ? { cache_control: { type: "ephemeral" as const } } : {}) });
    const msgs: Msg[] = [
      { role: "system", content: explicit ? [mark(DRIVER)] : DRIVER },
      // The task itself almost never changes, the journal changes at checkpoints: each layer has its own cache mark.
      { role: "user", content: [mark(this.brief), { type: "text", text: `${this.window}\n\nLAST STEPS follow.`.trim() }] },
    ];
    for (const t of this.turns) msgs.push({ role: "assistant", content: t.a }, { role: "user", content: [{ type: "text", text: t.r || "(no result)" }] });
    const tail = msgs.at(-1)!.content as Part[];
    if (explicit) tail[tail.length - 1] = mark((tail.at(-1) as { text: string }).text);

    const s = this.screen!, i = activeGoal(this.led), g = this.led.goals[i];
    const head = [`NOW ${s.now}, step ${this.steps}`, g ? `goal ${i + 1} of ${this.led.goals.length}: ${g.text} (add the line "check ${i + 1}" to your answer as soon as it is reached)${this.trod && !this.way.length ? `. The way to the goal before it was: ${this.trod}. If this goal differs only in a value, send all of it in one answer with the new value` : ""}` : "", this.led.kind === "long" ? `the whole task: ${JSON.stringify(clip(this.led.request, 160))}` : "", s.kb ? "keyboard is open" : "", s.loading ? "STILL LOADING" : ""].filter(Boolean).join(" · ");
    const body = s.blocked === "private" ? "This app is private: its screen is hidden from you. Leave it with back or home, or hand it to the user if the task needs it."
      : s.blocked === "secure" ? s.text ? `The app forbids screenshots, only the list is available.\n${s.text}` : "The app forbids screenshots of this screen, so it is hidden from you. Leave it with back or home, or hand it to the user if the task needs it." : s.text || "(no elements reported, use the picture and @x,y taps)";
    tail.push({ type: "text", text: `${head}\nSCREEN ${s.app}${s.title ? ` / ${s.title}` : ""}\n${body}` });
    if (s.img) tail.push(image(s.img));
    for (const c of this.crops) tail.push({ type: "text", text: `Large picture of ${c.label}:` }, image(c.img));
    // The fast model obeys the last lines of the request best: a long thought here is just an extra half second.
    tail.push({ type: "text", text: `Your answer: one line "> " with up to 12 words in English, then the commands. Texts for the user in ask, commit, hand and finish are in the user's language.` });
    return msgs;
  }

  // ——— The strong model ———

  private evidence(steps: number, lists = false): string {
    const s = this.screen!;
    const last = this.turns.slice(-steps).map((t) => `${t.a}\n→ ${clip(lists ? t.r.replace(/\n(?:All|First and last) rows:\n[\s\S]*/, "") : t.r, lists ? 500 : 900)}`).join("\n");
    return `${renderTask(this.led)}\n\n${renderJournal(this.led)}\n\nLAST STEPS\n${last || "none"}\n\nCURRENT SCREEN ${s.app}${s.title ? ` / ${s.title}` : ""}, ${s.now}\n${clip(s.text, lists ? 1800 : 7000)}`;
  }

  /** true: the task is waiting for the user or finished, the driver need not be called. */
  private async guide(signal: AbortSignal): Promise<boolean> {
    const reason = this.guideReason;
    const byUser = this.byUser;
    // The user's words are not lost even if the guide did not answer: it will be asked again.
    if (!byUser) this.guideReason = "";
    this.lastGuide = this.steps;
    this.idle = 0;
    if (this.gain > this.gainAtGuide) this.rescues = 0;
    this.gainAtGuide = this.gain;
    if (!byUser && ++this.rescues > 4) return this.judge("The agent could not get further.", signal, true);
    this.live(this.say.otherWay);
    const content: Part[] = [{ type: "text", text: `WHY YOU ARE CALLED: ${reason}\nSteps so far ${this.steps}, ${Math.round(this.ms / 1000)} s.\n\n${this.evidence(14)}` }];
    if (this.screen!.img) content.push(image(this.screen!.img));
    const { value: g, usage } = await callJson<Guide>(models.guide, [{ role: "system", content: GUIDE }, { role: "user", content }], GUIDE_SCHEMA, { maxTokens: 3000, signal, firstTokenMs: 25_000 });
    this.spend(usage, "guide");
    this.host.trace({ e: "guide", reason, g });
    if (byUser) { this.guideReason = ""; this.byUser = false; }
    const l = this.led;
    // What is reached does not vanish from the plan, and only the user changes the requirements.
    const lost = l.goals.filter((x) => x.state === "done" && !g.goals.some((y) => norm(y.text) === norm(x.text)));
    const kept = g.goals.filter((x) => x.state === "done").length;
    if (g.goals.length) {
      const go = moveGoals(l, kept < l.goals.filter((x) => x.state === "done").length ? [...lost, ...g.goals] : g.goals);
      for (const set of [this.gaps, this.doubted]) { const next = [...set].map(go); set.clear(); for (const n of next) if (n) set.add(n); }
    }
    let one = false;
    for (const x of l.goals) if (x.state === "active") { if (one) x.state = "todo"; one = true; }
    if (byUser && g.done_when.length) l.doneWhen = g.done_when;
    if (byUser && g.mode) l.mode = g.mode;
    l.deadEnds = g.dead_ends.slice(-12);
    if (g.advice) l.hint = { text: g.advice, step: this.steps }; else delete l.hint;
    if (l.goals.length && activeGoal(l) < 0) { const next = l.goals.find((x) => x.state === "todo"); if (next) next.state = "active"; }
    if (l.goals.length > 1) l.kind = "long";
    this.repeats.clear();
    this.carefulTill = g.advice ? 0 : this.steps + 1;
    this.compact(3);
    this.checkpoint();
    this.live();
    if (g.verdict === "ask" && g.ask) { this.ask({ kind: "question", ask: this.key(), text: g.ask.text }, g.ask.options); return true; }
    if (g.verdict === "finish") return this.judge("The planner decided to finish.", signal);
    return false;
  }

  /** The check by evidence and the finished result. true: the task is over. */
  private async judge(claim: string, signal: AbortSignal, final = false): Promise<boolean> {
    this.live(this.say.checking);
    final ||= this.rejections >= 1;
    // The snapshot is needed only when the proof is on it: collected texts and lists speak for themselves.
    const texts = this.led.data.length > 0 || this.led.facts.some((f) => f.from !== "picture"), seen = this.led.mode === "change" || this.led.changes.length > 0 || this.led.facts.some((f) => f.from === "picture");
    // Every list gets its room: cutting the common tail would mean not showing the last days.
    const room = Math.floor(55_000 / Math.max(1, this.led.data.length));
    const lists = this.led.data.map((d) => `D${d.n} rows:\n${clip(excerpt(d, this.led.data.length > 3 ? 16 : 300), room)}`).join("\n\n");
    const content: Part[] = [{ type: "text", text: `${final ? "THIS IS THE FINAL CALL: ok must be true, report honestly what was and was not achieved.\n\n" : ""}AGENT'S CLAIM: ${clip(claim, 300)}\n\n${this.demanded.length ? `EARLIER YOU ASKED FOR: ${this.demanded.join("; ")}\n\n` : ""}${this.evidence(lists && !seen ? 6 : 10, lists !== "" && !seen)}\n\nCOLLECTED LISTS\n${lists || "none"}` }];
    if (this.screen!.img && (seen || !texts)) content.push(image(this.screen!.img));
    if (process.env.FULL) this.host.trace({ e: "judge-ask", content });
    const { value: v, usage } = await callJson<Verdict>(models.judge, [{ role: "system", content: JUDGE }, { role: "user", content }], JUDGE_SCHEMA, { maxTokens: 6000, signal, firstTokenMs: 30_000 });
    this.spend(usage, "judge");
    this.host.trace({ e: "judge", claim, v });
    if (!v.ok && !final && v.missing.length) {
      this.rejections++;
      this.demanded.push(...v.missing.map((x) => clip(x, 140)));
      this.reworkTill = this.steps + Math.max(10, Math.round(this.steps / 2));
      // What is missing becomes a goal: the driver sees where it is, and checking it calls the judge again.
      for (const text of v.missing.slice(0, 3)) this.led.goals.push({ text: clip(text, 140), state: activeGoal(this.led) < 0 ? "active" : "todo" });
      this.summed = false;
      this.addNote(`NOT FINISHED YET. The check found missing: ${v.missing.join("; ")}. Do this, or finish and say why it is impossible.`);
      this.live();
      return false;
    }
    this.host.remember(this.mine(v.remember));
    // A press does not mean it worked: the judge writes the outcome from the screen, and what it kept silent about is said plainly.
    const told = (i: number) => v.covered ? v.covered.includes(i + 1) : v.changes.length > 0;
    const pressed = this.led.changes.filter((c, i) => (c.state === "pressed" || c.state === "unknown") && !told(i));
    const changes = [...v.changes, ...pressed.map((c) => this.say.pressed(c.text))];
    const tables = await this.tablesFor(v.tables, signal);
    // "Does not add up" and "done" never go together.
    this.finish({ status: !v.ok && v.status === "done" ? "partial" : v.status, headline: v.headline, details: v.details, tables, changes, proof: v.proof });
    return true;
  }

  private async tablesFor(tables: Verdict["tables"], signal: AbortSignal): Promise<Table[]> {
    if (tables.some((t) => t.data)) this.live(this.say.arranging);
    const known: Mappings = new Map();
    const out = await Promise.all(tables.map(async (t): Promise<Table | undefined> => {
      const d = t.data ? this.led.data[t.data - 1] : undefined;
      let columns = t.columns.map((c) => c.trim()).filter(Boolean).slice(0, 4), rows = t.rows;
      if (d) {
        const laid = columns.length > 1 ? await layout(d.rows, columns, (u) => this.spend(u, "layout"), signal, known).catch((e) => { if (signal.aborted) throw e; return undefined; }) : undefined;
        // A long list is more honestly shown as it is, while a short one that could not be laid out is usually buttons and headings around a couple of entries.
        if (laid) rows = laid; else if (d.rows.length <= 20 && columns.length > 1) return undefined; else { rows = d.rows; columns = []; }
      } else if (rows.some((x) => x.split(" | ").length !== columns.length)) columns = [];
      const note = d && !(d.top && d.end) ? [t.note, this.say.partRead].filter(Boolean).join(", ") : t.note;
      return rows.length ? { title: t.title, ...(note ? { note } : {}), ...(/^\d{4}-\d\d-\d\d$/.test(t.date ?? "") ? { date: t.date! } : {}), ...(columns.length ? { columns } : {}), rows } : undefined;
    }));
    return out.filter((x) => x !== undefined);
  }

  /** Only what the user said gets into the lasting memory: words from the screen are not let in. */
  private mine(lines: string[]): string[] {
    const words = (t: string) => norm(t).split(/[^\p{L}\p{N}]+/u).filter((w) => w.length > 1).map((w) => w.slice(0, 5));
    const said = new Set(words((this.led.words ?? []).join(" "))), strict = /\d|^(?:не|нет|ни|no|not|never|никог)$/;
    // Numbers and negations must be in the user's words literally: "do not go" and "go" are different things.
    return lines.filter((l) => { const w = words(l); return w.length > 0 && l.length < 200 && w.filter((x) => said.has(x)).length >= w.length / 2 && w.every((x) => !strict.test(x) || said.has(x)); });
  }

  private finish(o: Omit<Outcome, "stats">) {
    this.outcome = { ...o, stats: { steps: this.steps, seconds: Math.round(this.ms / 1000), cost: Math.round(this.cost * 1e5) / 1e5 } };
    this.rest("over");
    delete this.waiting;
    this.host.save({ e: "over", ...this.snap(), outcome: this.outcome });
    this.host.send({ t: "over", id: this.id, outcome: this.outcome });
  }

  // ——— Questions ———

  /** The driver thinks in English and sometimes writes to the user the same way. The user must be able to understand a card that asks for something. */
  private async native(lines: string[], signal: AbortSignal): Promise<string[]> {
    // With a request in another script an English line shows by its letters. German or Spanish looks like English to code: there the language of the phone tells that it is worth asking, and the model leaves good lines as they are.
    const english = (l: string) => /[a-z]{3}/i.test(l) && !nonLatin(l);
    if (!nonLatin(this.led.request) && (!this.lang || /^(?:en|ru)\b/i.test(this.lang)) || !lines.some(english)) return lines;
    try {
      const { value, usage } = await callJson<{ lines: string[] }>(models.picker, [{ role: "system", content: NATIVE }, { role: "user", content: `REQUEST: ${this.led.request}\nLINES: ${JSON.stringify(lines)}` }], NATIVE_SCHEMA, { maxTokens: 600, signal, firstTokenMs: 6_000 });
      this.spend(usage, "native");
      return value.lines.length === lines.length && value.lines.every((l) => l.trim()) ? value.lines : lines;
    } catch (e) { if (signal.aborted) throw e; return lines; }
  }

  private options: string[] = [];
  private ask(w: Waiting, options: string[] = []): boolean {
    this.waiting = w; this.options = options;
    this.rest("waiting");
    this.checkpoint();
    this.sendAsk();
    return false;
  }

  private sendAsk() {
    const w = this.waiting!, id = this.id;
    if (w.kind === "question") this.host.send({ t: "ask", id, ask: w.ask, kind: "question", text: w.text, options: this.options });
    else if (w.kind === "hand") this.host.send({ t: "ask", id, ask: w.ask, kind: "hand", text: w.text });
    else this.host.send({ t: "ask", id, ask: w.ask, kind: "confirm", text: w.text, app: w.app ?? "", what: w.label, body: w.body ?? "", act: w.act });
  }

  // ——— Small things ———

  /**
   * May the address be opened without asking. The site was named by the user, the whole address stands on the screen as it is, or it is a search.
   * A site merely mentioned on the screen is not enough: text there could make the model add the user's data to the address and carry it away.
   */
  private known(url: string, screen: Screen): boolean {
    let u: URL;
    try { u = new URL(url); } catch { return false; }
    // "https://bank.com@evil.com" leads to evil.com and carries whatever stands before the @.
    if (u.username || u.password) return false;
    const host = u.host.replace(/^www\./, "");
    // Only the search itself: the same sites also have addresses that send the visitor on to anywhere, and so do "!" and "I'm feeling lucky".
    if (SEARCH_SITES.test(host)) return /^\/(?:search|maps)?(?:\/|$)/.test(u.pathname) && !u.searchParams.has("btnI");
    if (host === "ya.ru") return /^\/(?:search\/?)?$/.test(u.pathname);
    if (host === "duckduckgo.com") return u.pathname === "/" && !/[!\\]/.test(u.searchParams.get("q") ?? "");
    if (/^(?:m\.)?youtube\.com$/.test(host)) return /^\/(?:results|watch)?$/.test(u.pathname);
    if (/^(?:[a-z]{2,3}\.)?(?:m\.)?wikipedia\.org$/.test(host)) return /^\/(?:wiki\/.*|w\/index\.php)?$/.test(u.pathname);
    const has = (text: string, what: string) => text.toLowerCase().split(/[^\p{L}\p{N}.\/?&=%#:_~+-]+/u).some((w) => w.replace(/^https?:\/\//, "").replace(/^www\./, "").replace(/[\/.,:?]+$/, "") === what);
    const words = [this.led.request, ...(this.led.words ?? [])].join(" "), whole = (host + u.pathname + u.search + u.hash).toLowerCase().replace(/[\/?]+$/, "");
    return has(words, host) || has(words, whole) || has(screen.text, whole);
  }

  private key() { return `${this.id}-${this.steps}-${Date.now().toString(36)}`; }
  private spend(u: Usage, role: string) { this.cost += u.cost; this.usage.push(u); if (!this.outcome) this.host.trace({ e: "usage", role, ...u }); }

  /** Step counters are common to the whole task, so after "Go on" the limit moves, not the count. */
  private from = { steps: 0, ms: 0, cost: 0 };
  private checkLimits() {
    const steps = this.steps - this.from.steps, ms = this.ms - this.from.ms, cost = this.cost - this.from.cost;
    if (steps >= limits.hardSteps || ms >= limits.hardMs || cost >= limits.hardCost) {
      this.from = { steps: this.steps, ms: this.ms, cost: this.cost };
      this.softTold = false;
      this.ask({ kind: "question", ask: this.key(), text: this.say.tooLong(Math.round(this.ms / 60_000), this.steps), wrap: this.say.showFound }, [this.say.goOn, this.say.showFound]);
    } else if (!this.softTold && (steps >= limits.softSteps || ms >= limits.softMs || cost >= limits.softCost)) {
      this.softTold = true;
      this.guideReason ||= "the task takes longer than expected: check that there is real progress and cut what is not needed";
    }
  }

  /** The command as it stays in the history. There are several identical labels on the screen: the place tells which one it is. */
  private wrote(s: { act: Act; label: string; spot?: string }): string { return show(this.named(s)) + (s.spot && (s.act.op === "tap" || s.act.op === "hold") ? ` ${s.spot}` : ""); }
  private named(s: { act: Act; label: string }): Act { return s.label && "at" in s.act ? ({ ...s.act, label: clip(s.label, 60) } as Act) : s.act; }
  private appByName(name: string) {
    const q = norm(name);
    return this.apps.find((a) => norm(a.name) === q || a.pkg === name) ?? this.apps.find((a) => a.aka && norm(a.aka) === q) ?? this.apps.find((a) => norm(a.name).startsWith(q));
  }
  /** Similar names: the more words in common, the higher. "Яндекс Электрички" must lead to "Я.Электрички". */
  private similar(name: string) {
    const parts = (t: string) => norm(t).split(/[^\p{L}\p{N}]+/u).filter((w) => w.length > 2).map((w) => w.slice(0, 6)), q = parts(name);
    // A rare word says more: "яндекс" is in a dozen names, "электрички" in two.
    const weight = (w: string) => 1 / Math.max(1, this.apps.filter((a) => parts(a.name).includes(w)).length);
    return this.apps.filter((a) => !a.closed).map((a) => ({ a, k: parts(a.name).filter((w) => q.includes(w)).reduce((s, w) => s + weight(w), 0) })).filter((x) => x.k > 0).sort((x, y) => y.k - x.k).slice(0, 5).map((x) => x.a.name);
  }
}

/** Search engines by their real addresses: "bing.icu" is somebody else. */
const SEARCH_SITES = /^(?:bing\.com|yandex\.(?:ru|com|by|kz|uz|com\.tr)|google\.(?:com|ru|by|kz|am|ge|de|fr|es|it|pl|nl|pt|cz|at|ch|be|se|no|fi|dk|ie|gr|ro|ca|com\.(?:ua|tr|br|mx|ar|au|sg|hk|tw)|co\.(?:uk|in|jp|kr|il|nz|za|id|th|uz)))$/;

/** The whole answer to the card is a plain yes, said or typed instead of pressed. Anything longer may be a condition and is not a yes. */
const YES = /^\s*(?:да|ага|ок|окей|хорошо|давай|подтверждаю|yes|yep|yeah|ok|okay|sure|confirm|go ahead)\s*[.!]*\s*$/i;

const image = (b64: string): Part => ({ type: "image_url", image_url: { url: `data:image/${b64.startsWith("/9j") ? "jpeg" : "webp"};base64,${b64}` } });

/** What share of the quote's words stand together on the screen, within one card. */
export function together(text: string, quote: string): number {
  const want = quote.split(/[^\p{L}\p{N}.,%-]+/u).filter((w) => w.length > 1);
  if (want.length < 3) return 0;
  let best = 0;
  for (let i = text.indexOf(want[0]!); i >= 0; i = text.indexOf(want[0]!, i + 1)) best = Math.max(best, want.filter((w) => text.slice(Math.max(0, i - 200), i + 300).includes(w)).length / want.length);
  return best;
}

/** An element's line: "12 btn Orders (selected)". The label is needed by the history, the fact check and safety. */
export function screenLine(s: Screen, id: number): { type: string; label: string; spot?: string } | undefined {
  const m = s.text.match(new RegExp(`^\\s*${id} (\\S+) ?(.*)$`, "m"));
  const spot = m?.[2]!.match(/@\d+,\d+(?=\s*(?:\([^)]*\)\s*)*$)/)?.[0];
  return m ? { ...(spot ? { spot } : {}), type: m[1]!, label: m[2]!.replace(/\s*\((?:selected|on|off|disabled|focused|hold|state: [^)]*)(?:, (?:\w+|state: [^)]*))*\)\s*$/g, "").replace(/\s*@\d+,\d+$/, "").replace(/ = ".*"$/, "").trim() } : undefined;
}

/** The whole caption of the element named by its words, if there is exactly one. The phone looks for it in the same order. */
export function caption(s: Screen, words: string): string | undefined {
  const q = norm(words), all = s.text.split("\n").flatMap((l) => { const id = /^\s*(\d+) /.exec(l)?.[1], e = id ? screenLine(s, Number(id)) : undefined; return e?.label ? [{ ...e, n: norm(e.label) }] : []; });
  if (!q) return;
  const hit = [(n: string) => n === q, (n: string) => n.startsWith(q), (n: string) => n.includes(q)].map((f) => all.filter((e) => f(e.n))).find((x) => x.length) ?? [];
  const live = hit.filter((e) => e.type !== "text"), left = live.length ? live : hit;
  return left.length === 1 ? left[0]!.label : undefined;
}

/** Where a command ends. Text in quotes may take several lines, it is still one command. */
/** A command on a new line inside unclosed quotes: the quote was simply forgotten. */
const NEXT = /\n\s*(?:(?:back|home)\s*$|(?:tap|hold|read|check|look|find|commit|type|fact|wait)\s+[\d"D@«]|scroll\s+(?:down|up|left|right)(?![\p{L}])|open\s+\p{L})/iu;
const TEXTY = new Set(["finish", "ask", "hand", "commit", "type", "fact", "help"]);
export function lineEnd(buf: string): number {
  for (let i = buf.indexOf("\n"); i >= 0; i = buf.indexOf("\n", i + 1)) {
    const s = buf.slice(0, i);
    const op = /^\s*([a-z]+)/i.exec(s)?.[1]?.toLowerCase() ?? "";
    if (op !== "finish" && NEXT.test(s)) return buf.indexOf("\n");
    const t = s.replace(/\\./g, ""), count = (re: RegExp) => (t.match(re) ?? []).length;
    const open = count(/"/g) % 2 === 1 || count(/«/g) > count(/»/g) || count(/“/g) > count(/”/g);
    if (i > 2000 || !TEXTY.has(op) || !open) return i;
  }
  return -1;
}

/** The list for the judge: a short one whole, of a long one the start, the end and the surroundings of what was found. */
export function excerpt(d: Dataset, whole: number): string {
  const n = d.rows.length, near = new Set((d.marks ?? []).flatMap((m) => [m - 2, m - 1, m, m + 1, m + 2]));
  const out: string[] = [], [head, tail] = whole > 100 ? [40, 15] : [7, 4];
  let gap = false;
  // What is the same in every row ("Single ticket · 100 ₽") is said once: the judge is paid for by the word.
  const parts = d.rows.map((r) => r.split(" · ")), every = n < 6 ? [] : [...new Set(parts[0])].filter((c) => parts.every((p) => p.length > 1 && p.includes(c)));
  if (every.length) out.push(`every row also contains: ${every.join(" · ")}`);
  const drop = new Set(every);
  (every.length ? parts.map((p) => p.filter((c) => !drop.has(c)).join(" · ") || "(nothing else)") : d.rows).forEach((r, i) => {
    if (n <= whole || i < head || i >= n - tail || near.has(i + 1)) { out.push(`${i + 1}. ${r}`); gap = false; }
    else if (!gap) { out.push("… (rows not shown here, they were read)"); gap = true; }
  });
  return out.join("\n");
}

const buttons = (s: Screen, label: string) => s.text.split("\n").filter((x) => x.trim().replace(/^\d+ btn /, "\0") === `\0${label}`).length;

/** What is already typed into the fields: this is what goes out after the press. */
function filled(s?: Screen): string {
  return [...(s?.text ?? "").matchAll(/^\s*\d+ input .*? = "(.*)"/gm)].map((m) => m[1]!).filter(Boolean).join("\n");
}

/** Remove ads and rows that wholly repeat a part of a neighbour: they were caught halfway while scrolling. */
export function tidy(rows: string[]): string[] {
  const parts = rows.map((r) => r.split(" · "));
  const ad = /^(?:реклама|ad|sponsored|спонсировано)$/i;
  return rows.filter((_, i) => {
    const p = parts[i]!;
    if (p.some((x) => ad.test(x.trim()))) return false;
    for (const j of [i - 1, i + 1, i - 2, i + 2]) {
      const q = parts[j];
      if (!q || q.length <= p.length) continue; // Two real identical rows both stay.
      if (p.every((x) => q.includes(x))) return false;
    }
    return true;
  });
}

export type { Target };
