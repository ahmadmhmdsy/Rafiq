# Rafiq for Android

Kotlin + Jetpack Compose client for [Rafiq](../README.md), the self-hosted agent coordinator.
Package `app.rafiq`. Min SDK 29, compile/target SDK 36.

The app pairs with your Rafiq server by QR code (or a pasted `rafiq://pair?...` link), keeps a local
Room cache of tasks, approvals and chat in sync over REST catch-up plus the WebSocket stream, and lets you
approve or deny agent actions from the phone. The blueprint and frozen contracts live in
[`../docs/blueprint/`](../docs/blueprint/).

## What is implemented

- Pairing link parser, session storage in Android Keystore, health check and pairing flow.
- Tasks, approvals, chat, brief, costs, diagnostics, settings and fake scenarios (debug only).
- Background sync: `GET /v1/events?since=` catch-up plus the WebSocket `/v1/stream?since=`
  (the server also exposes `GET /v1/events` for polling), cached in Room.
- Day-one features: BYOK assistant chat, task diff viewer, task file browser, scheduling and
  sub-agent runs. The file browser, sub-agent grouping and artifact events are app-side features
  beyond the frozen server contract; see [Server compatibility](#server-compatibility).
- **Pairing with the camera** (CameraX + ZXing) and **push notifications** (UnifiedPush + ntfy)
  for approval requests, tasks that need you / are blocked / failed, the morning brief and server
  notices — including approve/deny actions straight from the notification, on the lock screen and
  with the app closed. Push requires the server's B7 endpoints (`GET /v1/push/config`,
  `PUT /v1/devices/me/push`). A stored push endpoint is bound to its server: changing servers
  re-registers a fresh endpoint, and forgetting the server clears the local registration.

## Server compatibility

Everything in the frozen server contract works against the stock B0–B9 server: pairing/health,
devices, tasks, task events, task messages/cancel/done, diff, approvals and decisions, coordinator
chat and history, the event stream, agents, repos, costs and push registration. Push notifications
and camera pairing use the same base URL and B7/B9 routes.

A few extras have no route or field in `docs/blueprint/contracts.md`:

- **Task file browser** — `GET /v1/tasks/{id}/artifacts`, `/file`, `/file/raw`. Against a stock
  server `/artifacts` answers 404 and the Files tab shows its empty state; opening a preview maps
  404 to `not_supported` ("File previews are not available on this server."). The fake backend and
  in-app assistant tools still exercise these endpoints. If the server adds them later, the app
  uses them unchanged.
- **Sub-agent grouping** — `Task.parent_task_id` and `Task.agent_role` are optional app-side fields;
  the stock server sends neither, so the Sub-agents tab stays empty and the UI falls back to the
  Timeline tab.
- **Artifact timeline chips** — only the fake backend emits `task.artifact`.

`GET /v1/me` exists on the server and is not used by the app.

## Build and test

Prerequisites: JDK 21 and an Android SDK with platform 36 and build-tools. Robolectric 4.16 runs
SDK 36 tests only on Java 21 (the app itself still compiles for Java 17 bytecode). Point
`ANDROID_HOME` at the SDK; if the environment also sets `ANDROID_SDK_ROOT`, both must point at
the same directory.

```powershell
cd android
.\gradlew.bat assembleDebug
.\gradlew.bat testDebugUnitTest --no-daemon
```

On Linux/macOS use `./gradlew`. The debug APK is written to
`app/build/outputs/apk/debug/app-debug.apk`.

### Robolectric on Windows

Robolectric 4.16.1 URL-encodes `user.home` when it locates the `android-all` jar. If the Windows
profile path contains a space (for example `C:\Users\Ahmad Mahmoud`), unit tests fail with a
native/SQLite `UnsatisfiedLinkError`. The build avoids this by pointing Robolectric at a flat
directory of jars:

```powershell
pwsh -File scripts\robolectric-deps.ps1
```

The script copies the `android-all-instrumented` jars from `~/.m2/repository` into
`android/.robolectric-deps/` (gitignored). `app/build.gradle.kts` detects that directory
automatically; `ROBOLECTRIC_DEPS_DIR` overrides it (for example `D:\robolectric-deps`). If the
directory is empty, run the tests once without either override so Gradle downloads the jars, then
run the script.

## Notifications (UnifiedPush + ntfy)

The app is a UnifiedPush connector. Install the **ntfy** Android app as the UnifiedPush distributor
(F-Droid/Play), then in Rafiq open **Settings → Notifications → ntfy (UnifiedPush)**. Rafiq fetches
the server's VAPID public key, registers with the distributor, sends the endpoint and Web Push keys
to the server (`PUT /v1/devices/me/push`) and posts a local notification whenever the server pushes
an ids-only payload (`{"v":1,"seq":…,"kind":…,"task_id":…,"approval_id":…}`). The app wakes,
resumes from its persisted `lastSeq`, pages `GET /v1/events?since=…` until the pushed seq is
covered, applies the events and notifies from them; a wake for an already-applied seq fetches
nothing. `server.notice` events (for example a push endpoint that the server dropped) are shown
as a tasks-channel notification and a snackbar in the app.

On Android 13+ the first push setup asks for the notification permission. Channels:
`rafiq_approvals` (high), `rafiq_tasks` (default), `rafiq_brief` (default). Approval notifications
carry **Approve** / **Deny** actions that call `POST /v1/approvals/{id}/decision` in the background.
When **Settings → Approvals → Confirm before approving** is on, Android 12+ marks the Approve action
as requiring device authentication, while Android 11 opens the app's approval screen instead; if a
locked-device Approve still reaches the handler it opens the app rather than sending the decision.
Deny remains one tap. Telegram and None modes only update the device's mode on the server; Telegram
alerts come from the server's own bot.

Push catch-up runs fetch → apply → notify under one process-wide mutex so concurrent wakes cannot
double-post, and an approval already resolved locally is never re-posted from a stale event.
Diagnostics and Developer Tools show the last 300 log lines; the same redacted lines are mirrored
to logcat under `Rafiq/<tag>` and to `filesDir/logs/rafiq.log` (rotated at 1 MB, one backup).

## Pairing by camera

**Scan QR code** on the pairing screen opens a CameraX scanner (`QrScannerActivity`) that decodes QR
codes with ZXing and hands the `rafiq://pair?v=1&u=…&c=…&s=…` link to the normal pairing flow. The
`CAMERA` permission is requested the first time the scanner is opened.

## Project layout

- `app/src/main/java/app/rafiq/core/contracts/` — frozen API/domain contracts and models.
- `app/src/main/java/app/rafiq/data/` — HTTP/WebSocket clients, Room, push, pairing, repositories.
- `app/src/main/java/app/rafiq/domain/` — settings, session monitor, pairing link parser.
- `app/src/main/java/app/rafiq/ui/` — Compose screens, theme, navigation.
- `app/src/test/` — JUnit + Robolectric + MockWebServer tests.

## Release

Release builds read signing material from `KEYSTORE_PATH`, `STORE_PASSWORD` and `KEY_PASSWORD`.
If any of those environment variables is unset, Gradle skips release signing with a clear message
(debug builds and unit tests are unaffected). Never commit keystores, passwords, or `.env` files.
Building and publishing a signed APK is a human-only step (T12).
