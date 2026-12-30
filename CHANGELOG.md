# Changelog

The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## [0.2.1] - 2026-12-30

Three independent audits of the whole project. Most of it is about safety.

### Security

- More irreversible buttons are recognised: "Place your order", "Submit order", "Withdraw", "Leave group", "Перейти к оплате" and others. An emoji in front, a long caption or a long page no longer hides a button from the check.
- The confirmation card shows what is really on the screen and not what the model called it: the whole caption of the button, or that it has no name, and the whole text of the fields. If the caption changes before the press, for example the price, the phone does not press and asks again.
- Talking about messages or a wallet no longer opens the closed apps called Messages and Wallet. A closed app named in a task is closed again when the task is over.
- Nothing is pressed, typed or scrolled in a closed app, even if it came to the front in the middle of several commands.
- Closed apps are matched by whole words: "purchase" does not open Chase, "boarding pass" does not open Samsung Pass. A link that leads into a closed app is not opened, and the planner is not told which closed apps you have.
- A button that shows only a price or an arrow is also judged by its name in the markup.
- A password shown with the "eye" button is still treated as a password.
- The phone does not work without the safety rules. Before, it would have pressed anything if they had failed to load.
- A link is compared with what is on the screen as a whole, including the part after `#`. Addresses with a user name in them and redirects of well-known sites always need approval, and look-alikes of search engines are not search engines.
- More banks, wallets and authenticators are closed by default. The setup page lists the closed apps on your phone.
- The text of a screen whose app forbids screenshots could leave the phone when a list was read or a task was started over it.
- Enter is not pressed in a field whose keyboard button is "Send", whatever the field is called.
- The server limits connections that have not shown the device token, and silent ones cannot lock the owner out.

### Fixed

- "Go on" pressed while you were still speaking lost the last words.
- What you did by hand could be told to the agent twice, or not at all if the connection broke or a question came at that moment.
- A correction or a follow-up sent into a dead connection was lost. Now the phone repeats it until the server confirms.
- A break while the plan was being made froze the task for more than a minute and a half.
- "Show what you found" could be forgotten after a break, and the agent went on working.
- When the plan changed in the middle, facts and lists could end up under the wrong goal.
- "Yes" said into the confirmation card counted as a refusal.
- A press you had approved could be missing from the result.
- A correction made during the final check left no time to act on it.
- Checking product photos was cut off when the phone finished scrolling, so a similar product could pass for the right one.
- The agent could decide that the question was answered while the place it was looking at had not been checked yet.
- A connection replaced by a new one after a network change could confuse the new one.
- An app built before `tools/setup` crashed when it tried to connect.
- A second touch soon after the first could be missed.
- Dictation started right after the previous one could record twice.
- After opening the agent from its icon during a task, the first tap on the card did nothing.
- A closed app can be named in English when the phone runs in another language, and newly installed apps get their English names without a restart.
- "Payments" or "Deleted items" are no longer taken for "Pay" and "Delete".
- The cost of dictation and of draft plans is included in the cost of the task.
- The quick start without Docker did not work as written.

### Changed

- The connection rests while a card waits for you.
- The phone and the server are tested with the same list of buttons.
- CI also builds the release version of the app and checks the benchmarks.
- `tools/apk` and `tools/release` stop if the build fails instead of installing the old one.

## [0.2.0] - 2026-12-27

### Added

- A new icon: a touch over a screen, and what they share.
- Touch the agent's island, or "Tell me" on the ribbon, to add a detail in the middle of a task. What you did by hand before that is not forgotten.

### Fixed

- After you did by hand what the agent had asked for, it could take your change for its own failure and ask again.
- A touch on the island went through to the app under it.
- With a keyboard open, the ribbon said "type, I'll wait" while the text went to the app. Now it says so.
- An app is found by its English name when the phone runs in another language: "Calculator" opens "Калькулятор" instead of a search on the web.

### Changed

- The touch test makes no touch unless a calculator is on the screen.
- undici 8, TypeScript 7.

## [0.1.0] - 2026-12-26

The first public version.

- Operates any app through an accessibility service: taps, typing, scrolling, reading whole lists.
- Working together: a touch on a button helps, a touch on an empty spot stops, the agent asks you to press what it cannot.
- Task journal with verified facts, clean context windows, a judge before the result.
- Stops as soon as the question is answered.
- Confirmation for everything irreversible, checked on the server and on the phone.
- Voice input, questions, history, follow-up requests.
- Recovery from lost connections, restarts, a killed app and phone calls.
