import type { ModelSpec } from "./llm.ts";

const env = process.env;
const pick = (name: string, dflt: ModelSpec[]): ModelSpec[] => env[name] ? (JSON.parse(env[name]!) as ModelSpec[]) : dflt;

const HAIKU: ModelSpec = { id: "anthropic/claude-haiku-5.5", order: ["claude-on-aws", "azure", "amazon-bedrock", "anthropic"], explicitCache: true };

/** The same model is sold at prices seven times apart: we do not take the expensive providers. */
const CHEAP = { prompt: 0.25, completion: 0.8 };

/** Roles. The first model is the main one, the rest are spares. The reasons for the choice are in DESIGN.md, section 12. */
export const models = {
  driver: pick("DRIVER", [HAIKU, { id: "deepseek/deepseek-v4.1-flash-1214", sort: "latency" }]),
  /** The same driver, but with a short think: for a few steps after it got confused. */
  careful: pick("CAREFUL", [{ ...HAIKU, effort: "low" }, { id: "openai/gpt-6.1-terra", effort: "low" }]),
  /** No reasoning: the plan is the same, and with it every fourth answer took 12–20 seconds. */
  planner: pick("PLANNER", [{ id: "deepseek/deepseek-v4.1-flash-1214", sort: "latency", maxPrice: CHEAP }, HAIKU]),
  guide: pick("GUIDE", [{ id: "openai/gpt-6.1-terra", effort: "low" }, { ...HAIKU, effort: "medium" }]),
  judge: pick("JUDGE", [{ id: "openai/gpt-6.1-terra", effort: "low" }, { ...HAIKU, effort: "medium" }]),
  viewer: pick("VIEWER", [HAIKU, { id: "openai/gpt-6-luna", effort: "low" }]),
  enough: pick("ENOUGH", [{ id: "openai/gpt-6-luna" }, { id: "deepseek/deepseek-v4.1-flash-1214", sort: "latency", maxPrice: CHEAP }]),
  picker: pick("PICKER", [{ id: "deepseek/deepseek-v4.1-flash-1214", sort: "latency", maxPrice: CHEAP }, { id: "openai/gpt-6-luna" }]),
  layout: pick("LAYOUT", [{ id: "deepseek/deepseek-v4.1-flash-1214", sort: "throughput", maxPrice: CHEAP }, HAIKU]),
  speech: (env.SPEECH ?? "microsoft/mai-transcribe-2.5,nvidia/nemotron-3.5-transcribe").split(","),
};

export const limits = {
  softSteps: 80, hardSteps: 250,
  softMs: 5 * 60_000, hardMs: 15 * 60_000,
  softCost: Number(env.SOFT_COST ?? 0.5), hardCost: Number(env.HARD_COST ?? 1.5),
  /** How many characters of steps pile up before the window is cleared. */
  windowChars: 20_000,
  tail: 6,
  /** The unit of waiting while the model is silent, ms. */
  patience: Number(env.PATIENCE ?? 1000),
};
