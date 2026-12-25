# Changelog

The app and the server share one version number.

## Unreleased

### Changed
- An agent that has had nothing to do for 30 minutes after its last turn is stopped. The task and its
  changes stay; your next message starts the agent again without its earlier conversation. Set
  `agent_idle_min` in `config.yaml` to change the time, or to 0 to keep agents running.

### Fixed
- An approval alert no longer gets lost when tasks are busy. The app reads the server's log to the end,
  tries again if it runs out of time, and asks for the approval itself first.
- A very long command now keeps its end and says how many characters are hidden. The app warns you and
  asks again before you approve it, and its alert has no Approve button.
- A task that waits for your answer no longer stops other tasks from running.
- A task shows its earlier summary again after it was "Queued".

## 0.9.0 (2026-12-23)

First version prepared for other people to use.

### Added
- Alerts without a second app on phones with Google services. ntfy is now optional.
- Stay connected: alerts straight from your own server on phones without a push service. Off by default.
- `rafiq setup` writes the first config from what is installed and can start Rafiq when you log in.
- Diagnostics show the last event received and whether Stay connected is running.
- An alert without details when the phone can't reach your server, so a request isn't missed silently.
- A guided notification permission step in Settings.
- README, security and privacy pages, automatic checks and releases.

### Changed
- Approving from a notification asks you to unlock first, by default. Details are hidden on the lock screen.
- The morning list uses the PC's own time zone unless you set another.
- Cancelling a waiting task no longer talks about work the agent has done.

### Fixed
- Telegram approvals now appear in the server log like other approvals.
- Pulling to refresh while offline shows a clear message.
- Approving from the lock screen no longer gets lost when the phone is slow to unlock.
- After the server is restored from an older backup, alerts keep arriving and the app reloads its data.
- Problems with idle connections and the new-task screen found in phone testing.
