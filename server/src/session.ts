// One connected device: one live task, the voice, a draft of the plan.
import { models } from "./config.ts";
import { callJson, warm, type Msg, type Part, type Usage } from "./llm.ts";
import { norm } from "./ledger.ts";
import { PLANNER, PLAN_SCHEMA, type Plan } from "./prompts.ts";
import type { AppInfo, Down, Screen, Up } from "./protocol.ts";
import { rules } from "./safety.ts";
import { sayIn } from "./say.ts";
import { Store } from "./store.ts";
import { Task, type Host } from "./task.ts";
import { Voice } from "./voice.ts";

type Planned = { value: Plan; usage: Usage };
type ScreenNow = { app: string; title: string; text: string; blocked?: string };

/** Beginnings of words that are in the names of many apps or in ordinary speech. */
const GENERIC = new Set(["яндек", "yande", "googl", "samsu", "онлай", "onlin", "банк", "bank", "mobil", "мобил", "прило", "сообщ", "messa", "коше", "кошел", "walle", "парол", "passw", "pass", "cash"]);

export class Session {
  private store: Store;
  private out?: (m: Down) => void;
  private apps: AppInfo[] = [];
  private tz = "";
  /** The language of the phone, as its hello gave it. */
  private lang = "";
  private task?: Task;
  private planning?: { id: string; ctl: AbortController; epoch: number; screen?: Screen };
  /** The last words of the user that came with a name: after a break the phone repeats them. */
  private heard = "";
  private voice?: { id: string; v: Voice };
  private drafts = new Map<string, { at: number; plan: Promise<Planned> }>();
  /** What was on the screen when the user began to speak: "answer him" makes no sense without it. */
  private under?: ScreenNow;
  private draftCount = 0;
  /** Dictation and drafts of the plan are paid for before there is a task: the next one takes it over. */
  private spoken = 0;

  constructor(store: Store) { this.store = store; }

  /** The phone's previous connection may not have closed yet: only the latest one is listened to. */
  owns(out: (m: Down) => void) { return this.out === out; }

  attach(out: (m: Down) => void, hello: Extract<Up, { t: "hello" }>) {
    this.out = out; this.apps = hello.apps; this.tz = hello.tz; this.lang = typeof hello.lang === "string" ? hello.lang : "";
    void warm();
    if (this.task?.state === "over" && this.task.id !== hello.task) delete this.task;
    this.send({ t: "ready", ...(this.task ? { task: this.task.id } : {}), rules });
  }
  detach(out: (m: Down) => void) { if (this.out === out) { delete this.out; this.voice?.v.cancel(); delete this.voice; } }

  audio(chunk: Buffer) { this.voice?.v.push(chunk); }

  async on(m: Up) {
    switch (m.t) {
      case "hello": return;
      case "prefs": if (m.drop) this.store.forget(m.drop); return this.send({ t: "prefs", list: this.store.prefs() });
      case "voice":
        if (m.op === "start") { this.draftCount = 0; this.voice?.v.cancel(); this.voice = { id: m.id, v: new Voice((text, final, error) => this.send({ t: "heard", id: m.id, text, final, ...(error ? { error } : {}) }), this.lang, (c) => this.spoke(c)) }; }
        else if (this.voice?.id === m.id) { if (m.op === "end") void this.voice.v.end(); else { this.voice.v.cancel(); delete this.voice; } }
        return;
      case "draft":
        // While the user is speaking, the plan is prepared silently. Nothing is pressed on the phone.
        if (m.screen) this.under = m.screen;
        if (m.text.trim().length > 7 && this.draftCount < 6 && !this.drafts.has(this.draftKey(m.text, this.under))) { this.draftCount++; this.plan(m.text, this.under).catch(() => {}); }
        return;
      case "start": return this.start(m);
    }
    // Stopped before the plan was ready: there is no task yet, the phone will start it anew.
    if (this.planning?.id === m.id) { if (m.t === "pause" || m.t === "cancel") { this.planning.ctl.abort(); delete this.planning; } return; }
    const t = this.find(m.id);
    if (!t && (m.t === "pause" || m.t === "page")) return;
    if (!t) return this.send({ t: "lost", id: m.id });
    switch (m.t) {
      case "turn":
        if (t.state === "planning") return;
        return t.turn(m.epoch, m.results, m.screen);
      case "page": return t.page(m.epoch, m.n, m.i, m.img, m.rows);
      case "pause": return t.pause(m.epoch);
      case "resume":
        if (this.again(m.mid)) return t.reattach(m.epoch);
        // The task managed to finish while offline: the user needs the result, not another round.
        // The pause may not have reached us: what the user said or did meanwhile must not be lost.
        if (t.state === "over" || (t.state !== "paused" && !m.say && !m.did?.length)) return t.reattach(m.epoch);
        return t.resume(m.epoch, m.say, m.did);
      case "answer": return t.answer(m.epoch, m.ask, m.text);
      case "cancel": return t.cancel();
      case "more": return this.again(m.mid) ? t.reattach(m.epoch) : t.more(m.epoch, m.text);
    }
  }

  private again(mid?: string): boolean { if (mid && mid === this.heard) return true; if (mid) this.heard = mid; return false; }

  private spoke(cost: number) { if (this.task && this.task.state !== "over") this.task.cost += cost; else this.spoken += cost; }

  private send(m: Down) { this.out?.(m); }

  private host(id: string): Host {
    return {
      send: (m) => { this.send(m); if (m.t === "over") this.store.flush(id); },
      save: (e) => this.store.save(id, e),
      trace: (e) => { this.store.trace(id, e); if (process.env.LOG) log(e); },
      remember: (l) => this.store.remember(l),
    };
  }

  private find(id: string): Task | undefined {
    if (this.task?.id === id) return this.task;
    const saved = this.store.load(id);
    if (!saved) return;
    this.task = Task.restore(id, this.host(id), this.apps, { ...saved, lang: saved.lang || this.lang });
    if (saved.outcome) { this.task.outcome = saved.outcome; this.task.state = "over"; }
    return this.task;
  }

  private thinking(id: string) { this.send({ t: "live", id, title: sayIn(this.lang).thinking, early: true }); }

  private async start(m: Extract<Up, { t: "start" }>) {
    // The phone repeated the request after a break: no second task is created.
    if (this.planning?.id === m.id) { this.planning.epoch = m.epoch ?? 0; if (m.screen) this.planning.screen = m.screen; return this.thinking(m.id); }
    const same = this.find(m.id);
    if (same) return same.reattach(m.epoch ?? 0);
    if (this.task && this.task.state !== "over") this.task.cancel();
    delete this.task;
    this.planning?.ctl.abort();
    const ctl = new AbortController();
    const now = (this.planning = { id: m.id, ctl, epoch: m.epoch ?? 0, ...(m.screen ? { screen: m.screen } : {}) } as NonNullable<Session["planning"]>);
    this.draftCount = 0;
    this.thinking(m.id);
    try {
      const draft = this.drafts.get(this.draftKey(m.text, m.screen));
      const { value: plan, usage } = await (draft && Date.now() - draft.at < 180_000 ? draft.plan : this.plan(m.text, m.screen));
      if (ctl.signal.aborted) return;
      // It is known which app to open, so there is a place to look: the user is not asked what the screen can answer.
      if (plan.ask && plan.apps.length) { plan.advice = `${plan.advice} If the phone itself does not show it, ask the user: ${plan.ask.text}`.trim(); plan.ask = null; }
      const t = (this.task = new Task(m.id, this.host(m.id), this.apps, this.lang));
      t.cost = this.spoken; this.spoken = 0;
      t.begin(m.text, plan, m.now);
      this.store.trace(m.id, { e: "usage", role: "planner", ...usage });
      if (process.env.LOG) log({ e: "plan", plan });
      // From here the engine owns the task: pause and cancel must reach it and not the draft of the plan.
      delete this.planning;
      if (plan.impossible) return t.refuse(plan.impossible);
      if (plan.ask) return t.firstQuestion(plan.ask.text, plan.ask.options);
      // The connection may have broken while the plan was being made: the phone counts from its latest epoch.
      if (now.screen) return await t.turn(now.epoch, [], now.screen);
      t.epoch = now.epoch;
      this.send({ t: "look", id: m.id, epoch: now.epoch });
    } catch (e) {
      if (ctl.signal.aborted) return;
      console.error("start", (e as Error).message);
      this.send({ t: "trouble", id: m.id, text: sayIn(this.lang).noModel });
    } finally { this.drafts.clear(); delete this.under; if (this.planning?.ctl === ctl) delete this.planning; }
  }

  /** "Answer him" over another app is another task. */
  private draftKey(text: string, screen?: Screen | ScreenNow) { return `${norm(text)}|${screen && !screen.blocked ? screen.app : ""}`; }

  private plan(text: string, screen?: Screen | ScreenNow): Promise<Planned> {
    const prefs = this.store.prefs();
    const now = new Intl.DateTimeFormat(this.lang === "ru" ? "ru-RU" : "en-GB", { timeZone: this.tz || "UTC", dateStyle: "full", timeStyle: "short" }).format(new Date());
    // Banks and passwords stay out of the list: the model has no need to know which ones there are. An app the user names is opened up by that very request, and "Google Maps" does not name Google Wallet.
    const words = (t: string) => norm(t).split(/[^\p{L}\p{N}]+/u).filter((w) => w.length > 3).map((w) => w.slice(0, 5)), asked = new Set(words(text)), sms = /(?<!\p{L})(?:sms|смс)/iu.test(text);
    const named = (a: AppInfo) => sms && /messaging/.test(a.pkg) || [a.name, a.aka ?? ""].some((n) => { const own = words(n).filter((w) => !GENERIC.has(w)); return own.length > 0 && own.every((w) => asked.has(w)); });
    const content: Part[] = [
      { type: "text", text: `INSTALLED APPS\n${this.apps.filter((a) => !a.closed || named(a)).map((a) => a.name).join(", ")}` },
      { type: "text", text: `${prefs.length ? `KNOWN ABOUT THE USER\n${prefs.map((p) => `- ${p}`).join("\n")}\n\n` : ""}NOW ${now}\n${screen && !screen.blocked ? `ON THE SCREEN NOW: ${screen.app}${screen.title ? ` / ${screen.title}` : ""}\n${screen.text.slice(0, 1500)}\n\n` : ""}REQUEST\n${text}` },
    ];
    const messages: Msg[] = [{ role: "system", content: PLANNER }, { role: "user", content }];
    const p = callJson<Plan>(models.planner, messages, PLAN_SCHEMA, { maxTokens: 2500, session: "plan", firstTokenMs: 20_000 }).then((r) => { this.spoke(r.usage.cost); return { value: r.value, usage: r.usage }; });
    const key = this.draftKey(text, screen);
    this.drafts.set(key, { at: Date.now(), plan: p });
    p.catch(() => this.drafts.delete(key));
    return p;
  }
}

function log(e: any) {
  if (e.e === "step") console.log(`— ${e.step} [${e.app}] ${e.usage?.ms}ms ttft ${e.usage?.ttft} in ${e.usage?.in}/${e.usage?.cached} out ${e.usage?.out}\n${e.said.join("\n")}${e.notes.length ? "\n! " + e.notes.join("\n! ") : ""}`);
  else if (e.e !== "usage" && e.e !== "ask") console.log(JSON.stringify(e).slice(0, 1500));
}
