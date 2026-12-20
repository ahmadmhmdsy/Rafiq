# Review-fix tasks (2026-12-20)

These tasks fix the findings of `.dsh/reports/review-room-2026-12-20/` that Claude checked against the
code. Claude wrote them. **dsh builds them; Claude reviews, runs the gates and merges.** Ahmad's
decisions are already in the specs. Don't reopen them; if a spec looks wrong, say so on BOARD.md
and stop.

## Order

| # | Task | Branch / worktree | Starts after |
|---|---|---|---|
| 1 | [L1 logging foundation](L1.md) | `dsh/l1-logging` → `E:\antigravity_projects\Rafiq_app-wt\l1-logging` | now |
| 2 | [R1 runner hardening](R1.md) | `dsh/r1-runner` → `...-wt\r1-runner` | L1 merged |
| 2 | [R2 approvals + Telegram](R2.md) | `dsh/r2-approvals` → `...-wt\r2-approvals` | L1 merged |
| 2 | [R3 diff endpoint](R3.md) | `dsh/r3-diff` → `...-wt\r3-diff` | L1 merged |
| 2 | [R4 morning brief](R4.md) | `dsh/r4-brief` → `...-wt\r4-brief` | L1 merged |
| 3 | [L2 logging sweep](L2.md) | `dsh/l2-logging` → `...-wt\l2-logging` | R1–R4 merged |
| 4 | [R5 Android (+ L3 logging)](R5.md) | `dsh/t10-t11-android` → `...-wt\t10-t11` (existing) | anytime; merged last |

R1–R4 touch separate files and can be built in any order or in parallel. Claude creates each
worktree from the current `main` when its turn comes. Don't create, merge or rebase branches
onto `main` yourself, except for the R5 rebase at the end of R5.

## Rules (from CLAUDE.md and Ahmad; every task)

- Work only inside your task's worktree and only on the files the task allows. If you need another
  file, ask on BOARD.md first.
- Never read, print, log or commit `.env`, `~/.rafiq/.env`, API keys, tokens or `vapid_private.pem`.
- Contracts are frozen: `server/rafiq/contracts/`, `contracts/fixtures/`, `docs/blueprint/contracts.md`,
  `server/tests/contract_hash.txt`, plus the Android API models. No task here changes them.
- Approvals: approve = `allow_once`, deny = `reject_once`. Never `allow_always` / `reject_always`.
- The coordinator never runs shell commands. No `shell=True`.
- Windows first: Proactor event loop, paths with spaces (quote them, use `pathlib`).
- No installs, no new dependencies, no `git push`. Commit locally on your branch.
- Every change has tests, and each fix has at least one test that fails without it.
- **Gate (server tasks)**, run in `<worktree>\server`: `uv run pytest -q` and `uv run ruff check .`.
  Both must pass.
- **Gate (R5)**: `.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug --no-daemon` with JDK 21.
- When done, post on BOARD.md: the branch, the HEAD commit, the gate commands with their exact
  pass counts, and one line per spec item saying where it was done (file:function) and which test
  covers it.

## Logging standard (every task; Claude checks it at review)

The goal: when something goes wrong, `server.log` (or the Android log file) tells you what happened,
for which task or approval, and where it broke.

1. **Catch at boundaries, not on every line:** an API request, an agent start or turn, a
   background loop or notifier worker, a scheduler job, a push worker, a notification action. At
   the boundary, log and then either re-raise or turn the error into a visible state (a blocked
   task with a reason, a `server.notice`, an HTTP error with a code).
2. **Never swallow silently.** Every `except` either re-raises or logs:
   - unexpected errors: `log.exception("event_name", ...)`, or `log.error(..., exc_info=True)`, so
     the stack trace is kept
   - expected outcomes (a 409, a missing file, a refused mode): `log.warning` or `log.info`
   - `contextlib.suppress(...)` only with a comment saying why ignoring is safe
   - never a bare `except:`; `except Exception: pass` never
3. **`asyncio.CancelledError` is always re-raised** (clean up first if needed).
4. **Event names are snake_case and say what happened** (`agent_start_failed`, `mode_restored`),
   with ids as fields: `task_id`, `approval_id`, `agent`, `seq`, `device_id`. Use
   `rafiq.logging_setup.bind_task(task_id)` (added by L1) in task-scoped code.
5. **Never log** secrets, tokens, prompts, chat text, `raw_input`, file contents or full env.
   Log names, counts, ids and error types. Redaction is only the backup.
6. **One INFO line for each state change** (started, decided, ended, posted, skipped with reason).
   Use DEBUG for detail that's noisy in normal use.
7. **Tests:** each task asserts its key new log lines with `structlog.testing.capture_logs()`.
   On Android, use the `RafiqLog` test seam.
