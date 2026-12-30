// Speech: the phone sends sound, the server returns text along the way and the final one at the end.
import { transcribe } from "./llm.ts";
import { models } from "./config.ts";

const RATE = 16_000, BYTES = 2;
const sec = (n: number) => n * RATE * BYTES;
/** Below this it is a room without speech: speech near a phone in the hand is several times louder. */
const SILENT = 140;

export function wav(pcm: Buffer): Buffer {
  const h = Buffer.alloc(44);
  h.write("RIFF", 0); h.writeUInt32LE(36 + pcm.length, 4); h.write("WAVEfmt ", 8); h.writeUInt32LE(16, 16); h.writeUInt16LE(1, 20); h.writeUInt16LE(1, 22);
  h.writeUInt32LE(RATE, 24); h.writeUInt32LE(RATE * BYTES, 28); h.writeUInt16LE(BYTES, 32); h.writeUInt16LE(16, 34); h.write("data", 36); h.writeUInt32LE(pcm.length, 40);
  return Buffer.concat([h, pcm]);
}

/** Loudness of a chunk: the mean absolute value. */
export function level(pcm: Buffer): number {
  let s = 0; const n = pcm.length >> 1;
  for (let i = 0; i < n; i += 4) s += Math.abs(pcm.readInt16LE(i * 2));
  return n ? s / (n / 4) : 0;
}

/** The quietest place after from: a long dictation is cut there so as not to recognise everything again. */
export function quietest(pcm: Buffer, from: number): number {
  const w = sec(0.3) & ~1;
  let best = from, min = Infinity;
  for (let i = from; i + w <= pcm.length; i += w / 2) { const l = level(pcm.subarray(i, i + w)); if (l < min) { min = l; best = i + w / 2; } }
  return best & ~1;
}

export class Voice {
  private done = "";
  private pcm = Buffer.alloc(0);
  private heardBytes = 0;
  private lastText = "";
  /** The full text before the last cut: if the tail cannot be recognised, what the user has already seen is not lost. */
  private shown = "";
  private quietFor = 0;
  private busy = false;
  private current: Promise<void> = Promise.resolve();
  private over = false;
  private emit: (text: string, final: boolean, error?: true) => void;
  /** What language to expect. Empty: the model finds out by itself. */
  private lang: string;

  private spend: (cost: number) => void;

  constructor(emit: (text: string, final: boolean, error?: true) => void, lang = "", spend: (cost: number) => void = () => {}) { this.emit = emit; this.lang = lang; this.spend = spend; }

  push(chunk: Buffer) {
    if (this.over) return;
    this.pcm = Buffer.concat([this.pcm, chunk]);
    if (this.pcm.length > sec(180)) return void this.end();
    if (!this.busy && this.pcm.length - this.heardBytes >= sec(1.1)) this.current = this.partial();
  }

  private async partial() {
    this.busy = true;
    try {
      const upto = this.pcm.length, fresh = this.pcm.subarray(this.heardBytes, upto);
      this.heardBytes = upto;
      if (level(fresh) < SILENT) {
        // The user is thinking. A long silence is not kept: it carries no words, costs money and breeds invented phrases.
        this.quietFor += fresh.length;
        if (this.quietFor > sec(3) || (!this.lastText && !this.done)) { this.pcm = this.pcm.subarray(0, Math.max(0, upto - fresh.length)); this.heardBytes = this.pcm.length; }
        return;
      }
      this.quietFor = 0; // Silence: the text has not changed.
      const text = await this.recognise(this.pcm.subarray(0, upto));
      this.lastText = text;
      this.shown = this.join(text);
      if (this.over) return;
      this.emit(this.join(text), false);
      if (upto > sec(14)) {
        const cut = quietest(this.pcm.subarray(0, upto), sec(7));
        const head = await this.recognise(this.pcm.subarray(0, cut));
        if (this.over) return;
        this.done = this.join(head);
        this.pcm = this.pcm.subarray(cut);
        this.heardBytes = Math.max(0, this.heardBytes - cut);
        this.lastText = "";
      }
    } catch (e) { console.error("speech", (e as Error).message); /* the next chunk will try again */ } finally { this.busy = false; }
  }

  async end() {
    if (this.over) return;
    this.over = true;
    // After the last chunk there is silence, and it is already being recognised: wait for it instead of asking the same thing again.
    const rest = this.pcm.subarray(this.heardBytes), quiet = level(rest) < SILENT;
    if (this.busy && quiet) await this.current;
    let text = this.lastText, failed = false;
    try {
      if (this.pcm.length > sec(0.25) && (!text || !quiet)) text = await this.recognise(this.pcm);
    } catch (e) { failed = true; console.error("speech", (e as Error).message); }
    // The last draft remains; if there is none either, the user must learn that they were not heard.
    const now = this.join(text), all = failed && this.shown.length > now.length ? this.shown : now;
    if (failed && !all) this.emit("", true, true); else this.emit(all, true);
  }

  /** Nobody needs the text any more: do not go on paying for it. */
  cancel() { this.over = true; this.ctl.abort(new Error("cancelled")); }
  private ctl = new AbortController();

  private join(tail: string) { return [this.done, tail].filter(Boolean).join(" ").trim(); }

  private async recognise(pcm: Buffer): Promise<string> {
    let last: unknown;
    for (const m of models.speech) {
      try { const r = await transcribe(wav(pcm), m, this.ctl.signal, this.lang.split(/[-_]/)[0] || undefined); this.spend(r.cost); return r.text; } catch (e) { last = e; if (this.ctl.signal.aborted) break; }
    }
    throw last;
  }
}
