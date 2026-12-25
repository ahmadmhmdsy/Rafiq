# Changelog

The app and the server share one version number.

## Unreleased

### Changed
- Rafiq is now called RafiqSham (رفيق الشام). On the phone it installs as a new app: pair it again, then
  uninstall Rafiq. On the PC your data, settings and the `rafiq` command keep working. See the
  [setup guide](docs/SETUP.md), "Coming from Rafiq 0.9.0".
- An agent that has had nothing to do for 30 minutes after its last turn is stopped. The task and its
  changes stay; your next message starts the agent again without its earlier conversation. Set
  `agent_idle_min` in `config.yaml` to change the time, or to 0 to keep agents running.
- AI Provider settings: choose a model from your provider's own list. RafiqSham no longer fills in a model
  name that the provider may have retired.
- The OpenCode Go preset uses the address for Go. The old one was for pay as you go. If you already use
  this preset, tap it once in AI Provider settings and save.
- Stopped and failed tasks are now in "Needs you" and in its count. Cancel a task to take it off the list.

### Fixed
- Tapping an alert opens the task it is about, and an approval alert opens that task at the approval's
  card. A tap with an id that doesn't look right opens the task list.
- Opening the app no longer clears the alert of an approval you haven't decided. Closing the app brings
  such alerts back without a sound. A task's alert goes when you open the task or the task goes on.
- An undecided approval reminds you around half its time and around 5 minutes before it ends. The times are
  not exact, and Android may hold a reminder back while the phone is in deep sleep.
- An approval alert shows the first line of the command on an unlocked phone. A locked one shows no details.
- After a long absence, everything older than a day is one alert instead of many. An agent that stopped
  early gives one alert instead of two.
- When the app's assistant suggests a decision, you now see the real approval with its command before you
  decide. If it ended or changed meanwhile, or the server can't be reached, nothing is sent.
- Long values on the assistant's confirm cards have "Show all" instead of being cut after four lines.
- The app's assistant no longer gets stuck when you type while a confirmation waits, press Stop, or close
  the app in the middle of an action. With several confirmations it goes on once you have decided them all.
- An approval alert no longer gets lost when tasks are busy. The app reads the server's log to the end,
  tries again if it runs out of time, and asks for the approval itself first.
- A task that waits for your answer no longer stops other tasks from running.
- A task whose agent reached its limit no longer shows as done. It waits in "Needs you" and says that the
  agent stopped early. Your next message continues it.
- A task shows its earlier summary again after it was "Queued".
- A very long command now keeps its end and says how many characters are hidden. The app warns you and
  asks again before you approve it, and its alert has no Approve button.
- Forgetting a server now also clears its scheduled tasks, the assistant's chat, the logs and every alert
  from the phone. A scheduled task only runs on the server it was made for.
- A scheduled task that can't reach your server is tried again for an hour, and then you get an alert. After
  a dropped connection, RafiqSham first checks whether the task already started.
- The app's logs are left out of phone backups and transfers.
- A stopped or failed task has a way on: Continue, Reply, View changes and Cancel.
- A task's changes stay open: View changes is there while a task works and after it is done or cancelled.
  The Changes page offers only what fits the task, so no Reply for a cancelled one.
- On a tablet, Reply on the Changes page puts the cursor in the task's reply field.
- The task page, the task card and the alert say why a task stopped or failed. The common reasons are in
  English and Arabic.
- Arabic text has its own font now, IBM Plex Sans Arabic, so it looks the same on every phone. Before, the
  app's font had no Arabic letters and each phone used its own.
- Counted texts use the right Arabic form, such as "ملفان" and "11 ملفاً". Errors start with a sentence in the
  app's language, with the server's own words under it.
- Task pages and other inner screens no longer leave a second gap for the status bar, and the message fields
  sit right on the keyboard.
- Colored code text, such as the added and removed line counts, shows its colors.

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
