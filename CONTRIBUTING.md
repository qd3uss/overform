# Contributing

Thanks for looking in. The project is young, so a clear report is often worth more than a patch.

## Useful right now

- **Reports from other phones.** Which model and Android version, which app, what you asked, what happened. Android makers change a lot, and this has been tested on one phone model.
- **Dangerous buttons in other languages.** The lists in `server/src/safety.ts` cover Russian and English.
- **Translations** of the app: `android/app/src/main/res/values*/strings.xml` and `server/src/say.ts`.
- **Screens the agent reads badly**: an app whose list comes back empty, doubled or cut.

Please remove names, addresses, messages and order numbers from anything you attach. Screens are personal.

## Rules of the design

These are deliberate. A change that goes against one of them needs a good reason.

1. **No recorded routes and no per-app code.** The model decides from the screen. Code may read, check, wait and refuse; it does not know where a button is in a particular app.
2. **Word lists only ever stop an action.** They never press anything and never pick a command.
3. **The phone tells the truth.** If a press changed nothing, the report says so. Never report success that was not seen.
4. **Do not make the prompt longer to fix one case.** First see whether code can check it or a better report from the phone would explain it.
5. **Irreversible actions run once**, after a confirmation, on the same screen.

## Working on it

```bash
cd server && npm ci && npm test && npm run check       # no phone, no key, no network
cd android && ./gradlew :app:testDebugUnitTest :app:assembleDebug
```

The server tests run against a fake model that streams scripted answers, so a found bug can almost always become a test. Please add one with a fix.

With a phone on USB and a debug build (settings in `tools/env.example`):

```bash
tools/run "What is 17 times 23? Use the calculator" 60     # run a task and watch it
tools/help                                                 # real touches in the middle of a task
tools/storm                                                # cut, restart, kill, screen off
tools/ph screen                                            # what the agent sees right now
```

The touch tests press real buttons. Run them over the calculator only.

## Pull requests

- One topic per pull request, with a sentence about why.
- Comments explain reasons, not what the next line does.
- User-visible text is short and plain, in English and Russian if you can. If you cannot, say so and someone will help.

By contributing you agree that your work is published under the [Apache-2.0](LICENSE) license.
