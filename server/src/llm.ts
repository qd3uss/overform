// A thin OpenRouter client: streaming, fallback providers, accounting of money and cache.
import { Agent, fetch } from "undici";

const dispatcher = new Agent({ keepAliveTimeout: 240_000, keepAliveMaxTimeout: 600_000, connections: 8, allowH2: true });
const BASE = process.env.LLM_BASE ?? "https://openrouter.ai/api/v1";

export type Part = { type: "text"; text: string; cache_control?: { type: "ephemeral" } } | { type: "image_url"; image_url: { url: string } };
export type Msg = { role: "system" | "user" | "assistant"; content: string | Part[] };

/** A model together with how to call it. Changed only here and through environment variables. */
export interface ModelSpec {
  id: string;
  /** Providers in order. The first one holds the cache, the rest are spares. */
  order?: string[];
  sort?: "latency" | "throughput" | "price";
  /** undefined: no reasoning. */
  effort?: "none" | "minimal" | "low" | "medium" | "high";
  /** Claude needs an explicit cache mark, with the others it works by itself. */
  explicitCache?: boolean;
  tier?: "priority";
  maxPrice?: { prompt: number; completion: number };
}

export interface Usage { in: number; cached: number; out: number; cost: number; ms: number; ttft: number; provider: string; model: string; /** The answer was cut off by length. */ cut?: true }

export class LlmError extends Error {
  retryable: boolean;
  constructor(message: string, retryable: boolean) { super(message); this.retryable = retryable; }
}

export interface CallOptions {
  session?: string;
  maxTokens: number;
  json?: object;
  signal?: AbortSignal;
  onText?: (chunk: string) => void;
  /** How long to wait for the first word before the attempt counts as dead. */
  firstTokenMs?: number;
}

export async function call(spec: ModelSpec, messages: Msg[], o: CallOptions): Promise<{ text: string; usage: Usage }> {
  const started = performance.now();
  const ctl = new AbortController();
  const abort = () => ctl.abort(o.signal?.reason);
  if (o.signal?.aborted) throw o.signal.reason;
  o.signal?.addEventListener("abort", abort, { once: true });
  let timedOut = false;
  let timer = setTimeout(() => { timedOut = true; ctl.abort(); }, o.firstTokenMs ?? 12_000);

  try {
    const effort = spec.effort ?? "none";
    const body: Record<string, unknown> = {
      model: spec.id,
      messages,
      stream: true,
      max_tokens: o.maxTokens,
      usage: { include: true },
      reasoning: effort === "none" ? { enabled: false } : { effort, exclude: true },
      provider: {
        ...(spec.order ? { order: spec.order } : {}),
        ...(spec.sort && !spec.order ? { sort: spec.sort } : {}),
        ...(spec.maxPrice ? { max_price: spec.maxPrice } : {}),
        allow_fallbacks: true,
        data_collection: "deny",
      },
    };
    if (spec.tier) body.service_tier = spec.tier;
    if (o.session) { body.session_id = o.session; body.prompt_cache_key = o.session; }
    if (o.json) body.response_format = { type: "json_schema", json_schema: { name: "reply", strict: true, schema: o.json } };

    let res;
    try {
      res = await fetch(`${BASE}/chat/completions`, {
        method: "POST", dispatcher, signal: ctl.signal,
        headers: { "Authorization": `Bearer ${process.env.OVERFORM_KEY}`, "Content-Type": "application/json" },
        body: JSON.stringify(body),
      });
    } catch (e) {
      if (o.signal?.aborted) throw o.signal.reason;
      throw new LlmError(timedOut ? "no answer from the model" : `network: ${(e as Error).message}`, true);
    }
    if (!res.ok || !res.body) {
      const t = (await res.text()).slice(0, 400);
      throw new LlmError(`${res.status} ${t}`, res.status === 429 || res.status >= 500 || res.status === 408);
    }

    let text = "", buf = "", ttft = 0, provider = "", cut = false;
    let raw: any;
    const dec = new TextDecoder();
    try {
      for await (const chunk of res.body) {
        buf += dec.decode(chunk as Uint8Array, { stream: true });
        let nl;
        while ((nl = buf.indexOf("\n")) >= 0) {
          const line = buf.slice(0, nl).trim();
          buf = buf.slice(nl + 1);
          if (!line.startsWith("data:")) continue;
          const data = line.slice(5).trim();
          if (data === "[DONE]") continue;
          const d = JSON.parse(data);
          if (d.error) throw new LlmError(`${d.error.code ?? ""} ${d.error.message ?? "model error"}`, true);
          provider ||= d.provider ?? "";
          if (d.usage) raw = d.usage;
          const why = d.choices?.[0]?.finish_reason;
          if (why === "length") cut = true;
          const delta = d.choices?.[0]?.delta;
          if (!delta) continue;
          // Reasoning is a sign of life too: extend the wait.
          clearTimeout(timer);
          timer = setTimeout(() => { timedOut = true; ctl.abort(); }, 20_000);
          if (delta.content) {
            ttft ||= performance.now() - started;
            text += delta.content;
            o.onText?.(delta.content);
          }
          // The answer is finished: hand over the last command at once, the bill for the request comes later as a separate chunk.
          if (why === "stop" && text) o.onText?.("\n");
        }
      }
    } catch (e) {
      if (o.signal?.aborted) throw o.signal.reason;
      if (e instanceof LlmError) throw e;
      throw new LlmError(timedOut ? "the model went silent" : `the stream broke: ${(e as Error).message}`, true);
    }
    const usage: Usage = {
      in: raw?.prompt_tokens ?? 0, cached: raw?.prompt_tokens_details?.cached_tokens ?? 0, out: raw?.completion_tokens ?? 0,
      cost: raw?.cost ?? 0, ms: Math.round(performance.now() - started), ttft: Math.round(ttft), provider, model: spec.id, ...(cut ? { cut: true as const } : {}),
    };
    return { text, usage };
  } finally {
    clearTimeout(timer);
    o.signal?.removeEventListener("abort", abort);
  }
}

/** The same request to several models in turn. A break after the answer has begun is not silently retried: the caller decides. */
export async function callWithFallback(specs: ModelSpec[], messages: Msg[], o: CallOptions & { onRetry?: (e: Error) => void; /** The answer has begun but nothing is done yet: it is safe to ask again. */ restart?: () => boolean }) {
  let last: unknown;
  const dead = new Set<ModelSpec>();
  for (const [i, spec] of [specs[0]!, ...specs].entries()) {
    if (dead.has(spec)) continue;
    let emitted = false;
    try {
      const { onText, restart: _r, onRetry: _o, ...rest } = o;
      return await call(spec, messages, { ...rest, ...(onText ? { onText: (c: string) => { emitted = true; onText(c); } } : {}) });
    } catch (e) {
      if (o.signal?.aborted) throw e;
      last = e;
      if (emitted && !o.restart?.()) throw e;
      o.onRetry?.(e as Error);
      if (e instanceof LlmError && !e.retryable) dead.add(spec);
      await new Promise((r) => setTimeout(r, 150 * i));
    }
  }
  throw last;
}

export function parseJson<T>(text: string): T {
  const s = text.indexOf("{"), e = text.lastIndexOf("}");
  if (s < 0 || e < s) throw new LlmError(`answer without JSON: ${text.slice(0, 120)}`, true);
  try { return JSON.parse(text.slice(s, e + 1)) as T; } catch { throw new LlmError(`broken JSON: ${text.slice(-120)}`, true); }
}

/** An answer by a schema. A broken answer is a reason to ask the next model, not to crash. */
export async function callJson<T>(specs: ModelSpec[], messages: Msg[], schema: object, o: CallOptions): Promise<{ value: T; usage: Usage }> {
  let last: unknown;
  for (const spec of specs.concat(specs[0]!)) {
    try {
      const { text, usage } = await call(spec, messages, { ...o, json: schema });
      return { value: parseJson<T>(text), usage };
    } catch (e) {
      if (o.signal?.aborted) throw e;
      last = e;
    }
  }
  throw last;
}

export async function transcribe(wav: Buffer, model: string, signal?: AbortSignal, lang?: string): Promise<{ text: string; cost: number }> {
  const res = await fetch(`${BASE}/audio/transcriptions`, {
    method: "POST", dispatcher, signal: signal ?? AbortSignal.timeout(Math.round(5_000 + wav.length / 320)), // The answer usually takes a second: a stuck request is quicker to repeat with the spare model.
    headers: { "Authorization": `Bearer ${process.env.OVERFORM_KEY}`, "Content-Type": "application/json" },
    body: JSON.stringify({ model, language: lang, provider: { data_collection: "deny" }, input_audio: { data: wav.toString("base64"), format: "wav" } }),
  });
  if (!res.ok) throw new LlmError(`${res.status} ${(await res.text()).slice(0, 200)}`, res.status >= 500 || res.status === 429);
  const d = (await res.json()) as { text?: string; usage?: { cost?: number } };
  return { text: (d.text ?? "").trim(), cost: d.usage?.cost ?? 0 };
}

/** Warm up the connection so that the first real request does not pay for the handshake. */
export async function warm() {
  try { const r = await fetch(`${BASE}/key`, { dispatcher, headers: { "Authorization": `Bearer ${process.env.OVERFORM_KEY}` } }); await r.arrayBuffer(); } catch { /* does not matter */ }
}
