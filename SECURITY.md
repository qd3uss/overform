# Security

This app can see and press things on a phone, so security reports are taken first.

**Please report privately**: use [Report a vulnerability](https://github.com/qd3uss/overform/security/advisories/new) on GitHub, not a public issue. Describe what an attacker needs, what they get, and how to repeat it. Remove personal data from screenshots.

You can expect a first answer within a week. This is a small project without a bug bounty.

Especially interesting:

- text on the screen that makes the agent do something you did not ask for, past the confirmation card;
- an irreversible button that is pressed without a confirmation;
- a closed app, a password field or a one-time code that reaches the server;
- a way to talk to the server without the device token, or to a phone without its server's key;
- a touch that does not stop the agent.

Only the latest version is supported. How the protection is meant to work is described in [docs/safety.md](docs/safety.md).
