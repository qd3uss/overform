// Comparing planners on making a plan: node ../bench/plans.ts model,model
import { callJson, type ModelSpec } from "../server/src/llm.ts";
import { PLANNER, PLAN_SCHEMA, type Plan } from "../server/src/prompts.ts";

const apps = "Avito, ChatGPT, Chrome, Gmail, Google Календарь, Google Keep, Instagram, Discord, OZON, Notion, Slack, Samsung Health, Telegram, Todoist, VK, WhatsApp, Wildberries, YouTube, Авиасейлс, Будильник, Галерея, Диск, Калькулятор, Камера, Карты, Контакты, РЖД Пассажирам, Метро, Музыка, Я.Электрички, Ozon Селект, Самокат, ВкусВилл, Яндекс Еда, Настройки, Сообщения, Телефон, Электрички Туту, Яндекс Маркет, Яндекс Расписания, Яндекс Такси, Часы, Погода, Samsung Notes";
const reqs = [
  "Зайди в приложение с электричками и составь карту с расписанием на неделю вперёд",
  "Какого числа я последний раз заказывал шампунь и когда забрал",
  "Зайди в приложение Я.Электрички и составь расписание на неделю вперёд",
  "Напиши Диме что буду в семь",
  "Поставь будильник на семь ой нет на полвосьмого",
  "Сколько я прошёл шагов вчера и сегодня",
  "Зайди в Gmail, там много аккаунтов. Нужно найти с какого мне чел с ником совёнок на гитхабе доступ к разным репо давал",
  "Где мне Олег скидывал ссылку на квартиру, в телеге или вотсапе",
  "Сколько у меня непрочитанных писем во всех аккаунтах Gmail",
];
const haiku = { id: "anthropic/claude-haiku-5.5", order: ["claude-on-aws", "azure"] };
const M: Record<string, ModelSpec> = {
  "haiku": haiku,
  "haiku-low": { ...haiku, effort: "low" },
  "haiku-med": { ...haiku, effort: "medium" },
  "terra": { id: "openai/gpt-6.1-terra" },
  "terra-low": { id: "openai/gpt-6.1-terra", effort: "low" },
  "luna": { id: "openai/gpt-6-luna" }, "luna-low": { id: "openai/gpt-6-luna", effort: "low" },
  "ds": { id: "deepseek/deepseek-v4.1-flash-1214", sort: "latency", maxPrice: { prompt: 0.25, completion: 0.8 } },
  "ds-low": { id: "deepseek/deepseek-v4.1-flash-1214", sort: "latency", effort: "low" },
};

const names = (process.argv[2] ?? "").split(",").filter((n) => n in M);
if (!names.length) console.log(`usage: node bench/plans.ts model,model   models: ${Object.keys(M).join(", ")}`);
for (const n of names) {
  await Promise.all(reqs.map(async (r, i) => {
    const content = `INSTALLED APPS\n${apps}\n\nPrivate apps the agent may not open: Банк Север, Банк Юг\n\nNOW суббота, 26 декабря 2026 г. в 05:42\n\nREQUEST\n${r}`;
    try {
      const { value: p, usage } = await callJson<Plan>([M[n]!], [{ role: "system", content: PLANNER }, { role: "user", content }], PLAN_SCHEMA, { maxTokens: 2500, firstTokenMs: 25_000 });
      console.log(`[${n} #${i + 1}] ${usage.ms}ms out ${usage.out} $${usage.cost.toFixed(5)} ${p.title} | ${p.goals.length} ${p.mode} one=${p.one} | done: ${p.done_when.join("; ")} | goals: ${p.goals.join("; ")} | ${p.apps.join(",")} | adv: ${p.advice} | ask: ${p.ask ? `${p.ask.text} ${p.ask.options.join("/")}` : "-"} | ${p.impossible ?? ""}`);
    } catch (e) {
      console.log(n, i + 1, "ERR", (e as Error).message.slice(0, 200));
    }
  }));
}
