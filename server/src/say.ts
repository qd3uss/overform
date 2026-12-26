// Texts the server itself writes for the user. Everything else on the cards is written by the models in the language of the request.
import type { Danger } from "./safety.ts";

const EN = {
  thinking: "Thinking",
  noModel: "Could not reach the model.",
  silent: "The model is not answering, waiting",
  down: "The model is not answering. Everything found so far is saved.",
  viewing: "Looking at the pictures",
  otherWay: "Looking for another way",
  checking: "Checking the result",
  arranging: "Preparing the result",
  stopped: "Stopped",
  partRead: "the list was not read to the end",
  pressed: (what: string) => `${what}: pressed, check the result`,
  unlock: "Unlock the phone and I will go on.",
  lost: (where: string) => `I do not understand what to do next on the screen "${where}". Can you give me a hint?`,
  tooLong: (minutes: number, steps: number) => `I have been working for ${minutes} min and ${steps} steps, and the task is not finished. Shall I go on?`,
  goOn: "Go on",
  tryAgain: "Try again",
  showFound: "Show what you found",
  danger: { send: "Send", pay: "Pay or order", lose: "Delete or cancel", call: "Call", allow: "Give access", open: "Open the link" } as Record<Danger, string>,
  about: (what: string, label: string) => `${what}: "${label}"`,
};
export type Say = typeof EN;

const RU: Say = {
  thinking: "Думаю",
  noModel: "Не получилось связаться с моделью.",
  silent: "Модель не отвечает, жду",
  down: "Модель не отвечает. Всё, что найдено, сохранено.",
  viewing: "Рассматриваю картинки",
  otherWay: "Ищу другой путь",
  checking: "Проверяю результат",
  arranging: "Оформляю результат",
  stopped: "Остановлено",
  partRead: "список прочитан не до конца",
  pressed: (what) => `${what}: нажато, итог проверь`,
  unlock: "Разблокируй телефон, и я продолжу.",
  lost: (where) => `Не понимаю, что делать дальше на экране «${where}». Подскажешь?`,
  tooLong: (minutes, steps) => `Работаю уже ${minutes} мин и ${steps} шагов, а задача не закончена. Продолжать?`,
  goOn: "Продолжай",
  tryAgain: "Попробуй ещё раз",
  showFound: "Покажи, что нашёл",
  danger: { send: "Отправить", pay: "Заплатить или заказать", lose: "Удалить или отменить", call: "Позвонить", allow: "Дать доступ", open: "Открыть ссылку" },
  about: (what, label) => `${what}: «${label}»`,
};

/** lang comes from the phone's hello. Anything other than "ru" means English. */
export const sayIn = (lang?: string): Say => (lang === "ru" ? RU : EN);

/** Whether the text has letters of a script other than Latin: this is how code tells such a language from the models' English. */
export const nonLatin = (s: string) => /(?![\p{Script=Latin}\p{Script=Common}])\p{L}/u.test(s);
