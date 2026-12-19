# Route — Rafiq v1

- Step Zero (week one): S1–S2 with Claude Code or dsh on the PC. Gate decides whether phase 1 starts.
- Server: B0–B9 with dsh or Claude Code, one prompt per session, in the repo's `server/` folder.
- Android: hybrid.
  - AI Studio: T00–T09 (Prompts 0–9), all against FakeAgentApi and FakeEventStream.
  - Switch after: T09 (ZIP export, then local only).
  - Local (dsh-android-builder): T10 verify + real server + UnifiedPush, T11 QR scan, T12 phone end-to-end and release.
- Devices: AI Studio cloud emulator → local emulator → his real phone from T10.
- Order across tracks: S1, S2, gate → B0, B1 → Prompts 0–2 → B2, B3 → Prompts 3–4 → B4, B5 → Prompts 5–7 → B6 → Prompt 8 → B7, B8 → Prompt 9 → B9 → switch → T10, T11, T12.

## Results log

- B7 push probe (`server/scripts/push_probe.py`): **pending, needs Ahmad's phone.** Code path tested
  locally: real pywebpush aes128gcm encryption is decrypted with the phone-side key in
  `tests/test_notify.py`. Fill in: date, ntfy server, HTTP status, delay to the notification on the phone.
- B8 agent usage (checked 2026-12-19 against the agents' source): dsh sends `usage_update` with only
  the context window (`used`/`size`): no cost and no token counts. The Claude ACP adapter sends the
  session's running total in `usage_update.cost` (USD) and running token totals in `PromptResponse.usage`.
  Rafiq stores one `costs` row per agent turn: the change since the last turn, plus the turn's run time
  in `seconds` (migration 0004), so dsh turns show up with $0 and their duration. On a Claude
  subscription login the dollar figure is what the same tokens would cost on the API, not a charge.
- B8 morning list: `rafiq brief --now` posts it once and sends it to the phone/Telegram; the scheduler
  posts it daily at `brief_time` in `timezone` (default 08:00 Asia/Baghdad). Not yet run on Ahmad's PC.
- B9 `rafiq doctor` on Ahmad's PC (2026-12-19): 3 OK, 5 WARN, 3 FIX. OK: Python, data folder, clock
  (-0.1 s). FIX: no `~/.rafiq/config.yaml` (so no agents), `DEEPSEEK_API_KEY` not set, Tailscale not
  installed. WARN: no `.env`, database not created yet, no repos, Telegram not set, no VAPID key yet.
  Against `config.example.yaml`: dsh OK (node v24.22.3); claude-agent-acp is OK when `command` is the
  full path of `rafiq-step0\node_modules\.bin\claude-agent-acp.cmd` (0.118.1); goose not installed.
- B9 security pass: every route except `GET /v1/health` and `POST /v1/pair` returns 401 without a
  valid token (test enumerates the app's routes); `/docs`, `/redoc` and `/openapi.json` exist only with
  `RAFIQ_DEBUG=1`; no `shell=True` anywhere; `serve` refuses a non-loopback bind without `--allow-lan`.
  End-to-end test (pair, stream, chat -> start_task, approve over REST, report, diff) passes.
