# Changelog

The app and the server share one version number.

## Next version (not released yet)

### Added
- Stay connected: alerts straight from your own server on phones without a push service. Off by default.
- Diagnostics show the last event received and whether Stay connected is running.
- `rafiq setup` writes the first config from what is installed and can start Rafiq when you log in.

## 0.9.0 (not released yet)

First version prepared for other people to use.

### Added
- Alerts without a second app on phones with Google services. ntfy is now optional.
- An alert without details when the phone can't reach your server, so a request isn't missed silently.
- A guided notification permission step in Settings.
- README, security and privacy pages, and automatic checks.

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
