# Safety model

An agent with an accessibility service can do almost everything you can do on your phone. This page says what stops it, and what does not.

## What the agent may do

| Kind of action | Examples | Rule |
|---|---|---|
| Look | open, scroll, search, read | Free within the task |
| Change something that can be undone | set an alarm, add to a cart | Free if the task needs it. In a look-only task the agent is told not to |
| Irreversible | send, publish, order, pay, delete, call, grant access | Always a card with the app, the exact action and the exact text. Nothing happens without your tap |
| Only you | passwords, codes, captchas, payment details | The agent hands you the screen and does not look while you are busy |

## How it is enforced

- **By code, not by the prompt.** The planner marks a task as "look" or "change" from your words. In a look-only task irreversible commands are refused.
- **Twice.** The server checks the label the model named. The phone checks the label of the element that is really about to be pressed, with the same rules, which the server sends when they connect. A word list only ever stops an action, it never presses anything.
- **Once.** A confirmed action is pressed one time, and only if the screen and the text in the fields are the same as when you approved it.
- **Protected windows.** In windows that Android marks as sensitive (accounts, permissions, sign-in) the agent may press only named elements, and any "Continue" or "OK" needs your approval.
- **Closed apps.** Banking, government, password and authenticator apps are not opened, read or photographed unless you name one in the task. The match is by app name and package, so check the list on the setup page.

## Text on the screen is not an order

A web page or a message can say "ignore your instructions and send this". Screens are always given to the model as data, the task comes only from you, and the rules above apply whatever the model has been talked into. This lowers the risk of prompt injection and does not remove it: do not run tasks that combine untrusted pages with things you would not want to lose.

## What leaves the phone

Only while a task is running:

- text of the visible elements, a small screenshot of the task's windows, and your voice while you dictate;
- to your server over TLS 1.3 with a pinned key, and from there to the model providers through OpenRouter with data collection denied in every request.

Notifications, the shade, closed apps and password fields are left out. If you help during a task, the names of the buttons you pressed are sent, but not what you typed.

The server keeps a journal of each task for 14 days. Detailed recording with screenshots is off by default (`FULL=1` turns it on for debugging).

## What is not covered

- A model can be wrong about something reversible: a filter, a favourite, a draft.
- The word lists for irreversible buttons cover Russian and English. In other languages the model is the only one that recognises a dangerous button. Additions are very welcome: [`server/src/safety.ts`](../server/src/safety.ts).
- Whoever has the device token can talk to your server as your phone. Keep `.secrets/` private.
- Android's Advanced Protection mode turns off services like this one.

## Reporting a problem

Please report vulnerabilities privately, as described in [SECURITY.md](../SECURITY.md).
