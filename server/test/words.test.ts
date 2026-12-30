import assert from "node:assert/strict";
import { mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { test } from "node:test";
import { parseLine, show, type Line } from "../src/actions.ts";
import { closeGoal, norm, openLedger, renderTask } from "../src/ledger.ts";
import type { Act } from "../src/protocol.ts";
import { danger, near, rules } from "../src/safety.ts";
import { assemble, honest, regular } from "../src/layout.ts";
import { join, same } from "../src/study.ts";
import { excerpt, lineEnd, screenLine, tidy, together } from "../src/task.ts";
import { cases } from "./safety.cases.ts";

const act = (s: string) => { const l = parseLine(s) as Extract<Line, { kind: "act" }>; assert.equal(l?.kind, "act", s); return l; };
const mind = (s: string) => { const l = parseLine(s) as Extract<Line, { kind: "mind" }>; assert.equal(l?.kind, "mind", s); return l.mind; };

test("commands of the hands", () => {
  assert.deepEqual(act("tap 12").act, { op: "tap", at: { id: 12 } });
  assert.deepEqual(act("- tap [12]").act, { op: "tap", at: { id: 12 } });
  assert.deepEqual(act('tap "К заказу"').act, { op: "tap", at: { text: "К заказу" } });
  assert.deepEqual(act("tap @540,320").act, { op: "tap", at: { x: 540, y: 320 } });
  assert.deepEqual(act("tap «Готово»").act, { op: "tap", at: { text: "Готово" } });
  assert.deepEqual(act('type 5 "скажи \\"да\\"\\nи всё" enter').act, { op: "type", at: { id: 5 }, text: 'скажи "да"\nи всё', enter: true });
  assert.deepEqual(act("open Яндекс Маркет").act, { op: "open", app: "Яндекс Маркет" });
  assert.deepEqual(act("open https://ya.ru").act, { op: "link", url: "https://ya.ru" });
  assert.deepEqual(act("scroll down 7").act, { op: "scroll", dir: "down", at: { id: 7 } });
  assert.deepEqual(act("scroll 7 down").act, { op: "scroll", dir: "down", at: { id: 7 } });
  assert.deepEqual(act('scroll up 7 until "Получено 19 ноября"').act, { op: "scroll", dir: "up", at: { id: 7 }, until: "Получено 19 ноября" });
  assert.deepEqual(act("scroll up until the end").act, { op: "scroll", dir: "up", until: "end" });
  assert.deepEqual(act("wait 3").act, { op: "wait", ms: 3000 });
  assert.deepEqual(act('wait "Готово"').act, { op: "wait", ms: 6000, text: "Готово" });
});

test("reading a list", () => {
  assert.deepEqual(act('read 7 "шампунь"'), { kind: "act", act: { op: "read", dir: "both", max: 16, at: { id: 7 } }, query: "шампунь" });
  assert.deepEqual(act('read 7 first "the latest shampoo"').act, { op: "read", dir: "both", max: 16, first: true, at: { id: 7 } });
  assert.deepEqual(act('read down until "23:59"').act, { op: "read", dir: "down", max: 16, until: "23:59" });
  // Words inside the question must not become settings.
  assert.deepEqual(act('read 7 "first pictures up"').act, { op: "read", dir: "both", max: 16, at: { id: 7 } });
});

test("memory, people, the end", () => {
  assert.deepEqual(mind('fact "Заказ от 16 ноября" << "от 16 ноября"'), { op: "fact", text: "Заказ от 16 ноября", quote: "от 16 ноября" });
  assert.deepEqual(mind('fact "Цвет красный" << pic'), { op: "fact", text: "Цвет красный", quote: "" });
  assert.deepEqual(mind('ask "Какой?" "Первый" "Второй"'), { op: "ask", text: "Какой?", options: ["Первый", "Второй"] });
  assert.deepEqual(mind("done всё"), { op: "finish", text: "всё" });
  assert.deepEqual(mind('find D2 "вечером"'), { op: "find", data: 2, text: "вечером" });
  assert.equal(act('commit 12 "Отправить Ане: привет"').why, "Отправить Ане: привет");
  assert.equal(parseLine("press 12")?.kind, "bad");
  assert.equal(parseLine("commit 12")?.kind, "bad");
  assert.equal(parseLine("I will tap it")?.kind, "think");
  assert.equal(parseLine("> tap 5 to clear the field")?.kind, "think");
  assert.deepEqual(act("> tap 12").act, { op: "tap", at: { id: 12 } });
  assert.deepEqual(act('tap "@154,616"').act, { op: "tap", at: { x: 154, y: 616 } });
  assert.equal(parseLine("> <reasoning_effort>6</reasoning_effort>"), undefined);
  assert.deepEqual(act("tap C").act, { op: "tap", at: { text: "C" } });
  assert.equal(parseLine("```"), undefined);
  assert.equal(show({ op: "tap", at: { id: 5 }, label: "Заказы" } as Act), 'tap "Заказы"');
});

test("quoted text over several lines is one command", () => {
  const s = 'finish "Все ответы:\n1. да\n2. нет"\n';
  assert.equal(lineEnd(s), s.length - 1);
  assert.equal(lineEnd('finish "Все ответы:\n1. да'), -1);
  assert.equal(lineEnd('> он сказал "да\ntap 1\n'), 15);
  assert.equal(lineEnd('type 5 "привет\ntap 6\n'), 14);
  assert.equal(lineEnd("tap 1\ntap 2"), 5);
});

const tap = (label: string) => danger({ op: "tap", at: { id: 1 } }, label);
test("irreversible things are caught, ordinary ones are not", () => {
  for (const s of ["Отправить", "Send", "Отправить сообщение", "#btn_send", "#send"]) assert.equal(tap(s), "send", s);
  for (const s of ["Оплатить", "Купить", "Оформить заказ", "Оплатить · 1 200 ₽", "1 200 ₽ · Оплатить", "Заказать", "#btn_pay", "Buy now", "Перевести"]) assert.equal(tap(s), "pay", s);
  for (const s of ["Удалить", "Стереть все данные", "Удалить чат", "Отменить заказ", "Очистить историю", "Выйти из аккаунта"]) assert.equal(tap(s), "lose", s);
  for (const s of ["Позвонить", "Видеозвонок"]) assert.equal(tap(s), "call", s);
  for (const [label, around, want] of cases) assert.equal(danger({ op: "tap", at: { id: 1 } }, label, around), want ?? undefined, label);
  for (const s of ["Заказы", "Покупки · Заказать снова", "Отправления", "Удалённые", "Подписки", "Купоны", "Оплата", "Отменено 17 декабря", "Перевод", "Готово", "Сохранить", "", "#resend_hint", "#sender_name", "Крем · 261 ₽ · 4,9 · Купить в один клик завтра", "Да", "Подтвердить", "стереть"]) assert.equal(tap(s), undefined, s);
  assert.equal(danger({ op: "type", at: { id: 1 }, text: "привет", enter: true }, "Сообщение"), "send");
  assert.equal(danger({ op: "type", at: { id: 1 }, text: "привет", enter: false }, "Сообщение"), undefined);
  assert.equal(danger({ op: "type", at: { id: 1 }, text: "шампунь", enter: true }, "Искать на Ozon"), undefined);
  assert.equal(danger({ op: "link", url: "tel:112" }, ""), "call");
  for (const f of ["Введите сообщение", "Напишите сообщение…", "Type a message", "Комментарий"]) assert.equal(danger({ op: "type", at: { id: 1 }, text: "x", enter: true }, f), "send", f);
  assert.equal(danger({ op: "type", at: { id: 1 }, text: "x", enter: true }, "Поиск сообщений"), undefined);
  // "Yes" means what the dialog asks about.
  assert.equal(danger({ op: "tap", at: { id: 1 } }, "Да", "Удалить чат без возможности восстановления? Да Нет"), "lose");
  assert.equal(danger({ op: "tap", at: { id: 1 } }, "Подтвердить", "С карты спишется 500 ₽"), "pay");
  assert.equal(danger({ op: "tap", at: { id: 1 } }, "Разрешить", "Разрешить приложению доступ к контактам?"), "allow");
  assert.equal(danger({ op: "tap", at: { id: 1 } }, "Да", "Вам удобен этот пункт выдачи?"), undefined);
  // The rules go to the phone: nothing that only JavaScript understands.
  for (const [, re] of [...rules.button, ...rules.named, ...rules.about]) assert.doesNotThrow(() => new RegExp(re, "iu"));
});

test("the phone is tested with these very rules and cases", () => {
  // After a change of the rules: UPDATE=1 npm test
  const file = new URL("../../android/app/src/test/resources/safety.json", import.meta.url), now = JSON.stringify({ rules, cases }, null, 1) + "\n";
  if (process.env.UPDATE) { mkdirSync(new URL(".", file), { recursive: true }); writeFileSync(file, now); }
  assert.equal(readFileSync(file, "utf8"), now, "run UPDATE=1 npm test");
});

test("a quoted address and a direction in Russian", () => {
  assert.deepEqual(act('link "https://example.com/a"').act, { op: "link", url: "https://example.com/a" });
  assert.equal((act("scroll вниз 7").act as any).dir, "down");
});

test("the state of a button is not a part of its caption", () => {
  assert.equal(screenLine({ text: "12 btn Отправить (state: Доступно)" } as any, 12)!.label, "Отправить");
  assert.equal(screenLine({ text: '5 input Сообщение = "привет" (focused, state: Правка)' } as any, 5)!.label, "Сообщение");
  assert.equal(screenLine({ text: "7 btn Cart (2)" } as any, 7)!.label, "Cart (2)");
});

test("the button is found by its whole word", () => {
  const text = `Удалить чат? \n${"x\n".repeat(200)}2 btn Да\n${"строка\n".repeat(400)}Дата`;
  assert.match(near(text, "Да"), /2 btn Да\n/); assert.doesNotMatch(near(text, "Да"), /Дата/);
});

test("torn rows and ads in a list", () => {
  assert.deepEqual(tidy(["06:10 · 06:52 · 42 мин", "06:52 · 42 мин", "Реклама · купи", "07:10 · 07:52 · 42 мин"]), ["06:10 · 06:52 · 42 мин", "07:10 · 07:52 · 42 мин"]);
  // Two real identical trips in a row must not merge with neighbours of another length.
  assert.deepEqual(tidy(["a · b", "c · d"]), ["a · b", "c · d"]);
  assert.deepEqual(tidy(["Кофе · 250 ₽", "Кофе · 250 ₽", "Чай · 90 ₽"]), ["Кофе · 250 ₽", "Кофе · 250 ₽", "Чай · 90 ₽"]);
});

test("label of an element", () => {
  const s = { text: ' 3 list (scrolls down)\n  12 btn Заказы (selected)\n5 input Поиск = "шам" (focused)\n7 btn ? @500,300\n9 input #calc = "4.316 Результат" @610,234 (focused)' } as any;
  assert.deepEqual(screenLine(s, 12), { type: "btn", label: "Заказы" });
  assert.deepEqual(screenLine(s, 5), { type: "input", label: "Поиск" });
  assert.deepEqual(screenLine(s, 7), { spot: "@500,300", type: "btn", label: "?" });
  assert.deepEqual(screenLine(s, 9), { spot: "@610,234", type: "input", label: "#calc" });
  assert.equal(screenLine(s, 1), undefined);
  // The label is not unique: the place stays next to it and does not get lost among the brackets.
  assert.deepEqual(screenLine({ text: "4 btn 26 @775,425 (selected)" } as any, 4), { spot: "@775,425", type: "btn", label: "26" });
});

test("a quote from a card whose price is only in the picture", () => {
  const card = "29 item 5 и 1 ₽ · бренд проверен · president зубная паста classic, защита от кар… · 4.9 370512 отзывов\n30 btn завтра";
  assert.ok(together(card, "president зубная паста classic 420 ₽ 4.9 370512 отзывов") >= 0.6);
  assert.ok(together(card, "colgate зубная паста total 199 ₽ 4.1 200 отзывов") < 0.6);
  assert.equal(together(card, "420 ₽"), 0);
});

test("identical labels are told apart by place", () => {
  const a = act('tap "26" @775,425').act;
  assert.deepEqual(a, { op: "tap", at: { text: "26", near: { x: 775, y: 425 } } });
  assert.equal(show(a), 'tap "26" @775,425');
  assert.deepEqual(act('tap "#imageIv @249,432"').act, { op: "tap", at: { text: "#imageIv", near: { x: 249, y: 432 } } });
});

test("page pictures are joined without repeats", () => {
  assert.ok(same("Получено 19 ноября | шампунь Mirelle 400 мл | 1 250 ₽", "Получено 19 ноября | Mirelle шампунь, 400 мл | 1 250 ₽ | получен"));
  assert.ok(!same("Получено 19 ноября | крем", "Получено 18 ноября | крем"));
  assert.ok(!same("Получено 19 ноября | кондиционер", "Получено 19 ноября | шампунь"));
  const r = join([{ entries: ["A | x", "B | y", "C | обрезано"], found: [] }, { entries: ["C | обрезано шампунь 1 л", "D | z"], found: [1] }]);
  assert.deepEqual(r.entries, ["A | x", "B | y", "C | обрезано шампунь 1 л", "D | z"]);
  assert.deepEqual(r.found, [3]);
});

test("goals and the journal", () => {
  const l = openLedger("запрос", { title: "т", kind: "long", mode: "look", done_when: ["а"], goals: ["1", "2", "3"], apps: [], advice: "", ask: null, impossible: null }, "сейчас");
  assert.ok(closeGoal(l, 0, "done")); assert.equal(l.goals[1]!.state, "active");
  assert.ok(!closeGoal(l, 0, "done")); assert.ok(!closeGoal(l, 9, "done"));
  l.said.push("только утренние");
  assert.match(renderTask(l), /запрос[\s\S]*только утренние/);
  assert.equal(norm("«Ёлка» — 1 200"), norm('"елка" - 1 200'));
});

test("an even list is laid out by code, stray lines go to the model", () => {
  const row = (i: number, way = "1 путь") => `${way} · 0${i}:10 · 3${i} мин · 0${i}:45 · 100 ₽`;
  const raw = [...Array.from({ length: 9 }, (_, i) => row(i, i % 2 ? "1 путь" : "2 или 3 путь"))];
  assert.equal(regular(raw).length, 9);
  const mixed = [...raw, "09:55 · 31 мин · 10:26 · 100 ₽", "09:58 · 31 мин · 10:26 · 100 ₽ · отменён", "Реклама"];
  assert.deepEqual(regular(mixed), [1, 2, 3, 4, 5, 6, 7, 8, 9]); // As many parts, but the values have shifted: not ours either.
  assert.deepEqual(regular(raw.slice(0, 5)), []);
  assert.deepEqual(regular(["а", "б · в", "г · д · е", "ж", "з · и", "к · л · м"]), []);
  const seen = excerpt({ n: 1, app: "a", screen: "s", rows: raw, top: true, end: true, step: 1, notes: [] }, 100);
  assert.match(seen, /^every row also contains: 100 ₽\n1\. 2 или 3 путь · 00:10 · 30 мин · 00:45\n/);
});

test("parsing: a question to a list, the source of a fact, a forgotten quote", () => {
  assert.deepEqual(parseLine('read "расписание на 27 декабря"'), { kind: "act", act: { op: "read", dir: "both", max: 16 }, query: "расписание на 27 декабря" });
  assert.equal((parseLine('read "шампунь" first') as any).act.first, true);
  assert.equal(parseLine('fact "Цена 999"')!.kind, "bad");
  assert.deepEqual((parseLine('fact "Цена 5" << цена 5') as any).mind, { op: "fact", text: "Цена 5", quote: "цена 5" });
  assert.equal((parseLine('type [5] "привет"') as any).act.at.id, 5);
  assert.equal(lineEnd('type 5 "привет\nscroll down\n'), 14);
  assert.equal(lineEnd('finish "График:\nopen 10:00"\n'), 27);
  assert.equal(lineEnd('finish «Строка 1\nСтрока 2»\n'), 26);
});

test("table: numbers are checked against the screen, lost rows are visible", () => {
  assert.ok(honest(["04:38", "05:09", "31 мин"], "04:38 · 31 минута · 05:09 · 6002", 3));
  assert.ok(!honest(["04:38", "05:10", "31 мин"], "04:38 · 31 минута · 05:09", 3));
  assert.ok(!honest(["04:38", "04:38"], "04:38 · 05:09", 2)); // One number cannot be taken twice.
  assert.ok(!honest(["04:38"], "04:38", 2));
  assert.ok(!honest(["04:09", "05:38"], "04:38 → 05:09", 2)); // A time is compared whole.
  // A real entry cannot be skipped silently, a scrap of a neighbour can.
  const two = ["04:38 · 05:09 · до Сосновки", "05:10 · 05:44 · до Ольховой", "05:10 · 05:44"];
  assert.deepEqual(assemble(two, ["Отпр", "Приб"], { rows: [{ n: 1, cells: ["04:38", "05:09"] }], skipped: [2, 3] }), ["04:38 | 05:09", two[1]]);
  const raw = ["Сегодня, 26 дек", ...Array.from({ length: 12 }, (_, i) => `0${i % 10}:1${i % 10} · ${i + 20} мин`)];
  const rows = raw.slice(1).map((r, i) => ({ n: i + 2, cells: r.split(" · ") }));
  const cols = ["Отправление", "В пути"];
  assert.equal(assemble(raw, cols, { rows, skipped: [1] })!.length, 12);
  assert.equal(assemble(raw, cols, { rows: rows.slice(1), skipped: [1] })![0], raw[1]);
  assert.equal(assemble(raw, cols, { rows: rows.slice(6), skipped: [1] }), undefined);
});
