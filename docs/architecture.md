# How it works

Two programs and one connection. **The phone knows the truth about the screen, the server knows the truth about the task.** Whatever must happen at once lives on the phone: stopping, checking that a button is still the same button, waiting for a page, scrolling lists. Whatever must survive a crash lives on the server: the goal, the facts, what has already been sent.

- [One step](#one-step)
- [Eyes](#eyes)
- [Hands](#hands)
- [Touch: helping and stopping](#touch-helping-and-stopping)
- [Memory and context](#memory-and-context)
- [Roles and models](#roles-and-models)
- [Knowing when to stop](#knowing-when-to-stop)
- [Failures](#failures)
- [Known limits](#known-limits)

## One step

1. **Wait for the screen.** The phone watches accessibility events until they calm down, with an upper limit, because some screens never do.
2. **Look.** It sends a numbered list of visible elements and a small picture. The list is what the model acts on; the picture explains layout, icons and anything without a label.
3. **Decide.** The driver answers in a tiny line format: one short thought, then one or more commands. Commands are executed as they stream in, before the answer is finished.
4. **Act and check.** Every command finds its target again on the live screen. The phone reports what really happened: "opened the list of orders" or "pressed, but nothing changed".

Commands are lines rather than JSON tool calls because lines are shorter, stream well, and a half-written last line can be thrown away safely.

```
> order list is open, the item is not visible yet
read 7 first "phone case"
```

## Eyes

`Eyes.kt` walks the accessibility tree of the windows that belong to the task and turns it into lines such as `12 btn Send @870,930`. Our own overlays, the notification shade and closed apps never get into the list or the picture.

- **Protected windows.** Android hides windows marked as sensitive (the Google account picker is one) from services that do not declare themselves an accessibility tool, and drops their gestures there. The service declares itself one, and treats such windows with extra care: no blind taps, and any "Continue" needs your approval.
- **Hidden content.** Some apps mark a whole page as unimportant for accessibility. If a screen comes back almost empty, the phone looks again with those views included.

## Hands

`Hands.kt` presses elements through accessibility actions, not through touches. That is faster, does not miss, and lets the touch guard tell a finger from the agent. If an app accepts an action and stays silent, a repeated press is made as a real gesture, and the phone remembers buttons that listen only to a finger.

**Reading a list** is one command. The phone scrolls to both ends, recognises overlapping pages (`Stitch.kt`), drops repeats, notices when the user's own list turns into a shop window of recommendations, and returns all rows. If rows carry no names, product photos are described by a small vision model while scrolling continues.

## Touch: helping and stopping

While the agent works, the service receives raw touchscreen events before any window does. The first thing a touch does is to freeze the agent: a switch is flipped on finger down, and every action checks it right before it runs. What happens next depends on what was under the finger.

| Under the finger | What it means | What happens |
|---|---|---|
| The agent's own island | You want to tell it something | The card with a line to speak or type into |
| A button, a field, a swipe | You are helping | The same touch is replayed into the app. The agent waits next to you and goes on by itself |
| Nothing pressable, and the app does not react | You are stopping it | The "Continue?" card |
| A send, pay or delete button | Could be an accident | Not pressed. Press again if you mean it |
| The screen changed under the finger | You aimed at something else | Not pressed, press again |

The island is drawn over the app but takes no touches itself, otherwise it would get in the way of the agent's own presses. The guard knows where it is and tells such a touch from one meant for the app below.

After the first touch the screen is fully yours. The ribbon has a button to tell the agent something. If the app's keyboard is open at that moment, it switches from the app to the agent's card. A thin ribbon shows a countdown that restarts with every touch and waits without a limit on password fields and closed apps. When the agent goes on, the model is told what you pressed and that it must not undo it. The rules are in `Coop.kt`, which has no Android in it and is covered by plain unit tests.

It also works the other way round: when an app ignores three presses in a row, the agent is told to stop trying and ask you to press.

## Memory and context

The server keeps a **journal** instead of a chat history: the request word for word, requirements, goals and their state, facts with quotes, whole lists, dead ends and irreversible actions. Compaction is then not a summary written by a model but a clean window built from the journal plus the last few steps.

The prompt is ordered by how often it changes: rules, task, journal, recent steps, and only then the current screen. The first parts stay byte for byte the same, so most of the input is read from the provider's cache. Old screens are never resent.

- **Facts are checked by code.** A quote must be on one of the recent screens or in a stored list, otherwise the fact is rejected and the driver has to look again.
- **Lists stay out of the context.** The driver sees a short description and can ask a question about a list; a separate request searches all of its rows.
- **Tables are built by code** from the rows that were read. A model only names the columns.

## Roles and models

Defaults are in [`server/src/config.ts`](../server/src/config.ts); each role can be changed with an environment variable and has a fallback.

| Role | What it does | Default |
|---|---|---|
| Driver | Chooses the next command, without reasoning | Claude Haiku 5.5 |
| Careful driver | The same after a stumble, with brief reasoning | Claude Haiku 5.5, low |
| Planner | Turns the request into requirements and goals | DeepSeek V4.1 Flash |
| Guide | Finds another way when the driver is stuck | GPT-6.1 Terra, low |
| Judge | Checks the evidence and writes the result | GPT-6.1 Terra, low |
| Viewer | Describes list pages from pictures | Claude Haiku 5.5 |
| Picker, layout | Search a stored list, name table columns | DeepSeek V4.1 Flash |
| Enough | Is the question already answered? | GPT-6 Luna |
| Speech | Dictation | MAI-Transcribe 2.5 |

## Knowing when to stop

A planner that adds "all accounts have been looked through" to a question about *which* account can turn ten seconds into four minutes. Three things prevent it:

- the planner tells a **search** (over with the first find) from a **survey** (needs every place);
- after each new fact a small model is asked, next to the main loop, whether the user would already say thanks;
- the judge treats drafted requirements as a draft: only your own words are binding.

In the other direction, code watches for going in circles: the same command on the same screen, steps without new facts, rejected commands. That calls the guide first, then you.

## Failures

- Commands are numbered for the whole task, so none is executed twice.
- An irreversible action is written to disk as "about to" before it is pressed. If the outcome is unknown after a crash, the agent looks at the screen and does not press again.
- After a reconnect nothing unfinished is repeated: the phone shows the current screen and the driver decides afresh.
- The touch guard is held on a lease. If the app hangs, the screen turns off or a call comes in, the screen is released at once.

`tools/storm` cuts the connection, restarts and stops the server, leaves the app, kills the agent's process and turns the screen off in the middle of a task, and checks that the result is still right.

## Known limits

- The home and back gestures and the notification shade belong to Android and work as usual during a task. The agent notices that the screen is different.
- When an element cannot be pressed through an action, the agent draws a gesture. For those fractions of a second a touch of yours reaches the app directly.
- Products are recognised by photos with a model, which can be vague about similar goods.
- One task at a time, and it occupies the screen. Working in the background on a virtual display is not done yet.
- Tested on one phone model (Galaxy S23+, One UI).
