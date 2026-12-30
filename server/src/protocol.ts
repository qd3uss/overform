// The contract between the phone and the server. The phone knows the truth about the screen, the server about the task.

/** A snapshot of the screen: numbered elements and a picture. */
export interface Screen {
  v: number;
  app: string;
  pkg: string;
  title: string;
  /** The ready list of elements, one line per element. */
  text: string;
  /** Fingerprint of the content: the same screen gives the same fingerprint. */
  hash: string;
  kb: boolean;
  loading: boolean;
  /** The screen is closed to the agent: a bank, passwords, a secure window. */
  blocked?: "private" | "secure" | "locked";
  /** webp or jpeg in base64, empty if no picture can be taken. */
  img?: string;
  now: string;
}

/** What the phone did with one command. */
export interface Result {
  n: number;
  ok: boolean;
  /** In short, what came of it. For the model. */
  note: string;
  changed?: boolean;
  /** For confirmed actions: whether the press went out. false: definitely not pressed. */
  pressed?: boolean;
  /** The whole list that was read. */
  rows?: string[];
  /** What was around the list: the date, the selected tab. */
  head?: string;
  /** The phone has already read this list from pictures by the command with this number and did not scroll through it again. */
  was?: number;
  /** Whether the start and the end of the list were reached. */
  top?: boolean;
  end?: boolean;
  /** Large pictures without a caption inside the list. */
  bare?: number;
  /** How many page pictures the phone has already sent as page messages. */
  pages?: number;
  /** A close-up of one area. */
  crop?: string;
}

export type Target = { id: number } | { text: string; /** Which of the identical ones: the nearest to this point. */ near?: { x: number; y: number } } | { x: number; y: number };

/** A command for the hands. n grows through the whole task: by it the phone never does the same thing twice. */
export type Act =
  | { op: "open"; app: string }
  | { op: "link"; url: string }
  /** sure: the user has confirmed this. Press exactly once and only on the same screen. */
  | { op: "tap"; at: Target; label?: string; sure?: true }
  | { op: "hold"; at: Target; label?: string; sure?: true }
  | { op: "type"; at: Target; text: string; enter: boolean; label?: string; sure?: true }
  | { op: "scroll"; dir: "down" | "up" | "left" | "right"; at?: Target; until?: string }
  | { op: "back" }
  | { op: "home" }
  | { op: "wait"; ms: number; text?: string }
  | { op: "read"; at?: Target; dir: "down" | "up" | "both"; until?: string; max: number; pictures?: boolean; first?: boolean; /** Read even if this list has been read already. */ again?: boolean }
  | { op: "look"; at: Target };

/** aka: the English name, when the phone shows another one. */
export interface AppInfo { name: string; pkg: string; closed?: boolean; aka?: string }

/** Phone → server. */
/** prefs: show what is remembered, drop: forget one line. */
export type Up =
  | { t: "prefs"; drop?: string }
  /** lang: the language of the phone, "ru", "en" and so on. It picks the server's own texts: Russian for "ru", English for anything else. */
  | { t: "hello"; token: string; device: string; task?: string; apps: AppInfo[]; tz: string; now: string; lang?: string }
  | { t: "draft"; text: string; screen?: { app: string; title: string; text: string } }
  | { t: "start"; id: string; epoch?: number; text: string; screen?: Screen; now: string }
  | { t: "turn"; id: string; epoch: number; results: Result[]; screen: Screen }
  /** A page of the list as a picture while the list is still scrolling: its rows have no captions. */
  | { t: "page"; id: string; epoch: number; n: number; i: number; img: string; rows: string[] }
  | { t: "pause"; id: string; epoch: number }
  /** did: the user helped by hand and did this. No field: they just stopped the agent. mid: the name of the message, the phone repeats it after a break until it hears back. */
  | { t: "resume"; id: string; epoch: number; say?: string; did?: string[]; mid?: string }
  | { t: "answer"; id: string; epoch: number; ask: string; text: string }
  | { t: "cancel"; id: string }
  | { t: "more"; id: string; text: string; epoch: number; mid?: string }
  | { t: "voice"; id: string; op: "start" | "end" | "cancel" };

export interface Table { title: string; note?: string;
  /** The day the whole table is about: YYYY-MM-DD. The phone itself opens today's one and highlights the nearest time. */
  date?: string;
  /** Column names. The cells of a row are separated by " | ". No columns: the rows as they were on the screen. */
  columns?: string[]; rows: string[] }

export interface Outcome {
  status: "done" | "partial" | "failed" | "stopped";
  /** The answer in one line. */
  headline: string;
  details: string[];
  tables: Table[];
  /** What the agent changed on the phone. */
  changes: string[];
  /** Whether it can be trusted: what confirms it. */
  proof: string;
  stats: { steps: number; seconds: number; cost: number };
}

/** Server → phone. */
export type Down =
  /** rules: the signs of irreversible buttons, the phone checks against them what it is really about to press. */
  | { t: "ready"; task?: string; rules: object }
  | { t: "prefs"; list: string[] }
  /** early: the request has only been received, there is no task yet. */
  | { t: "live"; id: string; title: string; goal?: string; at?: number; of?: number; early?: true }
  | { t: "do"; id: string; epoch: number; n: number; act: Act }
  | { t: "go"; id: string; epoch: number }
  | { t: "look"; id: string; epoch: number }
  /** What was needed is found: reading n can stop. */
  | { t: "enough"; id: string; epoch: number; n: number }
  | { t: "ask"; id: string; ask: string; kind: "question"; text: string; options: string[] }
  /** act: what is about to be done. The phone finds the target on the live screen and shows its real caption; what and body are only what the server knows. */
  | { t: "ask"; id: string; ask: string; kind: "confirm"; text: string; app: string; what: string; body: string; act: Act }
  | { t: "ask"; id: string; ask: string; kind: "hand"; text: string }
  | { t: "over"; id: string; outcome: Outcome }
  | { t: "lost"; id: string }
  | { t: "trouble"; id: string; text: string }
  | { t: "heard"; id: string; text: string; final: boolean; error?: true }
  | { t: "denied" };
