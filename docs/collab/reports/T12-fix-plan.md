# T12 fix plan — council-reviewed plan for every T12 issue

- **Date:** 2026-12-21 (Asia/Baghdad)
- **Author:** dsh (T12 tester), for Claude Code review and Ahmad
- **Status:** PLAN ONLY. No app, server, contract, config, or scratch changes were made for this plan.
- **Source report (already saved):** `docs/collab/reports/T12-emulator.md` — committed `f3c7d82` on `dsh/t12-emulator`, pushed to `origin`. Report + 122 screenshots are in that commit; this plan does not modify it.
- **Scope:** T12-B01 … T12-B09, check 48 logging gaps, and the PARTIAL / NOT TESTED checklist items that need a fix or a verification run.
- **Explicit non-goals now:** implementing the fixes; starting T13; merging to main; Telegram check 45 without Ahmad's bot config.

## Goal and hard constraints

Goal: every FAIL in T12 (checks 16, 28, 32, 48) becomes PASS on `emulator-5554`, every T12 bug B01–B09 is closed with a regression test, every PARTIAL gap is either closed by a fix or re-run with evidence, and T13 can start from a stable T12 base.

- Frozen: `server/rafiq/contracts/`, `contracts/fixtures/`, `docs/blueprint/contracts.md`. No new event kind, task state, push payload field, or endpoint. Reuse `task.updated` + `summary="Queued"` and the existing `DELETE /v1/devices/{device_id}`.
- Never read/print `.env`, keys, tokens, pairing codes, or VAPID private keys. New logs must stay secret-free (no tokens, endpoints, keys, pairing codes, or message bodies).
- Test device only: `emulator-5554`. Never the physical phone `687d89e3`.
- Every change comes with tests; server gate `uv run pytest -q` + `uv run ruff check .` (use the main repo venv until the fix worktree has one); Android gate `gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease --no-daemon` with JDK 21 and `ROBOLECTRIC_DEPS_DIR=D:\robolectric-deps`.
- Per AGENTS.md, each fix task runs in its own worktree/branch, is reviewed by Claude, then merged. This plan groups work into disjoint file scopes so tasks can run in parallel; T13 does not start until the T12 re-test is accepted.

---

## Qiyas Council — Mode C (merged: qiyas + adversarial council)

### Seated roles

| Role | Type | Qiyas duty / main tool | Mandate |
|---|---|---|---|
| **Expert** | Core | Takhrij al-Manat + Second-order effect | Why precedents really worked; global invariants; 6–24 month effects |
| **Engineer** | Core | Al-Far' | Build the fix; every proposal needs a precedent and a cause |
| **Devil's Advocate** | Core | Al-Qawadih | Attack every cause; find the fatal flaw in the first draft |
| **Naive User** | Core | Tahqiq al-Manat | Check the cause in the real, impatient user; worst-case reading |
| **Ops & Release Lead** | Dynamic | Second-order effect / Reality check | Harness validity (emulator + adb reverse), deploy order, T13 overlap, verification cost |
| **Security & Privacy Auditor** | Dynamic | Counter-case / Invalid premise | Revocation, leftover credentials, notification privacy, secret-free logs |
| **Product & Contract Steward** | Dynamic | Material difference / Invalid premise | Frozen contracts, checklist authority, test edits, user-facing semantics |

**Role cards (dynamic roles)**

- **Ops & Release Lead** — Mandate: test environment validity and release sequencing. Signature question: *Will this fix be provable in the harness we actually have, and what happens in the field when it succeeds?* Qiyas tool: Second-order effect / Reality check. Red line: never call a check fixed from a unit test when the emulator evidence contradicts it.
- **Security & Privacy Auditor** — Mandate: auth/revocation, notification privacy, logs and secrets. Signature question: *What credential, action, or data stays alive or leaks after this change?* Qiyas tool: Counter-case / Invalid premise. Red line: no token left valid after a forgotten pairing, no silent skip, no secret in a log line.
- **Product & Contract Steward** — Mandate: frozen contracts, checklist authority, test edits, product semantics. Signature question: *Is this a product decision or a bug fix, and who approved changing the test?* Qiyas tool: Material difference / Invalid premise. Red line: no frozen-contract edit and no test rewritten merely to match an implementation without Claude/Ahmad sign-off.

Facts are grounded in the T12 report and the current `dsh/t12-emulator` source/tests (file:line below). External conventions cited (Android notification permission guidance, `ConnectivityManager` network callbacks, OkHttp WebSocket `pingInterval`) are well-known platform behavior, not invented numbers. No claim about a real-network 60 s blackhole is treated as proven until tested.

### Global invariants (Expert)

1. **Do not move the contract to fix a presenter or log bug.** Queued is already encoded by the server as `state=working` + `summary="Queued"`; the device record already has `DELETE /v1/devices/{id}`; notification behavior is not a schema field. Contract edits would force server/app lockstep and risk the frozen spec.
2. **Every fix is fail-first testable.** A regression test must fail on `f3c7d82` (or the Step Zero probe) and pass after. Emulator re-test is separate evidence, not a substitute for unit tests and not vice versa.
3. **Two product/test conflicts are decisions, not bugs to steamroll.** B04 (`done` notifies) and the existing 401 `auth_failed` logging convention need explicit Claude/Ahmad sign-off before tests or specs change.
4. **One user-facing alert per incident; foreground remains silent.** Task state dedupe happens at the notification boundary, not by deleting events the UI or other clients need.
5. **Offline must be real, but a local-only network is not offline.** Use network presence + socket failure, not public-internet validation; reconnect from last applied seq with no gap or duplicate.
6. **Every request/stream has request_id; every 4xx/5xx has a reason; every task/approval story has a closure; no secret is logged.** Existing 401 logs as `auth_failed` (already with a reason); all other 4xx get `api_error`.
7. **Ship app and server independently.** Old app + new server and new app + old server must not break; no dependency on simultaneous deploy.
8. **File-set isolation.** Disjoint write scopes per task; new string keys go into new resource files owned by one task, so nobody races on shared `strings.xml`.

### Qiyas cards (surviving branches)

| Branch | Al-Far' (proposal) | Al-Asl (real precedent) | Al-'Illa (cause) | Tanqih / conditions |
|---|---|---|---|---|
| B01 queued UI | Derive a presentation-only `isQueued` from `state==WORKING && summary=="Queued"`; badge/section, no timer/dot; server adds `turn_queued` | Existing `Task.needsYouKind()` in `TaskUiHelpers.kt:26–45` derives display semantics from task fields without changing the contract | Presentation state computed at the UI boundary prevents a frozen enum from hiding a real server state | Do not add `TaskState.QUEUED`; condition: server keeps summary exactly `Queued`. `TaskRowCard` and detail/tabs all use one helper |
| B02 costs | Refresh costs on Settings resume + explicit refresh icon + single-flight | Existing DevicesCard refresh icon and `refreshDevices()` (`SettingsSections.kt:124–143`, `SettingsViewModel.kt:165–190`); Android lifecycle-resume refresh | A cached ViewModel must re-fetch when its screen becomes visible; a visible control covers mid-session change | Do not add cost events or polling; coalesce duplicate in-flight calls (permission dialog resume) |
| B03 permission | Request POST_NOTIFICATIONS once after pairing; persistent Settings permission card with Allow / Open system settings; notifier preflight + logs | Existing `rememberLauncherForActivityResult(RequestPermission())` in `SettingsScreen.kt:93–110`; Android runtime-permission guidance: ask in context, provide a recovery path after denial | Permission prompts convert when tied to an obvious moment; a denied user needs a visible path back; a posting attempt must leave a trace | Not cold-start before pairing; not relying on the system dialog after permanent denial; log id/channel/kind, not content |
| B04 done alert | Add `done` to server `ALERT_STATES` and app `NOTIFY_TASK_STATES`, title string, tests | Existing attention whitelist `notify/base.py:12–29` already treats `task.updated` as the notification boundary for needs_you/blocked/failed; CI/agent tools notify on job completion | Same event boundary and state classification; completion is an outcome the background user cannot see in-app | No new event kind; foreground stays silent; explicitly gated on Claude/Ahmad sign-off because `test_notify.py:112–123` and app tests assert the opposite |
| B05 duplicate block | App-side dedupe of the `server.notice` that mirrors an already-notified blocked task; keep event and in-app notice | Existing app approval dedupe in `RafiqNotifier.notifyForEvents` (`RafiqNotifier.kt:121–153, 180–186`) keeps one alert per approval across batches | Dedupe keyed by incident identity at the notification layer removes the second card without losing the event or notice | Match task_id + notice text built by `_block` (`title: reason`), time-bounded cache; do not suppress unrelated notices |
| B06 offline | `NetworkMonitor` via default network callback; offline banner/pill; tear socket on loss, reconnect immediately on return; skip offline HTTP sync; existing ping for blackholes | Android `ConnectivityManager.registerDefaultNetworkCallback` guidance; OkHttp WebSocket `pingInterval` exists in `OkHttpEventStream.kt:53–56` to detect unanswered pings | A socket cannot report local radio loss when the path is loopback (adb reverse); external network state + forced teardown + seq replay is required | Use network presence/INTERNET capability, not VALIDATED (LAN server without internet must stay online); minSdk 29 allows direct default-network callback; real-network heartbeat tuning is Suspended-on-test |
| B07 forget | Call existing `DELETE /v1/devices/{own id}` before local wipe; on failure offer retry or explicit 'Forget on this phone anyway' with honest warning; update dialog copy; cancel notifications | Existing `AgentApi.revokeDevice` path (`SettingsViewModel.kt:192–233`, `HttpAgentApi.kt:253–263`) and `auth/routes.py:38–43`; standard logout/token-revocation practice | A local wipe without server revocation leaves a valid device credential and an active row; revoke first, then discard local state | No new endpoint; self-revoke is allowed by the existing route; handle 401/404 as already gone, network errors via explicit user choice |
| B08 channels | Re-run idempotent `ensureChannels` at Activity start with current locale context; log ensured locale | Existing `ensureChannels()` idempotent `createNotificationChannels` (`RafiqNotifier.kt:72–98`); Android channel API updates name/description on recreate | Channel labels are snapshotted from context resources at creation; locale change recreates the Activity but did not recreate channels | Do not force-stop; keep channel IDs/importance; update names only; condition: locale applied before `onStart` |
| B09 fake noise | Lazy fake backend/API/stream; track active stream in `RoutingEventStream`; idempotent silent `FakeEventStream.stop()` when idle | Existing lazy `okHttpEventStream`/`rafiqNotifier` in `AppContainer.kt:79–86, 114–121`; `FakeEventStream.kt:136–141` logs even when `streamJob==null` | Eager construction plus unconditional stop calls create 149 false lifecycle lines in real mode | Keep fake tooling (debug scenarios); do not remove debug mode; fix the lifecycle boundary only |
| Check 48 items 1–8 | Fix logging at existing choke points (middleware, handlers, stream finally, recovery, notifier) instead of ad-hoc lines | Existing `RequestContextMiddleware`, `install_error_handlers`, and logging tests (`logging_setup.py:161–194`, `errors.py:67–103`, `test_logging.py`); existing `test_logging_sweep.py` | Coverage gaps are at layer boundaries where unhandled branches bypass the one logging site | Keep 401 as `auth_failed` (current test asserts no double log); no values/endpoints; test each branch |

### Deliberation transcript

**Round 1 — first draft**

**Engineer:** Draft 1: (1) add `TaskState.QUEUED` and a queued section; (2) refresh costs on resume; (3) ask notification permission at app launch and log; (4) make `done` notify and update tests; (5) remove the server `server.notice` on block so only one event exists; (6) add a WS heartbeat watchdog; (7) add a server `/v1/devices/self/unpair` endpoint and block forget when offline; (8) call `ensureChannels` after language switch; (9) remove fake stream construction in debug; (10) extend logging plus `turn_ended` seconds. Run all five tasks in parallel in one wave.

**Expert:** Invariant 1 kills (1) and (7) before they cost a review cycle: `QUEUED` is already in the frozen `TaskState`; adding a state forces contracts and both clients. The contract has no self-unpair route, but `DELETE /v1/devices/{device_id}` exists. Draft 1's biggest risk is not any single fix; it is treating a product conflict (4) and a loopback-masked field test (6) as ordinary coding.

**Devil's Advocate:** Fatal flaws in Draft 1:

- **(B05, Counter-case + Invalid premise):** Removing the server `server.notice` destroys the in-app notice and contradicts `test_agents.py` assertions that a block emits it; it also does not stop the event log from carrying two events. The cause is not 'two events exist'; it is 'two notifications are posted for one incident'. Removing the notice is the wrong end of the pipe.
- **(B06, Non-causation):** The report's suspicion 'no heartbeat/read-timeout' is not the whole cause. `OkHttpEventStream` already sets `pingInterval(25s)` (`OkHttpEventStream.kt:53–56`). The T12 emulator stayed CONNECTED because adb reverse kept the loopback path alive through the radio-off window. A heartbeat watchdog alone would still get local pongs in that harness. The missing cause is connectivity state + intentional teardown + replay.
- **(B04, Invalid premise):** The checklist and the existing code/tests disagree. Rewriting `test_notify.py` because the checklist says so is not a bug fix; it is a product decision. Without explicit sign-off, that branch is unauthorized.
- **(B07, Invalid premise):** The report says there is no self-unpair route, but the route takes any current device token and `revoke()` has no self check (`auth/routes.py:38–43`, `db/repos.py` `DeviceRepo.revoke`). Draft's new endpoint is unnecessary contract surface.

**Naive User:** Fatal flaws in Draft 1:

- **B07:** 'I am on a plane and want to wipe a lost phone. You are going to refuse because the server is unreachable? Then I am stuck with the data on the phone.' Blocking offline forget fails the user's actual goal. Also, if you forget and my lock screen still has old approval buttons, why are they still there?
- **B03:** 'The very first time I open the app, before I have paired anything, a notification permission popup? I deny it. Then two months later I wonder why Rafiq never tells me anything. Nothing in the app tells me it is muted.' Cold-start prompting is how you get permanently denied.
- **B01:** 'If the row is still under the Working heading with a Working stripe, I still think it is running. Put Queued on the row and do not run a timer. Also, if I tap Cancel while it is queued, I do not want a fake duration.'
- **B02:** 'Opening Settings must show the new cost without killing the app; a tiny refresh icon is fine, but do not make me wait for the app to restart.'
- **B04:** 'If the app is open in front of me, do not buzz me. I already see it. Background is the only place I need the done alert.'

**Engineer:** I revise five branches immediately:

- **I revise B01:** no new enum/state. Presentation helper derives `Queued` from `state=WORKING` + exact server `summary="Queued"`, covering list rows, child rows, detail header, and sub-agent rows; queued tasks move to a Queued section, show no elapsed timer/breathing dot, and keep Cancel. Server adds `turn_queued`; `turn_started` and execution `seconds` begin only after the slot is acquired; a queued turn cancelled before start gets `turn_queued` + `turn_ended(stop_reason=cancelled, seconds=0.0)`.
- **I revise B05:** keep `server.notice`; dedupe at the app notifier, keyed by task_id and matching exact `title: reason` text, recording only after a blocked task notification is posted. Mirror existing approval dedupe; log `notify_skip_duplicate_task_notice`. Non-matching notices still post.
- **I revise B04:** branch is gated. Recommend `done` notify because the background user cannot see a finished task otherwise; update server/app tests and docs only after Claude/Ahmad approve. If rejected, amend checklist 28 instead and drop the code branch.
- **I revise B07:** reuse `DELETE /v1/devices/{device_id}` with our own id. Order: server revoke, then cancel notifications, then local push cleanup, cache clear, session clear, AI store clear. If network unreachable or 5xx, keep the dialog open with an explicit choice: Retry, Cancel, or 'Forget on this phone anyway' with the warning that the phone may still appear on the server and its token may remain valid until revoked. 401/404 = already gone, proceed. Update dialog copy to say exactly what is removed where; log app outcome; server already logs `device_revoked` with request_id.
- **I revise B06:** build `NetworkMonitor` and combine it with the existing ping. Offline banner + top-bar pill; on network loss cancel the socket and show DISCONNECTED/offline, wait for network, then reconnect immediately from `lastAppliedSeqProvider()`. Skip `eventsSince` HTTP refresh while offline so foreground entry does not burn 10 s connect + retries before starting the stream. Keep `NET_CAPABILITY_INTERNET`/network presence, not validated public internet, so a local LAN server stays online. A server-ping watchdog is Suspended-on-test pending real-network evidence.

**Round 2 — revised plan under stress**

**Ops & Release Lead:** Two release traps remain. (a) B06: if we show the offline banner on the pairing screen or while `UNAUTHORIZED`, it hides the real action; banner only when paired and not unauthorized. (b) `turn_ended.seconds` changes log semantics; normal `done` tasks must still show a float `seconds`, and queued-wait tests must be deterministic (inject a clock/monotonic sequence; do not sleep 2 s in CI). Also B10/T13 overlap: the 30 s background stop in `StreamLifecycleCoordinator` is unchanged; `NetworkMonitor` must be reusable by T13, but T13 is not started here. Finally, a unit test cannot prove B06 on emulator: re-test must remove adb reverse, disable Wi-Fi + data, assert Offline banner + app log `network_lost`, publish seq 471, restore, assert `stream_opened` reconnect from last seq and no gap/dup. Real-network blackhole remains a separate validation; do not overclaim from emulator alone.

**Security & Privacy Auditor:**

- B07: `DELETE` is self-authenticated, so a revoke request uses the same token it invalidates; do not issue any further authenticated call after a successful revoke. Local cleanup must still clear everything if the server revoke succeeds. On 401, the token is already invalid, so treat remote as already gone and log it; do not loop. On network failure, the user must know the remote row/credential may remain until the server is reachable. Also cancel posted notifications on forget so old approval actions do not linger; the action handler already fails closed when unpaired, but stale cards are still misleading.
- Logging: `stream_opened`/`stream_closed` must never log tokens, query strings, or Authorization values; request_id, device_id, since, last_seq, close_code, and a fixed reason enum are enough. `notify_sent` logs host (already used by `notify_failed`) but never endpoint path/query/keys. 404/422 `api_error` must not echo arbitrary request bodies; keep the existing message construction. `push_registered`/`notify_sent` no p256dh/auth. Test secret sweeps after new lines.
- B03: task titles already appear in notifications and lock screen; do not add message bodies/prompts to logs. No new dangerous permission: `ACCESS_NETWORK_STATE` is normal and does not reveal location. `POST_NOTIFICATIONS` stays the only runtime permission (plus existing CAMERA).
- B05: dedupe must not hide a legitimate `server.notice` that lacks a task_id or has different text; exact match + short TTL (injectable clock) and bounded cache.

**Product & Contract Steward:**

- B04: decision needed before merge, not after. Offer Claude/Ahmad the two explicit options: (A) approve done notifications, update tests/checklist evidence and EN/AR copy; (B) keep product behavior and amend checklist 28 (still document why T12's check changed). Do not sneak a test change into a logging PR. T12 report says this is a product decision; this plan agrees.
- B05: the in-app snackbar still consumes `server.notice`; only the duplicate system notification is suppressed. That preserves user-visible explanation in-app.
- B07: dialog copy must be honest in both outcomes: online = 'removes this phone from the server's device list and clears local data'; offline warning = 'this phone may still be listed and paired on the server until revoked'. No claiming server cleanup when it failed.
- B08: channel names are product-visible; verify both English and Arabic after a live switch and after cold start. Do not touch `docs/blueprint/contracts.md`; if any non-contract doc states notification behavior, update it in the same task as B04 sign-off.
- B01: Arabic copy must read naturally, not a literal English token. Use `قيد الانتظار` and a waiting hint; test RTL.

**Naive User:**

- 'Do not give me a banner, a pill, and a toast for offline. One obvious banner plus the existing pill is enough; keep the back-online toast I already have.' Accepted: offline banner + accent-strip pill; no extra offline toast.
- 'When notifications are off, Settings should tell me in one sentence and give me one button. If Android will not show the prompt again, give me the system settings button.' Accepted: permission card has one primary action (Allow or Open settings) + status; auto-prompt only once after pairing.
- 'Forget server should show a spinner while revoking; do not let me double-tap.' Accepted: disable both buttons while work is in flight; existing `isForgetting` guard + new failure state.
- 'Costs refresh icon must not spin forever after an error, and retry must work.' Accepted: single-flight state clears on error; Retry button and icon share `refreshCosts()`.

**Devil's Advocate (second pass):**

- **(B03, Invalid premise):** On Android 13+, after a denial the second launch of the launcher can return denied immediately without showing a dialog. The plan must not promise 'Allow notifications' always opens a prompt; the Settings card must switch to 'Open notification settings' when the launcher cannot show a rationale or after a denial. Covered below; without that, the fix repeats the silent failure in a new place.
- **(B02, Material difference):** Refresh on resume alone misses a cost change that lands while Settings stays open in the foreground. That is rare; the explicit refresh button covers it. Do not add a polling loop or new cost event. Single-flight required, because returning from the permission dialog also triggers resume.
- **(B06, Second-order effect):** Forcing disconnect on transient network handover (Wi-Fi to mobile) could flap the banner and reconnect. Recompute network availability from active networks; allow the existing backoff and only force teardown when no network remains. On local LAN without internet, INTERNET capability is normally present; test against scratch host on emulator not possible without LAN, so document as condition and keep the check based on real-network test.
- **(B08, Non-causation?):** `ensureChannels` runs in `Application.onCreate` already; the suspected cause is that Application context resources do not reflect the per-app locale after a live switch. Calling it with the recreated Activity context (new locale) is the causal difference; also call on every `onStart` so returning from system settings refreshes if needed. Test both en→ar and ar→en without process death.
- **(B09, Counter-case):** Lazy fake construction could break Diagnostics/FakeScenarios if they assume `fakeBackend` exists. `AppContainer.fakeBackend` remains a lazy property (not removed); tests/grep confirm consumers still work. Fake event stream noise in real mode must be exactly zero in log scan.

**Engineer:** I revise the remaining details:

- **B03:** `NotificationPermissionController` exposes state (Granted / NotGrantedCanAsk / DeniedNeedsSettings based on permission + `areNotificationsEnabled` + `shouldShowRequestPermissionRationale` + the once flag). After pairing, `NotificationPermissionEffect` requests once if not granted and not asked. Settings card calls the controller: Allow when it can ask, Open system settings when it cannot; always re-reads on ON_RESUME. `RafiqNotifier` logs skip/posted regardless of caller.
- **B02:** `refreshCosts()` uses a single-flight guard; trigger points are screen ON_RESUME, explicit CostsCard refresh icon, and the existing session-change initial load. No cost polling, no contract event.
- **B06:** `NetworkMonitor` tracks currently available networks and exposes `isOnline`; on transition false: log `network_lost`, cancel active WebSocket, state DISCONNECTED; on true: log `network_available`, wake reconnect immediately with backoff reset. `SyncRepository` skips the pre-stream `eventsSince` HTTP pull while offline (`sync_skip_events_offline`), then starts the stream which waits for online; WS replay from last applied seq closes the gap. Banner shown only when paired, not unauthorized; back-online toast remains.
- **B08:** `MainActivity.onStart()` calls `container.rafiqNotifier.ensureChannels(this)` after locale application; `RafiqApplication.onCreate()` keeps its initial call; log `notification_channels_ensured locale=...` without secrets.
- **B09:** `AppContainer` builds fake backend/API/stream lazily; `RoutingEventStream` accepts provider lambdas, tracks the actually running stream, stops only that stream, and logs selection only on a real transition; `FakeEventStream.stop()` is a no-op when idle. Keep debug scenarios.
- **Logging:** extend `RequestContextMiddleware` to websocket scope; add explicit `stream_opened`/`stream_closed` logs with request_id/device_id/since/last_seq/close_code/reason; log 404/422 via existing handlers; move `approval_decided` to one line with `request_id` + `decided_by`; log recovery closures (`approval_expired` by server; synthetic `turn_ended` stop_reason=server_restarted with `seconds=None`; `task_blocked`), `turn_queued`/execution-only `seconds`, `notify_sent`; keep 401 as `auth_failed`.

**Round 3 — stop check**

**Devil's Advocate:** I still dislike two things but they are now decision/test items, not unaddressed fatal flaws: B04's product choice must be signed off, and B06's real-network blackhole is not proven by an emulator loopback test. Both are explicitly gated/suspended, not hidden. The new endpoint, server-notice deletion, cold-start prompt, contract enum, and cost polling are all dropped. No new fatal objection.

**Ops & Release Lead:** Remaining checks are measurable in the verification task. No T13 work before acceptance. Good to stop.

**Product & Contract Steward:** The plan leaves contracts untouched and marks the only test-changing product decision for sign-off. Stop condition met.

**Naive User:** The offline banner, honest forget dialog, quiet foreground, and Queued badge are things I would actually understand. Stop.

**Maestro:** Debate closed. Rulings follow.

---

## Maestro verdict

### 1. Verdict table

| Branch | Ruling | Asl + 'Illa + constraint imposed by objections |
|---|---|---|
| B01 queued presentation + queue logging | **Survived** | Asl: `needsYouKind` presentation helper + server's summary convention. 'Illa: derive status where the contract is silent; log queue wait at the server. Constraint: no `TaskState` change; one helper used in list, detail, sub-agents, counts; Arabic RTL verified. |
| B02 costs refresh | **Survived** | Asl: DevicesCard refresh + resume lifecycle. 'Illa: cached browser data must refresh when screen becomes visible. Constraint: single-flight; explicit refresh icon; no polling/new events. |
| B03 permission UX + notifier preflight/logs | **Survived** | Asl: existing launcher + Android in-context permission guidance. 'Illa: context + visible recovery + observable posting. Constraint: no cold-start prompt; permanent denial routes to system settings; no content in logs. |
| B04 done notification | **Survived (gated)** | Asl: existing `task.updated` whitelist boundary. 'Illa: background completion is invisible without a notification. Constraint: Claude/Ahmad must approve changing existing product tests; if rejected, amend checklist 28 instead. Foreground stays silent. |
| B05 duplicate block alert | **Survived** | Asl: existing approval dedupe. 'Illa: dedupe incident at notification boundary. Constraint: keep server.notice and in-app snackbar; exact match only; bounded cache/TTL; tests for non-matches. |
| B06 offline detection + reconnect | **Survived** | Asl: Android network callback + existing OkHttp ping. 'Illa: external network state + forced teardown + seq replay. Constraint: banner only when paired and not unauthorized; INTERNET/available network not VALIDATED; skip offline HTTP sync; emulator test plus real-network validation. |
| B06b app-level server-ping watchdog | **Suspended-on-test** | Only add if real-network blackhole test (no adb reverse, server unreachable without network callback) shows >60 s detection. Asl: existing server ping frames every 25 s (`api/stream.py`) currently ignored by app; 'Illa: detect unresponsive server path independent of local network state. |
| B07 forget server | **Survived** | Asl: existing revoke API + token revocation on logout. 'Illa: server credential must be revoked before local discard. Constraint: reuse existing `DELETE`; offline needs explicit 'Forget on this phone anyway' warning; 401/404 already gone; cancel notifications; copy honest. |
| B08 channel names on live switch | **Survived** | Asl: idempotent `ensureChannels`. 'Illa: re-create channels with recreated Activity context. Constraint: call on `onStart`; keep IDs/importance; verify both languages without force-stop. |
| B09 fake stream noise | **Survived** | Asl: existing lazy container properties. 'Illa: construct/stop only what runs. Constraint: keep fake debug tools; zero FakeEventStream lines in real-mode log. |
| Check 48 items 1–8 | **Survived** | Asl: existing middleware/handlers/recovery choke points. 'Illa: log at the boundary where branches were missing. Constraint: 401 remains auth_failed (no double); secret sweep must stay 0; request_id on every stream line. |
| Draft C1: one big-bang parallel wave | **Dropped** | Replaced by Step Zero gates + five disjoint file-set tasks + verification task; single shared-file owners and new string resource files. |
| Draft C2: new `TaskState.QUEUED` / `/v1/devices/self/unpair` | **Dropped** | Frozen contract; existing summary and existing DELETE route already carry the cause. |
| Draft C3: remove server.notice on block | **Dropped** | Breaks in-app notice and existing tests; dedupe belongs at notification layer. |
| Draft C4: cold-start permission prompt | **Dropped** | Context-free prompt gets denied and exhausts the system dialog; replaced by paired-time prompt + Settings card. |
| Draft C5: event-driven costs polling / new cost event | **Dropped** | No contract event; refresh on resume + button covers the documented bug; avoids chatter. |
| Draft C6: block offline forget | **Dropped** | Hostile to a user trying to wipe a phone; explicit warning path retained. |
| Draft C7: remove fake mode/tooling | **Dropped** | Debug scenarios are a product tool; lazy construction and active-stream tracking fix the noise. |

### 2. Step Zero — falsification test before implementation commits

Run these cheap probes first. They can kill or reshape the riskiest branches before five tasks are built:

1. **B04 decision gate (no code):** Ask Claude/Ahmad: approve done notifications and update existing tests/checklist evidence, or keep behavior and amend checklist 28? Record the answer. If B, drop B04's server/app changes immediately.
2. **B07 self-revoke probe (scratch server + existing HTTP API, no repo edits):** Using a scratch paired device token, call `DELETE /v1/devices/<own device id>`. Expected: 204; device disappears from `GET /v1/devices`; old token returns 401 with `auth_failed reason=revoked`; second DELETE returns 404; `device_revoked` with request_id in server.log; active stream closes/next ping rejects. Also confirm existing tests still pass when only a test is added.
3. **B06 emulator connectivity spike (isolated fix worktree, fail-first tests + minimal probe):** On `emulator-5554`, foreground stream over adb reverse; remove adb reverse, disable Wi-Fi + data; expect the new network callback to flip offline within 5 s, app log `network_lost`, stream torn down (server sees close), Offline banner visible, no EventsSince storm; restore network; expect `network_available`, immediate reconnect from last applied seq, a brief posted during the gap arrives once with no gap/dup. Repeat once on a real network path (no adb reverse) if available, otherwise mark real-network validation pending.

| Probe result | Decision |
|---|---|
| B04 sign-off = A (done notifies) | Implement B04 server + app + test updates; re-test check 28. |
| B04 sign-off = B (keep behavior) | Drop B04 code; amend checklist 28 wording/evidence; implement only B03/B05 + logging. |
| Self-revoke 204 + revoked + log works | Implement B07 with existing route only. |
| Self-revoke is refused or unsafe | Suspend B07 code; keep improved honest dialog copy (local-only warning); raise a separate server/auth change task with Claude/Ahmad (contract/security review). |
| Callback + forced teardown + replay pass on emulator | Implement B06 as planned; repeat real-network check; do not call real-network blackhole proven from emulator. |
| Callback fails on emulator but works via test double | Keep unit-level design, investigate emulator callback permissions/registration; do not declare check 32 fixed; fallback to real-device test with Ahmad. |
| Both fail >60 s on real network | Add B06b watchdog (server ping expectation / read deadline) before claiming check 32; keep B06 UI work. |

### 3. Solution — fix task groups and exact changes

Check 48 gap mapping (all eight findings in the report):

| Check 48 gap | Fix task |
|---|---|
| 1. WebSocket lines lack ids; 0 close events | S — middleware WS binding + `stream_opened`/`stream_closed`/`stream_rejected` |
| 2. 404s have no `api_error` | S — `_http_error` + `_validation_error` log `api_error` |
| 3. Duplicate `approval_decided` | S — remove service duplicate, keep API line with request_id + `decided_by` |
| 4. Restart closure not logged | S — recovery logs `approval_expired`, `task_blocked`, synthetic `turn_ended` |
| 5. Notification posting / server push send not logged | N — notifier `notify_posted`/`notify_skip_*`; S — `notify_sent` |
| 6. Client-side pair errors have no server line by design | V — document pre-request path; verify expired link reaches server (`pair_failed` + `api_error`) |
| 7. FakeEventStream noise (149 lines) | A — B09 lazy fakes, active tracking, idempotent stop |
| 8. `turn_ended.seconds` includes queue wait | S — execution-only seconds + `turn_queued`; T — queued UI shows no timer |

All branches below are independent after Step Zero. Each task owns its files and tests; each gets its own worktree/branch from the plan commit on `dsh/t12-emulator` (or from main after Claude decides), is tested against the gates, and is reviewed/merged by Claude. New Android string keys go into new per-task resource files to prevent `strings.xml` conflicts. Only task G edits existing forget-dialog strings.

#### Task S — Server: queue timing, alert policy, and logging (owns `server/rafiq/**`, `server/tests/**`)

1. **B01 server timing/logging (`agents/service.py`)**
   - Move execution `started = time.monotonic()` and `turn_started` log to after the slot is acquired (lines 174–201). When `self._slots.locked()` is true, log `turn_queued` (task_id) before setting summary; after slot acquisition log `turn_started` with `queued=true/false` and `waited_seconds` (injectable clock).
   - `turn_ended.seconds` measures execution only. A turn cancelled/closed before execution gets `turn_ended` with `stop_reason="cancelled"` (or `"server_restarted"`), `seconds=0.0`/`None`, `queued=true`. Keep `turn_ended` after `turn_started` for normal turns; make queued test deterministic with a monkeypatched monotonic clock, not sleeps.
   - Tests (`test_agents.py`): existing queued test asserts `turn_queued` → later `turn_started` → `turn_ended`; queued-wait excluded from `seconds`; normal test still asserts float seconds; queued cancellation logs closure. Add `turn_started`/`turn_ended` field docs to sweep.
2. **B04 server done alert (`notify/base.py`)** — add `"done"` to `ALERT_STATES`; update docstring. Test `test_notify.py::test_which_events_notify` moves `done` to wanted; keep `working`/`cancelled` unwanted. Run full suite; update any count assertions changed intentionally by done notifications.
3. **L1 WebSocket audit (`logging_setup.py`, `api/stream.py`)**
   - Extend `RequestContextMiddleware` to handle `scope["type"] == "websocket"` (method `WEBSOCKET`, same path/id binding; state request_id; no HTTP header injection).
   - In `api/stream.py`, log `stream_opened` (request_id, device_id, since) after auth/accept; log `stream_rejected` for invalid token before close 4401 (reason only, no token); in `finally`, log `stream_closed` at info with request_id, device_id, since, last_seq, close_code, reason in {normal, client_gone, unauthorized, slow_client, revoked, server_shutdown, failed} — replace the debug-only `stream_client_gone` with a structured info line where appropriate. Keep `stream_failed` stack trace for unexpected errors. Ensure normal client disconnect logs a close line, not zero lines.
   - Tests (`test_stream.py`, `test_logging.py`): connect/reconnect/disconnect via TestClient, assert `stream_opened` and `stream_closed` each carry request_id (8 hex), device_id, since, last_seq/close_code; unauthorized attempt logs `stream_rejected` without the bad token; check log contains no token/`Authorization`. Record whether uvicorn raw `connection open` lines now carry context; the app pair is the audited request boundary regardless.
4. **L2 4xx logging (`errors.py`)** — log `api_error` (status, code, reason) in `_http_error` and `_validation_error`, matching `_api_error` fields; context middleware supplies request_id/method/path. Keep 401 excluded in `_api_error` (existing `auth_failed` reason; `test_logging.py:207–208` asserts no double log) and state that exception in the report. Tests: unknown route 404 and invalid body 422 each produce exactly one `api_error` with request_id, method, path, status, code, reason; 404 `/artifacts` now traceable; 401 test unchanged.
5. **L3 single `approval_decided` (`approvals/service.py`, `api/approvals.py`)** — remove the duplicate service-level line (`service.py:153`); keep the API audit line (already has request_id, decided_by, decision, approval_id), rename fields consistently to `decided_by`. Log once per decision request even on idempotent retry; conflict remains `approval_decision_conflict`. Tests: a decision produces exactly one `approval_decided` with request_id + decided_by; `test_logging_sweep.py` still finds it; `test_approvals.py` conflict/idempotency unchanged.
6. **L4 restart closure (`approvals/service.py`, `agents/service.py`)**
   - `ApprovalService.recover`: for each pending approval resolved EXPIRED by server, log `approval_expired` with approval_id, `by="server"`, `reason="server_restart"`; for each task it blocks, log `task_blocked` (reason RESTARTED) and synthetic `turn_ended` (task_id, `stop_reason="server_restarted"`, `seconds=None`).
   - `TaskService.recover`: for each WORKING task blocked, log `task_blocked` and synthetic `turn_ended` (`stop_reason="server_restarted"`, `seconds=None`). Avoid duplicate `turn_ended` when combined startup runs both (they handle disjoint states; assert no duplicate in a mixed-seed test).
   - Tests: extend `test_approvals.py::test_restart_expires_pending_approvals` and `test_agents.py::test_working_tasks_are_blocked_after_restart` with `capture_logs` asserting `approval_expired(by=server, reason=server_restart)`, `task_blocked`, `turn_ended(stop_reason=server_restarted)`; add mixed restart test proving every blocked task has one closure and no duplicate.
7. **L5 server push send log (`notify/webpush.py`)** — pass event kind/seq into `_send`; on 2xx log `notify_sent` info with device_id, kind, seq, status, host, attempt (no endpoint path, keys, or content). Keep `notify_failed` behavior and single `notify_sent` per successful send/attempt; test capture and secret sweep. Mirror to Telegram only if its existing send path lacks success/failure outcome logging (inspect `notify/telegram.py`; do not touch without a test).
8. **B07 server regression test (`tests/test_auth.py` or `test_security.py`)** — add self-revoke test: device A deletes its own id with its own token → 204; `GET /v1/me` with old token → 401 auth_failed revoked; `GET /v1/devices` with another remaining token no longer lists A; `device_revoked` log has device_id + request_id and no token. No production route change needed unless Step Zero disproves.

Server gate: `uv run pytest -q` and `uv run ruff check .`; log line fields checked; no contract files changed.

#### Task A — Android stream & shell: B06 offline + B09 fake noise (owns `AndroidManifest.xml`, `data/net/**`, `data/fake/FakeEventStream.kt`, `data/SyncRepository.kt`, `di/AppContainer.kt`, `ui/RafiqApp.kt`, `ui/RafiqChrome.kt`, new strings file `strings_t12_connectivity.xml`, stream/shell tests)

1. **Manifest** — add `ACCESS_NETWORK_STATE` (normal permission).
2. **`NetworkMonitor` (new `data/net/NetworkMonitor.kt`)** — interface `NetworkMonitor { val isOnline: StateFlow<Boolean> }`; `AndroidNetworkMonitor(context, log)` registers `ConnectivityManager.registerDefaultNetworkCallback` (minSdk 29, no legacy fallback needed), recomputes from active networks with `NET_CAPABILITY_INTERNET` (not VALIDATED; local LAN is online), initial `true` until first callback to avoid startup flicker, logs `network_lost` / `network_available` only on transitions. Unit-test with fake flow + Robolectric where possible; emulator probe validates real callback.
3. **`OkHttpEventStream`** — constructor takes `networkAvailable: StateFlow<Boolean> = MutableStateFlow(true)` (default keeps old tests valid). On loss: log `stream_network_lost`, cancel active WebSocket, set DISCONNECTED, pause retry. On return: log `stream_network_available`, reset backoff, reconnect immediately from `maxOf(sinceSeq, lastAppliedSeqProvider())`. Keep `pingInterval(25s)`; server replay fills gap; no new ConnState enum. Add `OkHttpEventStreamTest`/existing test updates with fake network flow + MockWebServer: loss cancels, no reconnect while offline, restore reconnects from last seq; logs contain transitions; no duplicate events/gap.
4. **`SyncRepository`** — optional `isOnline: () -> Boolean = { true }`; when offline at foreground sync, log `sync_skip_events_offline` and skip the HTTP `eventsSince` loop, still subscribe/start stream (which waits for online). Tests: offline start does not call eventsSince, starts stream, online restores events. This prevents foreground offline startup burning connect timeout × retries.
5. **UI (`RafiqApp.kt`, `RafiqChrome.kt`)** — collect `networkMonitor.isOnline`; `ConnectionStatusPill(connState, isOnline)` shows offline when `!isOnline` (UNAUTHORIZED still wins for unauthorized state); add persistent inline `OfflineBanner` under root when paired + offline + not unauthorized: EN 'Offline — showing saved data. Rafiq will reconnect when the network returns.' + AR (new strings file), testTag `offline_banner`. Keep existing bottom/back-online toast behavior but base transition on effective connection; no extra offline toast. Do not show banner on pairing screen. Tests: banner visible offline/paired, hidden online, hidden unpaired, unauthorized handling. Wire `NotificationPermissionEffect(enabled = paired, ...)` call here using Task N's agreed helper.
6. **B09** — `AppContainer`: make `fakeBackend`, `fakeAgentApi`, `fakeEventStream` lazy; `RoutingAgentApi`/`RoutingEventStream` accept lazy provider lambdas for fake. `RoutingEventStream`: track `activeStream`/`activeIsFake`; initial selection does not log a switch; only stop the stream that actually started; on real-mode start/stop never instantiate or stop fake; on genuine toggle switch active stream, log `Switched active EventStream -> fake|real`. `FakeEventStream.stop()`: if `streamJob == null` return with no log/state write; else cancel, clear, DISCONNECTED, log `Stream stopped`. Tests: real mode start/stop produces zero FakeEventStream logs; switching real→fake→real logs and starts/stops right streams; double stop idempotent; debug fake scenarios still reachable through lazy `fakeBackend`; no FakeAgentApi/fake event use in real mode.
7. **T13 handoff note** — export `NetworkMonitor` for T13; unchanged `StreamLifecycleCoordinator`; document that T13 may call `ensureChannels`/permission controller, not change wiring.

#### Task N — Android notifications: B04/B05/B03 postings/B08 channels (owns `data/push/RafiqNotifier.kt`, new `ui/components/NotificationPermission.kt`, `MainActivity.kt`, `RafiqApplication.kt` if needed, new strings file `strings_t12_notify.xml`, `PushNotificationsTest.kt` + new permission/routing tests)

1. **B03 notifier preflight + logging** — add permission/enabled preflight in `notify()` (or before batch in `notifyForEvents`): `ContextCompat.checkSelfPermission(POST_NOTIFICATIONS)` on API 33+ and `NotificationManagerCompat.areNotificationsEnabled()`; check target channel importance `IMPORTANCE_NONE`. If unavailable: log `notify_skip_no_permission notification_id=... channel=... kind=...` / `notify_skip_channel_disabled ...` and return without crash. After `manager.notify`: log `notify_posted notification_id=... channel=... kind=...`; catch `SecurityException` → `notify_failed_permission notification_id=... channel=... error=SecurityException` (not silent). Pass fixed kind tags from each caller: `approval_requested`, `approval_decided`, `approval_decision_failed`, `approval_gone`, `task_updated:<state>`, `brief_posted`, `server_notice`. No title/body/token in logs. Tests: granted logs posted; missing permission logs skip by id/channel/kind and posts nothing; channel disabled logs; SecurityException logs failure (Robolectric permission state / spy).
2. **B03 permission controller** — new `ui/components/NotificationPermission.kt`: `NotificationPermissionState` (Granted, CanAsk, NeedsSettings) computed from permission + notifications-enabled + `shouldShowRequestPermissionRationale` + once-asked prefs; `rememberNotificationPermissionController(log)` with `state`, `request()`, `openSettings()` (ACTION_APP_NOTIFICATION_SETTINGS with package extra), refresh on ON_RESUME; `NotificationPermissionEffect(enabled, controller, log)` requests once when enabled (paired) and not asked; logs `notification_permission_requested/result`. Android <33 skips runtime request and uses enabled state/settings. Tests: state mapping; one-time flag prevents repeat; denial switches to NeedsSettings/open-settings path; no Activity context crash from background. (Task A places the effect call; Task G uses the controller for the Settings card.)
3. **B04 app done alert (gated)** — add `TaskState.DONE` to `NOTIFY_TASK_STATES`; `postTaskUpdate` title for DONE uses new string `notification_task_done` (EN 'Task done', AR 'اكتملت المهمة'); foreground suppression and approval rules unchanged. Update `PushNotificationsTest`: split 'ignores working done cancelled' into ignores working/cancelled and notifies needs_you/blocked/failed/done; add done title test. Update any UI/catch-up tests asserting done silence. Do not merge before sign-off.
4. **B05 dedupe** — when a blocked task notification is posted, record bounded recent map `task_id → (title, reason, timestamp)` (injectable clock, e.g. 120 s TTL, max 16). When handling SERVER_NOTICE, if `event.taskId` matches and notice text matches exact `"title: reason"` (the `_block` format in `agents/service.py:362`), skip posting and log `notify_skip_duplicate_task_notice task_id=... notice_seq=...`. Same-batch and split-batch both covered because map persists across `notifyForEvents` calls. Keep in-app notice/event untouched. Tests: same-batch blocked+notice posts once; separate batches posts once; after TTL or different text/task posts notice; mode/push notices still post; log skip.
5. **B08 channels** — `MainActivity.onStart()` calls `(application as RafiqApplication).container.rafiqNotifier.ensureChannels(this)`; `ensureChannels(context: Context = appContext)` builds names/descriptions from passed localized context and logs `notification_channels_ensured locale=<tag>`; keep `RafiqApplication.onCreate()` initial call; keep channel IDs/importance. Tests: `@Config(qualifiers="ar")` / localized context produces Arabic channel names; recreate call idempotent; live switch test at Activity level if Robolectric supports, otherwise emulator re-test is mandatory acceptance; verify en→ar and ar→en without force-stop and channel names remain correct after cold start.

#### Task G — Android Settings: B02 costs, B07 forget, B03 settings card (owns `SettingsViewModel.kt`, `SettingsScreen.kt`, `SettingsSections.kt`, `SettingsRows.kt`, new `SettingsNotificationPermissionCard` file or within owned files, existing `res/values/strings.xml` + `values-ar/strings.xml` only for forget dialog copy, new strings file `strings_t12_settings.xml`, `SettingsAndAboutTest.kt`)

1. **B02** — add single-flight `refreshCosts()`; CostsCard gets always-visible refresh IconButton (testTag `settings_costs_refresh_button`, spinner while loading); retry/error shares it. Trigger on screen ON_RESUME (`LifecycleResumeEffect`/lifecycle observer calling `viewModel.refreshCosts()`), explicit icon, and existing session initial load. Remove any duplicate overlapping path or guard via `isLoadingCosts`; keep `isLoadingCosts`/`costsError` consistent on failure. Tests: stub API records calls and returns updated list; initial render; simulate second resume/re-entry → second GET and updated total displayed without process restart; refresh button works; error clears on retry; single-flight test prevents concurrent duplicate when loading.
2. **B07** — extend Settings state with forget failure/local-only choice; `forgetServer(onForgotten)` sequence: capture session/deviceId; call `agentApi.revokeDevice(ownDeviceId)`; classify 2xx/401/404 as remote gone, IOException/5xx as unreachable (keep dialog open, show `forgetRemoteError` + choices Retry / Cancel / 'Forget on this phone anyway'); on remote gone or explicit local-only: cancel all notifications (`rafiqNotifier.cancelAll` via injected callback/dependency), `pushController.forgetServer()`, `syncRepository.clearCacheForReset()`, `sessionMonitor.clear()`, `aiProviderStore?.clear()`, log `forget_server_outcome remote=revoked|already_gone|unreachable local=cleared|local_only` (no token), call `onForgotten()`. On local-only log warning. Update `ForgetServerDialog` to show busy state, inline error/warning, honest copy; update EN/AR `settings_forget_dialog_body` explaining server removal + local data; new strings for offline warning and alternative button. Server revoke already logs `device_revoked` with request_id. Tests: stub API; online success calls revoke before local clear + logs + clears + cancels; 404/401 proceed without failure; network error keeps dialog with options; choose local-only clears and warns; double tap guarded; `ForgetServerDialog` copy/testTags. No server endpoint change.
3. **B03 Settings UI** — add Notification permission card under Notifications section using Task N's controller: states granted (status only / maybe hidden), CanAsk → button 'Allow notifications' launches request, NeedsSettings → 'Open notification settings'; refresh on resume; one sentence explaining why notifications are off; visible in English/Arabic RTL. Selecting ntfy still requests if not granted; default None never silently suppresses explanation. Tests: not granted shows card and button; granted hides action; denied maps to settings button; selecting push mode still calls use; existing tests updated for new card if text/layout changes.
4. **B07 stale-data note** — historical stale devices from T12 tests must be cleaned in scratch DB via `rafiq devices revoke` (or fresh scratch data) during re-test; app cannot distinguish them retroactively.

#### Task T — Android task presentation: B01 + #17 inline validation (owns `TaskUiHelpers.kt`, `TasksViewModel.kt`, `TasksScreen.kt`, `TaskDetailComponents.kt`, `TaskDetailTabs.kt`, `TaskDetailScreen.kt`, new strings file `strings_t12_tasks.xml`, `TasksScreenTest.kt`, `TaskDetailScreenTest.kt`)

1. **B01 helper** — add `Task.isQueued()` (`state == TaskState.WORKING && summary == "Queued"` exact server constant, documented in one place), `Task.displayLabelRes()` returning new `task_state_queued` ('Queued' / 'قيد الانتظار'), `Task.displayStateStyle()` (neutral/warning queued style instead of working primary), and `isActivelyRunning`. Update all display sites: `TaskRowCard` (state pill, no breathing dot, no elapsed timer, relative updated time, queued hint/aria), child rows (`TasksScreen` nested row), `TaskDetailComponents` header status, `TaskDetailTabs` sub-agent cards, filters/counts (`TasksViewModel` running vs queued; working filter includes queued; `hasWorkingTasks` ticker excludes queued; summary strip running count + queued count). Group queued tasks under a distinct `Queued` section (header/count; new strings) rather than under Working; keep cancel action in detail/row; no contract/server state changes.
2. **B01 tests** — TasksScreenTest with a queued task (`state=working`, `summary=Queued`): queued section/header appears, Working section excludes it, row shows 'Queued' and relative time not elapsed timer/test tag, no pulse semantics; detail test shows Queued header, no elapsed text/dot, Cancel still available; filter WORKING includes queued; running count excludes queued; queued cancels/transition removes section; Arabic RTL render.
3. **#17 inline validation** — in New Task sheet show field-level supporting text when title/prompt blank and field touched or Start disabled explanation ('Add a title and prompt to start'); keep Start disabled. Unknown agent/repo remain server-validated; verify via API on retest. Add tests for hint visibility and Start disabled; existing new-task test preserved.
4. **Server timestamp note** — no app-side fallback timer for queued; elapsed uses `updatedAt` relative; when server flips summary to null and task starts, timer starts (existing `createdAt`-based calculation remains for running tasks; consider not rewording to started_at since no contract field).

#### Task V — Verification, emulator re-test, report addendum (after S/A/N/G/T merge; owns test scratch setup + `docs/collab/reports/T12-emulator.md` addendum or new `T12-retest.md`, no app/server feature edits)

1. Run gates: server pytest + ruff; Android unit tests + assembleDebug + assembleRelease with JDK 21/`ROBOLECTRIC_DEPS_DIR=D:\robolectric-deps`; check `git diff --name-only` has no frozen contract paths.
2. Rebuild/install APK on `emulator-5554`; fresh app data for permission flow; scratch server restarted with clean or audited data (existing scratch data may be reused after revoking stale devices); never read `.env`/keys/tokens.
3. Re-test failed/caveated checks with screenshots + logs: **#5** (forget online: server log `device_revoked`, current device gone, copy; offline path: warning/local-only), **#16** (queued section/badge/no timer, filters/sorting refresh, queue cancel), **#24** (fresh pairing permission prompt; deny → Settings card/log skip; allow/system settings → approval notification, Approve/Deny from shade), **#28** (done notification + blocked single notification, at most one per incident), **#30** (live language switch channels EN↔AR then cold start), **#32** (radio off + adb reverse removed: Offline banner/pill, log `network_lost`, no silent half-open; restore: reconnect/replay, no gap/dup), **#34** (zero FakeEventStream log lines in real mode; fake mode still works), **#39** (cost updates on Settings re-entry/refresh without process restart), **#48** (full log scan against all sub-checks below), **#49** (secret scan all 0).
4. Close PARTIAL/untested items: **#2** expired pairing link (seed/wait 10-min TTL on scratch DB; expired link must reach the server and log `pair_failed` + `api_error`; garbled/unreachable links stay pre-request by design), **#12** `fake_missing` (scratch config only), **#17** unknown agent/repo 400 via API + inline hint, **#21** 409 UI path, **#22** expired card/410 path via API + UI state, **#38** clean brief auto catch-up isolation, **#40** confirm-before-approve toggle + Project row, **#41** clipboard/share, **#42** fake scenarios gating + debug-only controls, **#43** rotation, **#44** CrashFallback debug trigger; **#25/#26** only if a secure lock can be configured on emulator (otherwise document setup blocker); **#37** requires Ahmad to enter his Gemini key in-app; **#45** remains skipped unless Ahmad configures Telegram. If any re-test finds a new defect, stop and open a new bug instead of widening this wave.
5. Check 48 pass criteria for the new log: every HTTP/WS request traceable by request_id; every non-401 4xx has `api_error` reason; 401 has `auth_failed` reason (documented exception); every 5xx has `unhandled_error`; stream open/close lines with close reason; every task has story closure (including restart synthetic `turn_ended`) and execution-only seconds; restart-closed approval has `approval_expired`; exactly one `approval_decided` per decision; app notify `notify_posted`/`notify_skip_*` with id/channel/kind; server `notify_sent`; zero FakeEventStream real-mode lines; secret scans count 0.
6. Append retest results to the report (or `T12-retest.md` linked from it), commit, push branch only after Claude review; do not start T13 until Claude/Ahmad accept.

### 4. Continue / kill metrics

| Checkpoint | Continue if | Stop/change if |
|---|---|---|
| Step Zero B04 | Product owner gives explicit A (done alerts) or B (amend checklist) | No answer → B04 stays unmerged; do not edit tests |
| Step Zero B07 | Existing DELETE self-revoke returns 204/401 semantics and log; test passes | Route refuses self-revoke or invalidates other flow → suspend B07, keep copy fix |
| Step Zero B06 | Callback + teardown + replay pass emulator (and ideally real network); no gaps/dups | Callback unreliable or replay gaps → redesign before UI merge; no check 32 claim |
| Task gate (each) | Fail-first test red → green; full server/Android gates green; lint/ruff clean; no frozen file diff; no secrets in new logs | Any red gate or contract edit → branch does not merge; return to Claude |
| Wave review | All S/A/N/G/T reviewed and green; change log references every B/L item | Conflicts or scope creep into T13 → split/stop; no T13 work |
| Final T12 acceptance | FAIL count 0 for #16/#28/#32/#48; B01–B09 closed with tests + emulator evidence; PARTIALs closed or explicitly blocked with owner; secret counts 0; no FakeEventStream noise | Any unexplained FAIL/PARTIAL or secret count >0 → fix before T13 |
| Decision timing | Step Zero outcome before any fix branch starts; final go/no-go at Task V review | Same-day Step Zero; final at verification review |

### 5. Risks and mitigations

| Risk | Owner / mitigation |
|---|---|
| B04 changes product behavior/tests and gets rejected after work | Gate at Step Zero; only start B04 after explicit sign-off; fallback checklist edit; keep large tests untouched until decision |
| Emulator + adb reverse hides real socket failure; false confidence on B06 | Connectivity callback forces offline + teardown; explicit server/app logs; real-network test when available; downgrade check 32 evidence honestly |
| False Offline on LAN without public internet | Use available network/INTERNET capability, not VALIDATED; document/test LAN condition; keep socket/ping for real reachability |
| B07 offline forget leaves remote credential / stale shade actions | Best-effort revoke first; explicit local-only warning; cancelAll; handle 401/404; server self-revoke test; clean historical stale DB before retest |
| B03 permission fatigue / permanent denial | Ask once after pairing; Settings card with correct Allow vs Open settings state; no cold-start prompt; log skips; verify fresh install and denied flow |
| B05 dedupe suppresses a real notice | Match task_id + exact title/reason text; TTL + bounded map; keep server event and snackbar; tests for non-matching notices |
| B08 system caches channel labels | Call ensureChannels on Activity start with locale-applied context; verify live switch + cold start; if OEM cache proves impossible, document a user-visible fallback in Settings rather than claim fixed |
| B01 helper drift (some sites still show Working/timer) | Single helper + exhaustive render sites; tests for row/detail/sub-agent/filter/summary; Arabic RTL; code review checklist |
| B02 duplicate requests on resume from permission dialog | Single-flight guard + test; explicit refresh button; no polling |
| New logging leaks secrets or floods logs | Fixed fields only; never values/endpoints/tokens; tests with secret sweep; 404 api_error volume accepted by check 48 |
| Parallel worktree conflicts | Disjoint file sets; new strings files; fixed helper interface between N/A/G; Claude merges; T13 after |
| Test harness cannot simulate Robolectric connectivity/permission callbacks | Fake flows for unit tests; emulator probe is acceptance evidence; do not overstate unit coverage |

### 6. Open decisions needed from Claude / Ahmad

1. **B04:** approve `done` notifications (update existing server/app tests + check-28 evidence) or amend checklist 28? Recommended: approve done, because background completion is otherwise invisible; foreground remains silent.
2. **Fix-task ownership:** Claude converts S/A/N/G/T into fix tasks (per AGENTS.md) from this plan and reviews/merges; confirm base branch/worktree scheme.
3. **B06 real-network check:** is a LAN/real-network run possible on `emulator-5554` with the scratch server (no adb reverse), or should real-network blackhole remain Suspended-on-test pending Ahmad's device/network?
4. **#37 / #25 / #26 / #45 setup:** Ahmad enters Gemini key for #37; secure lock setup for #25/#26 if desired; Telegram config for #45 remains optional/skipped.
5. **401 logging exception:** confirm check 48 accepts 401 as `auth_failed` with reason (as T12 report already recorded as good and `test_logging.py:208` asserts no duplicate `api_error`).

### 7. First action

Ask Claude/Ahmad for the B04 decision and run Step Zero (existing self-revoke probe + B06 connectivity/teardown spike on `emulator-5554`); do not start coding the five tasks or T13 until those outcomes and the file-set split are confirmed.
