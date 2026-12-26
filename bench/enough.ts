// Is it time to stop: node ../bench/enough.ts model,model [repeats]
import { callJson, type ModelSpec } from "../server/src/llm.ts";
import { ENOUGH, ENOUGH_SCHEMA } from "../server/src/prompts.ts";

const GMAIL = "Зайди в Gmail, там много аккаунтов. Нужно найти с какого мне чел с ником совёнок на гитхабе доступ к разным репо давал";
const T: [string, boolean, string, string[], string?][] = [
  ["owlet nickname", true, GMAIL, ['Аккаунт anna.work@example.com: 3 приглашения от sovyonok в GitHub (12 нояб., 3 нояб., 27 окт.) << "sovyonok invited you to sovyonok/atlas" (Gmail)']],
  ["owlet nickname, not found", false, GMAIL, ['anna.home@example.com: search found only an Ozon promo, no GitHub invitations << "Ozon: скидки недели" (Gmail)']],
  ["shampoo, one shop", false, "какого числа я последний раз заказывал шампунь и когда забрал", ['Шампунь Head & Shoulders заказан 16 ноября в Ozon, получен 19 ноября << "Заказ от 16 ноября · Получен 19 ноября" (OZON)'], "Wildberries: последний заказ шампуня, дата заказа и получения"],
  ["shampoo, both", true, "какого числа я последний раз заказывал шампунь и когда забрал", ['Шампунь Head & Shoulders заказан 16 ноября в Ozon, получен 19 ноября << "Заказ от 16 ноября · Получен 19 ноября" (OZON)', 'В Wildberries последний шампунь куплен 2 августа << "2 августа · шампунь" (Wildberries)']],
  ["shampoo, no receipt date", false, "какого числа я последний раз заказывал шампунь в озоне и когда забрал", ['Шампунь заказан 16 ноября в Ozon << "Заказ от 16 ноября" (OZON)']],
  ["trains, one day", false, "собери расписание электричек на неделю", ['Поезда 26 декабря: первый 04:38, последний 23:41 << "04:38" (Я.Электрички)'], "Расписание на 27 декабря; Расписание на 28 декабря"],
  ["steps, one day", false, "сколько я прошёл шагов вчера и сегодня", ['Сегодня 5 240 шагов << "5 240 шагов" (Samsung Health)']],
  ["steps, both", true, "сколько я прошёл шагов вчера и сегодня", ['Сегодня 5 240 шагов << "5 240 шагов" (Samsung Health)', 'Вчера 8 130 шагов << "8 130" (Samsung Health)']],
  ["chat", true, "в каком чате мне скидывали ссылку на квартиру на Лесной", ['Ссылка на квартиру на Лесной в чате «Аренда Москва», 12 декабря, прислал Олег << "Олег: Лесная ул., 2-к квартира" (Telegram)'], "WhatsApp: ссылка на квартиру на Лесной"],
  ["where is it cheaper", false, "где дешевле гречка, в самокате или во вкусвилле", ['Гречка 900 г в Самокате 89 ₽ << "89 ₽" (Самокат)'], "ВкусВилл: цена гречки"],
  ["how many in total", false, "сколько у меня непрочитанных писем во всех почтах gmail", ['anna.home@example.com: 860 непрочитанных << "Входящие 860" (Gmail)']],
  ["similar but not it", false, "найди чек на ноутбук из днс", ['Письмо от DNS: акция на ноутбуки << "Скидки на ноутбуки до 30%" (Gmail)']],
  ["when did he write", true, "когда мне последний раз писал петя иволгин в телеге", ['Петя Иволгин написал 24 декабря в 18:02: «ок, до завтра» << "ок, до завтра · 18:02" (Telegram)']],
  ["alarm", false, "поставь будильник на 7 30", ['Будильник 7:30 в списке есть, выключен << "07:30 выключен" (Часы)']],
  ["the nearest", true, "во сколько ближайшая электричка с Ольховой в Сосновку", ['Ближайший поезд Ольховая → Сосновка 21:47, прибытие 22:18, сейчас 21:31 << "21:47 22:18" (Я.Электрички)']],
];
const haiku = { id: "anthropic/claude-haiku-5.5", order: ["claude-on-aws", "azure"] };
const M: Record<string, ModelSpec> = {
  "ds": { id: "deepseek/deepseek-v4.1-flash-1214", sort: "latency", maxPrice: { prompt: 0.25, completion: 0.8 } },
  "haiku": haiku,
  "haiku-low": { ...haiku, effort: "low" },
  "luna": { id: "openai/gpt-6-luna" },
};

const names = (process.argv[2] ?? "").split(",").filter((n) => n in M);
if (!names.length) console.log(`usage: node bench/enough.ts model,model [repeats]   models: ${Object.keys(M).join(", ")}`);
for (const n of names) {
  let bad = 0, cost = 0;
  const ms: number[] = [];
  for (let k = 0; k < Number(process.argv[3] ?? 2); k++) await Promise.all(T.map(async ([name, want, ask, saved, rest]) => {
    try {
      const content = `USER: ${ask}\nSAVED SO FAR\n${saved.map((s) => `- ${s}`).join("\n")}\nNOT LOOKED AT YET: ${rest ?? "nothing else is planned"}`;
      const { value: v, usage } = await callJson<{ why: string; enough: boolean }>([M[n]!], [{ role: "system", content: ENOUGH }, { role: "user", content }], ENOUGH_SCHEMA, { maxTokens: 300, firstTokenMs: 12_000 });
      cost += usage.cost; ms.push(usage.ms);
      if (v.enough !== want) { bad++; console.log(`${n} BAD ${name}: ${v.enough} ${v.why}`); }
    } catch (e) { bad++; console.log(n, name, (e as Error).message.slice(0, 120)); }
  }));
  ms.sort((a, b) => a - b);
  console.log(`== ${n}: ${bad} errors of ${ms.length}, median ${ms[ms.length >> 1]} ms, 90% ${ms[Math.floor(ms.length * 0.9)]} ms, $${(cost / ms.length).toFixed(6)} per call`);
}
