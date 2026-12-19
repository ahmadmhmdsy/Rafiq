# NOTES.dsh.md — Step Zero S1, findings from the dsh side

Draft for `rafiq-step0/NOTES.md`; Claude to merge and finish the claude-half sections.
Written 2026-12-19 12:27 Asia/Baghdad by dsh. The spike code itself was written by Claude and is unchanged.

## Launch commands that worked

- **dsh:** `"C:\Program Files\nodejs\node.EXE" --import file:///D:/deepseek-harness_2/node_modules/tsx/dist/esm/index.mjs D:\deepseek-harness_2\apps\cli\src\bin.ts --profile acp`
  - cwd: the target repo (any folder; paths with spaces work).
  - env added by `acp_spike.py`: `DSH_HOME=%USERPROFILE%\.dsh`, `TSX_TSCONFIG_PATH=D:\deepseek-harness_2\tsconfig.json` (needed so tsx resolves the workspace from the target repo's cwd).
  - stderr goes to `rafiq-step0/logs/dsh-stderr.log`.
- **claude:** pending `@agentclientprotocol/claude-agent-acp` install + working auth. Documented launch is the package bin `claude-agent-acp` (or `node node_modules/@agentclientprotocol/claude-agent-acp/dist/index.js`).

## Why the dsh ACP profile needed a change

The packaged ACP profile (bundle `@deepseek-ai/dsh-acp-app`) defaults to provider `deepseek-official` / model `deepseek-v4-flash`; the stored DeepSeek key is rejected ("Authentication Fails, your api key ... is invalid"). With the shipped base permission defaults (`workspace-write` + `ask`), writes inside the cwd are auto-allowed, so no `request_permission` is sent for a simple write in the repo.

Patched `%USERPROFILE%\.dsh\profiles\acp\cordis.patch.yml` (backup: `cordis.patch.yml.bak-202612190920`):

- `llm-pi-ai`: providers copied from the working web profile (includes `opencode-go`).
- `agent-default-model` and the `acp` row: `opencode-go` / `deepseek-v4.1-flash`.
- `sandbox-policy`: `mode: read-only`; `approval`: `policy: ask`; `permission`: `defaultPreset: read-only`.

No API key is needed in `rafiq-step0/.env` for dsh; it resolves its own managed credentials. A test repo with .git/notes.txt/README.md is at `rafiq-step0/test repo`.

## Verified checks

```
uv run python acp_spike.py --agent dsh --cwd "...\rafiq-step0\test repo" --auto deny "list the files and create hello.txt ..."
```
- ACP init: protocol 1, agent `deepseek-harness-acp 0.0.1`; session created.
- Permission asked; `d` = `reject_once (reject-once)`; `hello.txt` absent. stop reason `end_turn`, 18.1 s.
- `--auto approve`: `a` = `allow_once (allow-once)`; `hello.txt` created with content `hello`. stop reason `end_turn`, 14.3 s.
- Logged in `logs/observations.jsonl` (3 rows; the first was before the permission fix, when the write was auto-allowed).

## What arrived from dsh (ACP 0.0.1, protocol 1)

- `session_update` kinds observed: `agent_message_chunk`, `agent_thought_chunk`, `tool_call`, `tool_call_update`, `usage_update` (no `plan` seen in these runs).
- `tool_call` example: title `write`, kind `other`, status `in_progress` → `completed` / `failed`.
- `request_permission`: `toolCall` carries **only `toolCallId`**; title, kind, locations and raw_input are empty in the ACP request. Correlate the `toolCallId` with the preceding `tool_call`/`tool_call_update` updates to get title/kind/locations/raw_input (important for Rafiq's approval cards in B4/B5).
- Options offered: `allow-once` (`allow_once`) and `reject-once` (`reject_once`). No `allow_always`/`reject_always` ever.
- Stop reason: `end_turn`.
- `usage_update` events arrive during the turn (candidate for B8 agent cost accounting; inspect fields when B8 is written).

## Still open for S1

1. claude half: install adapter, run deny/approve check, record the real launch command and option kinds.
2. Known auth risk for the claude half: headless `claude -p` fails with "Credit balance is too low" (both npm 2.1.138 and desktop-bundled 2.1.353). The desktop Claude Code session works. If the adapter fails the same way, the user needs to fix Claude auth or add a funded `ANTHROPIC_API_KEY` to `rafiq-step0/.env` (user fills it; never commit).
3. Merge this into `NOTES.md`.
