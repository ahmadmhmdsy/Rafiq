# RafiqSham — rules for coding agents

RafiqSham is a self-hosted personal agent coordinator: a Python 3.12 FastAPI server (`server/`) that
drives coding agents (dsh, Claude Code) over ACP, and an Android app (`android/`, app ID
`app.rafiqsham`). The app was first called Rafiq: the code packages (`rafiq`, `app.rafiq`), `~/.rafiq`,
`RAFIQ_*`, `rafiq.db`, the `rafiq://pair` link and the names the app stores keep that name. Don't rename them.

## Rules

- Read `docs/blueprint/` first (decisions, architecture, contracts, route, tasks). One prompt per session.
- Never change `server/rafiq/contracts/`, `contracts/fixtures/` or `docs/blueprint/contracts.md`
  without Ahmad's explicit approval. If a change seems needed, stop and tell him.
- Never read, print or commit `.env`, `~/.rafiq/.env`, API keys, tokens or the VAPID private key.
- Every change comes with tests. Done means `uv run pytest -q` and `uv run ruff check .`
  (run in `server/`) both pass.
- The coordinator never runs shell commands. Approvals are enforced in code.
- Agent permissions: approve = `allow_once`, deny = `reject_once`. Never `allow_always` / `reject_always`.
- Windows is the main platform: Proactor event loop, paths with spaces.
- Never push to GitHub or publish anything without Ahmad's approval.

## Who builds what

- Claude Code: contracts and models, database and migrations, event log and stream, pairing,
  ACP runner, approvals, security (B9); runs every checklist and test, reviews every diff, merges.
- dsh: well-defined pieces handed over as task files (B7 notifiers, B8 morning list and costs,
  `rafiqsham doctor`, setup docs, later Android tasks). Each dsh task runs in its own git worktree and
  branch and is merged only after review and passing tests.
- While dsh builds a task, Claude Code approves dsh's file edits inside that task's worktree.
  Shell commands and anything outside the worktree go to Ahmad.
