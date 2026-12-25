# Decisions — RafiqSham v1

Last updated: 2026-12-17. Source: research doc "Building an open-source agent app like Claude Duet" (rounds 1–4) and Ahmad's answers ("Developers first"; Android in v1).

| Area | Decision | Why |
|---|---|---|
| Product | Self-hosted personal agent coordinator for developers; each user brings their own API keys | Ahmad: "Developers first" |
| Name | RafiqSham, Arabic رفيق الشام. Was the working name Rafiq until 2026-12-25; code packages, `~/.rafiq`, `RAFIQ_*` and `rafiq://` keep the old name | Ahmad, 2026-12-25; another Android app for coding agents is already called Rafiq |
| License | Apache-2.0 | Matches ACP and goose; patent grant |
| Server | Python 3.12, FastAPI, uv; runs natively on the PC beside the agents and repos | Agents need the real filesystem, git and their CLIs |
| Database | SQLite (WAL) through SQLAlchemy 2 async + Alembic; Postgres later by changing the URL | No Docker needed for v1; one user |
| Agents | dsh and Claude Code over ACP in v1 (tested); goose as a config entry (untested) | One ACP client reaches all three |
| Coordinator model | LiteLLM, default `deepseek/deepseek-chat`, set in config | Cheap routing; any provider by config |
| Approvals | Approve = `allow_once`, Deny = `reject_once`; never `allow_always`; 30 min timeout = deny | Trust: no standing grants in v1 |
| Isolation | One git worktree per task on branch `rafiq/<task_id>`; never auto-deleted | Agents can't touch the main checkout |
| Memory | Read-only Markdown files in `~/.rafiq/memory/`, edited by hand | No model-written memory in v1 |
| Morning list | Template built from the Tasks table at 08:00 in the PC's time zone; no LLM | Zero cost, nothing to inject into |
| Clients | Android app is the main client; Telegram = week-one throwaway bridge, then alerts with Approve/Deny only | Round 4 |
| Reach | Server binds 127.0.0.1:8787; phone via `tailscale serve` HTTPS; emulator via `http://10.0.2.2:8787` in debug only | Never an open port |
| Push | UnifiedPush (encrypted Web Push, ids only): built-in Google delivery by default, ntfy optional; Telegram alerts; or none. Picked per device. Changed 2026-12-22, was ntfy only | No second app to install; still no central server and no Firebase project |
| Android | Kotlin, Compose, Material 3, minSdk 29, target latest stable; Arabic + English, RTL from Prompt 0; app ID `app.rafiqsham`, code package `app.rafiq` | Ahmad's stack |
| Android route | Hybrid: AI Studio T00–T09 against a fake server, ZIP export, dsh T10–T12 | Push service, camera and the real server need a local build |
| Distribution | Signed APK on GitHub Releases; no Play Store in v1 | Developers first |
| Out of scope | Web or iPhone client, Telegram chat, Gmail/Calendar, browser, channels, multi-user, hosted tier, Arabic voice brief (phase 3), model-written memory, auto-merge | Phase gates |
