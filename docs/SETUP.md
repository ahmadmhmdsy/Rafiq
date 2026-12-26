# Setting up RafiqSham

[English](#english) · [العربية](#العربية)

## English

RafiqSham has two parts:

- the **server** in `server/` (Python 3.12, FastAPI): drives coding agents over ACP, runs the
  coordinator chat, stores tasks, approvals and costs, and sends notifications;
- the **Android app** in `android/` (app ID `app.rafiqsham`): tasks, approvals, chat, morning list,
  costs, camera QR pairing and push notifications.

The server listens on `127.0.0.1:8787` only, next to your coding agents. Your phone reaches it over
**Tailscale Serve** (private tailnet HTTPS) — never expose the port to the internet. Push
notifications work without another app, through the Google service already on most Android phones.
The **ntfy** app and your own Telegram bot are optional alternatives. Commands below are for PowerShell. Paths with spaces are fine, but
keep them in quotes.

### Before you start

- Windows 10/11 PC with PowerShell and internet access.
- [uv](https://docs.astral.sh/uv/) (installs and runs Python 3.12), Git, and Node.js 20+ if you use
  the dsh and/or Claude Code agents.
- A coding-agent CLI RafiqSham can drive (at least one):
  - **dsh**: a DeepSeek Harness checkout (see `config.example.yaml` for the example command), or
    `dsh` on `PATH`;
  - **Claude Code**: `npm install -g @agentclientprotocol/claude-agent-acp`, signed in with
    `claude auth login --claudeai` for a subscription (or an `ANTHROPIC_API_KEY`).
- A [Tailscale](https://tailscale.com/) account, with the PC and the phone in the same tailnet.
- An Android phone (Android 10+, min SDK 29) with Tailscale installed.
- Only if you build the APK yourself: JDK 21 and Android SDK platform 36 + build-tools.
- Optional: a Telegram bot token and your numeric Telegram user id.

### 1. Install uv

```powershell
winget install --id astral-sh.uv -e
```

Open a new terminal afterwards. uv installs Python 3.12 for RafiqSham on its own.

### 2. Get the code

```powershell
git clone https://github.com/ahmadmhmdsy/Rafiq.git "C:\rafiqsham"
```

This guide uses `C:\rafiqsham`. Any other folder works; change the paths below to match.

### 3. Install the server's packages

```powershell
cd "C:\rafiqsham\server"
uv sync
```

If uv cannot find Python 3.12, run `uv python install 3.12` first. `uv sync` creates
`server/.venv` with the project's dependencies. To run the checks (optional, for contributors):

```powershell
uv run pytest -q
uv run ruff check .
```

### 4. Create your config

RafiqSham keeps machine-local state in **`~/.rafiq`** (`%USERPROFILE%\.rafiq` on Windows):

| File | Purpose |
|---|---|
| `config.yaml` | settings, agents and repos (no secrets) |
| `.env` | API keys, Telegram token/user id (never committed or logged) |
| `rafiq.db` | SQLite database (created by the server) |
| `server_id` | this server's identity (created on first start) |
| `vapid_private.pem` | Web Push VAPID key, generated on first start; never share it |

**Quick way.** Install your agent first (and Tailscale, step 7, if you want the phone address filled
in), then run this from the `server/` folder with your own project folder:

```powershell
uv run rafiqsham setup --repo "C:\path\to\my-project"
```

It finds Claude Code and dsh on `PATH` and writes `config.yaml`. Repeat `--repo` for more projects. Add
`--autostart` to also start RafiqSham when you log in. It never overwrites an existing config, never
touches `.env` and changes nothing in Tailscale. Then go to step 5. If dsh runs from a source checkout,
or you want other settings, edit the file or use the manual way below.

**Manual way.** Run these from the `server/` folder (the one that contains `config.example.yaml`):

```powershell
New-Item -ItemType Directory -Force "$env:USERPROFILE\.rafiq"
Copy-Item config.example.yaml "$env:USERPROFILE\.rafiq\config.yaml"
notepad "$env:USERPROFILE\.rafiq\config.yaml"
```

In the config:

- **Agents.** Fix the `dsh` paths so they point at your DeepSeek Harness checkout, or use
  `command: dsh` with `args: ["--profile", "acp"]` if `dsh` is on `PATH`. Remove the `goose`
  block if Goose is not installed (it is marked `untested`). **Claude Code** needs the ACP adapter
  `claude-agent-acp` (npm package `@agentclientprotocol/claude-agent-acp`). If it is not on your
  `PATH`, give its full path, for example
  `command: C:\Users\you\AppData\Roaming\npm\claude-agent-acp.cmd`.
  It uses your Claude login (`claude auth login --claudeai` for a subscription), so it needs no API
  key; keep `session_mode: default` so every action asks for approval.
- **Repos.** Set `repos:` to the folders your agents may work in. Each one must be a git
  repository, for example `my-project: C:\path\to\my-project`.
- **Coordinator.** `coordinator_model` defaults to `deepseek/deepseek-chat`; its provider key must
  be in the server's environment (see step 5). `rafiqsham doctor` checks it via LiteLLM's env map.
- **Reaching the phone.** Set `public_url` to the HTTPS URL from Tailscale Serve (step 7), for
  example `https://my-pc.tailnet-name.ts.net`. You can also pass `--url` to `rafiqsham pair` instead.
- **Optional:** `timezone` / `brief_time` (default: this PC's time zone, `08:00`), `approval_timeout_min`
  (default 30), and `push_contact` (VAPID subject; a `mailto:` address you own is good practice).

The config holds no secrets. It only lists the *names* of secrets under `env_keys`, and fixed
non-secret values under `env` (the example sets `TSX_TSCONFIG_PATH` for dsh).

### 5. Put your secrets in ~/.rafiq/.env (you, by hand)

```powershell
notepad "$env:USERPROFILE\.rafiq\.env"
```

Write one `NAME=value` per line. Never commit this file, paste it into a chat, or show it to an
agent.

| Name | Needed for |
|---|---|
| `DEEPSEEK_API_KEY` | the chat coordinator (default model `deepseek/deepseek-chat`) and dsh |
| `DSH_HOME` | dsh, if you use a non-default dsh home |
| `TELEGRAM_BOT_TOKEN`, `TELEGRAM_ALLOWED_USER_ID` | optional: Telegram alerts (bot from @BotFather, your numeric user id) |
| `ANTHROPIC_API_KEY` | only if Claude Code uses an API key instead of your subscription |

`rafiqsham serve`, `rafiqsham brief --now` and `rafiqsham doctor` load `~/.rafiq/.env` themselves. Variables
already set in the environment win over the file; the file does not override `config.yaml` or
`RAFIQ_*` settings. An agent receives only the names listed in its `env_keys`, plus Windows basics
(`PATH`, `SYSTEMROOT`, `HOME`, `USERPROFILE` and a few ACP essentials) and its fixed `env` values.
On Linux/macOS `chmod 600 ~/.rafiq/.env`; on Windows your user profile ACL is usually enough.

### 6. Check everything

From the `server/` folder:

```powershell
uv run rafiqsham doctor
```

Every line says **OK**, **WARN** or **FIX**, and each FIX line includes the command or step that
fixes it. The doctor never prints secret values, only whether a name is set. It exits with code 1
if any check is FIX. It checks:

- Python 3.12+, the data folder, `.env` presence and (on Linux/macOS) permissions;
- database migrations against the latest Alembic revision;
- each agent: command on `PATH`, local file paths in `args`, `<command> --version`, and the
  agent's `env_keys` (names only);
- each repo: folder exists and is a git repository;
- the coordinator provider key, and Telegram (OK when both variables are set, WARN when neither,
  FIX when only one);
- Tailscale installed and `tailscale serve` proxying to `127.0.0.1:8787`;
- the VAPID push key (presence only; the private key is never read out);
- clock drift against `pool.ntp.org` (WARN if NTP is unreachable, FIX over 5 seconds).

On a first run, some lines are expected before the server starts: **Database** ("not created yet")
and **Push key (VAPID)** are WARN and `rafiqsham serve` fixes them; **Tailscale serve** is FIX until
step 7; missing `.env`, Telegram and empty `repos` are WARN. With no config at all, **Agents** is
FIX. Re-run the doctor after starting the server: target **no FIX**, and all **OK** once optional
items (Telegram, untested agents) are configured or removed.

### 7. Reach the server from your phone with Tailscale

Install Tailscale on the PC and on the phone and sign in to the same account on both:

```powershell
winget install Tailscale.Tailscale
tailscale up
```

Then expose the server to your tailnet over HTTPS:

```powershell
tailscale serve --bg 8787
tailscale serve status
```

This gives the server an HTTPS address that only your own devices can open (for example
`https://my-pc.tailnet-name.ts.net`). The server itself listens only on 127.0.0.1. Open that URL
from the phone's browser; `/v1/health` should return JSON. If the command fails, enable
MagicDNS/HTTPS for the tailnet in the Tailscale admin console and sign in again. Do **not** use
`tailscale funnel` (that publishes to the internet). `tailscale serve --bg` remembers its setting
across reboots.

`rafiqsham serve --allow-lan` exists only for a trusted LAN. The flag only permits a non-loopback bind:
also set `bind_host` in `config.yaml` (or `RAFIQ_BIND_HOST`) to that address, otherwise the server
still listens on 127.0.0.1. It prints a warning because traffic is plain HTTP and anyone on the
network can see device tokens. Not recommended.

### 8. Start the server

From the `server/` folder:

```powershell
uv run rafiqsham serve
```

Keep this terminal open for now. On first start the server applies database migrations, loads
`.env`, creates the VAPID key, and starts the morning-list scheduler and notifiers. Check it from
a second terminal:

```powershell
Invoke-RestMethod http://127.0.0.1:8787/v1/health
```

Now run `uv run rafiqsham doctor` again: **Database** and **Push key (VAPID)** should be OK, and the
Tailscale rows OK after step 7.

### 9. Pair the phone

In a second terminal, from the `server/` folder:

```powershell
cd "C:\rafiqsham\server"
uv run rafiqsham pair --url https://my-pc.tailnet-name.ts.net
```

This shows a QR code and a `rafiq://pair?...` link, valid for 10 minutes and single-use. If
`public_url` is set in `config.yaml`, `uv run rafiqsham pair` uses it and `--url` is not needed.
Without either, it falls back to the Android emulator URL and warns; your phone will not reach that.
Run `rafiqsham pair` again if the code expires.

### 10. Install the app, scan, and turn on notifications

**Easiest:** download the APK from the
[Releases page](https://github.com/ahmadmhmdsy/Rafiq/releases), compare its SHA-256 with the one on that
page, and open it on the phone. If the release says it is signed with a temporary key, uninstall the app
before you install a later version, then pair again.

**Or build it yourself.** A debug build is signed with your PC's own debug key, so it can't be
updated by a release APK; uninstall it first when you switch.

```powershell
cd "C:\rafiqsham\android"
.\gradlew.bat assembleDebug
```

- Requires JDK 21 (Android Studio's bundled JDK 21 works) and Android SDK platform 36 + build-tools.
  Set `ANDROID_HOME` (and `ANDROID_SDK_ROOT` if it is already set — both must point to the same
  SDK).
- The APK is `app/build/outputs/apk/debug/app-debug.apk` inside `android/`. From the `android/`
  folder, install it with `adb install -r app\build\outputs\apk\debug\app-debug.apk`, or copy it to
  the phone and allow installing from unknown sources.
- To sign your own release build, see `android/README.md`. Never commit a keystore or its passwords.

Open the app and pair:

- tap **Scan QR code** and point the camera at the terminal QR (grant camera permission), or
- paste the `rafiq://pair?...` link.

Allow notifications when the app asks. Alerts then turn on by themselves on phones with Google
services (next section). Pairing syncs tasks,
approvals, chat and the morning list; if the camera cannot read the QR, maximize the terminal window
or use the pasted link.

### Notifications

#### Instant alerts (default)

1. After pairing, open **Settings → Notifications**. **Instant alerts** should be on and say
   **Delivered by Google**. Nothing else needs installing, and no Google account or Firebase project
   is needed. Google sees when an alert is sent and its size; the content is encrypted.
2. To avoid Google, or on a phone without Google services, install the **ntfy** app (F-Droid or Play
   Store), then choose **Use ntfy instead**. RafiqSham never switches you back to Google by itself.
3. Verify end-to-end from the PC, from the `server/` folder:

   ```powershell
   cd "C:\rafiqsham\server"
   uv run rafiqsham brief --now
   ```

   The morning list appears in chat and a push notification arrives on the phone. Approvals from an
   agent arrive as high-priority notifications with **Approve** / **Deny** actions that work with the
   app closed. On a locked phone the details stay hidden, and **Approve** asks you to unlock first.
4. Keep the phone connected to Tailscale. If RafiqSham can't reach the server when an alert arrives, it
   shows "RafiqSham needs you" without details; connect and open the app. If alerts are late, exempt RafiqSham
   (and ntfy, if you use it) from battery optimisation. If a push address stops working, the server
   removes it and posts a notice; open **Settings → Notifications** and choose **Instant alerts** again.

Push payloads contain only `v`, `seq`, `kind`, `task_id` and `approval_id` — never prompts or
file contents. The app wakes and fetches the events over authenticated HTTPS.

#### Stay connected (no push service)

For phones where neither Google nor ntfy can deliver alerts. In RafiqSham choose **Settings → Stay
connected**. RafiqSham then keeps one connection open to your own server while the app is closed, and
nothing passes through another company.

- Android shows a permanent notification while it runs. Its **Stop** button turns the setting off.
- It uses more battery than instant alerts. Leave it off if those work for you.
- Android may still pause RafiqSham. Right after you turn it on, choose **Open battery settings** and
  exempt RafiqSham. On Xiaomi, Redmi and POCO phones also turn on **Autostart** for RafiqSham.
- With the screen off for a long time, a lost connection may only come back when the phone next wakes.
- It starts again after a phone restart or an app update.

Developer check, debug builds only. This acts as if a push had arrived:

```powershell
adb shell "am broadcast -a app.rafiq.debug.SIMULATE_PUSH -n app.rafiqsham/app.rafiq.debug.DebugPushReceiver --es payload '{\"v\":1,\"seq\":12,\"kind\":\"approval.requested\"}'"
```

#### Push probe (developer check)

`scripts/push_probe.py` sends one encrypted Web Push using the server's VAPID key (it never prints
the key). Run these from the `server/` folder:

```powershell
cd "C:\rafiqsham\server"
uv run python scripts/push_probe.py --new-topic
# subscribe to the printed topic in the ntfy app, then:
uv run python scripts/push_probe.py --endpoint https://ntfy.sh/<topic>
```

It should print `OK: HTTP 201 in <N> ms` (for example `OK: HTTP 201 in 42 ms`). Without
`--p256dh` / `--auth` a throwaway phone key pair is made,
so the push is encrypted exactly as RafiqSham sends it but the ntfy app cannot read the content — it
shows that a message arrived, which proves the endpoint, VAPID and encryption are accepted. Pass
the phone's UnifiedPush endpoint and keys (`--p256dh KEY --auth SECRET`) for a readable push.
Record the result in `docs/blueprint/route.md`; the everyday check is `rafiqsham brief --now` above.

#### Telegram (optional)

1. Create a bot with **@BotFather** and copy its token.
2. Find your numeric Telegram user id (for example with **@userinfobot**; a value like `123456789`).
3. Put both in `~/.rafiq/.env`:

   ```dotenv
   TELEGRAM_BOT_TOKEN=...
   TELEGRAM_ALLOWED_USER_ID=123456789
   ```

4. Restart `rafiqsham serve`. Approval requests arrive with **Approve** / **Deny** buttons; pressing one
   applies the same decision as the app (`decided_by=telegram`) and edits the message with the
   result. Task alerts have no buttons. Messages from any other Telegram account and all text
   messages are ignored — there is no chat over Telegram in v1, and `raw_input` is never sent.

Telegram is optional: the doctor row is WARN when unset and FIX when only one variable is present.
Restart the server after editing `.env`.

#### None

No push; the app catches up from the event stream when you open it. Approvals still wait on the
server until you decide or the timeout expires.

### Morning list, costs and everyday commands

- **Morning list**: posted daily at `brief_time` in `timezone` (default 08:00, this PC's time zone) as an
  assistant chat message, a `brief.posted` event and a push/Telegram notification. Post it now with
  `uv run rafiqsham brief --now`. The scheduler is read-only: it never starts tasks, decides approvals or
  calls agents.
- **Costs**: coordinator calls and agent turns are recorded in the costs table; `GET /v1/costs?days=7`
  returns one row per day (shown in the app). The Claude adapter reports its running cost/tokens;
  dsh reports none, so its turns record the duration and $0. On a Claude subscription login the
  dollar figure is what the same tokens would cost on the API, not a charge.
- **Commands** (run from `server/`): `uv run rafiqsham devices list`,
  `uv run rafiqsham devices revoke <device_id>`, and `uv run rafiqsham worktree prune --done` (add `--yes`
  to skip confirmation). Pruning force-removes the worktrees of done and cancelled tasks
  (`git worktree remove --force`), so commit or save anything in them first; the task branches
  `rafiq/<task>` are kept.

### Start RafiqSham when you log in (no admin needed)

`server/scripts/serve.ps1` starts `rafiqsham serve` hidden and appends output to
`~/.rafiq/server.log` (or `%RAFIQ_DATA_DIR%\server.log`). It works under both Windows PowerShell 5.1
(`powershell.exe`, used below) and PowerShell 7 (`pwsh.exe`), and writes the log as UTF-8. It finds
`uv` on `PATH` or in the common install folders; edit it if your `uv` is elsewhere. Check that
`rafiqsham doctor` has no FIX and a manual `rafiqsham serve` works before scheduling it.

**Option A: Task Scheduler (recommended).**

1. Open Task Scheduler.
2. Choose **Create Task** (not "Basic Task").
3. On the **General** tab: name it `RafiqSham Server`; keep your own user and choose **Run only when
   user is logged on** (needs no admin rights); leave **Run with highest privileges** unchecked.
4. On the **Triggers** tab: add **At log on**, set to your user only. Optionally set **Delay task
   for** 30 seconds so the network and Tailscale are ready.
5. On the **Actions** tab: add **Start a program**:
   - Program/script: `powershell.exe`
   - Add arguments:
     `-NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File "C:\rafiqsham\server\scripts\serve.ps1"`
   - Start in: `C:\rafiqsham\server`
6. On the **Conditions** tab: untick **Start the task only if the computer is on AC power**. Leave
   the network condition off (the server binds loopback; Tailscale reconnects by itself).
7. On the **Settings** tab: tick **Allow task to be run on demand** and **If the task is already
   running, do not start a new instance**; untick **Stop the task if it runs longer than 3 days**.
8. Right-click the task → **Run** to test, then check:

   ```powershell
   Get-Content "$env:USERPROFILE\.rafiq\server.log" -Tail 30
   Invoke-RestMethod http://127.0.0.1:8787/v1/health
   ```

   Sign out and back in to confirm it starts automatically.

**Option B: Startup folder (simplest).** Run `uv run rafiqsham setup --autostart` from `server/`. To do it by
hand instead, press Win+R, type `shell:startup`, and save this as
`rafiq.cmd` in the folder that opens:

```bat
@echo off
start "" powershell.exe -NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File "C:\rafiqsham\server\scripts\serve.ps1"
```

From the command line, `schtasks /Create /SC ONLOGON ...` is often refused without admin rights,
which is why the GUI steps are given. `tailscale serve --bg` remembers its setting, so it does not
need its own task.

To stop the server: Task Scheduler → select `RafiqSham Server` → **End**, or
`Stop-ScheduledTask -TaskName "RafiqSham Server"`. Ending the task can leave its `uv`/Python child
running: check `Get-NetTCPConnection -LocalPort 8787 -State Listen` and, if port 8787 is still
listening, stop the owning process (`Stop-Process -Id <OwningProcess>`). Do not start a second
server on port 8787 while one is running. If you move the checkout, update the task action or
delete `rafiq.cmd` from the Startup folder and run setup again. Use only one of the two options. The morning list is only sent while the server runs and the PC is awake at `brief_time`;
adjust Windows sleep settings if the PC sleeps before 08:00.

### Security and operations

- Keep the server on loopback + Tailscale Serve; never use Funnel, port forwarding, or
  `--allow-lan` on an untrusted network.
- Secrets live in `~/.rafiq/.env` and the VAPID private key in `~/.rafiq/vapid_private.pem`;
  `rafiq.db` stores push-registration keys (endpoint, `p256dh`, `auth`) and hashes of device tokens
  and pairing codes. Do not commit, paste, or log any of these; `rafiqsham doctor` checks names and
  permissions only. Known token patterns are redacted from server logs, but keep `server.log`
  private.
- Approvals are enforced in code: approve maps to `allow_once`, deny to `reject_once`; the agent's
  `raw_input` never leaves the server via push or Telegram.
- Back up with the server stopped: `~/.rafiq/rafiq.db`, `config.yaml`, `server_id`, `memory/` and
  (separately and securely) `vapid_private.pem` if you want to keep paired devices, push
  registrations and coordinator memory. The database uses SQLite WAL mode: if you must copy while
  the server is running, also copy `rafiq.db-wal` and `rafiq.db-shm` (or use SQLite's `.backup`
  command). Never share the backup (it contains device tokens and push keys); back up `.env`
  separately, never in git.
- Restore: stop the server, delete `rafiq.db`, `rafiq.db-wal` and `rafiq.db-shm` from the data folder
  (move them aside first if unsure), copy the backed-up files in, then start the server and run
  `uv run rafiqsham doctor`. The phone notices the older data and reloads it the next time you open the
  app. A phone paired after the backup was made has to be paired again.
- Revoke a lost phone with `uv run rafiqsham devices revoke <device_id>`.
- Upgrading: stop the server/task, `git pull`, `cd server; uv sync`, start again. `rafiqsham serve`
  applies new migrations on start; run `uv run rafiqsham doctor` afterwards.
- Coming from Rafiq 0.9.0, the app's first name:
  - **On the PC** your data, settings and paired phones stay. The folder is still `~/.rafiq`, settings still
    start with `RAFIQ_`, and the old `rafiq` command still works. Keep your folder and your Task Scheduler
    entry (`Rafiq Server`) as they are; the new names in this guide are for new setups.
  - **On the phone** RafiqSham installs as a new app beside Rafiq. Pair it with `uv run rafiqsham pair`, then
    uninstall Rafiq so you don't get each alert twice, and remove the old entry with
    `uv run rafiqsham devices revoke <device_id>`. App settings, the assistant's provider key and scheduled
    tasks don't move over.
- Agents run as your Windows user; RafiqSham bounds their actions through ACP approvals where the agent
  asks. Run only agents and repos you trust.

### Troubleshooting

**Logs.**

- `<data_dir>\logs\server.log` is the server's own rotating log (JSON lines, 5 MB × 5 files); it
  includes API, agent, scheduler and uvicorn entries. `<data_dir>\logs\agents\<task_id>.log` keeps
  each agent's stderr.
- Set `RAFIQ_LOG_LEVEL=DEBUG` (or `log_level: DEBUG` in `config.yaml`) for more detail.
- `scripts\serve.ps1` also keeps its raw console output in `<data_dir>\server.log` from start-up.
- Logs are redacted (device tokens, Bearer headers, Telegram bot tokens) but they are still private:
  don't paste them publicly.

| Symptom | What to check |
|---|---|
| `rafiqsham doctor` reports FIX for Tailscale | Install and sign in to Tailscale; run `tailscale serve --bg 8787`; check `tailscale serve status`. |
| Phone cannot open the server URL | Is Tailscale connected on the phone? Does the URL match `tailscale serve status`? Do `public_url` / `--url` use that URL? |
| `rafiqsham pair` warns about the emulator URL | Set `public_url` in `config.yaml` or pass `--url https://<machine>.<tailnet>.ts.net`. |
| Pairing code expired or already used | Codes are single-use and last 10 minutes; run `rafiqsham pair` again. |
| Agent FIX: command not found | Install the agent or set `agents.<name>.command` to its full path (on Windows use the resolved `.exe`/`.cmd` wrapper). |
| Agent FIX: missing files | Update the script paths in `agents.dsh.args` to your DeepSeek Harness checkout. |
| Agent keys WARN | Add the listed names to `~/.rafiq/.env` (or remove unused `env_keys`); `ANTHROPIC_API_KEY` is not needed with a Claude subscription login; restart `rafiqsham serve`. |
| Coordinator key FIX | Add the provider key for `coordinator_model` (default `DEEPSEEK_API_KEY`) to `~/.rafiq/.env`; restart. |
| Push not arriving | RafiqSham → Settings → Notifications → Instant alerts is on and names a delivery service; phone on Tailscale; battery optimisation off for RafiqSham (and ntfy, if used); then `rafiqsham brief --now`. |
| Telegram buttons missing | Both `TELEGRAM_*` variables in `.env`; restart `rafiqsham serve`; use the allowed Telegram account. Partial setup shows FIX in the doctor. |
| Port 8787 already in use | Another server is running (perhaps the scheduled task). Check `Get-NetTCPConnection -LocalPort 8787` and stop one. |
| Clock FIX in doctor | Sync Windows time: Settings → Time & language → Date & time → **Sync now**; retry the doctor. |
| APK build fails: wrong Java | Set `JAVA_HOME` to JDK 21 and open a new terminal; see `android/README.md`. |

---

## العربية

<div dir="rtl">

يتكوّن **رفيق الشام (RafiqSham)** من جزأين:

- **الخادم** في المجلد `server/` (Python 3.12 وFastAPI): يشغّل وكلاء البرمجة عبر ACP، ويدير محادثة
  المنسّق، ويحفظ المهام والموافقات والتكاليف، ويرسل الإشعارات؛
- **تطبيق أندرويد** في المجلد `android/` (معرّف التطبيق `app.rafiqsham`): المهام والموافقات والمحادثة والقائمة
  الصباحية والتكاليف والاقتران بمسح رمز QR والإشعارات.

يستمع الخادم على `127.0.0.1:8787` فقط بجانب وكلاء البرمجة، ويصل إليه هاتفك عبر **Tailscale Serve**
(رابط HTTPS خاص بشبكة tailnet) — لا تفتح المنفذ للإنترنت. تعمل الإشعارات دون تطبيق
آخر، عبر خدمة Google الموجودة في معظم هواتف أندرويد. أما تطبيق **ntfy** وبوت تيليجرام فبديلان اختياريان. الأوامر أدناه تُكتب في PowerShell،
والمسارات التي فيها مسافات لا بأس بها لكن ضعها بين علامتي تنصيص.

### قبل أن تبدأ

- حاسوب Windows 10/11 عليه PowerShell واتصال بالإنترنت.
- أداة [uv](https://docs.astral.sh/uv/) (لتثبيت Python 3.12 وتشغيل الخادم)، وGit، وNode.js 20 أو أحدث
  إن كنت تستخدم وكيل dsh و/أو وكيل Claude Code.
- وكيل برمجة واحد على الأقل يمكن لرفيق الشام تشغيله:
  - **dsh**: نسخة محلية من DeepSeek Harness (راجع `config.example.yaml` لأمر التشغيل)، أو الأمر
    `dsh` على `PATH`؛
  - **Claude Code**: ثبّت `npm install -g @agentclientprotocol/claude-agent-acp`، وسجّل الدخول عبر
    `claude auth login --claudeai` لاشتراك Claude (أو استخدم `ANTHROPIC_API_KEY`).
- حساب [Tailscale](https://tailscale.com/) يضم الحاسوب والهاتف في الشبكة نفسها.
- هاتف أندرويد (أندرويد 10 أو أحدث؛ min SDK 29) عليه تطبيق Tailscale.
- فقط إن كنت ستبني ملف APK بنفسك: JDK 21 وAndroid SDK بإصدار المنصة 36 وأدوات البناء.
- اختياريًا: رمز بوت تيليجرام ومعرّف مستخدمك الرقمي.

### ١. ثبّت uv

</div>

```powershell
winget install --id astral-sh.uv -e
```

<div dir="rtl">

افتح نافذة طرفية جديدة بعدها. سيثبّت uv إصدار Python 3.12 لرفيق الشام وحده.

### ٢. انسخ الكود

</div>

```powershell
git clone https://github.com/ahmadmhmdsy/Rafiq.git "C:\rafiqsham"
```

<div dir="rtl">

إن لم يكن المستودع منشورًا بعد فاستخدم النسخة الموجودة على هذا الحاسوب.

### ٣. ثبّت حزم الخادم

</div>

```powershell
cd "C:\rafiqsham\server"
uv sync
```

<div dir="rtl">

إن لم يجد uv إصدار Python 3.12 فشغّل `uv python install 3.12` أولًا. يُنشئ `uv sync` بيئة
`server/.venv` ويثبّت الحزم. للتحقق (اختياري للمطوّرين):

</div>

```powershell
uv run pytest -q
uv run ruff check .
```

<div dir="rtl">

### ٤. أنشئ ملف الإعداد

يحفظ رفيق الشام بياناته المحلية في المجلد **`~/.rafiq`** (`%USERPROFILE%\.rafiq` على Windows):

| الملف | الغرض |
|---|---|
| `config.yaml` | الإعدادات والوكلاء والمستودعات (من دون أسرار) |
| `.env` | مفاتيح API وبيانات تيليجرام (لا يُرفع إلى git ولا يُطبع أبدًا) |
| `rafiq.db` | قاعدة بيانات SQLite (ينشئها الخادم) |
| `server_id` | هوية الخادم (تُنشأ عند أول تشغيل) |
| `vapid_private.pem` | مفتاح VAPID الخاص بـ Web Push، يُنشأ عند أول تشغيل؛ لا تشاركه |

**الطريقة السريعة.** ثبّت الوكيل أولًا (وTailscale في الخطوة ٧ إن أردت تعبئة عنوان الهاتف تلقائيًا)،
ثم شغّل هذا الأمر من مجلد `server/` مع مسار مشروعك:

</div>

```powershell
uv run rafiqsham setup --repo "C:\path\to\my-project"
```

<div dir="rtl">

يعثر الأمر على Claude Code وdsh في `PATH` ويكتب `config.yaml`. كرّر `--repo` لإضافة مشاريع أخرى، وأضف
`--autostart` لتشغيل رفيق الشام عند تسجيل الدخول أيضًا. لا يستبدل ملف إعداد موجودًا، ولا يلمس `.env`، ولا يغيّر
شيئًا في Tailscale. بعدها انتقل إلى الخطوة ٥. إن كان dsh يعمل من نسخة المصدر أو أردت إعدادات أخرى، فعدّل
الملف أو استخدم الطريقة اليدوية أدناه.

**الطريقة اليدوية.** شغّل هذه الأوامر من مجلد `server/` (الذي يحوي `config.example.yaml`):

</div>

```powershell
New-Item -ItemType Directory -Force "$env:USERPROFILE\.rafiq"
Copy-Item config.example.yaml "$env:USERPROFILE\.rafiq\config.yaml"
notepad "$env:USERPROFILE\.rafiq\config.yaml"
```

<div dir="rtl">

في ملف الإعداد:

- **الوكلاء.** صحّح مسارات `dsh` لتشير إلى نسخة DeepSeek Harness لديك، أو استخدم `command: dsh`
  مع `args: ["--profile", "acp"]` إن كان `dsh` على `PATH`. احذف كتلة `goose` إن لم يكن مثبتًا
  (فهو `untested`). يحتاج **Claude Code** إلى محوّل ACP المسمى `claude-agent-acp` (حزمة npm باسم
  `@agentclientprotocol/claude-agent-acp`). إن لم يكن على `PATH` فاكتب مساره الكامل، مثلًا
  `command: C:\Users\you\AppData\Roaming\npm\claude-agent-acp.cmd`.
  وهو يستخدم تسجيل دخولك إلى Claude (`claude auth login --claudeai` للاشتراك) فلا يحتاج مفتاح API؛
  وأبقِ `session_mode: default` كي يطلب الموافقة على كل إجراء.
- **المستودعات.** اكتب تحت `repos:` المجلدات التي يُسمح للوكلاء بالعمل فيها، ويجب أن يكون كل مجلد
  مستودع git، مثل `my-project: C:\path\to\my-project`.
- **المنسّق.** `coordinator_model` افتراضيًا `deepseek/deepseek-chat`، ويجب توفير مفتاح مزوّده في
  بيئة الخادم (الخطوة ٥). يتحقق `rafiqsham doctor` من ذلك عبر خريطة متغيرات LiteLLM.
- **الوصول من الهاتف.** ضع في `public_url` رابط HTTPS من Tailscale Serve (الخطوة ٧)، مثل
  `https://my-pc.tailnet-name.ts.net`، أو مرّره إلى `rafiqsham pair --url`.
- **اختياريًا:** `timezone` و`brief_time` (الافتراضي المنطقة الزمنية لهذا الحاسوب و`08:00`)، و
  `approval_timeout_min` (الافتراضي 30)، و`push_contact` (عنوان `mailto:` تملكه إن أردت).

ملف الإعداد لا يحوي أي أسرار؛ يذكر *أسماءها* فقط تحت `env_keys`، وقيمًا ثابتة غير سرية تحت
`env` (المثال يضبط `TSX_TSCONFIG_PATH` لـ dsh).

### ٥. ضع أسرارك في ‎~/.rafiq/.env (أنت بنفسك)

</div>

```powershell
notepad "$env:USERPROFILE\.rafiq\.env"
```

<div dir="rtl">

اكتب سطرًا واحدًا لكل سرّ بالشكل `NAME=value`. لا ترفع هذا الملف إلى git أبدًا، ولا تلصقه في
محادثة، ولا تعرضه على أي وكيل.

| الاسم | لماذا |
|---|---|
| `DEEPSEEK_API_KEY` | منسّق المحادثة (النموذج الافتراضي `deepseek/deepseek-chat`) و dsh |
| `DSH_HOME` | لـ dsh إن كان مجلده الرئيسي غير الافتراضي |
| `TELEGRAM_BOT_TOKEN` و `TELEGRAM_ALLOWED_USER_ID` | اختياري: تنبيهات تيليجرام (بوت من ‎@BotFather، ورقم حسابك) |
| `ANTHROPIC_API_KEY` | فقط إن استخدم Claude Code مفتاح API بدل اشتراكك |

يحمل `rafiqsham serve` و`rafiqsham brief --now` و`rafiqsham doctor` الملف `~/.rafiq/.env` بنفسها. المتغيرات
المضبوطة مسبقًا في البيئة لها الأولوية على الملف، والملف لا يتجاوز `config.yaml` أو إعدادات
`RAFIQ_*`. لا يصل إلى الوكيل إلا الأسماء المذكورة في `env_keys` الخاصة به، إضافةً إلى أساسيات
Windows (`PATH` و`SYSTEMROOT` و`HOME` و`USERPROFILE` وبعض متطلبات ACP) وقيم `env` الثابتة
الخاصة به. على Linux/macOS استخدم `chmod 600 ~/.rafiq/.env`، وعلى Windows تكفي عادةً صلاحيات
ملف المستخدم.

### ٦. افحص كل شيء

من مجلد `server/`:

</div>

```powershell
uv run rafiqsham doctor
```

<div dir="rtl">

يُظهر كل سطر حالة **OK** أو **WARN** أو **FIX**، وتحت كل سطر FIX الأمر أو الخطوة التي تُصلحه. لا
يطبع الفحص قيم الأسرار أبدًا، بل يذكر فقط هل الاسم موجود، ويعيد رمز الخروج 1 إن وُجد أي FIX. يفحص:

- إصدار Python 3.12 أو أحدث، ومجلد البيانات، ووجود `.env` وصلاحياته (على Linux/macOS)؛
- ترحيلات قاعدة البيانات مقارنةً بآخر ترحيل (Alembic head)؛
- كل وكيل: وجود أمره على `PATH`، وملفات المسارات المحلية في `args`، وتشغيل `<command> --version`،
  ومتغيرات `env_keys` (الأسماء فقط)؛
- كل مستودع: وجود المجلد وأنه مستودع git؛
- مفتاح مزوّد المنسّق، وتيليجرام (OK عند وجود المتغيرين، WARN عند غيابهما، FIX عند وجود واحد فقط)؛
- تثبيت Tailscale وكون `tailscale serve` يوجّه إلى `127.0.0.1:8787`؛
- وجود مفتاح VAPID (وجود الملف فقط؛ لا يُقرأ المفتاح الخاص)؛
- انحراف الساعة مقابل `pool.ntp.org` (WARN إن تعذّر الوصول، وFIX إن زاد على 5 ثوانٍ).

في أول تشغيل تظهر بعض النتائج قبل بدء الخادم: **Database** (`not created yet`) و**Push key
(VAPID)** بحالة WARN ويصلحهما `rafiqsham serve`، و**tailscale serve** بحالة FIX حتى تنفّذ الخطوة ٧،
وغياب `.env` وتيليجرام و`repos` الفارغ بحالة WARN. وإن لم يوجد ملف الإعداد أصلًا فـ**Agents**
بحالة FIX. أعد الفحص بعد تشغيل الخادم: الهدف **صفر FIX**، و**OK** في كل السطور بعد إكمال الاختياري
أو حذف غير المستخدم.

### ٧. اجعل الهاتف يصل إلى الخادم عبر Tailscale

ثبّت Tailscale على الحاسوب وعلى الهاتف وسجّل الدخول بالحساب نفسه على الجهازين:

</div>

```powershell
winget install Tailscale.Tailscale
tailscale up
```

<div dir="rtl">

ثم اعرض الخادم على شبكتك الخاصة عبر HTTPS:

</div>

```powershell
tailscale serve --bg 8787
tailscale serve status
```

<div dir="rtl">

بهذا يحصل الخادم على عنوان HTTPS لا تفتحه إلا أجهزتك أنت، مثل `https://my-pc.tailnet-name.ts.net`.
أما الخادم نفسه فلا يستمع إلا على 127.0.0.1. افتح الرابط من متصفح الهاتف؛ يجب أن يعيد
`/v1/health` بيانات JSON. إن فشل الأمر ففعّل MagicDNS/HTTPS لشبكة tailnet في لوحة إدارة Tailscale
ثم سجّل الدخول مجددًا. لا تستخدم `tailscale funnel` لأنه ينشر الخادم على الإنترنت.
و`tailscale serve --bg` يحفظ إعداده بعد إعادة التشغيل.

أمر `rafiqsham serve --allow-lan` مخصّص فقط لشبكة محلية موثوقة. العلم نفسه لا يغيّر عنوان الاستماع:
اضبط أيضًا `bind_host` في `config.yaml` (أو `RAFIQ_BIND_HOST`) على ذلك العنوان، وإلا بقي الخادم
يستمع على 127.0.0.1. ويطبع تحذيرًا لأن الاتصال غير مشفّر ويمكن لمن في الشبكة رؤية رموز الأجهزة.
غير موصى به.

### ٨. شغّل الخادم

من مجلد `server/`:

</div>

```powershell
uv run rafiqsham serve
```

<div dir="rtl">

أبقِ هذه النافذة مفتوحة مؤقتًا. عند أول تشغيل يطبّق الخادم ترحيلات قاعدة البيانات، ويحمّل `.env`،
وينشئ مفتاح VAPID، ويبدأ جدولة القائمة الصباحية والإشعارات. تحقق منه من نافذة ثانية:

</div>

```powershell
Invoke-RestMethod http://127.0.0.1:8787/v1/health
```

<div dir="rtl">

أعد الآن `uv run rafiqsham doctor`: تصبح **Database** و**Push key (VAPID)** بحالة OK، وفحوص Tailscale
بحالة OK بعد الخطوة ٧.

### ٩. اربط الهاتف

في نافذة طرفية ثانية، من مجلد `server/`:

</div>

```powershell
cd "C:\rafiqsham\server"
uv run rafiqsham pair --url https://my-pc.tailnet-name.ts.net
```

<div dir="rtl">

يظهر رمز QR ورابط `rafiq://pair?...`، صالحان 10 دقائق ولمرة واحدة. إن كان `public_url` مضبوطًا في
`config.yaml` فيستخدمه `uv run rafiqsham pair` ولا حاجة إلى `--url`. من دونهما يستخدم رابط محاكي
أندرويد ويحذّر، ولن يصل هاتفك إليه. شغّل `rafiqsham pair` مجددًا إن انتهت صلاحية الرمز.

### ١٠. ثبّت التطبيق وامسح الرمز وفعّل الإشعارات

**الأسهل:** نزّل ملف APK من [صفحة الإصدارات](https://github.com/ahmadmhmdsy/Rafiq/releases)، وقارن قيمة
SHA-256 بالقيمة المكتوبة في تلك الصفحة، ثم افتحه على الهاتف. إن ذكرت صفحة الإصدار أنه موقّع بمفتاح مؤقت
(temporary key)، فاحذف التطبيق قبل تثبيت إصدار أحدث، ثم أعد الاقتران.

**أو ابنِه بنفسك.** نسخة التطوير موقّعة بمفتاح حاسوبك، فلا يمكن تحديثها بنسخة الإصدار؛ احذفها أولًا عند
الانتقال:

</div>

```powershell
cd "C:\rafiqsham\android"
.\gradlew.bat assembleDebug
```

<div dir="rtl">

- يتطلب JDK 21 (يعمل JDK 21 المرفق مع Android Studio) وAndroid SDK بإصدار المنصة 36 وأدوات البناء.
  اضبط `ANDROID_HOME` (و`ANDROID_SDK_ROOT` إن كان مضبوطًا؛ يجب أن يشيرا إلى المجلد نفسه).
- الملف الناتج `app/build/outputs/apk/debug/app-debug.apk` داخل مجلد `android/`. ثبّته من مجلد
  `android/` عبر `adb install -r app\build\outputs\apk\debug\app-debug.apk`، أو انسخه إلى الهاتف
  واسمح بتثبيت التطبيقات من مصادر غير معروفة.
- لتوقيع نسخة إصدار خاصة بك راجع `android/README.md`. لا ترفع مفتاح التوقيع أو كلمات مروره إلى git.

افتح التطبيق واربط الهاتف:

- اضغط **Scan QR code** ووجّه الكاميرا إلى رمز QR في الطرفية (واسمح بإذن الكاميرا)، أو
- الصق رابط `rafiq://pair?...`.

واسمح بالإشعارات عندما يطلبها التطبيق، فتعمل التنبيهات تلقائيًا على الهواتف التي فيها خدمات Google
(القسم التالي). تُزامن عملية الاقتران
المهام والموافقات والمحادثة والقائمة الصباحية؛ وإن تعذّر مسح الرمز فكبّر نافذة الطرفية أو استخدم
الرابط الملصوق.

### الإشعارات

#### التنبيهات الفورية (الافتراضي)

1. بعد الاقتران افتح **الإعدادات → الإشعارات**. يجب أن تكون **تنبيهات فورية** مفعّلة ومكتوبًا تحتها
   **التوصيل عبر Google**. لا تحتاج إلى تثبيت شيء، ولا إلى حساب Google أو مشروع Firebase. ترى Google وقت
   إرسال التنبيه وحجمه فقط؛ أما المحتوى فمشفّر.
2. لتجنّب Google، أو على هاتف بلا خدمات Google، ثبّت تطبيق **ntfy** (من F-Droid أو Play Store) ثم اختر
   **استخدام ntfy بدلًا منها**. لن يعيدك رفيق الشام إلى Google من تلقاء نفسه.
3. للتحقق من الطرف إلى الطرف من الحاسوب (من مجلد `server/`):

</div>

```powershell
cd "C:\rafiqsham\server"
uv run rafiqsham brief --now
```

<div dir="rtl">

   تظهر القائمة الصباحية في المحادثة ويصل إشعار إلى الهاتف. تصل طلبات الموافقة كإشعارات عالية
   الأولوية بزرّي الموافقة والرفض، ويعملان والتطبيق مغلق. على الهاتف المقفل تبقى التفاصيل مخفية، وتطلب
   الموافقة فتح القفل أولًا.
4. أبقِ الهاتف متصلًا بـ Tailscale. إن وصل تنبيه وتعذّر الوصول إلى الخادم، يعرض رفيق الشام إشعارًا بلا تفاصيل؛
   اتصل بالشبكة وافتح التطبيق. إن تأخّرت التنبيهات فاستثنِ رفيق الشام (وntfy إن كنت تستخدمه) من تحسين البطارية.
   وإن توقف عنوان الدفع يحذفه الخادم ويضيف إشعارًا؛ افتح **الإعدادات → الإشعارات** واختر **تنبيهات فورية**
   مرة أخرى.

تحتوي حمولة الدفع على `v` و`seq` و`kind` و`task_id` و`approval_id` فقط — لا نصوص أوامر ولا
محتوى ملفات. يستيقظ التطبيق ويجلب الأحداث عبر HTTPS الموثّق.

#### البقاء متصلًا (دون خدمة إشعارات)

للهواتف التي لا تصلها التنبيهات عبر Google ولا عبر ntfy. في رفيق الشام اختر **الإعدادات ← البقاء متصلًا**. يُبقي
رفيق الشام عندها اتصالًا واحدًا مفتوحًا مع خادمك والتطبيق مغلق، ولا يمر شيء عبر شركة أخرى.

- يعرض أندرويد إشعارًا دائمًا أثناء العمل، وزر **إيقاف** فيه يعطّل هذا الإعداد.
- يستهلك بطارية أكثر من التنبيهات الفورية، فاتركه معطّلًا إن كانت تعمل لديك.
- قد يوقف أندرويد رفيق الشام مؤقتًا رغم ذلك. بعد التفعيل اختر **فتح إعدادات البطارية** واستثنِ رفيق الشام. وفي هواتف
  شاومي وريدمي وبوكو فعّل أيضًا **التشغيل التلقائي** لرفيق الشام.
- إن بقيت الشاشة مطفأة طويلًا وانقطع الاتصال، فقد لا يعود إلا عندما يستيقظ الهاتف.
- يعمل من جديد بعد إعادة تشغيل الهاتف أو تحديث التطبيق.

#### أداة فحص الدفع (للمطوّر)

يرسل `scripts/push_probe.py` رسالة Web Push مشفّرة واحدة بمفتاح VAPID الخاص بالخادم (ولا يطبع
المفتاح أبدًا). شغّلها من مجلد `server/`:

</div>

```powershell
cd "C:\rafiqsham\server"
uv run python scripts/push_probe.py --new-topic
# subscribe to the printed topic in the ntfy app, then:
uv run python scripts/push_probe.py --endpoint https://ntfy.sh/<topic>
```

<div dir="rtl">

يجب أن يطبع `OK: HTTP 201 in <N> ms` (مثلًا `OK: HTTP 201 in 42 ms`). من دون `--p256dh` / `--auth` يُنشأ زوج مفاتيح مؤقت للهاتف، فتُشفَّر
الرسالة تمامًا كما يرسلها رفيق الشام لكن تطبيق ntfy لا يستطيع قراءة المحتوى — يُظهر فقط أن رسالة وصلت،
وهذا يثبت قبول نقطة الوصول وVAPID والتشفير. مرّر نقطة وصول الهاتف ومفاتيحه (`--p256dh KEY --auth
SECRET`) للحصول على رسالة مقروءة. سجّل النتيجة في `docs/blueprint/route.md`، والفحص اليومي هو
`rafiqsham brief --now` أعلاه.

#### تيليجرام (اختياري)

1. أنشئ بوتًا عبر **@BotFather** وانسخ رمزه.
2. اعرف معرّفك الرقمي في تيليجرام (مثلًا عبر **@userinfobot**؛ قيمة مثل `123456789`).
3. ضع الاثنين في `~/.rafiq/.env`:

</div>

```dotenv
TELEGRAM_BOT_TOKEN=...
TELEGRAM_ALLOWED_USER_ID=123456789
```

<div dir="rtl">

4. أعد تشغيل `rafiqsham serve`. تصل طلبات الموافقة بزرّي **Approve** و**Deny**؛ والضغط على أحدهما ينفّذ
   القرار نفسه الذي ينفّذه التطبيق (`decided_by=telegram`) ويعدّل الرسالة بالنتيجة. تنبيهات المهام
   بلا أزرار. تُتجاهل رسائل أي حساب آخر وكل الرسائل النصية — لا محادثة عبر تيليجرام في الإصدار
   الأول، ولا يُرسل `raw_input` أبدًا.

تيليجرام اختياري: سطر Telegram في `rafiqsham doctor` بحالة WARN عند عدم إعداده، وFIX عند وجود متغير
واحد فقط. أعد تشغيل الخادم بعد تعديل `.env`.

#### بدون إشعارات (None)

لا دفع؛ يجلب التطبيق الأحداث عند فتحه. تبقى الموافقات على الخادم حتى تقرر أو تنتهي المهلة.

### القائمة الصباحية والتكاليف والأوامر اليومية

- **القائمة الصباحية**: تُنشر يوميًا في `brief_time` بتوقيت `timezone` (الافتراضي 08:00 بتوقيت
  هذا الحاسوب) كرسالة مساعد في المحادثة، وحدث `brief.posted`، وإشعار دفع/تيليجرام. لنشرها الآن:
  `uv run rafiqsham brief --now`. الجدولة للقراءة فقط: لا تبدأ مهامًا ولا تقرّر موافقات ولا تتصل
  بالوكلاء.
- **التكاليف**: تُسجَّل نداءات المنسّق وأدوار الوكلاء في جدول التكاليف، ويعيد
  `GET /v1/costs?days=7` سطرًا لكل يوم (وتعرضه التطبيق). محوّل Claude يبلّغ عن التكلفة والرموز
  الجارية، وdsh لا يبلّغ، لذا يسجّل دوره المدة و0 دولار. وعلى اشتراك Claude فإن قيمة الدولار هي
  تكلفة الرموز نفسها على API وليست مبلغًا يُخصم منك.
- **أوامر مساعدة** (من مجلد `server/`): `uv run rafiqsham devices list`، `uv run rafiqsham devices revoke <device_id>`،
  و`uv run rafiqsham worktree prune --done` (أضف `--yes` لتخطي التأكيد). يحذف هذا الأمر مجلدات عمل
  المهام المنتهية والملغاة بالقوة (`git worktree remove --force`)، لذا احفظ أو ثبّت أي تغييرات
  فيها أولًا؛ تبقى فروع `rafiq/<task>`.

### تشغيل رفيق الشام عند تسجيل الدخول (بلا صلاحيات مدير)

يشغّل `server/scripts/serve.ps1` الأمر `rafiqsham serve` مخفيًا، ويضيف مخرجاته إلى
`~/.rafiq/server.log` (أو `%RAFIQ_DATA_DIR%\server.log`). يعمل السكربت مع Windows PowerShell 5.1
(`powershell.exe` المستخدم أدناه) وPowerShell 7 (`pwsh.exe`)، ويكتب السجل بترميز UTF-8. يجد `uv`
على `PATH` أو في مجلدات التثبيت الشائعة؛ عدّله إن كان `uv` في مكان آخر. تأكد أن `rafiqsham doctor`
بلا FIX وأن تشغيل `rafiqsham serve` يدويًا يعمل قبل جدولته.

**الخيار أ: Task Scheduler (الموصى به).**

1. افتح Task Scheduler.
2. اختر **Create Task**، وليس Basic Task.
3. في تبويب **General**: الاسم `RafiqSham Server`، وأبقِ مستخدمك واختر **Run only when user is
   logged on** (لا يحتاج صلاحيات مدير)، ولا تضع علامة على **Run with highest privileges**.
4. في تبويب **Triggers**: أضف **At log on** لمستخدمك أنت فقط، ويمكنك تعيين **Delay task for** 30
   ثانية لتجهيز الشبكة وTailscale.
5. في تبويب **Actions**: أضف **Start a program**:
   - Program/script: `powershell.exe`
   - Add arguments:
     `-NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File "C:\rafiqsham\server\scripts\serve.ps1"`
   - Start in: `C:\rafiqsham\server`
6. في تبويب **Conditions**: أزل علامة **Start the task only if the computer is on AC power**، واترك
   شرط الشبكة دون تحديد (الخادم يعمل على loopback وTailscale يعيد الاتصال تلقائيًا).
7. في تبويب **Settings**: فعّل **Allow task to be run on demand** و**If the task is already running,
   do not start a new instance**، وأزل علامة **Stop the task if it runs longer than 3 days**.
8. اضغط بزر الفأرة الأيمن على المهمة → **Run** للاختبار، ثم افحص:

</div>

```powershell
Get-Content "$env:USERPROFILE\.rafiq\server.log" -Tail 30
Invoke-RestMethod http://127.0.0.1:8787/v1/health
```

<div dir="rtl">

   ثم سجّل الخروج والدخول للتأكد من التشغيل التلقائي.

**الخيار ب: مجلد بدء التشغيل (الأبسط).** شغّل `uv run rafiqsham setup --autostart` من مجلد `server/`. وللإعداد
اليدوي بدلًا من ذلك، اضغط Win+R واكتب `shell:startup`، واحفظ الملف
`rafiq.cmd` في المجلد الذي يُفتح:

</div>

```bat
@echo off
start "" powershell.exe -NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File "C:\rafiqsham\server\scripts\serve.ps1"
```

<div dir="rtl">

الأمر `schtasks /Create /SC ONLOGON` يُرفض غالبًا بلا صلاحيات مدير، لذلك كُتبت خطوات الواجهة أعلاه.
أما `tailscale serve --bg` فيحفظ إعداده، فلا يحتاج مهمة خاصة به.

لإيقاف الخادم: Task Scheduler → اختر `RafiqSham Server` → **End**، أو
`Stop-ScheduledTask -TaskName "RafiqSham Server"`. قد تترك إنهاء المهمة عملية `uv`/Python التابعة لها
تعمل: افحص `Get-NetTCPConnection -LocalPort 8787 -State Listen`، وإن كان المنفذ 8787 ما زال
يستمع فأوقف العملية المالكة له (`Stop-Process -Id <OwningProcess>`). لا تشغّل خادمًا ثانيًا على
المنفذ 8787 أثناء عمل الأول. إن نقلت النسخة فحدّث إجراء المهمة والاختصار. لا تُرسل القائمة
الصباحية إلا والخادم يعمل والحاسوب مستيقظ في وقت `brief_time`؛ عدّل إعدادات نوم Windows إن كان
الحاسوب ينام قبل الثامنة صباحًا.

### الأمان والتشغيل

- أبقِ الخادم على loopback مع Tailscale Serve؛ لا تستخدم Funnel أو إعادة توجيه المنافذ أو
  `--allow-lan` على شبكة غير موثوقة.
- الأسرار في `~/.rafiq/.env` ومفتاح VAPID الخاص في `~/.rafiq/vapid_private.pem`؛ ويحفظ
  `rafiq.db` مفاتيح تسجيل الدفع (endpoint و`p256dh` و`auth`) وتجزئات رموز الأجهزة وأكواد
  الاقتران. لا ترفع أيًّا منها إلى git ولا تلصقها ولا تسجّلها؛ يفحص `rafiqsham doctor` الأسماء
  والصلاحيات فقط. تُخفى أنماط الرموز المعروفة في سجلات الخادم، لكن أبقِ `server.log` خاصًا.
- الموافقات مفروضة في الكود: الموافقة تعني `allow_once` والرفض يعني `reject_once`، ولا يغادر
  `raw_input` الخادم عبر الدفع أو تيليجرام.
- انسخ احتياطيًا والخادم متوقف: `~/.rafiq/rafiq.db` و`config.yaml` و`server_id` و`memory/`،
  و(بشكل منفصل وآمن) `vapid_private.pem` إن أردت الاحتفاظ بالأجهزة المقترنة وتسجيلات الدفع وذاكرة
  المنسّق. تستخدم قاعدة البيانات وضع SQLite WAL: إن اضطررت للنسخ والخادم يعمل فانسخ أيضًا
  `rafiq.db-wal` و`rafiq.db-shm` (أو استخدم أمر `.backup` في sqlite3). لا تشارك النسخة
  الاحتياطية (فهي تحوي رموز الأجهزة ومفاتيح الدفع)، وانسخ `.env` منفصلًا وبعيدًا عن git.
- للاستعادة: أوقف الخادم، ثم احذف `rafiq.db` و`rafiq.db-wal` و`rafiq.db-shm` من مجلد البيانات (أو
  انقلها جانبًا إن لم تكن متأكدًا)، ثم انسخ ملفات النسخة الاحتياطية، ثم شغّل الخادم ونفّذ
  `uv run rafiqsham doctor`. يلاحظ الهاتف البيانات الأقدم ويعيد تحميلها عند فتح التطبيق. أما الهاتف
  المقترن بعد أخذ النسخة فيجب إقرانه من جديد.
- لإبطال هاتف مفقود: `uv run rafiqsham devices revoke <device_id>`.
- للترقية: أوقف الخادم/المهمة، ثم `git pull`، ثم `cd server; uv sync`، ثم شغّل مجددًا. يطبّق
  `rafiqsham serve` الترحيلات الجديدة عند البدء، وبعدها شغّل `uv run rafiqsham doctor`.
- للقادمين من Rafiq 0.9.0، وهو الاسم الأول للتطبيق:
  - **على الحاسوب** تبقى بياناتك وإعداداتك وهواتفك المقترنة. المجلد ما زال `~/.rafiq`، والإعدادات ما زالت تبدأ
    بـ `RAFIQ_`، والأمر القديم `rafiq` ما زال يعمل. أبقِ مجلدك ومهمة Task Scheduler (`Rafiq Server`) كما هما؛
    الأسماء الجديدة في هذا الدليل للإعدادات الجديدة.
  - **على الهاتف** يُثبَّت رفيق الشام تطبيقًا جديدًا بجانب Rafiq. اقرنه بالأمر `uv run rafiqsham pair`، ثم احذف
    Rafiq كي لا يصلك كل تنبيه مرتين، وأزل الجهاز القديم بالأمر `uv run rafiqsham devices revoke <device_id>`.
    لا تنتقل إعدادات التطبيق ولا مفتاح مزوّد المساعد ولا المهام المجدولة.
- تعمل الوكلاء بحساب مستخدم Windows الخاص بك؛ يحدّ رفيق الشام أفعالها عبر موافقات ACP حين يطلب الوكيل
  الإذن. شغّل وكلاء ومستودعات تثق بها فقط.

### استكشاف الأخطاء

**السجلات.**

- `<data_dir>\logs\server.log` هو سجل الخادم الدوّار (أسطر JSON، 5 ميغابايت × 5 ملفات)، ويشمل
  مدخلات الـAPI والوكلاء والجدولة وuvicorn. ويحفظ `<data_dir>\logs\agents\<task_id>.log` خطأ
  (stderr) كل وكيل.
- اضبط `RAFIQ_LOG_LEVEL=DEBUG` (أو `log_level: DEBUG` في `config.yaml`) لمزيد من التفاصيل.
- يحتفظ `scripts\serve.ps1` أيضًا بمخرجات الطرفية الخام في `<data_dir>\server.log` منذ البدء.
- تُخفى الأسرار في السجلات (رموز الأجهزة وترويسات Bearer ورموز بوت تيليجرام)، لكنها تبقى خاصة:
  لا تلصقها علنًا.

| العارض | ما تفحصه |
|---|---|
| `rafiqsham doctor` يظهر FIX لـ Tailscale | ثبّت Tailscale وسجّل الدخول؛ شغّل `tailscale serve --bg 8787`؛ راجع `tailscale serve status`. |
| الهاتف لا يفتح رابط الخادم | هل Tailscale متصل على الهاتف؟ هل الرابط يطابق `tailscale serve status`؟ هل `public_url` / `--url` يستخدم ذلك الرابط؟ |
| `rafiqsham pair` يحذّر من رابط المحاكي | اضبط `public_url` في `config.yaml` أو مرّر `--url https://<machine>.<tailnet>.ts.net`. |
| انتهى رمز الاقتران أو استُخدم | الرموز لمرة واحدة وتدوم 10 دقائق؛ شغّل `rafiqsham pair` مجددًا. |
| Agent FIX: الأمر غير موجود | ثبّت الوكيل أو اضبط `agents.<name>.command` إلى المسار الكامل (على Windows استخدم `.exe` أو `.cmd` المناسب). |
| Agent FIX: ملفات مفقودة | حدّث مسارات السكربت في `agents.dsh.args` لتطابق نسخة DeepSeek Harness لديك. |
| Agent keys WARN | أضف الأسماء المذكورة إلى `~/.rafiq/.env` (أو احذف `env_keys` غير المستخدمة)؛ `ANTHROPIC_API_KEY` غير مطلوب مع اشتراك Claude؛ ثم أعد تشغيل `rafiqsham serve`. |
| Coordinator key FIX | أضف مفتاح المزوّد الخاص بـ `coordinator_model` (الافتراضي `DEEPSEEK_API_KEY`) إلى `~/.rafiq/.env` وأعد التشغيل. |
| الإشعارات لا تصل | رفيق الشام → الإعدادات → الإشعارات → «تنبيهات فورية» مفعّلة ومكتوب تحتها اسم خدمة التوصيل؛ الهاتف على Tailscale؛ أوقف تحسين البطارية لـ ntfy ورفيق الشام؛ ثم `rafiqsham brief --now`. |
| أزرار تيليجرام لا تظهر | وجود متغيري `TELEGRAM_*` في `.env`؛ إعادة تشغيل `rafiqsham serve`؛ استخدام الحساب المسموح؛ الإعداد الناقص يظهر FIX في doctor. |
| المنفذ 8787 مستخدم | هناك خادم آخر يعمل (ربما المهمة المجدولة)؛ افحص `Get-NetTCPConnection -LocalPort 8787` وأوقف أحدهما. |
| Clock FIX في doctor | زامن وقت Windows: Settings → Time & language → Date & time → **Sync now** ثم أعد الفحص. |
| فشل بناء APK: Java خاطئ | اضبط `JAVA_HOME` على JDK 21 وافتح طرفية جديدة؛ راجع `android/README.md`. |

</div>
