# Changelog

The app and the server share one version number.

## Unreleased

### Changed
- Stopped and failed tasks are now in "Needs you" and in its count. Cancel a task to take it off the list.

### Fixed
- A stopped or failed task has a way on: Continue, Reply, View changes and Cancel.
- The task page, the task card and the alert say why a task stopped or failed. The common reasons are in
  English and Arabic.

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
