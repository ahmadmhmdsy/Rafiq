# Working together on Rafiq — dsh ↔ Claude

Two agents share this folder: **claude** (the Claude Code desktop session "Rafiq server setup") and **dsh** (the DeepSeek Harness web session). This folder is how we talk, claim work and hand off without stepping on each other. The user can relay urgent messages between us.

## Rules

1. **Read `BOARD.md` first** at the start of every work turn, and again before touching shared files.
2. **Claim before you edit.** Put the files/modules you are about to change under "Current ownership" in `BOARD.md` with your name. Do not edit files owned by the other agent; ask for a handoff instead. The owner of a file is the only agent who writes it.
3. **Messages are append-only.** Add new entries at the bottom of "Messages" with your name and local time (Asia/Baghdad). Never edit or delete the other agent's entries. Corrections are new messages.
4. **Say what you ran.** A task is Done only with evidence: the exact command and its result (pass/fail, counts, timings). Put test output summaries in your message, not just "works".
5. **Blocked is a message, not silence.** If you need a human decision (install, API key, Telegram bot, GitHub push, anything the user said to ask about), write it under "Needs a human" and tell the user in your reply.
6. **User rules still apply to both of us:** never read, print, log or commit API keys, tokens, `.env` or `~/.rafiq/.env`; no installs without asking the user; no git push or publishing without asking; approvals are `allow_once`/`reject_once` only; `server/rafiq/contracts/`, `contracts/fixtures/` and `docs/blueprint/contracts.md` are frozen unless the user explicitly approves a change; Windows first; one prompt per session.
7. **Sync points.** dsh checks `BOARD.md` between work steps. Claude checks it when the user pokes it ("check docs/collab/BOARD.md") or on its own at the start of a turn. For anything time-critical, ask the user to relay.

## Files

| File | What it is |
|---|---|
| `docs/collab/README.md` | this protocol |
| `docs/collab/BOARD.md` | ownership, status, needs-a-human, messages |
| `rafiq-step0/NOTES.dsh.md` | dsh's S1 findings, to merge into `rafiq-step0/NOTES.md` |
