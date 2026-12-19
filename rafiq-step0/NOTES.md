# S1 notes — ACP spike (2026-12-19)

## Exact launch commands

**dsh** (source checkout at `D:\deepseek-harness_2`, not on PATH):

```
node --import file:///D:/deepseek-harness_2/node_modules/tsx/dist/esm/index.mjs D:\deepseek-harness_2\apps\cli\src\bin.ts --profile acp
env: TSX_TSCONFIG_PATH=D:\deepseek-harness_2\tsconfig.json
process cwd = target repo; new_session(cwd=<target repo>)
```

- `pnpm dsh acp` only works with cwd = the dsh checkout. Run from another folder, tsx needs a
  file-URL `--import` and `TSX_TSCONFIG_PATH`, otherwise boot fails with
  `SyntaxError: '@deepseek-ai/cordis' does not provide an export named 'FiberState'`.
- Model credentials come from dsh's own config (now an OpenCode Go key). An invalid key shows up
  only at the first `prompt` as `RequestError: Internal error: turn failed: Authentication Fails`,
  not at initialize/new_session.
- initialize → protocol 1, agentInfo `deepseek-harness-acp 0.0.1`, authMethods [].

**claude** (adapter README: npm package, bin `claude-agent-acp` = `dist/index.js`):

```
node E:\antigravity_projects\Rafiq_app\rafiq-step0\node_modules\@agentclientprotocol\claude-agent-acp\dist\index.js
process cwd = target repo; new_session(cwd=<target repo>)
```

- Uses the local Claude login (no API key passed). Must be the Claude.ai subscription login:
  an old Console `/login` left a managed API key that won (`auth status` → `authMethod: api_key`,
  `apiKeySource: /login managed key`) and every prompt failed with `Credit balance is too low`.
  Fixed by the user with `claude.exe auth logout` + `claude.exe auth login --claudeai`
  (bundled exe: `node_modules\@anthropic-ai\claude-agent-sdk-win32-x64\claude.exe`, Claude Code 2.1.347).
- **Permission mode:** new sessions start in the user's Claude Code default mode (`auto` here),
  which writes files without asking. The spike calls `set_session_mode(mode_id="default")`
  ("Manual") right after `new_session`; then every edit asks. Modes offered: default, acceptEdits,
  plan, auto, bypassPermissions. The server runner (B4) must do the same, and check it took. `CLAUDE_CODE_EXECUTABLE` not set
  (installed Claude Code 2.1.138 < 2.1.327 the adapter requires for it).

## Permission option kinds per agent

| agent | kinds offered |
|---|---|
| dsh | `allow_once`, `reject_once` (every request so far) |
| claude | `allow_once` ("Yes", id `allow-once`), `reject_once` ("No", id `reject`) in default mode |

## session_update types seen

- dsh: `agent_thought_chunk`, `agent_message_chunk`, `tool_call`, `tool_call_update`, `usage_update`.
  No `plan` updates. The final answer arrives as one `agent_message_chunk`.
- claude: `available_commands_update`, `session_info_update`, `usage_update`, `tool_call`,
  `tool_call_update`, `agent_message_chunk` (many small chunks). No `plan` updates seen.

## Checklist

- [x] dsh, "list the files and create hello.txt": streams, asks before writing.
- [x] dsh, deny → reject_once → no hello.txt; agent reports the write was denied and stops.
- [x] dsh, approve → allow_once → hello.txt created.
- [x] claude, deny → no hello.txt; approve → hello.txt created (after forcing mode `default`).
- [x] NOTES.md has the real launch commands.

## Failures

1. dsh boot outside its checkout (fixed with TSX_TSCONFIG_PATH, above).
2. dsh invalid DeepSeek key (fixed by the user: OpenCode Go key in dsh config).
3. claude: `Credit balance is too low` from a stale Console API-key login (fixed, see above).
6. claude in `auto` mode created hello.txt with no permission request at all (fixed by
   forcing mode `default`).
4. claude sends a notification the Python SDK client does not route
   (`RequestError: Method not found`, logged and ignored; probably an unstable method such as
   auth/elicitation status). Harmless for the spike; the server must tolerate unknown notifications.
5. After a deny, dsh's own reply explains that the write was denied and it stops; the turn
   still ends with stop reason `end_turn`.
