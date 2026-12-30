// The driver's language: one command per line. Parsing is tolerant but loses nothing silently.
import type { Act, Target } from "./protocol.ts";

/** Commands that stay on the server: memory, people, the end. */
export type Mind =
  | { op: "fact"; text: string; quote: string }
  | { op: "check"; goal: number }
  | { op: "ask"; text: string; options: string[] }
  | { op: "hand"; text: string }
  | { op: "help"; text: string }
  | { op: "find"; data: number; text: string }
  | { op: "finish"; text: string };

/** why: text for the confirmation card. query: what to look for in the list that was read. */
export type Command = { kind: "act"; act: Act; why?: string; query?: string } | { kind: "mind"; mind: Mind };
export type Line = { kind: "think"; text: string } | Command | { kind: "bad"; raw: string; why: string };

/** A string in quotes of any kind; \" and line breaks \n are allowed inside. */
const Q = String.raw`(?:"((?:[^"\\]|\\.)*)"|«([^»]*)»|“([^”]*)”)`;
const unq = (m: RegExpMatchArray, i: number) => (m[i] ?? m[i + 1] ?? m[i + 2] ?? "").replace(/\\n/g, "\n").replace(/\\(["\\])/g, "$1");

function target(s: string): { at: Target; rest: string } | undefined {
  s = s.trim();
  let m = s.match(/^\[?#?(\d+)\]?(?!\s*[,;]\s*\d)(?![\p{L}\d]|\.\d)/u);
  if (m) return { at: { id: Number(m[1]) }, rest: s.slice(m[0].length) };
  m = s.match(/^@?\(?\s*(\d+(?:\.\d+)?)\s*[,;]\s*(\d+(?:\.\d+)?)\s*\)?/);
  if (m) return { at: { x: Number(m[1]), y: Number(m[2]) }, rest: s.slice(m[0].length) };
  m = s.match(/^"@(\d+),\s*(\d+)"/);
  if (m) return { at: { x: Number(m[1]), y: Number(m[2]) }, rest: s.slice(m[0].length) };
  m = s.match(new RegExp("^" + Q));
  if (m) {
    const near = s.slice(m[0].length).match(/^\s*@(\d+)\s*[,;]\s*(\d+)/);
    // The place slipped inside the quotes.
    const within = near ? null : unq(m, 1).match(/^(.*\S)\s+@(\d+)\s*,\s*(\d+)$/);
    if (within) return { at: { text: within[1]!, near: { x: Number(within[2]), y: Number(within[3]) } }, rest: s.slice(m[0].length) };
    return { at: { text: unq(m, 1), ...(near ? { near: { x: Number(near[1]), y: Number(near[2]) } } : {}) }, rest: s.slice(m[0].length + (near?.[0].length ?? 0)) };
  }
}

const DIRS = { down: "down", up: "up", left: "left", right: "right", вниз: "down", вверх: "up", влево: "left", вправо: "right" } as const;

export function parseLine(raw: string): Line | undefined {
  // Now and then the model drops service tags into the answer: they are neither a thought nor a command.
  let s = raw.trim().replace(/<\/?[a-z_]+>(?:\d+<\/[a-z_]+>)?/g, "").trim();
  if (s === ">") return;
  if (!s || /^```/.test(s)) return;
  s = s.replace(/^[-*•]\s+(?=[a-z]+\b)/i, "").replace(/^`(.*)`$/, "$1").replace(/^(?:cmd|action|команда)\s*:\s*/i, "");
  const think = s.match(/^(?:>|think:|thought:|мысль:)\s*(.*)$/i);
  // A command under the thought sign is still a command if there is nothing else on the line.
  if (think && !/^(?:(?:tap|hold|check)\s+(?:\d+|"[^"]*"|@\d+,\d+)|type\s+\d+\s+"[^"]*"(?:\s+enter)?)$/i.test(think[1]!.trim())) return { kind: "think", text: think[1]!.trim() };
  if (think) s = think[1]!.trim();

  const m = s.match(/^([a-z]+)(?:\s+|$)([\s\S]*)$/i);
  const op = m?.[1]?.toLowerCase();
  const rest = m?.[2]?.trim() ?? "";
  const bad = (why: string): Line => ({ kind: "bad", raw: raw.trim().slice(0, 200), why });
  const act = (a: Act, more: { why?: string; query?: string } = {}): Line => ({ kind: "act", act: a, ...more });
  const mind = (x: Mind): Line => ({ kind: "mind", mind: x });

  switch (op) {
    case "open": {
      const q = rest.match(new RegExp("^" + Q));
      const app = (q ? unq(q, 1) : rest).trim();
      if (!app) return bad("open needs an app name");
      return /^https?:\/\//i.test(app) ? act({ op: "link", url: app }) : act({ op: "open", app });
    }
    case "link": { const url = rest.replace(/^["«“]|["»”]$/g, ""); return /^[a-z][a-z0-9+.-]*:/i.test(url) ? act({ op: "link", url }) : bad("link needs a full address"); }
    case "tap": case "click": case "hold": {
      const t = target(rest) ?? (rest && rest.length < 60 ? { at: { text: rest } } : undefined);
      if (!t) return bad(`${op} needs an element number`);
      return act({ op: op === "hold" ? "hold" : "tap", at: t.at });
    }
    case "commit": {
      const t = target(rest);
      const q = t?.rest.trim().match(new RegExp("^" + Q));
      if (!t || !q) return bad('commit needs an element number and text for the user: commit 12 "what will happen"');
      return act({ op: "tap", at: t.at }, { why: unq(q, 1) });
    }
    case "type": {
      const t = target(rest);
      const q = t?.rest.trim().match(new RegExp("^" + Q + "\\s*(enter)?", "i"));
      if (!t || !q) return bad('type needs an element number and text in quotes: type 5 "text" enter');
      return act({ op: "type", at: t.at, text: unq(q, 1), enter: !!q[4] });
    }
    case "scroll": {
      const d = rest.match(/^(down|up|left|right|вниз|вверх|влево|вправо)(?![\p{L}\p{N}])\s*(.*)$/iu);
      const alt = d ? undefined : rest.match(/^(.*?)\s+(down|up|left|right)$/i);
      const dir = DIRS[(d?.[1] ?? alt?.[2] ?? "").toLowerCase() as keyof typeof DIRS];
      if (!dir) return bad("scroll needs a direction: scroll down 7");
      const tail = d?.[2] ?? alt?.[1] ?? "";
      const u = tail.match(new RegExp("until\\s+" + Q, "i")), edge = /\buntil\s+(?:the\s+)?(?:end|start|top|bottom)\b/i;
      const t = target(tail.replace(new RegExp("until\\s+" + Q, "i"), "").replace(edge, ""));
      return act({ op: "scroll", dir, ...(t ? { at: t.at } : {}), ...(u ? { until: unq(u, 1) } : edge.test(tail) ? { until: "end" } : {}) });
    }
    case "back": return act({ op: "back" });
    case "home": return act({ op: "home" });
    case "wait": {
      const q = rest.match(new RegExp("^" + Q));
      const sec = Number(rest.match(/(\d+(?:\.\d+)?)\s*(?:s|sec|с)?\s*$/)?.[1] ?? (q ? 6 : 2));
      return act({ op: "wait", ms: Math.min(Math.max(sec, 0.3), 20) * 1000, ...(q ? { text: unq(q, 1) } : {}) });
    }
    case "read": {
      // Quotes in read are always a question, not the name of a list.
      const t = /^(?:(?:down|up|both|first|pictures?)\b|["«“])/i.test(rest) ? undefined : target(rest);
      const tail = (t ? t.rest : rest).trim();
      const stop = new RegExp("until\\s+" + Q, "i"), u = tail.match(stop), q = tail.replace(stop, "").match(new RegExp(Q));
      // Settings are looked for outside the quotes: a word from the question must not change the direction.
      const words = tail.replace(new RegExp(Q, "g"), "");
      const dir = (words.match(/\b(down|up|both)\b/i)?.[1]?.toLowerCase() ?? "both") as "down" | "up" | "both";
      return act({ op: "read", dir, max: 16, ...(/\bpictures?\b/i.test(words) ? { pictures: true } : {}), ...(q && /\bfirst\b/i.test(words) ? { first: true } : {}), ...(t ? { at: t.at } : {}), ...(u ? { until: unq(u, 1) } : {}) }, q ? { query: unq(q, 1) } : {});
    }
    case "look": case "zoom": {
      const t = target(rest);
      return t ? act({ op: "look", at: t.at }) : bad("look needs an element number or a point");
    }
    case "fact": {
      const q = rest.match(new RegExp("^" + Q)), form = 'fact "meaning" << "exact words from the screen", or << pic if it is only on the picture';
      if (!q) return bad(`fact needs text in quotes: ${form}`);
      // The source is mandatory: without it an invention would look like something read from the picture.
      const from = rest.slice(q[0].length).replace(/^\s*(?:<<|<-|from\b|:|\|)?\s*/i, "").trim(), w = from.match(new RegExp("^" + Q));
      const quote = w ? unq(w, 1) : from;
      return quote ? mind({ op: "fact", text: unq(q, 1), quote: /^pic(?:ture)?\b/i.test(quote) ? "" : quote }) : bad(`fact needs its source: ${form}`);
    }
    case "check": { const n = Number(rest.match(/\d+/)?.[0]); return n ? mind({ op: "check", goal: n }) : bad("check needs a goal number"); }
    case "ask": {
      const all = [...rest.matchAll(new RegExp(Q, "g"))].map((x) => unq(x, 1)).filter(Boolean);
      return all.length ? mind({ op: "ask", text: all[0]!, options: all.slice(1, 5) }) : rest ? mind({ op: "ask", text: rest, options: [] }) : bad("ask needs a question");
    }
    case "find": {
      const f = rest.match(new RegExp("^D?(\\d+)\\s*" + Q, "i"));
      return f ? mind({ op: "find", data: Number(f[1]), text: unq(f, 2) }) : bad('find needs a list and a question: find D1 "what"');
    }
    case "hand": case "handover": case "help": case "finish": case "done": {
      const q = rest.match(new RegExp("^" + Q));
      const text = (q ? unq(q, 1) : rest).trim();
      return mind({ op: op === "handover" ? "hand" : op === "done" ? "finish" : op, text } as Mind);
    }
  }
  // A Latin word at the start looks like a mistyped command; the rest is a thought without its sign.
  if (op && /^(press|touch|swipe|input|enter|select|launch|goto|navigate|close|clear|confirm|note|submit|drag|long)\b/.test(op)) return bad(`unknown command "${op}"`);
  return { kind: "think", text: s };
}

/** The canonical form of a command for the history: numbers from past screens mean nothing without a label. */
export function show(a: Act): string {
  const at = (t?: Target, label?: string) => !t ? "" : label ? JSON.stringify(label) : "id" in t ? `#${t.id}` : "text" in t ? JSON.stringify(t.text) + (t.near ? ` @${t.near.x},${t.near.y}` : "") : `@${t.x},${t.y}`;
  switch (a.op) {
    case "open": return `open ${a.app}`;
    case "link": return `link ${a.url}`;
    case "tap": case "hold": return `${a.op} ${at(a.at, a.label)}`;
    case "type": return `type ${at(a.at, a.label)} ${JSON.stringify(a.text)}${a.enter ? " enter" : ""}`;
    case "scroll": return `scroll ${a.dir}${a.until ? ` until ${JSON.stringify(a.until)}` : ""}`;
    case "wait": return a.text ? `wait ${JSON.stringify(a.text)}` : `wait ${a.ms / 1000}`;
    case "read": return `read ${a.dir}${a.first ? " first" : ""}${a.pictures ? " pictures" : ""}${a.until ? ` until ${JSON.stringify(a.until)}` : ""}`;
    case "look": return `look ${at(a.at)}`;
    default: return a.op;
  }
}
