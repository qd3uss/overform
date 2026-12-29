# Setup

You run your own server and build your own app. The app only ever talks to the server it was built for: the address, the server's key and the device token are compiled into it.

## What you need

- A phone with Android 14 or newer.
- A server the phone can reach. 512 MB of memory is enough. For a try-out, your own computer in the same Wi-Fi works too.
- An [OpenRouter](https://openrouter.ai) key. Set a spending limit on it.
- For building: JDK 21 and the Android SDK (platform 37), or just Android Studio.

## 1. Settings and keys

```bash
tools/setup wss://203.0.113.10:29443
```

This creates `.secrets/`, which is ignored by git:

| File | What it is |
|---|---|
| `cert.pem`, `key.pem` | The server's own certificate. No domain or certificate authority is needed: the app checks the key itself |
| `env` | Server settings: the device token and a place for your OpenRouter key |
| `device.properties` | What gets compiled into the app: address, key fingerprint, device token |

Open `.secrets/env` and put your OpenRouter key after `OVERFORM_KEY=`.

## 2. Server

**Docker**

```bash
docker compose up -d
docker compose logs -f
```

**Without Docker**, with Node 24 or newer:

```bash
cd server
npm ci
set -a; . ../.secrets/env; set +a
CERT=../.secrets/cert.pem KEY=../.secrets/key.pem npm start
```

**As a systemd service on another machine**: put the ssh host into `tools/.env` (see `tools/env.example`) and run `server/deploy.sh`. It creates a separate user, copies the files to `/opt/overform` and starts the service. It touches nothing else on the machine.

Open port 29443 (TCP) in the firewall.

## 3. App

```bash
cd android
./gradlew :app:installDebug
```

For everyday use build a release version with your own signing key: put `release.jks` (key alias `overform`) and `release.properties` with a line `store=<password>` into `.secrets/`, then run `./gradlew :app:installRelease`. Keep that file: without it you cannot update the app without removing it first.

## 4. First launch

The setup page shows what is still missing:

- **Screen control.** The accessibility service. Android warns you about it, and it is right to: read [safety.md](safety.md) first. If the switch is greyed out, open the app's page in the system settings, tap the three dots and choose "Allow restricted settings".
- **Microphone**, if you want to dictate.
- **Notifications**, for questions while you are not looking at the screen.
- **Battery without restrictions**, otherwise some phones put the service to sleep.

Then start the app from its icon, or put it into the edge panel on a Samsung phone, and say what you want.

## Settings

All of them are environment variables of the server.

| Variable | Default | What it does |
|---|---|---|
| `OVERFORM_KEY` | | OpenRouter key |
| `DEVICE_TOKEN` | | Lets only your phone in |
| `PORT` | `29443` | |
| `DATA` | `./data` | Task journals, deleted after 14 days |
| `SOFT_COST`, `HARD_COST` | `0.5`, `1.5` | Dollars per task. At the first the guide checks that there is real progress, at the second the agent asks you whether to go on |
| `DRIVER`, `JUDGE`, `PLANNER`, … | see `config.ts` | Models of a role as JSON, first the main one, then the spares |
| `LOG=1` | off | Print every step |
| `FULL=1` | off | Keep full requests with screenshots. Only for debugging |

## If something does not work

| What you see | What to check |
|---|---|
| "No connection" | The port is open, the address in `device.properties` is right, and the app was rebuilt after `tools/setup` |
| The service turns itself off | Battery restrictions, or Android's Advanced Protection mode |
| The agent does not see an app | It may be on the list of closed apps, or draw its own interface without accessibility information, as games do |
