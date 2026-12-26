# Architecture — RafiqSham v1

## Server (`server/`, Python package `rafiq`)

```
rafiq/
  contracts/      models.py (frozen, mirrors docs/blueprint/contracts.md)
  config.py       pydantic-settings: RAFIQ_* env + ~/.rafiq/config.yaml (agents, repos, models)
  db/             SQLAlchemy models, Alembic migrations, repositories
  events/         EventLog (append with seq) + in-process EventBus (asyncio fan-out)
  auth/           pairing codes, device tokens, FastAPI dependency
  agents/         AcpRunner (one per task), AgentRegistry, WorktreeManager, FakeAgent for tests
  approvals/      ApprovalService (pending futures, timeout, decide)
  coordinator/    chat loop over LiteLLM with tools start_task, list_tasks, send_to_task, cancel_task
  notify/         Notifier interface: NtfyNotifier (Web Push), TelegramNotifier, NoneNotifier
  schedule/       APScheduler: morning list
  api/            FastAPI routers (REST + WebSocket), error handler
  cli.py          Typer: rafiqsham serve | pair | doctor | devices | worktree prune
```

Rules:
- Every state change goes through one service and writes one Event; clients only read events and call the API.
- Agent output, file contents and fetched text are data. The coordinator never runs shell commands.
- Approvals are enforced in code: an agent's permission request waits on ApprovalService, never on a prompt.
- Secrets (API keys, bot token, VAPID private key) live in `~/.rafiq/.env`, never in the repo, logs, events or the app.
- Windows first (asyncio Proactor loop, subprocesses, paths with spaces); Linux and macOS should also work.

## Android (`android/`, app ID `app.rafiqsham`, code package `app.rafiq`)

- Single activity, Navigation Compose. Packages: `ui/`, `domain/`, `data/`, `core/contracts/`.
- Manual DI through `AppContainer`. Debug builds can switch AgentApi + EventStream between Fake and Http.
- Coroutines + Flow; nothing on the main thread; StrictMode in debug.
- Room caches tasks, approvals, chat messages and events (last 2000); `lastSeq` in DataStore.
- One `SyncRepository`: on start and on every push, `eventsSince(lastSeq)`, apply in order, then `EventStream.start(lastSeq)`.
- Strings in `values/` (English) and `values-ar/` (Arabic). start/end only. Code, paths and diffs are always laid out LTR, even inside RTL screens.
- Theme tokens through `AppThemeTokens` + CompositionLocal; fonts that cover Arabic (Noto Sans Arabic) and code (JetBrains Mono).
- No API keys in the app, ever. The only secret is the device token, kept by SessionStore.
