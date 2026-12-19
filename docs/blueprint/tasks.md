# Tasks — Rafiq v1 (Android)

Status as of 2026-12-17. Format: android-app-blueprint `references/task-format.md`. Full requirements for T00–T09 are in the AI Studio prompts (docs/prompts-android.md), and for T10–T12 in its Local tasks section. Server tasks B0–B9 and Step Zero S1–S2 are in docs/prompts-server.md.

## T00 — Skeleton, contracts, Arabic and English, theme
- status: todo
- depends: —
- fit: ai-studio=yes; dsh=yes
- size: M
- loop-safe: no
- done-in:

### Acceptance
- [device] App opens with four tabs
- Arabic mirrors every screen

## T01 — Local cache and settings
- status: todo
- depends: T00
- fit: ai-studio=yes; dsh=yes
- size: M
- loop-safe: no
- done-in:

### Acceptance
- [auto] SyncRepository and fixture tests pass
- [device] tasks survive a restart

## T02 — Debug scenarios and diagnostics
- status: todo
- depends: T01
- fit: ai-studio=yes; dsh=yes
- size: M
- loop-safe: no
- done-in:

### Acceptance
- [device] each scenario fills the app
- no duplicate or missing event in Disconnects

## T03 — Pairing (paste link)
- status: todo
- depends: T02
- fit: ai-studio=yes; dsh=yes
- size: M
- loop-safe: no
- done-in:

### Acceptance
- [auto] PairingLinkParser tests
- [device] fake pairing and revoke banner

## T04 — Real server client (OkHttp REST + WebSocket)
- status: todo
- depends: T03
- fit: ai-studio=yes (checked against the real server in T10); dsh=yes
- size: M
- loop-safe: no
- done-in:

### Acceptance
- [auto] MockWebServer tests
- [device] real server in T10

## T05 — Tasks page and task detail
- status: todo
- depends: T04
- fit: ai-studio=yes; dsh=yes
- size: L
- loop-safe: no
- done-in:

### Acceptance
- [device] Busy day sections
- [human] mixed Arabic and English readable

## T06 — Approval cards
- status: todo
- depends: T05
- fit: ai-studio=yes; dsh=yes
- size: M
- loop-safe: no
- done-in:

### Acceptance
- [device] Approval storm
- approve and deny update the task

## T07 — Diff view
- status: todo
- depends: T06
- fit: ai-studio=yes; dsh=yes
- size: M
- loop-safe: no
- done-in:

### Acceptance
- [auto] hunk parser tests
- [device] Big diff scrolls
- [human] LTR in Arabic

## T08 — Chat with the coordinator
- status: todo
- depends: T05
- fit: ai-studio=yes; dsh=yes
- size: M
- loop-safe: no
- done-in:

### Acceptance
- [device] streamed reply and task chip

## T09 — Settings, notifications choice, About, stabilization
- status: todo
- depends: T08
- fit: ai-studio=yes; dsh=yes
- size: M
- loop-safe: no
- done-in:

### Acceptance
- [human] every screen in Arabic

## T10 — Verify, real server, UnifiedPush
- status: todo
- depends: T09
- fit: ai-studio=no (push service, local server); dsh=yes
- size: L
- loop-safe: no
- done-in:

### Acceptance
- [auto] all unit tests
- [device] real pairing
- [device] push with app closed
- [human] lock-screen approve

## T11 — QR scanning (CameraX + ZXing)
- status: todo
- depends: T10
- fit: ai-studio=no (camera not in the cloud emulator); dsh=yes
- size: S
- loop-safe: no
- done-in:

### Acceptance
- [device] scan pairs the phone

## T12 — Phone end-to-end, battery test, first release
- status: todo
- depends: T11
- fit: ai-studio=no (real phone, signing); dsh=yes
- size: M
- loop-safe: no
- done-in:

### Acceptance
- [human] Tailscale on mobile data
- 8-hour idle push test
- signed APK on GitHub
