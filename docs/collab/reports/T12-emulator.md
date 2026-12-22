# T12 — Emulator end-to-end test report (app + server)

> Screenshots are kept only on the local branch `dsh/t12-emulator`; names below refer to them.

Date: 2026-12-21. Tester: dsh (T12). Scope: test and report only — **no app, server, contract or
scratch-config changes were made**. All testing was on emulator-5554; Ahmad's phone was never used.
Commit under test: 04a517b (worktree t12-emulator, branch dsh/t12-emulator).

> **Fix-wave retest addendum (2026-12-22):** see [T12-retest.md](T12-retest.md). It records the
> approved fix wave and the re-test that supersedes the FAIL/PARTIAL rows for checks 2, 5, 12, 16,
> 17, 21, 22, 24, 28, 30, 32, 34, 38, 39, 40, 41, 42, 43 and 48, and the B01–B09 bug entries.
> Checks 25, 26, 37, 44 (CrashFallback) and 45 remain blocked/not tested as noted there.

- **Setup:** debug APK from this worktree installed on emulator-5554 (AVD Small_Phone, API 36);
  server run from the scratch data dir E:/antigravity_projects/rafiq-phone-test/data
  (RAFIQ_DATA_DIR), base URL http://127.0.0.1:8787 through adb reverse tcp:8787 tcp:8787.
  Special runs used env overrides only (RAFIQ_APPROVAL_TIMEOUT_MIN=1,
  RAFIQ_APPROVAL_SWEEP_SECONDS=5, RAFIQ_MAX_PARALLEL_TASKS=1, GEMINI_API_KEY=invalid for the
  check-36 error run); the scratch .env was never read or printed. Final state is a normal server.
- **Times:** server log timestamps are host UTC; app log timestamps are device UTC (emulator
  clock was ~0.5–2 s behind the host). Times below are UTC unless noted.
- **Evidence:** 122 screenshots in [T12/](T12/), server log data/logs/server.log, per-task agent
  logs data/logs/agents/*.log, app log files/logs/rafiq.log and dumpsys notification --noredact.
- **Log sizes at final scan:** server.log 945 lines / 187,490 bytes (934 JSON records); app log
  1,950 lines / 165,340 bytes (ring-buffer content at scan time); 42 agent log files, 111 lines /
  3,781 bytes total.

## Summary

| Result | Count | Checks |
|---|---|---|
| **PASS** | **33** | 1, 3, 4, 6, 7, 8, 9, 10, 11, 13, 14, 15, 18, 19, 20, 21, 23, 24, 27, 29, 30, 31, 33, 34, 35, 36, 38, 39, 41, 43, 46, 47, 49 |
| **FAIL** | **4** | 16, 28, 32, 48 |
| **PARTIAL** | **8** | 2, 5, 12, 17, 22, 40, 42, 44 (partly exercised; remaining sub-case listed under "Not tested / limitations") |
| **NOT TESTED** | **4** | 25, 26, 37, 45 |

Total checklist rows: 49 (all rows counted; PARTIAL rows are counted separately from PASS/FAIL/NOT TESTED).

### Top 5 problems

1. **T12-B03 (blocker, app) — default local notifications are silently never posted.** On the
   default Push=None setup the app never asks for POST_NOTIFICATIONS (the launcher runs only when
   the user selects ntfy in Settings), and a denied post throws SecurityException that
   RafiqNotifier swallows with no log. Only after a manual pm grant did check 24 produce
   notifications. This is the "main open issue" from the checklist.
2. **T12-B06 (major, app) — network loss is not detected; no offline state.** With Wi-Fi + mobile
   data off and the adb reverse removed for 60 s, the foreground Tasks screen showed no Offline
   indicator and the app logged no WebSocket failure; the existing stream stayed half-open. A
   brief event posted during the gap was only fetched after network restore via ntfy push wake.
   Recovery was clean (no gaps/dups), but the UI never reflected the outage (check 32 FAIL).
3. **T12-B01 (major, app) — queued tasks are shown as Working with a running timer.** The server
   marks queued tasks with summary="Queued" and logs turn_started at schedule time, but the Tasks
   UI ignores the summary and renders a spinner + elapsed timer, so queue vs running is not
   visible (check 16 FAIL).
4. **T12-B04 / T12-B05 (major/minor, both) — task-state notifications don't match the checklist.**
   A task ending done produces **no** task notification, while a blocked agent failure
   (T12-tfail) produced **two** notifications for one incident (task.updated blocked + server.notice
   error). The done omission matches server tests and code (deliberate design vs checklist 28);
   the duplicate is a real defect (check 28 FAIL).
5. **T12-B02 (major, app) — Settings → Costs card is stale ($0.00) until the app process
   restarts.** Costs were already in the DB/API; the card only refreshed after a process restart
   (then $0.75, later $1.00). Refreshing Settings or receiving cost events does not update it.

Other findings (details below): **B07** forget-server leaves stale active device records
server-side and is not explained in the dialog; **B08** notification channel names don't update on
live language switch until restart; **B09** 149 FakeEventStream: Stream stopped lines in real mode
(no fake data used). **Check 48 FAIL:** several logging gaps (WS close/request ids, 404s without
api_error, duplicate approval_decided, missing restart closure/turn_ended logs).

**Good news / negative results:** no 5xx or unhandled_error in the server log; paired mode used the
real stream (12 Switched active EventStream -> real, 0 fake API/event evidence); no leaked
WebSocket accumulation observed at check 33 (119 accepted before and after 5 task open/close cycles;
one ESTABLISHED socket; final 125 opens after further syncs, still no leak observed); secret scan
counts are all **0**; ntfy push delivered exactly one approval notification per approval, including
the offline/queued case; process death restored state and resumed the stream; Arabic RTL, dark mode,
landscape rotation and 1.3× font rendered without cut-off on the screens captured.

## Checklist table

Legend: **Err** = error handling OK? (clear human message, no raw exception, no crash, no stuck
state); **Log** = logging/traceability OK for that check; **P** = PASS, **F** = FAIL,
**Pa** = PARTIAL, **NT** = NOT TESTED. Screenshot names are in [T12/](T12/).

| # | Check (short) | Result | Err | Log | Evidence (ids, short log lines, screenshots) |
|---|---|---|---|---|---|
| 1 | Pair with paste link; server device_paired | P | Yes | Yes | 01-after-pair.png; server device_paired ×4 (4 pairings over the session, latest dev_01MABT05SZK2E075Q2GVH4RS0K). |
| 2 | Pair errors: reused, expired, garbled, wrong URL/server down | Pa | Yes | Partial | Garbled: "Link not valid" (04-pairing-invalid-link.png, client-side); unreachable: "Server not reachable" (06-pairing-unreachable.png, dummy link); reused: server pair_failed reason=conflict + api_error "This pairing code was already used. Run rafiq pair again." (HTTP 409). **Expired link not tested** (10 min wait not exercised; no pair_failed for expiry in log). |
| 3 | Restart app, reinstall APK → stays paired | P | Yes | Yes | Multiple force-stop/relaunches + adb install -r (new pid 20791) stayed paired; 117-reinstall-still-paired.png; app log Starting foreground sync from lastSeq=472, GET /v1/events -> 200, GET /v1/devices -> 200, GET /v1/costs -> 200. |
| 4 | devices list / revoke → 401, auth_failed, app offers re-pair | P | Yes | Yes | 07-revoked.png: "Revoked" badge + "This phone was removed from the server" + "Pair again"; server auth_failed reason=revoked ×4 (one without path, one /v1/events), no token in log; re-paired afterwards. |
| 5 | Unpair / forget server → pairing screen, server cleanup/explained | Pa | Yes | **No** | 08-forget-dialog.png (clears cached data + pairing token **from this phone**), 09-after-forget.png (pairing screen). Server log has **no event** for forget; DB still lists old unrevoked emulator devices (B07); dialog doesn't explain server-side cleanup (needs rafiq devices revoke). |
| 6 | Agents/repos load in new-task sheet; unavailable disabled | P | Yes | Yes | 10-new-task-sheet.png, 11-new-task-agents-repo.png (agents list; "Missing agent command (test)" disabled + "not installed"; repo test). |
| 7 | New task fake/test/edit notes; list, stream, plan, tool, approval | P | Yes | Yes | 12-task-created.png, 13-task-detail.png, 14-task-approval-card.png; server task_created, turn_started, approval_requested; app Subscribed to EventStream, live events. |
| 8 | Prompts many, refuse, cost, bare, no once | P | Yes | Yes | 30-many-detail.png (40 chunks in order), 21-refusal-detail.png (refusal shown), 23-cost-detail.png / 24-cost-followup.png, 31–34 (bare approved; no-once Approve shows clear red card, then Deny works); server api_error (409, "The agent did not offer a one-time allow option…") with request_id cb020799; no allow_always sent. |
| 9 | Cancel running hang → cancelled, agent process gone | P | Yes | Yes | 35-hang-working.png, 36-hang-cancelled.png; server task_cancelled / turn_ended stop_reason=cancelled; no leftover python agent for the task. |
| 10 | Cancel fake_slow during start → cancelled, no leftover process | P | Yes | Yes | 37-slow-cancelled.png; turn_ended cancelled; no residual agent process. |
| 11 | Agent dies mid-turn (die) → blocked with reason | P | Yes | Yes | 38-die-failed.png; DB T12-die blocked: "The agent stopped unexpectedly (exit code 3)."; server task_blocked (request_id 4c751d09), agent log present. |
| 12 | fake_fail, fake_missing, fake_drift+drift → blocked clear reason | Pa | Yes | Partial | 39-fail-list-banner.png, 39-fail-detail.png, 40-drift-list.png, 41-drift-detail.png; agent_start_failed ×2 with exception tracebacks, task_blocked ×4, mode_drift_detected + mode_restore_failed, app shows the reason. **fake_missing not exercised** (no task row/log for it; only the disabled agent row in check 6). |
| 13 | Follow-up message in finished task → new turn | P | Yes | Yes | 24-cost-followup.png; new turn_started/turn_ended with request_id; no error. |
| 14 | Mark task done → state changes; worktree kept/removed as designed | P | Yes | Yes | 29-marked-done.png; server turn_ended stop_reason=end_turn; finished worktrees stay until worktree prune --done (check 47 lists 19 finished worktrees). |
| 15 | Diff tab, Files tab/viewer; /artifacts 404 shows "no files" | P | Yes | Partial | 25-review-detail.png, 26-diff-view.png, 27-file-preview.png, 28-files-tab.png; 26 /artifacts (and 1 /file) 404 access lines; app logs 404 and shows "no files", not an error. Log gap: these 404s have no api_error (expected absent route). |
| 16 | Task list: filters, sorting, pull refresh, empty state, many/queue | **F** | Yes | Partial | Filters 18/19/22/117; empty state 07-revoked.png; pull-to-refresh 47-pull-refresh.png + app log Starting sync refresh from lastSeq=472 11:24:12; blocked list 48-list-blocked.png; queue tests 44-queue-list.png, 45-queue-detail.png, 46-queue-after-cancel.png. **FAIL: queued tasks render as Working + timer, not Queued (B01).** Sorting was not separately exercised (no explicit sort control observed). |
| 17 | Validation: empty title/prompt, unknown agent/repo invalid 400 | Pa | Partial | **No** | 119-new-task-empty.png: empty form; 10/11: Start task stays disabled until required fields are filled; **no inline error message** was shown for empty fields. Unknown agent/repo invalid 400 was **not exercised**: server log has 0 HTTP 400 (and 0 api_error for validation). |
| 18 | Approve in app → approval_decided, allow_once, notes.md = written (once) | P | Yes | Yes | 32-bare-approved.png, 97-approved-after-idle.png; server approval_decided; notes.md = "written (once)"; app ApprovalAction/HTTP 200. Note: approval_decided logged twice per decision (check 48 nit confirmed). |
| 19 | Deny in app → reject_once, "Permission denied", no file | P | Yes | Yes | 16-approvals-denied.png, 34-no-once-denied.png, 74-notif-denied.png; approval_decided decision=deny; task summary "Permission denied…", no file; agent told no. |
| 20 | Approvals tab lists pending across tasks; disappears when decided | P | Yes | Yes | 15-approvals-pending.png, 16-approvals-denied.png, 96-approval-idle-pending.png; history count moved 19→20 etc.; pending card disappeared after decision; denied cards remain only in History. |
| 21 | Double tap / decide twice → no error on second tap (409 treated) | P | Yes | Partial | 17-approval-doubletap.png; one decision per approval in DB/log; accepted 200. The 409 "already decided" path was not triggered by the double tap (the only approval 409 in the log is the no-once error), so the 409 UI path itself is not independently proven. |
| 22 | Approval timeout 1 min → timeout, app expired; Approve → 410 clear | Pa | Yes | Yes | Timeout run: 55-timeout-pending.png, 56-timeout-expired.png, 57-timeout-expired-card.png (red "Expired, the agent was told no"); server approval_expired by=timeout ×2. **Approve→410 not exercised:** expired cards no longer offer Approve, and no HTTP 410 exists in the access log. |
| 23 | Server restart with approval pending → decided_by=server, app shows closed | P | Yes | **No** | 58-restart-approval-closed.png (T12-restart "Expired, the agent was told no"); DB approval apr_01MAC076ZS2PQ1SWQCX20H71GV state=expired decided_by=server; **no server log event** for the closure and T12-restart lacks turn_ended (logging gap). |
| 24 | Background, no push (fake_slow): exactly one approval notification; Approve/Deny from it | P | Yes* | Partial | 70-shade-perm-denied.png (default permission denied → **no notification**, silent), then after manual pm grant app.rafiq android.permission.POST_NOTIFICATIONS: 72-notif-approval-bg.png, 73-notif-approved.png, 74-notif-denied.png; one notification per approval; Approve from notification → ApprovalActionReceiver start/outcome ok, POST 200, notes.md written (once); Deny → denied, no file. *Default-denied path is B03 (silent). |
| 25 | Same as 24 on locked screen; Approve without unlocking | NT | — | — | No secure lock configured: locksettings get-disabled = true; device security was not changed. |
| 26 | Confirm before approve ON: lock-screen Approve asks unlock, no decide while locked; Deny one tap | NT | — | — | Same lock-screen limitation as 25; confirm-before-approve toggle was not re-exercised. |
| 27 | Background >30 s then approval arrives → no notification; approval visible on return | P | Yes | Yes | 77-bgwait-delayed-notif.png (delayed notification while background), 78-bgwait-no-notif-after-30s.png (none after stream stop), 79-bgwait-approval-on-return.png, 80-bgwait-approval-shown.png; app log stream stop after 30 s, then Applied 14 event(s): seq 364..377, notify_skip_foreground events=14 approval_ids=apr_…EAZ…,apr_…FPX5…; T12b3 approval pending shown on return. |
| 28 | Task updates (done, blocked) notify in background, at most one per event | **F** | **No** | Partial | 75-notif-task-needsyou.png (empty shade for T12-tdone), 76-notif-task-blocked.png (two cards for T12-tfail: seq 324 task.updated blocked "Task blocked" + seq 325 server.notice "Rafiq"); T12-tdone done produced no notification; server ALERT_STATES excludes done, app mirrors; tests assert this. B04 + B05. |
| 29 | ntfy push flow: register, swiped away >30 s, one notif, Approve/Deny, offline queue, delay | P | Yes | Yes | 81-ntfy-open.png, 82-settings-notifications.png, 83-ntfy-selected.png, 84-diagnostics-push.png; server push_registered provider=ntfy; 86-push-approval-notif.png / 87-push-approved.png: T12push1 push approval delivered ~2.6–3.0 s after approval_requested (10:38:26.335→~10:38:28.94 host equivalent), Approve from notification 10:40:06.322, task review; one push receive/notification. Offline: T12push3 Wi-Fi+data off 10:47:56.623–10:48:53.072 (88-offline-start.png, 89-offline-no-push.png), approval_requested 10:47:59.392, no notification offline; after restore Push received seq=423 10:48:53.854, notification rafiq_approvals "Edit notes.md", denied from notification 10:49:36.741 (90-online-push-delivered.png, 91-push-denied-after-recovery.png): exactly once, ~3.2 s after restore (~56.9 s incl. outage). ntfy/UnifiedPush used public ntfy.sh. |
| 30 | Notification channels exist; texts correct in English and Arabic | P | Yes | Yes | Channels rafiq_approvals (HIGH, importance 4), rafiq_tasks (3), rafiq_brief (3); English names correct; Arabic names طلبات الموافقة, تحديثات المهام, الملخص الصباحي after force-stop/relaunch (95-system-notif-settings.png, 95-system-notif-settings-arabic.png, 94-arabic-rtl-tasks.png); live language switch lag = B08. |
| 31 | Stop server while app open → clear offline; restart → reconnect + catch-up, no gaps/dups | P | Yes | Yes | 101-offline-server-stopped.png (Offline badge while port 8787 closed; server killed 11:09:35); app WebSocket failure: EOFException, reconnect backoff 1118/2213/4418/8356 ms, no crash; server back 11:10:01 → WebSocket connected since=468, brief seq 469 applied, seqs 468→469, no dup/gap; server log brief_posted, access 200s. (Earlier 42-offline.png, 43-back-online.png.) |
| 32 | Network off 1 min then on → same offline state + reconnect/catch-up | **F** | **No** | Partial | 104-network-off.png (Wi-Fi/data off; Tasks list normal, **no Offline indicator**), 105-network-restored.png. 11:11:53–11:13:04 disabled Wi-Fi+data and removed adb reverse; app foreground (Tasks). No WS failure/offline transition in app log during the 60 s. Brief seq 471 posted 11:12:07 was not fetched until after restore: 11:13:05 Push received seq=471 kind=brief.posted, GET /v1/events -> 200, Applied 1 event(s): seq 471..471, push_catch_up_outcome … result=ok; no dup/gap 470→471. B06 (+ caveat: emulator loopback socket may survive radio-off). |
| 33 | Leaked streams: 5 task open/close cycles; netstat + accepted/closed log lines | P | — | Partial | At check: server accepted 119 and connection open 119 before/after T12appr ×2, T12push1 ×2, T12-notif2; netstat: one ESTABLISHED server-side + client side, 8 TIME_WAIT pairs, no accumulation; 0 close/disconnect lines in server log. Final scan: 125 accepted / 125 open (later syncs each opened one), still one live socket observed. Log gap: WS lines have no request_id and no close event (can't audit closures from server log). |
| 34 | Fake backend in real mode? Any fake data/stream used? | P | — | Partial | Paired mode: 12 RoutingEventStream: Switched active EventStream -> real; 0 FakeAgentApi/fake-event evidence; diagnostics Push provider ntfy, EventStream CONNECTED real seq. FakeEventStream: Stream stopped appears **149** times (debug noise; stop() logs unconditionally), no fake data used. B09/noise. |
| 35 | Idle >5 s, >1 min: approve, deny, new task, cancel first try | P | Yes | Yes | 96-approval-idle-pending.png→97-approved-after-idle.png (approve after 2m52s idle: 200, request_id a1f6e44c, turn_ended 240.39 s, notes.md written (once)); deny after ~2.5 min idle (T12b3, 200, db1f0ece, turn_ended 1829.328 s); cancel T12hang after >5 s (confirmation → turn_ended stopped cancelled 291.734 s, task_cancelled bf197882, 98–99); new T12t35 after >5 s idle → task_created 11:06:02, done (100-new-task-after-idle.png). |
| 36 | Coordinator chat: normal reply, tool use, invalid-key error; no key in log | P | Yes | Yes | 61-chat-hello.png ("Hello" → "Hello. How can I help you today?"); 62-chat-tool-wait.png, 63-chat-tool-reply.png (coordinator_tool ok=true list_tasks; reply lists Needs review/Blocked); 64-chat-invalid-key.png (red reply "Sorry, I could not reach the coordinator model (AuthenticationError). Check coordinator_model and its API key in the server environment."); server coordinator_failed with traceback, 4 AuthenticationError occurrences, no key; GEMINI_API_KEY=invalid used only for that server start; no key logged. Chat usage kept minimal. |
| 37 | In-app Assistant / AI provider: no-key message, Ahmad types key, reply/tools/wrong key/no network | NT | — | — | **Blocked:** requires Ahmad to type the Gemini key into in-app AI Provider settings; tester must not enter/read keys. No AI Provider key configured; none of the assistant sub-cases were run (including first-run no-key explanation). |
| 38 | Morning brief: brief --now in chat + notification; catch-up once | P | Yes | Yes | 102-brief-in-chat.png (Chat "Morning list / Dec 21, 2026 / Good morning. Monday 21 December."); 103-brief-notification.png (shade after background Home: "Morning brief", brief body, 5 "Waiting on you" tasks); server brief_posted seq 470/472, app Push received: seq=472 kind=brief.posted, push_fetch_worker_start/outcome, Applied 1 event(s): seq 472..472, push_catch_up_outcome … posted=callback result=ok; startup catch-up earlier posted once at 07:50:34 (brief_catch_up posted) and later skips (brief_catch_up skipped already_posted, 11:10:06) = no duplicate. Caveat: auto-catch-up with **no** brief after RAFIQ_BRIEF_TIME was not isolated cleanly (a manual brief existed on later restarts; the initial posted run came from startup catch-up). |
| 39 | Costs after cost prompts: /v1/costs and app cost view ($0.25/turn) | P | Yes | Yes | 93-costs-refreshed.png ($0.75 last 7 days, Mon 21 $0.75 after restart); later 92-settings-bottom.png, 115-large-font.png (Mon 21 $1.00); DB costs $0.50 from 2×cost + $0.25 turns; app log GET /v1/costs -> 200; bug B02 (stale $0.00 until process restart). |
| 40 | Every Settings row: does something, persists after restart, reads correctly (language, theme, confirm-before-approve, notifications, server info) | Pa | Yes | Yes | Walked 03, 65–70, 81-settings-top.png, 82, 92, 107–112, 114, 116, 118. Verified: language (Arabic persisted, switched back English), theme (Night Desk applied, persisted across reinstall, switched back to Day Desk in 118-day-desk-restored.png), notifications (ntfy (UnifiedPush) Active; persisted), Costs, devices/server info, AI Provider row, Project row, Appearance, Diagnostics/Developer, About. **Not re-exercised:** confirm-before-approve toggle; Project row not opened. B07/B08 noted. |
| 41 | Diagnostics / developer tools: app log tail ISO times, sharing, no tokens | P | Yes | Yes | 110-diagnostics.png, 111-diagnostics-logtail.png, 84-diagnostics-push.png; log tail lines ISO 2026-12-21T…Z; "Copy report" → toast "Diagnostics report copied" (clipboard content not inspected; system share sheet not seen); Push mode ntfy, EventStream CONNECTED lastSeq 471/472, Server mode Real; 0 token patterns in logs. |
| 42 | About screen; Fake scenarios debug-only, must not mix fake data into paired app | Pa | Yes | Yes | 112-about.png (About Rafiq open, readable). Fake scenarios is reachable only from the Developer section (debug build) via RafiqApp.kt:606–619; FakeScenariosViewModel.runScenario returns early unless useFakeServer (FakeScenariosViewModel.kt:17–72); Developer section compiled only if BuildConfig.DEBUG (SettingsScreen.kt:509–575). Not opened/toggled in paired mode, so runtime gating not directly demonstrated. |
| 43 | Rotation, dark mode, Arabic RTL, large font: nothing cut off/overlapping | P | — | — | Dark: 113-dark-theme.png (Night Desk); rotation: 114-landscape.png (1280×720, nav rail layout, Settings readable) after cmd window user-rotation lock 1; large font 1.3: 115-large-font.png; Arabic RTL: 94-arabic-rtl-tasks.png (RTL Tasks list) and Arabic channel names 95-system-notif-settings-arabic.png; Day Desk restored 118-day-desk-restored.png. No cut-off/overlap observed in these captured screens (sheet/card content can scroll normally). |
| 44 | Process death: am kill → reopen restores state/stream; CrashFallback | Pa | Yes | Yes | 106-process-death-restored.png; Home then am kill app.rafiq (pid gone); relaunch new pid 19924 → Starting foreground sync from lastSeq=471, GET /v1/events -> 200, Subscribed…471, WebSocket connected since=471, prior screen/state restored. **CrashFallback not tested:** no debug crash trigger exists; RafiqCrashHandler only handles uncaught exceptions. |
| 45 | Telegram (dropped) | NT | — | — | Skipped per instruction; not tested. |
| 46 | rafiq doctor scratch data: every check explained; Python 3.12 OK | P | — | Yes | Output: 12 OK, 1 WARN, 2 FIX; exit 1. Python 3.12.9 OK; server/repo/push key/migrations (0004)/DB/auth checks OK; 1 WARN = Telegram optional not set up; 2 FIX are expected test-env items: agent fake_missing command intentionally absent, Tailscale not installed. Every check has an explanation. |
| 47 | worktree prune dry run if available: only finished task worktrees | P | — | Yes | No dry-run flag; worktree prune alone says "Nothing to do: pass --done…"; worktree prune --done listed **19 finished-task worktrees** (e.g. T12push3, T12push2, T12b1, T12b2) and asked "Remove these 19 worktrees? [y/N]"; answered N → "Nothing removed." Only finished (done/cancelled/expired) worktrees listed. |
| 48 | Log review: task stories by task_id, request_ids, 4xx/5xx, app workers/actions, duplicate nit | **F** | — | **No** | See "Log review (check 48)" below. Main failures: 125 WS open lines with no request_id + 0 close lines; 27 404s without api_error; T12-restart missing turn_ended and restart-closed approval has no log event; approval_decided duplicated (34 lines/17 decisions). Positives: all 320 HTTP requests have request_id+method+path; 0 5xx/unhandled_error; app logs push worker and notification-action start/outcome; agent_start_failed and coordinator_failed carry tracebacks. |
| 49 | Secret scan (counts only): server.log, agents, app log | P | — | Yes | **0** for all patterns in all three logs; see "Secret scan (check 49)" below. |

## Bug list

### T12-B01 — Queued tasks render as Working with a running timer
- **Severity:** major — **Area:** app
- **Steps:** occupy task slots (e.g. RAFIQ_MAX_PARALLEL_TASKS=1 or pending approvals); create more tasks; open Tasks list/detail and observe a queued task.
- **Expected:** queued task clearly shows "Queued" and no running elapsed timer.
- **Actual:** queued rows/cards show the Working state and a growing elapsed timer; the server summary Queued is not shown. Screenshots 44-queue-list.png, 45-queue-detail.png, 46-queue-after-cancel.png.
- **Log lines:** server logs turn_started at schedule time even when queued, so queue waiting is not distinguishable in server log; task DB summary is Queued.
- **Suspected cause:** android/.../ui/components/TaskRowCard.kt ignores summary="Queued"; MilestoneRow computes a queued note but never renders it. (Suspect from code read; no fix made.)

### T12-B02 — Settings Costs card stays stale ($0.00) until process restart
- **Severity:** major — **Area:** app
- **Steps:** complete two cost turns ($0.50 in DB); open Settings → Costs while app process is still the old one; compare with GET /v1/costs.
- **Expected:** cost view reflects recorded costs when opened/refreshed.
- **Actual:** card showed $0.00 across days while DB already had $0.50; after app process restart/relaunch it showed $0.75 (incl. later turn) and later $1.00 (93-costs-refreshed.png, 92-settings-bottom.png, 115-large-font.png).
- **Log lines:** app log GET /v1/costs -> 200 around process start; no new GET /v1/costs when re-entering Settings (until restart).
- **Suspected cause:** SettingsViewModel.init calls refreshCosts() once; no refresh on re-entry or cost events (SettingsViewModel.kt).

### T12-B03 — Background notifications silently never posted on default Push=None
- **Severity:** blocker — **Area:** app
- **Steps:** fresh state/default Push=None with POST_NOTIFICATIONS not granted; background the app and let a fake_slow approval arrive (check 24). Then repeat after pm grant app.rafiq android.permission.POST_NOTIFICATIONS.
- **Expected:** app requests notification permission (or clearly tells the user why notifications cannot be shown), and logs a failure if posting is denied.
- **Actual:** before manual grant: no notification in shade, no app error/log (70-shade-perm-denied.png); after manual grant: working notification (72, 73). SettingsScreen only runs the permission launcher when ntfy is selected (SettingsScreen.kt:89–110); RafiqNotifier.notify() catches SecurityException silently.
- **Log lines:** no notify success/failure line; notify_skip_foreground only for foreground skips. Dumpsys before grant showed permission denied.
- **Suspected cause:** SettingsScreen.kt:89–110 (permission request only in push-provider flow), RafiqNotifier.kt notify() catch, AndroidManifest.xml permission declaration only.

### T12-B04 — Task reaching done produces no background notification (checklist 28 mismatch)
- **Severity:** major — **Area:** both (design vs checklist)
- **Steps:** background the app; run T12-tdone (fake, prompt cost) to completion; inspect shade and logs.
- **Expected (checklist 28):** background task updates for done and blocked each produce a task notification.
- **Actual:** done produces no notification (75-notif-task-needsyou.png empty shade for T12-tdone). Server ALERT_STATES = {"needs_you","blocked","failed"} excludes done; app NOTIFY_TASK_STATES mirrors; server/tests/test_notify.py:112–123 asserts done is not notified — so this looks intentional on the server/app, and the checklist expectation differs. Needs product decision, not a silent code change.
- **Log lines:** seq 318–321 applied in background; turn_ended for T12-tdone; no notification/notify log.
- **Suspected files:** server/rafiq/notify/base.py:12,16–29; server/tests/test_notify.py:112–123; android/.../RafiqNotifier.kt (NOTIFY_TASK_STATES).

### T12-B05 — One blocked agent failure posts two notifications
- **Severity:** minor — **Area:** both (app notifier + server notices)
- **Steps:** background app; run T12-tfail (fake_fail agent); it blocks with "Agent failed to start".
- **Expected:** at most one notification for this event/incident (checklist 28).
- **Actual:** two notification cards: seq 324 title "Task blocked" (subText fake_fail) and seq 325 title "Rafiq" (text "T12-tfail: Agent failed to start…"); 76-notif-task-blocked.png.
- **Log lines:** server events seq 324 task.updated state blocked and seq 325 server.notice error; app posts both.
- **Suspected cause:** RafiqNotifier.kt posts SERVER_NOTICE unconditionally (around lines 200–205) in addition to the task-blocked notification.

### T12-B06 — Network loss not detected: no Offline state, half-open stream
- **Severity:** major — **Area:** app
- **Steps:** app foreground on Tasks; disable Wi-Fi and mobile data (svc wifi disable, svc data disable) and remove adb reverse tcp:8787; keep off for 60 s; post rafiq brief --now during the gap; restore.
- **Expected:** clear Offline state in the UI during the outage, reconnect and catch up cleanly on restore.
- **Actual:** no Offline indicator in UI (104-network-off.png shows normal Tasks list), no WS failure/offline log during 60 s; event seq 471 (posted 11:12:07) not fetched until 11:13:05 after restore, via Push received seq=471 (ntfy) → GET /v1/events -> 200 → Applied 1 event(s): seq 471..471. No gaps/dups (470→471). The existing WebSocket stayed half-open (loopback through adb reverse), so the loss went unnoticed. 105-network-restored.png.
- **Log lines:** during gap: none for WS/offline; after restore: 11:13:05 PushFetchWorker/PushCatchUp/SyncRepository Applied 1 event(s): seq 471..471.
- **Suspected cause:** OkHttpEventStream.kt / StreamLifecycleCoordinator.kt have no heartbeat/read-timeout or connectivity callback; UI offline state is not driven by connectivity; server WS has no ping/timeout visible. **Caveat:** emulator + adb reverse loopback; radio-off may not tear an established local socket. Re-test on a real network/device before fixing; checklist 32 still fails in this setup.

### T12-B07 — "Forget server" clears only the phone; stale active device records remain and are not explained
- **Severity:** minor — **Area:** both
- **Steps:** Settings → Forget server (08-forget-dialog.png); confirm; later re-pair and open Settings devices; compare devices table and server log.
- **Expected:** server side cleaned up or clearly explained (checklist 5); device list shouldn't show unexplained active emulator devices.
- **Actual:** dialog says it clears cached tasks/approvals/chat and the pairing token **from this phone**; server log has no event; DB still has unrevoked old emulator devices dev_01MABSBD69WVR3TFHNKVRW2JJF (created 07:51:40Z) and dev_01MABSXQZ7ZXA7ZGGG75KEHXMH (08:01:41Z), only dev_01MABSQ06CHCJXRR82NT9EHP47 was revoked (07:59:20Z); 118-day-desk-restored.png shows a stale device row with Revoke alongside "This phone". Old tokens remain valid until manual rafiq devices revoke.
- **Log lines:** no device_unpaired/forget event in server.log; no app log line for forget.
- **Suspected cause:** app forget only clears local storage; no server-side unpair/revoke call; dialog copy doesn't mention server cleanup; server has no device self-unpair route/log event (SettingsScreen forget dialog, server device endpoints).

### T12-B08 — Notification channel names don't update on live language switch
- **Severity:** minor — **Area:** app
- **Steps:** switch app language English → العربية while process stays alive (or vice versa); open system notification settings; then force-stop/relaunch and check again.
- **Expected:** channel names follow the selected language (or the app explains a restart is needed).
- **Actual:** channel labels in system settings stayed in the old language until process restart; after force-stop/relaunch Arabic names appeared (95-system-notif-settings.png, 95-system-notif-settings-arabic.png).
- **Log lines:** no channel-creation log; ensureChannels() runs only from Application.onCreate.
- **Suspected cause:** RafiqNotifier.ensureChannels() called only in Application.onCreate; language change in Settings doesn't recreate channels.

### T12-B09 — 149 FakeEventStream: Stream stopped lines in real mode (log noise)
- **Severity:** minor — **Area:** app
- **Steps:** normal paired use; inspect app log.
- **Expected:** no fake-stream lifecycle noise in real mode (or debug-gated noise only).
- **Actual:** 149 lines I/FakeEventStream: Stream stopped alongside 12 RoutingEventStream: Switched active EventStream -> real; no fake data or fake API calls were observed (check 34 PASS on substance). Noise makes logs harder to follow and mimics the known "FakeEventStream in real mode" suspect.
- **Suspected cause:** AppContainer.kt:60–123 always constructs fake stream in DEBUG; RoutingEventStream.kt calls fake.stop() when switching to real; FakeEventStream.kt:136–141 logs Stream stopped unconditionally even when never started.

## Log review (check 48) — FAIL

Final scan of server.log (945 lines, 934 JSON records), app log (1,950 lines), 42 agent logs.

**What is good**
- **HTTP requests:** 320/320 access records have request_id, method, path; distinct request_ids = 320.
- **5xx:** 0; unhandled_error 0.
- **Real 4xx errors:** 401 ×2 carry auth_failed with reason (revoked, missing_token); 409 /v1/pair carries pair_failed reason=conflict + api_error reason; 409 no-once approval decision carries api_error reason (request_id cb020799).
- **Task/approval stories:** 41/42 tasks have task_created + turn_started (+ turn_ended when terminal) keyed by task_id; agent_start_failed ×2 include full exception tracebacks; task_blocked reasons present; mode_drift_detected + mode_restore_failed present; approval_requested ×20, approval_decided ×17 decisions, approval_expired ×2 (timeout), DB expiry ×1 (server restart).
- **App:** push worker start/outcome logged (push_fetch_worker_start/_outcome, push_catch_up_start/_outcome), push wakes and fetched/applied counts; notification action receiver start/outcome logged (approval_action_receiver_start, approval_action_start, approval_action_outcome result_code=ok, receiver outcome handled); HttpAgentApi POST …/decision -> 200; notify_skip_foreground events=… approval_ids=…; coordinator_failed traceback with AuthenticationError; no key.
- **No sensitive data:** see check 49.

**Gaps / failures**
1. **WebSocket lines lack ids and close events:** 125 [accepted] lines and 125 connection open lines have **no request_id/method/path**; **0** close/closed/disconnect events. WS lifecycle cannot be audited from server.log; netstat had to be used for check 33.
2. **404s have no api_error:** 27 404s at scan (26 /artifacts and /file from the app + 1 /health from the tester's probe) — expected absent /artifacts route per contract, but violates "every 4xx has an api_error"; /file 404 also had none. (HTTP 400: 0 in whole log.)
3. **Duplicate approval_decided (known nit confirmed):** 34 lines for 17 decisions; each decision is logged twice, once with by=dev_… and once with decided_by=dev_… (DB has 17 device decisions). Needs dedup/key alignment.
4. **Restart closure not logged:** approval apr_01MAC076ZS2PQ1SWQCX20H71GV (T12-restart) is state=expired, decided_by=server, decided 09:51:51Z; **no server log event** records the server-side closure. T12-restart is also the 1/42 task missing turn_ended. Story ends at turn_started/approval.
5. **Notification posting isn't logged:** for background notifications there is no app RafiqNotifier: notify posted id=… channel=… line (nor a failure line); evidence is only push_catch_up_outcome … posted=callback and dumpsys. Foreground suppression is logged; silent SecurityException denial isn't (B03). Server doesn't log push send either (only push_registered).
6. **Client-side pair errors have no server line by design:** garbled link (Link not valid) and unreachable URL (Server not reachable) are handled before any request; only reused link reaches the server (pair_failed+api_error). Expired-link pair_failed unverified.
7. **FakeEventStream noise:** 149 Stream stopped lines for a stream that never runs in real mode (B09).
8. **turn_ended.seconds includes queue wait:** e.g. T12b3 1829.328 s, T12appr 240.39 s; makes duration misleading when a turn waits for a slot or approval. (May be intentional "turn wall time"; noted.)

## Secret scan (check 49) — counts only, PASS

Scanned server.log (945 lines), all 42 agent logs (111 lines), and app log (1,950 lines). Counts of
matches (case-insensitive where applicable), **0 for every pattern in every source**:

| Pattern | server.log | agents/*.log | app log |
|---|---|---|---|
| rfq_ token prefix | 0 | 0 | 0 |
| Bearer … | 0 | 0 | 0 |
| sk-… | 0 | 0 | 0 |
| pairing link prefix rafiq://pair | 0 | 0 | 0 |
| AIza… (extra) | 0 | 0 | 0 |
| GEMINI_API_KEY (extra) | 0 | 0 | 0 |
| PEM private key header (extra) | 0 | 0 | 0 |
| Authorization: … header (extra) | 0 | 0 | 0 |

Prompt text check: "edit notes", "hello" and "T12-prompt" appear 0 times in server.log. Device IDs,
task IDs, approval IDs and request IDs are in logs as expected. No pairing codes, tokens, API keys
or VAPID material appear in this report or in committed screenshots (the pairing screenshot 06
uses a dummy link with c=DUMMY).

## Not tested / limitations

- **Check 25 / 26 (lock screen):** no secure lock is configured on the emulator
  (locksettings get-disabled = true); device security was not changed. Lock-screen
  Approve/Deny and "Confirm before approve" lock-screen behavior were not tested.
- **Check 37 (In-app Assistant / AI provider):** requires Ahmad to type his Gemini API key into
  the app's AI Provider settings; tester must not enter/read keys. Blocked; no assistant call or
  wrong-key/no-network test was run. The "no key explains what is missing" state was not verified.
- **Check 45 (Telegram):** skipped per instruction (feature dropped for now).
- **Partial sub-cases:** expired pairing link (#2, 10-minute wait not done); fake_missing agent
  path (#12; only unavailable row in agent list); unknown agent/repo invalid 400 validation and
  inline empty-field message (#17; only disabled Start button observed); Approve-after-expiry 410
  (#22; button removed on expired card; no 410 in access log); CrashFallbackActivity (#44; no debug
  crash trigger exists, only uncaught exception handler); Fake scenarios runtime toggle (#42; code
  gating only, not opened in paired mode); confirm-before-approve toggle and Project row (#40);
  brief auto-catch-up with no existing brief after RAFIQ_BRIEF_TIME not cleanly isolated (#38 —
  initial startup catch-up posted once at 07:50:34, later restarts skipped; manual --now briefs
  were also posted).
- **Environment caveats:** emulator + adb reverse loopback for offline tests (#32 half-open local
  socket; radio-off may not tear it — real-network retest advised); ntfy uses public ntfy.sh;
  first rotation attempt with settings put system user_rotation 1 did not rotate — rotation worked
  only after cmd window user-rotation lock 1 and 114-landscape.png was recaptured; app log is a
  bounded ring buffer (old lines roll off; counts are at scan time); server.log rotated/restarted
  multiple times during the session (normal server left running at end).
- **Screenshot housekeeping:** debug/tmp captures removed; 94-settings-arabic.png renamed to
  94-arabic-rtl-tasks.png (it shows the Arabic RTL Tasks screen); 116-restored-day.png was actually
  Night Desk selected, renamed 116-night-desk-before-restore.png; Day Desk restore is evidenced by
  118-day-desk-restored.png; 47-pull-refresh.png was recaptured and verified distinct;
  103-brief-notification.png was recaptured while the brief notification was visible;
  114-landscape.png was recaptured in landscape (1280×720) after rotation.
