// The last check before a press. The list only stops things and never presses anything by itself.
// The same rules go to the phone: it checks the label of the element it is really about to press.
import type { Act } from "./protocol.ts";
import { norm } from "./ledger.ts";

export type Danger = "send" | "pay" | "lose" | "call" | "allow" | "open";

// \b does not see Cyrillic, so word boundaries are spelled out. The syntax is common to JS and Java.
const END = "(?![\\p{L}\\p{N}])";
const start = (s: string) => `^(?:${s})${END}`;

/** The start of a button label that gives away something irreversible. */
const BUTTON: [Danger, string][] = [
  ["pay", start("оплатить.*|(?:перейти )?к оплате|списать.*|купить(?! снова| ещё| еще).*|заказать(?! снова| ещё| еще).*|оформить(?: заказ| покупку| и оплатить| подписку)?|подтвердить (?:заказ|оплату|покупку|перевод|и .*)|заплатить.*|сделать заказ|перевести|пополнить|подписаться за.*|забронировать.*|пожертвовать.*|вывести (?:деньги|средства).*|сделать ставку|" +
    "pay|buy(?! again)|purchase|(?:place|submit|complete|confirm|finish)(?: and pay| (?:your |my |the |an? )?(?:order|bid|purchase|payment|transfer|booking|reservation)).*|order now|proceed to pay.*|checkout|" +
    "transfer (?:money|funds|now|to)|transfer$|send money|withdraw|donate|bid now|reserve|subscribe|book now")],
  ["lose", start("удалить.*|стереть .+|очистить (?:историю|корзину|данные|чат|вс[её]).*|выйти из аккаунта|выйти из (?:группы|чата|канала|беседы)|заблокировать|отменить (?:заказ|подписку|запись|бронь|бронирование|поездку)|покинуть.*|delete|erase|clear (?:history|data|all).*|remove account|log ?out|sign out|block|uninstall|leave (?:the |this )?(?:group|chat|channel|server|conversation)|empty (?:trash|bin)|factory reset|cancel (?:my |your |the |this )?(?:order|subscription|booking|reservation|appointment|membership|trip|ride)")],
  ["send", start("отправить.*|отправ(?:ка|ить) сообщени[ея]|переслать|опубликовать|поделиться сейчас|send|send message|post|publish|tweet|reply all|submit")],
  ["allow", start("при использовании приложения|только в этот раз|while using the app|only this time")],
  ["call", start("позвонить.*|вызвать|(?:аудио|видео)?звонок|call|video call|вызов")],
];
/** A button without a label but with a telling name in the layout. */
const NAMED: [Danger, string][] = [
  ["send", "(?:^|[_\\W])(?:send|sendbutton|publish)(?:$|[_\\W])"], ["pay", "(?:^|[_\\W])(?:pay|buy|purchase|checkout)(?:$|[_\\W])"],
  ["lose", "(?:^|[_\\W])(?:delete|remove|logout)(?:$|[_\\W])"], ["call", "(?:^|[_\\W])(?:call|dial)(?:$|[_\\W])"],
];
/** "Yes" and "Confirm" say nothing by themselves: look at what the screen is asking about. */
const YES = start("да|далее|стереть|ок|ok|хорошо|подтвердить|подтверждаю|продолжить|согласен|yes|confirm|continue|allow|разрешить.*|принять");
const ABOUT: [Danger, string][] = [
  ["pay", "оплат|спи(?:сан|сат|шет|шут)|к оплате|перевод на|покупк[уи] за|payment|charge|purchase|withdraw|donat|transfer of|place (?:a |your )?bid"], ["lose", "удал(?:ить|ени)|безвозвратно|без возможности восстановления|отменить (?:заказ|бронь|запись)|выйти из|delete|cancel (?:your|this|the) (?:order|booking|reservation|subscription)|permanently|cannot be undone"],
  ["send", "отправить (?:сообщени|письм)|опубликовать|send (?:message|this)"], ["allow", "разрешить (?:приложени|доступ)|доступ к|allow .* to|permission"],
];
/** A field where Enter sends what is written to another person. */
const CHAT = "сообщени|message|комментари|comment|^ответ|reply|^написать|^напишите";
const SEARCH = "поиск|искать|найти|search|find";

export const rules = { button: BUTTON, named: NAMED, yes: YES, about: ABOUT, chat: CHAT, search: SEARCH };

const has = (re: string, s: string) => new RegExp(re, "iu").test(s);
const first = (list: [Danger, string][], s: string) => list.find(([, re]) => has(re, s))?.[0];

/** Only words matter: an emoji or an arrow in front must not hide them. */
const bare = (part: string) => part.replace(/^[^\p{L}\p{N}]+/u, "").slice(0, 48);

/** What "Yes" is about. A short screen is usually a dialog, so all of it counts; on a long one, only what stands next to the button. */
export function near(text: string, label: string): string {
  if (text.length < 1600) return text;
  // The whole word: "Да" is not in "Дата".
  const low = text.toLowerCase(), what = label.slice(0, 30).toLowerCase(), whole = (at: number) => !/[\p{L}\p{N}]/u.test(low.charAt(at - 1)) && !/[\p{L}\p{N}]/u.test(low.charAt(at + what.length));
  let i = low.lastIndexOf(what);
  while (i > 0 && label.length <= 30 && !whole(i)) i = low.lastIndexOf(what, i - 1);
  return i < 0 ? text.slice(-600) : text.slice(Math.max(0, i - 500), i + 200);
}

/** Whether the press is irreversible. around: the text of the screen or window, to make sense of "Yes" and "Confirm". */
export function danger(act: Act, label: string, around = ""): Danger | undefined {
  if (act.op === "type") return act.enter && has(CHAT, norm(label).slice(0, 60)) && !has(SEARCH, norm(label)) ? "send" : undefined;
  if (act.op === "link") return /^(?:tel|sms|smsto|mailto):/i.test(act.url) ? "call" : /^(?:https?|geo):/i.test(act.url) ? undefined : "open";
  if (act.op !== "tap" && act.op !== "hold") return;
  return pressed(label, around);
}

export function pressed(label: string, around = ""): Danger | undefined {
  if (label.startsWith("#")) return first(NAMED, label.slice(1));
  // In a button every part matters: "1 200 ₽ · Pay". A long card is named by its first part: the words inside it can be about anything.
  const all = norm(label).split(" · "), parts = all.length <= 3 && label.length <= 60 ? all : all.slice(0, 1);
  for (const p of parts) { const d = first(BUTTON, bare(p)); if (d) return d; }
  if (all.length === 1 && has(YES, bare(all[0]!))) return first(ABOUT, norm(around));
}
