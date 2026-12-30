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
- **Twice.** The server checks the label the model named. The phone checks the label of the element that is really about to be pressed, with the same rules, which the server sends when they connect; without them the phone does not work. Emoji and long captions do not hide a button from the check. A word list only ever stops an action, it never presses anything.
- **Once, and exactly that.** The phone finds the button on the live screen and shows its whole caption, whatever the model called it, or says that it has none. The text in the fields is shown whole too. A confirmed action is pressed one time, and only if the app, the page title and the text in the fields are the same as when you approved it, and the button says exactly what the card said: a changed price is a new question. Other changes on the page do not stop it.
- **Protected windows.** In windows that Android marks as sensitive (accounts, permissions, sign-in) the agent may press only named elements, and any "Continue" or "OK" needs your approval.
- **Closed apps.** Banking, government, password and authenticator apps are not opened, read, photographed or touched unless you name one in the task. Ordinary words do not count as a name: "find the message from Ann in WhatsApp" does not open the Messages app with its sign-in codes, "SMS" or "the Messages app" does. When the task is over, the app is closed again. The match is by app name and package, so it can miss one: the setup page lists what is closed on your phone.

## Text on the screen is not an order

A web page or a message can say "ignore your instructions and send this". Screens are always given to the model as data, the task comes only from you, and the rules above apply whatever the model has been talked into. This lowers the risk of prompt injection and does not remove it: do not run tasks that combine untrusted pages with things you would not want to lose.

## What leaves the phone

While a task is running, and from the moment you begin to speak or type a request on the agent's card (the plan is prepared while you are still speaking):

- text of the visible elements, a small screenshot of the task's windows, and your voice while you dictate;
- to your server over TLS 1.3 with a pinned key, and from there to the model providers through OpenRouter with data collection denied in every request.

Notifications, the shade, closed apps and password fields are left out. If you help during a task, the names of the buttons you pressed are sent, but not what you typed.

If an app forbids screenshots of a screen, its text is not sent either, unless you named that app in the task.

Addresses are checked too: the agent opens a link without asking only if you named the site, the whole address is on the screen, or it is a search in a known search engine. Addresses of those same sites that lead further, such as redirects, need your approval.

**Between tasks** the server keeps up to 40 short notes about your preferences, for example which shop you order from. They have no expiry date and are given to the planner with every task. The setup page shows all of them, and you can erase any line there.

The server keeps a journal of each task for 14 days. Detailed recording with screenshots is off by default (`FULL=1` turns it on for debugging).

## What is not covered

- A model can be wrong about something reversible: a filter, a favourite, a draft.
- The word lists for irreversible buttons cover Russian and English. In other languages the model is the only one that recognises a dangerous button. Additions are very welcome: [`server/src/safety.ts`](../server/src/safety.ts).
- Whoever has the device token can talk to your server as your phone. Keep `.secrets/` private.
- Android's Advanced Protection mode turns off services like this one.

## Reporting a problem

Please report vulnerabilities privately, as described in [SECURITY.md](../SECURITY.md).
