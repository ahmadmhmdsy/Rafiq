# Tasks — Rafiq v1 (Android)

Status as of 2026-12-21. Format: android-app-blueprint `references/task-format.md`. Full requirements for T00–T09 are in the AI Studio prompts (docs/prompts-android.md), and for T10–T12 in its Local tasks section. Server tasks B0–B9 and Step Zero S1–S2 are in docs/prompts-server.md.

## T00 — Skeleton, contracts, Arabic and English, theme
- status: done
- depends: —
- fit: ai-studio=yes; dsh=yes
- size: M
- loop-safe: no
- done-in: AI Studio export, imported in c5d561a; local fixes on main up to effc609

### Acceptance
- [device] App opens with four tabs
- Arabic mirrors every screen

## T01 — Local cache and settings
- status: done
- depends: T00
- fit: ai-studio=yes; dsh=yes
- size: M
- loop-safe: no
- done-in: AI Studio export, imported in c5d561a; local fixes on main up to effc609

### Acceptance
- [auto] SyncRepository and fixture tests pass
- [device] tasks survive a restart

## T02 — Debug scenarios and diagnostics
- status: done
- depends: T01
- fit: ai-studio=yes; dsh=yes
- size: M
- loop-safe: no
- done-in: AI Studio export, imported in c5d561a; local fixes on main up to effc609

### Acceptance
- [device] each scenario fills the app
- no duplicate or missing event in Disconnects

## T03 — Pairing (paste link)
- status: done
- depends: T02
- fit: ai-studio=yes; dsh=yes
- size: M
- loop-safe: no
- done-in: AI Studio export, imported in c5d561a; local fixes on main up to effc609

### Acceptance
- [auto] PairingLinkParser tests
- [device] fake pairing and revoke banner

## T04 — Real server client (OkHttp REST + WebSocket)
- status: done
- depends: T03
- fit: ai-studio=yes (checked against the real server in T10); dsh=yes
- size: M
- loop-safe: no
- done-in: AI Studio export, imported in c5d561a; local fixes on main up to effc609

### Acceptance
- [auto] MockWebServer tests
- [device] real server in T10

## T05 — Tasks page and task detail
- status: done
- depends: T04
- fit: ai-studio=yes; dsh=yes
- size: L
- loop-safe: no
- done-in: AI Studio export, imported in c5d561a; local fixes on main up to effc609

### Acceptance
- [device] Busy day sections
- [human] mixed Arabic and English readable

## T06 — Approval cards
- status: done
- depends: T05
- fit: ai-studio=yes; dsh=yes
- size: M
- loop-safe: no
- done-in: AI Studio export, imported in c5d561a; local fixes on main up to effc609

### Acceptance
- [device] Approval storm
- approve and deny update the task

## T07 — Diff view
- status: done
- depends: T06
- fit: ai-studio=yes; dsh=yes
- size: M
- loop-safe: no
- done-in: AI Studio export, imported in c5d561a; local fixes on main up to effc609

### Acceptance
- [auto] hunk parser tests
- [device] Big diff scrolls
- [human] LTR in Arabic

## T08 — Chat with the coordinator
- status: done
- depends: T05
- fit: ai-studio=yes; dsh=yes
- size: M
- loop-safe: no
- done-in: AI Studio export, imported in c5d561a; local fixes on main up to effc609

### Acceptance
- [device] streamed reply and task chip

## T09 — Settings, notifications choice, About, stabilization
- status: done
- depends: T08
- fit: ai-studio=yes; dsh=yes
- size: M
- loop-safe: no
- done-in: AI Studio export, imported in c5d561a; local fixes on main up to effc609

### Acceptance
- [human] every screen in Arabic

## T10 — Verify, real server, UnifiedPush
- status: doing
- depends: T09
- fit: ai-studio=no (push service, local server); dsh=yes
- size: L
- loop-safe: no
- done-in: code merged 37e117c, 3fc5765 (R5), effc609 (R5b); 202 unit tests green 2026-12-21. Open: [device]/[human] checks on Ahmad's phone

### Acceptance
- [auto] all unit tests
- [device] real pairing
- [device] push with app closed
- [human] lock-screen approve

## T11 — QR scanning (CameraX + ZXing)
- status: doing
- depends: T10
- fit: ai-studio=no (camera not in the cloud emulator); dsh=yes
- size: S
- loop-safe: no
- done-in: code merged 37e117c, 3fc5765 (A4 camera fix), effc609. Open: [device] QR scan on Ahmad's phone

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
