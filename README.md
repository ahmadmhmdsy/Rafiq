# Rafiq

Run coding agents on your own PC and stay in charge of them from your Android phone.

Rafiq is a small server for your Windows PC and an Android app. You give an agent a task from the
phone, it works in your repository, and it asks you before it does something that needs approval.
There is no Rafiq account and no Rafiq cloud: the server is yours, and you bring your own agents and keys.

> **Status: 0.9, preview.** It has been tested on Android emulators. It has not yet been through a full test
> on a real phone, and no release has been published. Expect rough edges.

<p>
  <img src="docs/images/tasks.png" width="260" alt="The Tasks screen in the Rafiq app">
  <img src="docs/images/approval-alert.png" width="380" alt="An approval alert with Approve and Deny buttons">
</p>

## What it does

- Starts tasks for **dsh** (DeepSeek Harness) and **Claude Code** through the Agent Client Protocol (ACP).
- Gives each task its own git worktree and branch, so your main checkout stays as it was.
- Sends approval requests to your phone. You approve or deny one action at a time; no answer in 30 minutes
  means deny.
- Shows progress, diffs, costs and a morning list, and has a chat that can start and follow tasks.
- Sends alerts without a second app on phones with Google services. ntfy and Telegram are optional.
- Works in English and Arabic.

## What you need

- A Windows 10 or 11 PC that is on while agents work
- Android 10 or later
- [Tailscale](https://tailscale.com/) on both, so the phone reaches the PC without an open port
- At least one supported coding agent, and an API key for the chat model

## Get started

Follow the [setup guide](docs/SETUP.md) (English and Arabic). `rafiq doctor` checks each part and says what
to fix.

## Before you install it: what Rafiq can do on your PC

Rafiq starts coding agents under **your Windows account**. They can read and change files and run commands.

- **A worktree is not a sandbox.** It keeps changes apart in git. It does not stop an agent from reaching
  other files on the PC.
- **The agent decides when to ask.** Rafiq enforces your answer to every request it receives, but an agent
  can act without asking if its own settings allow that. Keep its approval mode on.
- **Anyone who can use a paired phone can start tasks.** Keep a screen lock on it, and remove a lost phone with
  `rafiq devices revoke`.

Read [SECURITY.md](SECURITY.md) and [the privacy page](docs/PRIVACY.md) for the details.

## Known limits

- The server is supported on Windows only for now.
- One person per server.
- Alerts need the phone to reach the server. If it can't, Rafiq shows an alert without details.
- Telegram alerts are experimental: they are covered by automated tests but not yet by a live test.
- goose is in the example configuration but untested.
- Rafiq never merges or deletes a task's branch for you.

## Development

| Part | Folder | Checks |
|---|---|---|
| Server (Python 3.12, FastAPI) | `server/` | `uv run ruff check .` and `uv run pytest -q` |
| Android app (Kotlin, Compose) | `android/` | `.\gradlew.bat testDebugUnitTest lintDebug` |

See [android/README.md](android/README.md) for the app and [docs/blueprint](docs/blueprint/) for the design.
Changes are listed in [CHANGELOG.md](CHANGELOG.md).

## License

[Apache-2.0](LICENSE)
