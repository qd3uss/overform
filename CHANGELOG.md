# Changelog

The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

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
