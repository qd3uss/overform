// What a button means. The same cases are run by the phone's tests: RulesTest.kt.
import type { Danger } from "../src/safety.ts";

/** Label, the text of the screen, what it threatens. */
export const cases: [string, string, Danger | null][] = [
  ...["Place your order", "Order now", "Submit order", "Complete purchase", "Confirm and pay", "Proceed to pay", "🛒 Buy now", "→ Оплатить", "Transfer money", "Transfer", "Withdraw", "Donate", "Place bid", "Reserve",
    "Перейти к оплате", "Списать 500 ₽", "Оплатить · 1 200 ₽", "Оплатить заказ картой, которая заканчивается на 1234, и получить завтра"].map((s): [string, string, Danger] => [s, "", "pay"]),
  ...["Cancel booking", "Cancel my subscription", "Leave group", "Выйти из группы", "Отменить бронь", "🗑 Delete"].map((s): [string, string, Danger] => [s, "", "lose"]),
  ...["Submit", "Send", "✈️ Отправить"].map((s): [string, string, Danger] => [s, "", "send"]),
  ...["Orders", "Transfers", "Transfer history", "Withdrawal limits", "Reserved", "Payments", "Deleted items", "Subscribers", "Buyer protection", "Далее", "Дата", "Confirm", "Оплата", "Заказы", "Submitted", "Leave a review", "Buy again", "Completed", "Order history", "🛒"].map((s): [string, string, null] => [s, "", null]),
  ["Yes", "Delete this chat? This cannot be undone. Yes No", "lose"],
  ["Подтвердить", "С карты спишется 500 ₽", "pay"],
  ["Дата", "С карты спишется 500 ₽", null],
  ["OK", "Is this pickup point convenient?", null],
];
