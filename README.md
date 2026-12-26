# RafiqSham: control AI coding agents from your Android phone

[![Checks](https://github.com/ahmadmhmdsy/Rafiq/actions/workflows/checks.yml/badge.svg?branch=main)](https://github.com/ahmadmhmdsy/Rafiq/actions/workflows/checks.yml)
[![Release](https://img.shields.io/github/v/release/ahmadmhmdsy/Rafiq?include_prereleases&label=release)](https://github.com/ahmadmhmdsy/Rafiq/releases)
[![License: Apache-2.0](https://img.shields.io/badge/license-Apache--2.0-blue)](LICENSE)

**English** · [العربية](README.ar.md)

RafiqSham is a self-hosted server for your Windows PC and an Android app. Give **Claude Code** or **DeepSeek
Harness** a task from your phone. The agent works in your own repository and asks you before it does
something that needs approval. You approve or deny it from the notification.

There is no RafiqSham account and no RafiqSham cloud. The server is yours, and you bring your own agents and keys.

**[Download the Android app](https://github.com/ahmadmhmdsy/Rafiq/releases)** · **[Setup guide](docs/SETUP.md)** ·
**[Changes](CHANGELOG.md)**

> **Preview.** RafiqSham has been tested on Android emulators, but not yet fully on a real phone. Expect rough edges.

<p>
  <img src="docs/images/tasks.png" width="200" alt="RafiqSham's Tasks screen on Android, with one coding task waiting for approval">
  <img src="docs/images/changes.png" width="200" alt="Reviewing an AI coding agent's code changes in RafiqSham on a phone">
  <img src="docs/images/tasks-arabic.png" width="200" alt="RafiqSham's Tasks screen in Arabic, laid out right to left">
  <img src="docs/images/approval-alert.png" width="300" alt="Android notification from RafiqSham with Approve and Deny buttons">
</p>

## What it does

- **Approve from your phone.** Each request is answered once, with Approve or Deny. No answer in 30 minutes
  means deny.
- **Start and follow tasks.** See progress, code changes and costs, reply to the agent, or ask the chat to
  start a task for you.
- **Keep your checkout clean.** Each task gets its own git worktree and branch.
- **Get alerts your way.** Use Google push, a direct connection to your own server, ntfy or Telegram.
- **Start the day with a list** of what is waiting for you and what failed.
- **Use it in English or Arabic**, with full right-to-left layout.

## How it works

```mermaid
flowchart LR
    phone["Android app"] <-->|"HTTPS over Tailscale"| server["RafiqSham server on your PC"]
    server <-->|"Agent Client Protocol"| agent["Claude Code or DeepSeek Harness"]
    agent --> tree["Git worktree for this task"]
```

The server talks to agents through the [Agent Client Protocol](https://agentclientprotocol.com/) (ACP). It
listens only on your PC by default, and [Tailscale](https://tailscale.com/) gives the phone a private way in
without an open port.

## Get started

You need a Windows 10 or 11 PC that is on while agents work, Android 10 or later, Tailscale on both, at least
one supported agent, and an API key for the chat model.

1. On the PC, install the tools and get the code: [setup guide](docs/SETUP.md) (English and Arabic).
2. In the `server` folder, run `uv run rafiqsham setup`. It writes the first settings from what is installed.
3. Run `uv run rafiqsham doctor`. It checks each part and says what to fix.
4. Install the app from [Releases](https://github.com/ahmadmhmdsy/Rafiq/releases).
5. Run `uv run rafiqsham serve`, then `uv run rafiqsham pair` in a second window, and scan the code.

## Before you install it: what RafiqSham can do on your PC

RafiqSham starts coding agents under **your Windows account**. They can read and change files and run commands.

- **A worktree is not a sandbox.** It keeps changes apart in git. It does not stop an agent from reaching
  other files on the PC.
- **The agent decides when to ask.** RafiqSham enforces your answer to every request it receives, but an agent
  can act without asking if its own settings allow that. Keep its approval mode on.
- **Anyone who can use a paired phone can start tasks.** Keep a screen lock on it, and remove a lost phone with
  `rafiqsham devices revoke`.

Read [SECURITY.md](SECURITY.md) and [the privacy page](docs/PRIVACY.md) for the details.

## Questions

**Does my code go through a RafiqSham service?** No, there isn't one. Your coding agent and the chat still send
what they need to the AI provider you chose. Push alerts carry only ids and are encrypted for your phone.

**What does it cost?** RafiqSham is free and open source. You pay your AI provider for what the agents and the
chat use.

**Does it work with other coding agents?** The server can start agents that support ACP, but only Claude Code
and DeepSeek Harness have been tried. goose is in the example settings and untested.

**Can I run the server on Linux or macOS, or use an iPhone?** Not yet. Only Windows is supported for the
server, and there is no iPhone app.

**Does it work while the PC is off?** No. The agents run on your PC, so it has to be on.

## Known limits

- One person per server.
- Alerts need the phone to reach the server. If it can't, RafiqSham shows an alert without details.
- Telegram alerts are experimental: they are covered by automated tests but not yet by a live test.
- RafiqSham never merges or deletes a task's branch for you.

## Development

| Part | Folder | Checks |
|---|---|---|
| Server (Python 3.12, FastAPI) | `server/` | `uv run ruff check .` and `uv run pytest -q` |
| Android app (Kotlin, Jetpack Compose) | `android/` | `.\gradlew.bat testDebugUnitTest lintDebug` |

Start with [CONTRIBUTING.md](CONTRIBUTING.md). The design is in [docs/blueprint](docs/blueprint/), and app
details are in [android/README.md](android/README.md).

## License

[Apache-2.0](LICENSE). RafiqSham is an independent project. It is not affiliated with or endorsed by Anthropic,
DeepSeek, Google or Tailscale.
