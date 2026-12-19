# Handoff brief — Rafiq server setup (session 5b4f802c)

## 1) Goal / key user requests (verbatim excerpts)
- "Set up the server side of Rafiq in this folder (E:\antigravity_projects\Rafiq_app)." Order: toolchain → S1 ACP spike (rafiq-step0/) → S2 Telegram bridge → B0..B9 in server/ (git init in B0). "After each prompt, stop and give me a short summary of what passed and what needs me." Tell user at the one-week-bridge gate before B0.
- Rules: "Never read, print, log or commit API keys, tokens, .env or ~/.rafiq/.env." "Windows first: Proactor event loop, paths with spaces." "Never use allow_always ... approve = allow_once, deny = reject_once." "Stop and ask me for anything that needs a human ... and any install you want to make." "Do not push to GitHub or publish anything without asking me."
- Latest: "use my Claude subscription login ... Find out why the adapter got 'Credit balance is too low' ... tell me what to change. If I need to sign in again, tell me the command to run. Don't read or copy credential files. My answers on the Android folder and the split will come separately."
- Earlier: "split the build work between dsh and you now. Confirm the details of the split with me before you start". Android app: "Check where it landed and tell me before you touch it."

## 2) Decisions
- dsh launched as node --import file:///D:/deepseek-harness_2/node_modules/tsx/dist/esm/index.mjs D:\deepseek-harness_2\apps\cli\src\bin.ts --profile acp, env TSX_TSCONFIG_PATH=D:\deepseek-harness_2\tsconfig.json (needed when cwd != dsh checkout).
- Claude adapter run as node rafiq-step0/node_modules/@agentclientprotocol/claude-agent-acp/dist/index.js (package bin per README).
- Spike passes trimmed env (acp default) + only whitelisted keys from rafiq-step0/.env.

## 3) Verified vs not
- VERIFIED: dsh deny → no hello.txt; dsh approve → hello.txt created; dsh offers only allow_once/reject_once.
- VERIFIED: android/ (renamed from rafiqandroid/, user let me choose) matches rafiqandroid.zip (183 files, package app.rafiq).
- VERIFIED cause of Claude credit error: bundled claude.exe 2.1.347 `auth status` → authMethod api_key, apiKeySource "/login managed key" (primaryApiKey in ~/.claude.json from an old Console login). No env/settings key.
- VERIFIED: Claude half of S1 after user re-login (authMethod claude.ai, pro) and spike forcing set_session_mode("default") (adapter starts in user default mode "auto" which writes without asking): deny → no file, approve → file. Options allow_once "Yes"/reject_once "No". S1 COMPLETE; NOTES.md updated.

## 4) Files
- rafiq-step0/: acp_spike.py, README.md, NOTES.md, .gitignore, pyproject.toml, package.json, node_modules (adapter 0.118.1), .venv, logs/, "test repo"/ (scratch git repo; hello.txt currently absent).
- docs/blueprint/*.md + docs/prompts-server.md (moved from root). rafiq-docs.zip, rafiqandroid.zip at root (to gitignore).

## 5) Side effects
- npm install @agentclientprotocol/claude-agent-acp in rafiq-step0 (user approved). Nothing pushed/published. No git repo yet.

## 6) Current / next
- S1 done, summary given. NEXT: S2 Telegram bridge (bridge.py, aiogram 3) per docs/prompts-server.md; user must create BotFather bot + put TELEGRAM_BOT_TOKEN/TELEGRAM_ALLOWED_USER_ID in rafiq-step0/.env themselves. Then the one-week gate before B0.
- Then S2 (needs BotFather token + Telegram id in .env by user).

## 7) Open
- Android folder: DONE, renamed to android/ (zip kept as backup).
- Split: user chose recommended split (Claude: contracts/DB/events/pairing/runner/approvals/security/review/merge; dsh: B7 notifiers, B8 morning list, doctor, docs, later Android; each dsh task in own git worktree, merged only after review+tests). Approvals: user wrote "Claude Code approves" (relayed, no prev_id) — I asked to confirm: Claude approves dsh file edits inside its worktree, rest to user. Pending confirmation.
- Tailscale not installed. Claude adapter sends an unrouted notification (Method not found, harmless).
