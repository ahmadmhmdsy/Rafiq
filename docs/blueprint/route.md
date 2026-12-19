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
