# T12 retest addendum — fix-wave verification (app + server)

Date: 2026-12-22. Tester: **dsh** (Task V). Branch: **dsh/t12-emulator**, worktree
E:/antigravity_projects/Rafiq_app-wt/t12-emulator. Base commit: **be9cd5d**
(docs(collab): T12 council-reviewed fix plan), on top of the original T12 report commit
**f3c7d82**. This addendum records the re-test of the fix wave (Tasks S, A, N, G, T) and
does not change the original report's history; [T12-emulator.md](T12-emulator.md) keeps
the original 2026-12-21 findings and now points here.

## Result summary

Final retest tally for the 49 checklist rows: **44 PASS, 0 FAIL, 5 not verified**
(checks 25, 26, 37, 44, 45). This is **not** a claim that every checklist row was executed:
check 44 remains blocked on its CrashFallback sub-case, and the legal/setup skips below
remain open. Details and partial caveats:

- Checks that failed in the original report — **16 (B01), 28 (B04/B05), 32 (B06), 48** — now pass.
- Originally PARTIAL checks **2, 5, 12, 17, 22, 40, 42** now pass; **44** stays blocked on CrashFallback.
- Base-pass checks with footnotes — **21, 24, 30, 34, 38, 39, 41, 43** — were re-exercised or
  their fixed behaviour was re-verified (caveats in the table and limitations below).
- Not verified: **25, 26** (no secure lock configured on the emulator), **37** (needs Ahmad's
  Gemini key), **44** (CrashFallback has no debug trigger and its activity is unexported), **45**
  (Telegram not configured, skipped by instruction).
- No server/app/contract change outside the approved plan. No T13 work was started.

| Area | Before | After | Main evidence |
|---|---|---|---|
| B01 queued tasks shown as Working + timer | FAIL (#16) | Fixed | queued section/pill/detail/cancel screenshots; server turn_queued then cancel before start |
| B02 stale Costs card | bug | Fixed | refreshed $0.50 with refresh icon; repeated GET /v1/costs on resume/re-entry; unit tests |
| B03 permission denied silently | bug | Fixed | pairing prompt → deny; Settings card; notify_skip_no_permission log; grant → approval alert |
| B04 done notification | FAIL (#28) | Fixed (option A) | done notification posted and shown; foreground still silent; tests updated |
| B05 blocked duplicate alert | bug | Fixed | one blocked notification + duplicate notice skipped |
| B06 offline detection / half-open stream | FAIL (#32) | Fixed (emulator) | network_lost, Offline UI, replay on restore; real-radio blackhole caveat |
| B07 forget server cleanup/explanation | bug | Fixed | online revoke 204 + device_revoked; offline warning/local-only path |
| B08 channel names on live language switch | bug | Fixed | Arabic names immediately, cold start, restore English/System |
| B09 FakeEventStream log noise | bug | Fixed | only 3 lines in deliberate fake window; 0 after real switch |
| Check 48 logging gaps | FAIL | Pass with documented exceptions | 177 access/conn records, 0 missing request_id, 4xx mapping, stream close reasons, restart closure |
| Check 49 secret scan | PASS | PASS | 0 hits across 22 log sources; screenshots curated; no secrets committed |

### Decision and assumptions

- **B04 option A was approved** by the user's **proceed** instruction (the plan recommended
  done alerts; the council noted the existing tests asserted the opposite). Implementation:
  done added to the server alert states and app task-notification states, new title strings,
  and the opposing tests updated. Foreground notifications remain silent.
- B05 approval permits a single blocked notification per incident (duplicate server notice skipped).
- B07 keeps best-effort remote revoke first, then an explicit honest local-only choice when the
  server is unreachable; no server endpoint change.
- No app/server/contract/config change was made beyond the approved plan. The only test change
  outside feature work is the SyncRepositoryTest stabilization described under Gates.
- Scratch server ran worktree code on 127.0.0.1:8787 with RAFIQ_DATA_DIR=data-t12fix; the scratch
  .env was never read or printed. All emulator work used emulator-5554; Ahmad's phone was not used.

## Retest results by check

| Check | Result | Evidence (UTC times from server/app logs unless noted) |
|---|---|---|
| 2 pair errors | **PASS** | Expired scratch link reached server: POST /v1/pair → 410, pair_failed reason=expired + api_error 410 expired on request ddefb963; app log POST /v1/pair -> 410 (expired); UI error "Code used or expired". Fresh link paired 200. Garbled/unreachable links stay pre-request by design (original report). |
| 5 forget / unpair | **PASS** | Online: DELETE /v1/devices/<current> → 204, app forget_server_outcome remote=revoked local=cleared, server device_revoked, device list afterwards only retest-api, UI on pairing screen. Offline (airplane + adb reverse removed): DELETE failed after retries, forget_server_remote_failed remote=unreachable error=network; dialog stayed open with honest copy + Retry / Forget on this phone anyway / Cancel; local-only choice logged forget_server_outcome remote=unreachable local=local_only and came back to pairing while server still listed the device (warning was true); stale device then revoked via API (device_revoked). See [retest-68](T12/retest/retest-68-forget-dialog-online.png), [retest-69](T12/retest/retest-69-after-forget-online.png), [retest-73](T12/retest/retest-73-forget-offline-dialog.png). |
| 12 fake_missing / blocked reason | **PASS** | Task with agent fake_missing created and blocked at 06:07:00 with reason "Agent command not found: ...no-such-agent.exe" (request e350f46b); app agent list shows "Missing agent command (test)" / "not installed". fake_fail and fake_drift paths were covered by the original report and unit tests. |
| 16 queued tasks | **PASS** | Summary pills show 1 queued; separate **Queued** section, Queued pill (no breathing dot or running timer), detail header Queued, cancel dialog, Cancelled state: [retest-24](T12/retest/retest-24-tasks-queued.png), [retest-26](T12/retest/retest-26-tasks-queued-section2.png), [retest-27](T12/retest/retest-27-queued-detail.png), [retest-28](T12/retest/retest-28-cancel-queued-dialog.png), [retest-29](T12/retest/retest-29-queued-cancelled.png). Server: turn_queued for T12r-queued at 05:54:31, cancelled before start, no turn_started. Filters verified in base; no explicit sort control exists ("sorting" is grouping/refresh; not separately exercised). Kinds of cancel-dialog copy issue recorded as T12-R1 below. |
| 17 validation | **PASS** | Empty New Task: hint "Add a title and prompt to start", Start disabled: [retest-39](T12/retest/retest-39-newtask-empty.png), [retest-42](T12/retest/retest-42-newtask-hint.png). Unknown agent → 400 invalid "Unknown agent 'no_such_agent'." (request 06828653); unknown repo → 400 invalid "Unknown repo 'no_such_repo'..." (request 906dd142), both with api_error. |
| 21 duplicate decide / 409 | **PASS** | API duplicate decide → 409 conflict "This approval was already approved." with api_error (requests 39c3f227 and 8a18645f; conflicts logged twice). Stale approval notification tapped: receiver start → POST decision → 409 → approval_action_outcome result=gone → notify_posted approval_gone; shade switches to "This approval is no longer pending.": [retest-56](T12/retest/retest-56-shade-stale-approval.png), [retest-57](T12/retest/retest-57-shade-409-handled.png). |
| 22 expired approval / 410 | **PASS** | Timeout expiry logged at 06:40:56 (approval_expired by=timeout); direct decision on expired approval → 410 expired "This approval has expired." (request 7e55af70); app expired card "Expired, the agent was told no" with no Approve action: [retest-38](T12/retest/retest-38-approval-expired.png). Restart-expired approval also logged (by=server, reason=server_restart). |
| 24 permission + approval notification | **PASS (one caveat)** | Fresh app data/pairing: notification_permission_requested source=after_pairing at 05:43:16 → denied 05:43:31; Settings card "Notifications are off" with rationale and "Allow notifications": [retest-75](T12/retest/retest-75-notification-permission-card.png). Denied background path exercised: approval alert produced notify_skip_no_permission notification_id=1566628238 channel=rafiq_approvals kind=approval_requested (06:42:04), no notification posted. Allow from Settings: requested source=settings 05:51:32 → granted 05:51:36; background approval notification posted (05:51:49, notification 1832329734, channel rafiq_approvals) [retest-19](T12/retest/retest-19-shade-approval.png); action Approve → POST 200 + approval_decided notification + needs_you task notification [retest-20](T12/retest/retest-20-after-shade-approve.png). Caveat: Deny-from-notification was not repeated in this wave (original 74-notif-denied and receiver tests cover it). |
| 25 locked-screen approve | **BLOCKED (setup)** | No secure lock on emulator-5554: locksettings get-disabled = true; dumpsys trust: trustState=UNTRUSTED, deviceLocked=0, strongAuthRequired=0x0. Device security was not altered. |
| 26 confirm-before-approve with lock | **BLOCKED (setup)** | Same lock blocker. What was verified: toggle ON persists across Tasks→Settings re-entry, then reset OFF ([retest-46](T12/retest/retest-46-confirm-toggle.png), [retest-55](T12/retest/retest-55-confirm-reentry.png)); without a secure lock, approving shows inline error "Set a device PIN, pattern, or biometric lock first, or disable lock confirmation in Settings." ([retest-48](T12/retest/retest-48-approve-confirm-no-lock.png)). Gate logic is unit-tested; live lock-screen flow not exercised. |
| 28 done + single blocked notification | **PASS** | B04=A: notify_posted notification_id=28 channel=rafiq_tasks kind=task_updated:done at 05:53:11; shade "Task done / T12r-done2" [retest-21](T12/retest/retest-21-shade-done.png). Blocked: notify_posted id=33 kind=task_updated:blocked at 05:53:27, immediately followed by notify_skip_duplicate_task_notice task_id=... notice_seq=34 (05:53:27.206), one blocked card in shade [retest-22](T12/retest/retest-22-shade-blocked.png). Foreground skips: 79 notify_skip_foreground events. |
| 30 channels EN/AR + live switch | **PASS** | Channel ensures by locale: en-US 34, ar 3, en 1. Live switch to العربية: locale=ar logged, Arabic RTL UI and Arabic channel names immediately [retest-62](T12/retest/retest-62-arabic-live.png), [retest-63](T12/retest/retest-63-arabic-coldstart.png) (cold start persisted ar). Restored English then System: locale=en then en-US, English UI and channel names [retest-64](T12/retest/retest-64-english-restored.png). B08 lag not reproduced. |
| 32 network off/on + offline state | **PASS (emulator caveat)** | Airplane mode on + adb reverse removed: network_lost, stream_network_lost; Offline state visible in Tasks and after restart ([retest-31](T12/retest/retest-31-offline.png), [retest-32](T12/retest/retest-32-offline-restart.png)); event posted during outage was not lost; restore reverse/airplane: network_available, reconnect, replay, online state ([retest-33](T12/retest/retest-33-online-restored.png), [retest-36](T12/retest/retest-36-offline-live-fixed.png), [retest-37](T12/retest/retest-37-online-replay-fixed.png)). Logs: 4 network_lost / 3 network_available, 6 stream_network_lost / 2 stream_network_available, 4 sync_skip_events_offline. Caveat: loss detected through emulator connectivity callbacks over loopback; a real-radio blackhole (no callbacks, silent TCP) was not exercised on device. B06b watchdog remains unit-tested, not emulator-proven. |
| 34 fake data in real mode | **PASS** | Only 3 unique FakeEventStream lines, all in the deliberate fake-mode window 06:12:08–06:13:22 (Connecting / Stream connected / Stream stopped); 0 FakeEventStream lines after the real-mode switch at 06:13:22 and 0 in logcat; RoutingEventStream real active; fake mode itself still worked and scenario gating was checked under 42. B09 noise gone. |
| 37 Assistant / AI provider | **BLOCKED** | Requires Ahmad to enter the Gemini key in-app; tester must not enter/read keys. No key configured; assistant sub-cases (no-key message, reply/tools, wrong key, no network) remain unrun. |
| 38 brief + catch-up once | **PASS (carried + catch-up evidence)** | Server log: startup catch-up posted once at 05:35:56 (brief_posted + brief_catch_up action=posted); next server restart 06:06:31 logged brief_catch_up action=skipped reason=already_posted (no duplicate). Original T12 verified brief in Chat + notification; manual brief was not re-run in this wave, and channel naming was re-verified under 30. |
| 39 Costs refresh | **PASS** | Settings Costs card shows refreshed $0.50 with refresh icon and Notifications-on card [retest-23](T12/retest/retest-23-tasks-queued.png); app log shows repeated GET /v1/costs -> 200 on Settings resume/re-entry/permission-dialog return (05:50:43, 05:50:57, 05:51:02, 05:51:37, 05:53:05, 05:53:45) with no process restart; twice without an intervening app launch. Stale $0.00 not reproduced. Unit tests assert second GET and updated total; no separate post-tap refresh screenshot was captured. |
| 40 Settings rows | **PASS** | Confirm-before-approve toggle ON persisted across Tasks→Settings re-entry then reset OFF; Project row opens About Rafiq screen with readable license/version content ([retest-44](T12/retest/retest-44-settings-project.png), [retest-45](T12/retest/retest-45-about-project.png)); other rows verified in base. |
| 41 Diagnostics / copy / share | **PASS (share-sheet caveat)** | Copy report produced Android 15 clipboard preview containing the diagnostics report and a share chip ([retest-59](T12/retest/retest-59-copy-report.png), [retest-66](T12/retest/retest-66-clipboard-preview.png)) and toast "Diagnostics report copied"; [retest-58](T12/retest/retest-58-diagnostics.png) shows Real mode, EventStream CONNECTED, lastSeq. No tokens in report. The system share sheet was not opened (transient preview dismissed before the share-chip tap; no in-app share button) — same limitation as original report; share-target flow remains unverified. |
| 42 About + fake scenarios gating | **PASS** | About screen opens [retest-45](T12/retest/retest-45-about-project.png). Fake ON → Local Preview Mode, scenarios enabled [retest-50](T12/retest/retest-50-scenarios-fake-on.png); Fake OFF → notice "Turn on useFakeServer to run scripted scenarios.", scenarios dimmed, "Back online · Live sync active" [retest-51](T12/retest/retest-51-scenarios-fake-off.png); real restored [retest-52](T12/retest/retest-52-real-mode-restored.png). Developer section is debug-build only. |
| 43 rotation / RTL / layout | **PASS** | Diagnostics rotated to landscape 1280x720 with state preserved, then portrait restored, stream stayed connected ([retest-60](T12/retest/retest-60-rotation-landscape.png), [retest-61](T12/retest/retest-61-rotation-portrait.png)); Arabic RTL rendered; dark/large-font evidence carried from original T12. |
| 44 process death / CrashFallback | **BLOCKED (CrashFallback)** | CrashFallbackActivity is unexported; no debug crash trigger exists in source/tests; run-as am start is denied; no approved plan task adds a trigger. Process-death restore was verified in original T12; CrashFallback remains unit-covered only if/where tests exercise the handler, not end-to-end. No app/feature change was added to force it. |
| 45 Telegram | **NOT TESTED** | Telegram bridge not configured; skipped per instruction. |
| 48 log review | **PASS (documented exceptions)** | Full scan below: 177 access/connection records with 0 missing request_id; all non-401 4xx carry api_error for the same request; 0 5xx/unhandled; 401 has auth_failed; stream open/close lines complete; one-per-decision approval logging; restart closures; task closures; execution-only seconds; app notify logging; fake-mode noise gone. Exceptions: no server notify_sent in scratch (push provider=none; unit tests cover); 1 unclosed WS from killing the scratch server process; 2 recovery task_blocked lines have no request_id; 401 intentionally has no api_error. |
| 49 secret scan | **PASS** | 0 hits across 22 sources (3 server logs, 16 agent logs, 3 app/logcat logs) for token prefixes, bearer headers, API-key formats, PEM/private-key markers, VAPID/private-key names, pairing-link/code query patterns, and the two test prompt markers. Counts only; no secret values are reproduced here. |

## Blocked / not verified (explicit owners)

| Item | Status | Why / owner |
|---|---|---|
| 25, 26 | Blocked by device setup | Emulator has no secure lock; changing device security was out of scope and risky. Needs a locked device/Ahmad to set a PIN; unit tests cover the no-lock error and gate logic. |
| 37 | Blocked on Ahmad | Requires Ahmad to enter his Gemini API key in-app; tester must not handle keys. |
| 44 (CrashFallback sub-case) | Blocked by no trigger | Activity unexported, no debug crash trigger in approved scope; adding one would be a new product feature. Owner: Ahmad/next Android task. |
| 45 | Skipped by instruction | Telegram not configured. |
| 24 deny-from-shade, 38 manual brief, 41 share sheet | Partial coverage only | Not repeated in this wave; base T12 evidence and/or unit tests cover the path. Not defects, listed so PASS is not read as "every sub-case re-run". |
| 32 real-radio blackhole | Partial environment | Emulator callbacks over loopback; real-radio silent TCP blackhole and B06b watchdog not device-proven. |

## New finding during retest (not fixed, to avoid widening the wave)

- **T12-R1 (minor, app copy):** the cancel confirmation shown for a **queued** task still says
  "Cancel task? This will stop the running agent for this task." ([retest-28](T12/retest/retest-28-cancel-queued-dialog.png)),
  although no agent is running yet for a queued task. Check 16 still passes (presentation,
  cancel and removal work); this is a wording inconsistency surfaced by B01. Recommend a
  queued-specific wording in a follow-up. It was not changed here because the plan forbids
  widening the wave and asks for a new bug instead.
- **Test-only flake fixed (not a product defect):** the first full Android gate run failed
  SyncRepositoryTest "refresh syncs backlog and collects live stream updates" (expected:<0>
  but was:<1>) because the test read Room before the async event apply completed. The test now
  awaits the state transitions inside withContext(Dispatchers.Default) with a 5 s timeout,
  with the same assertions. It passed alone and in the final full gates; no production code
  changed for it.

## Check 48 — log review detail

Scope: three scratch server logs (current server.log plus captured server-t12fix.log and
server-t12fix-restart.log), 16 agent logs, the final app ring-buffer log (570 lines) and the
emulator logcat app log.

- **HTTP/WS traceability:** 177 raw access/connection records; 151 HTTP responses:
  200×128, 204×13, 400×2, 401×1, 404×1, 409×2, 410×2, 422×2; **0 missing request_id**.
  Every non-401 4xx (400×2, 404×1, 409×2, 410×2, 422×2) has an api_error event with the same
  request_id and a reason (api_error total 9); **0 5xx / 0 unhandled_error**.
- **401 exception:** invalid-token probe on GET /v1/tasks returned 401; server logged
  auth_failed reason=missing_token request_id=bf3285b7, with no api_error, as documented.
- **WS streams:** 26 stream_opened / 25 stream_closed; no missing request_id, device_id, since,
  last_seq or close_code fields; all 25 closures are reason=client_gone. The one open without
  a close is the scratch server process being killed during the 06:06 restart (old process
  request f04b76bc, opened 06:05:04) — not a normal client disconnect. Graceful server-shutdown
  close and revocation-initiated close reasons were not captured live (stream route unit tests
  cover rejection/closure); stream_rejected and stream_failed are 0 in scratch.
- **Approvals:** 6 approval_requested; 4 approval_decided, 4 distinct request_ids, 0 duplicate
  decisions, decided_by present on all (3 approve, 1 deny cleanup); 2 approval_expired
  (1 by=server reason=server_restart, 1 by=timeout); 2 approval_decision_conflict + 2 api_error
  409 — every requested approval is closed exactly once.
- **Tasks/restart:** 17 task_created; all 17 have a closure record (17 turn_ended plus 4
  task_blocked and 4 task_cancelled); 2 synthetic turn_ended stop_reason=server_restarted
  have run time seconds=null and no duplicates; 2 recovery task_blocked lines lack request_id
  because startup recovery has no HTTP request (the 2 request-bound task_blocked lines have
  request_ids). 4 approvals/tasks killed by restart were closed by recovery events.
- **Execution-only seconds:** 17 turn_ended: stop reasons end_turn×9, blocked×2, cancelled×4,
  server_restarted×2; 3 have seconds=null (2 synthetic restart closures + 1 cancellation
  before execution); for all 14 non-null pairs seconds matches the start/end log delta
  within 1.5 s (0 timing anomalies). Queue wait is excluded: 1 turn_queued (T12r-queued) was
  cancelled before its turn_started; no turn_started has queued=true.
- **Pairing/notifications:** pair_failed expired carries api_error 410 on the same request
  ddefb963; 4 device_revoked each with request_id and device_id; server notify_sent=0 because
  scratch push provider is none (push_registered 9; server webpush send path is covered by
  tests test_notify.py::test_successful_push_logs_notify_sent_without_secrets and
  ::test_push_retry_success_logs_one_notify_sent_with_attempt_number; push transport itself
  was not exercised end-to-end in scratch).
- **App-side:** 7 notify_posted lines (done, blocked, needs_you, approval_requested×2,
  approval_decided, approval_gone), each with notification_id, channel and kind;
  notify_skip_foreground 79, notify_skip_duplicate_task_notice 1 (task notice seq=34),
  notify_skip_no_permission 1; 0 notify_failed_permission; 0 channel-disabled;
  2 permission requests (denied once, granted once); channels-ensured locales en-US 34,
  ar 3, en 1; forget outcomes: 3× remote=revoked local=cleared, 1× remote=unreachable
  local=local_only, 1× remote_failed unreachable/network; pair 200×4 / 410×1.
- **Fake noise:** see check 34; 0 FakeEventStream lines after real switch. No EventsSince
  storm in the logs; sync_skip_events_offline=4.

## Check 49 — secret scan detail

Scanned 22 log sources: 3 server logs, 16 agent logs, final app log, earlier app snapshot and
emulator logcat app log. Patterns include token prefixes, bearer headers, API-key shapes,
PEM/private-key blocks, VAPID/private-key names, pairing-link/query-code patterns, and the two
unique test prompt markers. **Total hits: 0; sources: 22.** Counts only; no secret values are
printed. The 43 screenshots copied to [T12/retest/](T12/retest/) were chosen to exclude the
pairing-entry screens (retest-01..18) and the deleted secret-link shots; retest-70 (blank
pairing) was not copied. Scratch files (api token, device token, pairing links, .env, keys)
remain outside the repository and are not committed.

## Gates, frozen contracts, scope

- **Server gate (fresh, 2026-12-22, after the last server change):** pytest and ruff run in
  the worktree server/ with the scratch project's venv: **216 passed in 175.89 s**, ruff
  **All checks passed!**, both exit 0 (gate-server-final3.log). No server file changed after
  this run.
- **Android gate (fresh, 2026-12-22, after the last Android source change):**
  - assembleDebug + assembleRelease + testDebugUnitTest with JDK 21 and
    ROBOLECTRIC_DEPS_DIR=D:/robolectric-deps: BUILD SUCCESSFUL, exit 0
    (gate-android-final3.log; assemble tasks up-to-date, no source change since the last full build).
  - To get fresh test execution, testDebugUnitTest was then forced with --rerun-tasks:
    **BUILD SUCCESSFUL in 3 m 29 s**, 32 tasks executed, exit 0; XML results: **29 test
    files, 266 tests, 0 failures, 0 errors, 0 skipped** (gate-android-tests-final3.log).
  - The only test change outside feature work is the SyncRepositoryTest stabilization
    described above; no production source changed after the last green full gate.
- **Frozen contracts:** verified with git diff --name-only and git ls-files --others: 0
  changed/untracked paths under server/rafiq/contracts/, contracts/fixtures/ or
  docs/blueprint/contracts.md.
- **Scope:** changed files are the planned server modules/tests and Android modules/resources/
  tests plus docs (this addendum, T12 pointer, screenshots). Scratch logs and scratch session
  data are not committed. T13 was not started.

## Environment and final state

- Emulator-5554, AVD Small_Phone, API 36; debug APK from this worktree; app data cleared for
  the fresh-pairing permission run.
- Scratch server: 127.0.0.1:8787, worktree server code, RAFIQ_DATA_DIR
  E:/antigravity_projects/rafiq-phone-test/data-t12fix; no .env was read or printed.
  Scratch artifacts (logs, screenshots, helper scripts, gate logs) are under
  E:/antigravity_projects/rafiq-phone-test/t12-tools and data-t12fix.
- Final emulator state verified after evidence capture: app was unpaired by an online Forget
  this server (DELETE 204, device_revoked), then force-stopped on the pairing screen;
  POST_NOTIFICATIONS permission restored to granted; airplane mode off; adb reverse tcp:8787
  active; Gboard enabled and set as default IME. Scratch device list contains only the helper
  device retest-api. The emulator job then exited and emulator-5554 is no longer attached;
  the AVD keeps the installed APK/data.
- The scratch server was stopped after capture: job pwsh-205 killed, port 8787 no longer
  listening, no rafiq.cli serve process remains. Scratch data remains on disk for audit.

## Evidence index

- New screenshots: [T12/retest/](T12/retest/) (43 files, copied from the scratch tools folder).
- Scratch logs and scan outputs (not committed): E:/antigravity_projects/rafiq-phone-test/t12-tools
  (app-t12fix-final.log, server-t12fix*.log, agent logs, log-scan-final.txt, gate-*.log,
  log_scan.py, api_client.py, mklink.py).
- Original report: [T12-emulator.md](T12-emulator.md); fix plan: [T12-fix-plan.md](T12-fix-plan.md).

*End of T12 retest addendum.*
