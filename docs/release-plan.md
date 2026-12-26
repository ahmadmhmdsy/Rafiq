# RafiqSham release plan

Date: 2026-12-23. Status: **0.9.0 is the first public preview, published as a GitHub pre-release and signed
with a temporary key.**

## Where it stands

| Part | State |
|---|---|
| 0.9 (P0 to P5) | Done. Server and Android tests, lint and the release build pass; closed-app alerts arrived 5 of 5 on the emulator |
| 0.9 (P6) | Partly done. Not tested live: Telegram, chat with a real key, and Approve while locked with the confirmation turned off |
| 0.9 (P7) | Research started (see Name). Ahmad decides |
| 1.0-rc | Q2 and Q5 done. Q1, Q3 and Q4 are Ahmad's |
| 1.0 | R1 to R4 done; the checks pass on GitHub. R5 to R7 are open |
| 1.1 | Stay connected and `rafiqsham setup` are done and part of 0.9.0. Not tested on an image without Google services |

Stay connected on the emulator, push set to None: alerts took about 2.3 s with the app closed and in forced
Doze (one round each); Approve wrote the file. It came back after the process was killed and after a
restart, and Stop turned it off. In Doze the phone may delay reconnecting if the connection has dropped.

Pushing a version tag builds and publishes a release (see `android/README.md`, Release).

### Name

A first web search only; no trademark register was checked.

- **RafiQ**, Cairo: an Android assistant for Arabic voice commands, founded in 2016
  ([CB Insights](https://www.cbinsights.com/company/rafiq)). Closest conflict; whether it is still active is unknown.
- Several Android apps use Rafiq, including a
  [Hajj and Umrah companion](https://appgoblin.info/apps/com.rafiq.app) with package `com.rafiq.app`.

- Another open-source Android app for coding agents, [tatawurAI/rafiq](https://github.com/tatawurAI/rafiq), is
  close to ours in what it does.

The name is crowded, so Ahmad chose **RafiqSham** (رفيق الشام) on 2026-12-25. A search that day found no app
or project with that exact name. Trademark registers in Iraq and Syria, and Arabic spellings, were not checked.
The app ID can't change after 1.0.

### Ahmad's steps, in order

1. Choose the final name and app ID: done on 2026-12-25, RafiqSham and `app.rafiqsham`.
2. Decide whether the notes in `rafiq-step0/` and `docs/collab/` should stay public.
3. Add the repository description, topics and social preview image (`docs/images/social-preview.png`).
4. Create the signing key, keep two backups and add the three signing secrets (see `android/README.md`).
5. Install Tailscale on the PC and phone, run `rafiqsham setup`, then `rafiqsham doctor`.
6. Test the signed build on the phone (Q4), then use it for at least 3 days.
7. Follow the guide on a clean Windows account (R5).
8. Register with Google's developer verification (R7) and publish the release (R6).

The release workflow publishes the APK's SHA-256 and the certificate fingerprint with every release.

### Open question on the contract

T13 asks for reconnect waits of up to 60 s; the contract says 30 s. The app follows the contract.

## Decisions

| Topic | Decision | Status |
|---|---|---|
| Channels | GitHub first, then F-Droid. Google Play is optional, later | Ahmad, 2026-12-22 |
| Server in 1.0 | Windows only. Linux later | Ahmad, 2026-12-22 |
| Testing order | Everything passes on the emulator first. Ahmad's phone with Tailscale is the last test | Ahmad, 2026-12-22 |
| Alerts | Built into RafiqSham: Google push by default, Stay connected (T13) as the fallback, ntfy optional | Ahmad, 2026-12-22 |
| Google's push service | Allowed. This replaces the v1 decision "No Google, no central server" for alerts only | Ahmad, 2026-12-22 |
| Name | RafiqSham, Arabic رفيق الشام | Ahmad, 2026-12-25 |
| App ID `app.rafiqsham` | Replaces `app.rafiq`. It can't change after 1.0 without users reinstalling | Ahmad, 2026-12-25 |

## Built-in alerts

Android suspends closed apps, so something must wake RafiqSham. There are three ways to do it:

| | A. Google push inside RafiqSham | B. Stay connected (T13) | C. ntfy app (today) |
|---|---|---|---|
| Extra app | None | None | ntfy |
| Permanent notification | No | Yes | Depends on ntfy's settings |
| Battery | Low: uses the phone's shared Google connection | Higher: RafiqSham keeps its own connection | ntfy keeps the connection |
| Phones without Google services | No | Yes | Yes |
| Who sees what | Google sees timing, size and the phone's push address. The content is encrypted | Nobody outside your network | The ntfy server sees the same as Google would |
| Main risk | Google doesn't clearly document this route | Some phone brands stop background apps | Setup effort |

**Approved: A by default, B as the fallback, C kept for people who prefer it.**

Why A fits RafiqSham:

- The [UnifiedPush embedded library](https://unifiedpush.org/kdoc/embedded_fcm_distributor/) puts the
  receiving part inside our app. Version 3.1.0 is Apache-2.0 and has no Google code in it.
- It needs no Firebase project, account or central server. It registers with the VAPID key that each
  RafiqSham server already has, and our server already sends encrypted Web Push signed with that key.
- The contract stays the same: the existing `ntfy` mode carries any `https://` push endpoint. The
  Settings text would change, because "ntfy" would no longer describe it.
- The push still carries ids only. RafiqSham then fetches the details from the user's own server.

What could go wrong:

- UnifiedPush describes this route as "not (well?) documented by Google". Google could change it, which is
  why B and C stay.
- P0 passed on one emulator only (see Step Zero). A real phone hasn't been tested.
- **Existing gap:** if the phone can't reach the server (for example, Tailscale is off),
  `PushFetchWorker` retries twice, then gives up without telling the user. An alert that arrived is
  lost. It must show "RafiqSham needs you. Connect to see the details" instead.
- Google may [lower the priority](https://firebase.google.com/docs/cloud-messaging/android/message-priority)
  of pushes that don't lead to a visible notification. The same fix helps here.

## Versions

Owners: **CC** = Claude Code, **dsh** = task file in its own worktree, **A** = Ahmad.
Each version starts only when the one before it has passed its gate.

### 0.9: complete on the emulator

| # | Work | Owner |
|---|---|---|
| P0 | **Passed 2026-12-22.** Test native push on a Google Play emulator image, in a throwaway branch (see Step Zero) | CC |
| P1 | Finish reviewing the T12 branch. Keep its ~164 screenshots out of `main`. Merge after approval | CC, A |
| P2 | T14 native push: library, Settings and Diagnostics text (EN + AR), fallback when Google services are missing | dsh, CC reviews |
| P3 | Alert when details can't be fetched, replaced by the real one once connected | dsh, CC reviews |
| P4 | Ask for fingerprint or PIN before approving from a notification, **on by default**. Hide details on the lock screen | CC |
| P5 | Fix T12-R1 (cancel text for a queued task) | dsh |
| P6 | Emulator checks still open: lock screen (25, 26), crash screen (44), assistant with a key (37). Telegram (45) is tested or labelled experimental | CC |
| P7 | Decide the final name and package; check for existing apps and trademarks | A, CC researches |

**Gate:** all server and Android tests pass; emulator checks have 0 failures; with the app swiped away and
no ntfy installed, an approval arrives and Approve writes the file.

### 1.0-rc: signed build on Ahmad's phone

| # | Work | Owner |
|---|---|---|
| Q1 | Create the signing key and back it up in two places. Losing it means users can't update. Agents never see its passwords | A |
| Q2 | Signing set up from local settings outside git; same version number for app and server | CC |
| Q3 | Install Tailscale on the PC and phone; create `~/.rafiq/config.yaml`; `rafiqsham doctor` shows no FIX | A |
| Q4 | Phone test with the **signed release** build: pairing over HTTPS, mobile data, lock-screen approve and deny, PC restart, 8 hours idle | A, CC guides |
| Q5 | Back up, upgrade and restore a server that has real data | CC |

**Gate:** 20 approval alerts in real use over at least 3 days, none lost, and no approval possible from a
locked phone without unlocking. (20 and 3 are chosen limits, not measured ones.)

### 1.0: public on GitHub

| # | Work | Owner |
|---|---|---|
| R1 | Root README with screenshots, what RafiqSham can do on your PC, and known limits | dsh |
| R2 | Remove Ahmad's paths, repo and time zone from the example config and setup guide | dsh |
| R3 | SECURITY.md, privacy page (including Google push), changelog, issue templates | dsh, CC reviews |
| R4 | GitHub checks on every change: server tests on Windows, Android tests, lint, dependency scan for both | CC |
| R5 | Clean install on a Windows account that has never had RafiqSham, using only the guide | A |
| R6 | Signed APK, checksum and signing certificate fingerprint on GitHub Releases | CC prepares, A publishes |
| R7 | Register the app with Google's developer verification (see Outside rules) | A |

**Gate:** R5 finishes without help from outside the guide; no open bug that loses data, loses an alert or
approves something by mistake.

### 1.1: works without Google, easier to install

- T13 "Stay connected", for phones without Google services or when Google push fails.
- One setup command on Windows that checks tools, writes the config and sets up autostart.
- Fixes from the first public users.

**Gate:** alerts arrive on an emulator image without Google services, including after a restart.

### 1.2: F-Droid

- Make the build reproducible, so F-Droid can confirm that our APK matches the source and copy our signature.
- Check every library against F-Droid's rules, then submit. F-Droid may add a "Non-Free Network
  Services" label because of Google push; T13 and ntfy show that RafiqSham doesn't depend on it entirely.
- If the reproducible build fails, stop and decide. An F-Droid build signed with another key can't
  update the GitHub build.

**Gate:** listed on F-Droid, and an update from the GitHub APK works.

### 1.3: Linux server

- Tests on Linux in GitHub checks, a systemd service, setup guide, one real machine tested.

### 2.0 (optional): Google Play

- Only if there is demand. Needs store forms, a hosted privacy policy, a declared reason for the T13
  background service, a server reviewers can use, and usually
  [12 testers for 14 days](https://support.google.com/googleplay/android-developer/answer/14151465).

## Outside rules

- **Developer verification.** Since 2026-09-30 it covers participating stores in Brazil, Indonesia,
  Singapore and Thailand; Google plans to expand it
  [globally in 2027](https://developer.android.com/developer-verification), with no exact date. After
  that, installing an unregistered APK takes a one-time setup with a one-day wait, or ADB. A free
  account covers [up to 50 devices](https://developer.android.com/developer-verification/guides/limited-distribution);
  the full account costs $25. For a public release, use the full account.
- **Google Play** requires target API 36. RafiqSham already targets 36.
- Not checked: trademark registers, F-Droid's full inclusion policy, and the Android libraries'
  known vulnerabilities (the server's 98 packages were clean on 2026-12-22).

## Step Zero

**P0: does Google push reach a closed Rafiq without a Firebase project?** Use a throwaway branch and a
Google Play emulator image. Add the library, register with the server's own VAPID key, swipe the app away,
trigger 10 approvals, some of them with the emulator forced into Doze.

| Result | Then |
|---|---|
| 10 of 10 arrive | Build T14 for 0.9; T13 stays in 1.1 |
| Registration works, but some are late or lost | Find the cause. If it's not ours, move T13 into 0.9 and offer both |
| Registration or sending is refused | First check the server's default VAPID contact, `mailto:rafiq@localhost`. If it still fails, drop A; T13 becomes the 0.9 default |

### Result, 2026-12-22: passed, build T14 for 0.9

Setup: Android 16 (API 36) emulator with Google Play services, no Google account signed in and no ntfy app.
The branch is the T12 code plus one library dependency.

| Check | Result |
|---|---|
| Register with Google using the server's own key | Worked, no Firebase project |
| App closed, 5 approvals | 5 of 5 shown, 2.6 to 4.9 s after the approval was created |
| App closed, screen off, forced Doze, 5 approvals | 5 of 5 shown, 2.5 to 5.3 s |
| Tap Approve in the notification, app closed | Approval accepted, file written once |
| Server unreachable when the push arrives | **Nothing shown.** Confirms the gap that P3 fixes |
| Android unit tests with the library | 266 passed |

- The default contact `mailto:rafiq@localhost` was accepted by Google.
- Four earlier closed-app alerts also arrived, one of them after 19 s. The cause wasn't found.
  Two more rounds in that first run don't count: the test script had filled the 3-task limit, so no push was sent.
- Not tested: a real phone, hours of natural Doze, phone-brand battery savers, phones without Google services.

## Council record

| Role | Question it keeps asking |
|---|---|
| Expert (self-hosted mobile apps) | Why did the precedent really work? |
| Engineer | What is the precedent, and what is the cause? |
| Devil's Advocate | Where does the cause break? |
| Naive User | Why would I bother? |
| Maestro | Silent until the verdict |

Dynamic roles:

| Role | Mandate | Signature question | Qiyas tool | Red line |
|---|---|---|---|---|
| Security Auditor | Approvals, keys, privacy | Who else can press Approve? | Material difference | Approval without the owner |
| Release Lead | Signing, updates, support | Can a user still update in a year? | Second-order effect | Losing the key or the update path |
| Policy Guardian | Google and F-Droid rules | Whose permission do we depend on? | Invalid premise | Claiming a rule nobody checked |

**Global invariants (Expert):** a lost alert means a blocked agent; one wrong approval ends trust; every
extra install step loses users; the signing key and package name last forever.

**Qiyas cards**

| | Native push | Stay connected | GitHub, then F-Droid |
|---|---|---|---|
| Target | Google push inside Rafiq | T13 service | Release order |
| Precedent | UnifiedPush embedded library | Home Assistant's minimal Android build | Home Assistant's minimal build on F-Droid |
| Cause | Each server's own key authorises its pushes, so no shared project is needed | A foreground service keeps the connection alive | Technical users accept an APK if the source and updates can be trusted |
| Stripped noise | Chat apps, large user base | Smart-home sensors | Home Assistant's fame |
| Conditions | Google services on the phone; route still accepted | User accepts battery use and the notification | Stable key, reproducible build |

**Round 1**

- **Engineer:** Merge T12, sign it, publish 1.0 on GitHub, with ntfy for alerts. Precedent: ntfy already works
  as a UnifiedPush app.
- **Naive User** *(reality check, fatal flaw)*: I install Python tools, Git, Node, an agent and Tailscale, and
  then you want *another* app so the first one can ring? No.
- **Devil's Advocate** *(invalid premise, fatal flaw)*: "Publish 1.0" assumes it works. No signed build has
  reached a real phone over HTTPS, and nobody has tested push with the app closed.
- **Security Auditor** *(material difference)*: A thermostat alert is harmless on a locked phone. Ours has an
  Approve button that changes code, and the confirmation is off by default.

**Round 2**

- **Engineer:** I revise: 0.9 on the emulator, then a signed candidate on the phone, then 1.0. Confirmation
  on by default. T13 replaces ntfy.
- **Devil's Advocate** *(counter-case)*: Home Assistant has that same service, and its users still report
  battery drain and connections closing when the phone sleeps. You'd be copying the complaint too.
- **Expert:** The cause of reliable alerts is a connection the system already keeps open. On most phones
  that's Google's. The embedded library uses it, and our server already speaks its protocol.
- **Policy Guardian** *(invalid premise)*: Your own decisions say "No Google", and this route isn't clearly
  documented. Ahmad must change that decision knowingly.

**Round 3**

- **Engineer:** I revise: native push first, T13 as the fallback, ntfy optional. Nothing is built until P0 passes.
- **Naive User:** And if my Tailscale is off when it rings?
- **Engineer:** The code retries twice and says nothing.
- **Naive User** *(reality check)*: So it rings inside its own pocket. Wonderful.
- **Engineer:** I revise: P3 always shows something.
- **Security Auditor:** That text must not include the command or the project name. Accepted.
- **Release Lead** *(second-order effect)*: If F-Droid signs its own build, GitHub users can't move to it.
  Reproducible build first, submission second.
- **Policy Guardian:** Verification goes global in 2027. Register before users hit the one-day wait.

**Round 4**

- **Devil's Advocate:** Six releases for one builder. Something must go.
- **Engineer:** Google Play goes to optional. Linux moves behind F-Droid. T13 leaves 1.0 if P0 passes.
- **Expert:** No new fatal flaw. What remains is a test, not an argument.

**Maestro's verdict**

| Idea | Verdict | Limit |
|---|---|---|
| Publish 1.0 now | **Dropped** | Needs 0.9 and the phone test |
| ntfy required | **Dropped** | Stays as an option |
| Native Google push | **Survived** (was suspended on test) | Approved, and P0 passed on 2026-12-22 |
| T13 Stay connected | **Downgraded** to fallback in 1.1 | Moves to 0.9 if P0 fails |
| Approve from the lock screen without confirming | **Dropped** as the default | Owner can turn it off |
| GitHub, then F-Droid | **Survived** | Reproducible build first |
| Google Play | **Downgraded** to optional | Only with demand |

**Rulings on the dynamic roles:** Security Auditor upheld (P4, no details in the P3 text). Release Lead upheld
(Q1, reproducible build). Policy Guardian upheld (Ahmad approves Google push; R7).

**Continue or stop**

- Native push: decided. Go ahead with T14.
- Go to 1.0 only if the 1.0-rc gate passes. One lost alert restarts the count after the fix.
- Decide on Google Play after 1.2: go ahead only if users ask for it and 12 testers are available.

**Risks that remain:** Google changes the push route (T13 and ntfy stay); a phone brand stops background work
(only one phone is tested before 1.0, so the README says so); setup is still long (1.1); no outside tester
before 1.0 (R5 is the nearest substitute).

**First action:** done (approved, P0 passed). What comes next is under "Where it stands".
