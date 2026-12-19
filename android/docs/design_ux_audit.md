# Rafiq Android — Design, Frontend, UI & UX Audit

**Date:** 2026-12-18  
**Scope:** Read-only audit of all UI, theming, typography, layout, interaction, accessibility, and frontend architecture files under `app/src/main/java/app/rafiq/ui/` and `app/src/main/res/`. No application source files were modified.  
**Frameworks Referenced:**
- **Impeccable** (`https://github.com/pbakaus/impeccable`) — `critique` (qualitative UX/hierarchy/IA) vs. `audit` (deterministic a11y/contrast/responsive/performance), anti-pattern checklist, and command taxonomy (`polish`, `distill`, `bolder`, `quieter`, `typography`, `color`, `layout`, `motion`).
- **Android Design Guidelines Skill** (`/skills/system_skills/design_guidelines/SKILL.md`) — cohesive visual direction, atmospheric depth, typography pairing, empty states, M3 navigation/icons/ripples, motion (<300 ms, `spring()`), `tonalElevation`, edge-to-edge insets, `48.dp` touch targets, MVVM modularity.
- **Android Typography Skill** (`/skills/system_skills/android_typography/SKILL.md`) — locally bundled static `.ttf` fonts via `font-util` / `Font(R.font.*)` rather than downloadable fonts.

---

## 1. Executive Summary

Rafiq has a **strong, intentional foundation**: a distinctive **Night Desk / Day Desk** terminal-slate and emerald visual identity (refreshingly free of generic purple-on-white defaults), disciplined token usage (`RafiqTheme.tokens`), thoughtful Arabic/English **Unicode Bidi handling** (`firstStrongDirection` + isolate characters), lazy unified diff rendering, approval-storm stability, and a crash-resilient fallback screen.

However, viewed through **Impeccable** and **Material 3 / Android Design Guidelines**, the UI currently reads like a **high-craft wireframe** rather than a finished, expressive consumer/developer product. The highest-impact gaps are:

1. **Wireframe / Card-in-Card Density** — **79 `BorderStroke(` calls**, **0 `tonalElevation`**, **0 `Brush.`**, **0 `drawBehind`**. Borders are nested inside borders across tasks, approvals, diffs, and empty states.
2. **Real WCAG AA Contrast Failures in Day Desk** — `#A86A00` warning text/icons fail normal-text contrast on both `surface` (**4.44:1**) and `surfaceElevated` (**3.90:1**), and `#FFFFFF` on `#A86A00` fails at **4.44:1**.
3. **Interactive Destructive Safety Gap** — **Forget this server** in `SettingsScreen.kt:188` executes immediately with no confirmation dialog, unlike `RevokeDeviceDialog` and Cancel Task.
4. **Typography Weight Collapse & Fallback** — `noto_sans_arabic.ttf` (21 KB) and `jetbrains_mono.ttf` (57 KB) are each mapped to multiple `FontWeight` entries in `Type.kt:12-23` using a single file, and `headlineSmall` is omitted from `RafiqTypography` (causing system-font fallback in `FriendlyErrorScreen.kt:94`).
5. **Zero Adaptive Multi-Pane Layouts** — **0 `WindowSizeClass`**, **0 `NavigationRail`**, no List-Detail layouts on tablets/foldables.
6. **Flat Motion & Minimal Haptics** — **0 `spring(`**, **0 `AnimatedContent`**, **0 `Crossfade`**, and only **2 actual haptic call sites** (both using weak `TextHandleMove` in `ApprovalCard.kt:360,393`).
7. **Arabic Diff Summary & IME Gaps** — `TaskDiffScreen.kt:196` wraps *localized summary text and truncation warnings* inside `LtrBlock`, forcing Arabic strings LTR; `ChatScreen` and `PairingScreen` do not apply `.imePadding()` directly.

### Scorecard

| Dimension | Rating | Notes |
| --- | :---: | --- |
| Brand Identity & Color Concept | **Strong (8/10)** | Purposeful Night/Day Desk developer-ops aesthetic; no generic defaults |
| Color Accessibility (WCAG 2.1) | **Needs Fix (6/10)** | Night Desk is AAA/AA; Day Desk `warning` fails AA; `outline` == `outlineVariant` |
| Visual Polish & Atmosphere | **Needs Fix (5/10)** | Heavy 1.dp wireframe borders (79x), zero tonal elevation or subtle depth |
| Typography Craft | **Needs Fix (5/10)** | Local fonts bundled properly, but single-file weight mapping & missing `headlineSmall` |
| Layout & Adaptive Responsiveness | **Weak (4/10)** | Good `widthIn` max widths and no `LocalConfiguration`, but 0 `WindowSizeClass`/`NavigationRail` |
| Motion & Micro-Interactions | **Weak (4/10)** | Abrupt state transitions; 0 `spring()`/`AnimatedContent`/`Crossfade`; weak haptics |
| Core UX & Safety Flows | **Good (7.5/10)** | Approval-storm stability, optimistic chat/retry, diff laziness; missing Forget Server confirm & live connection badge |
| Internationalization & RTL/Bidi | **Strong (8/10)** | Excellent inline Bidi handling; minor LTR over-wrapping in diff summary + hardcoded English push labels |
| Accessibility (TalkBack/Scaling) | **Fair (6.5/10)** | Good `48.dp` min heights & `contentDescription`s; only **1 `heading()`** across entire `ui/` |
| Code Maintainability (UI) | **Needs Split (5.5/10)** | 8 UI files exceed 500 lines (`TaskDiffScreen.kt` = 845, `TasksScreen.kt` = 808) |

---

## 2. Quantitative Metrics Snapshot

Scanned across `app/src/main/java/app/rafiq/ui` (11,492 total lines across 36 Kotlin files):

| Pattern | Count | Interpretation |
| --- | ---: | --- |
| `BorderStroke(` | **79** | Excessive outlined wireframe look; nested borders inside cards |
| `widthIn(` | **19** | All centered single-column max widths; no multi-pane layouts |
| `HapticFeedback` | **7 hits (2 calls)** | Only `ApprovalCard.kt:360,393`, both `TextHandleMove` |
| `AnimatedVisibility` | **4** | Minimal expand/collapse or banner choreography |
| `tween(` | **3** | No spring physics anywhere |
| `imePadding` | **2 hits (1 screen)** | Used only in `TaskDetailScreen.kt:138`; absent in `ChatScreen` & `PairingScreen` |
| `heading()` | **1** | Only `ApprovalCard.kt:115`; missing on all section headers |
| `headlineSmall` | **1** | `FriendlyErrorScreen.kt:94` — not overridden in `RafiqTypography` |
| `WindowSizeClass` | **0** | No canonical tablet/foldable breakpoints |
| `NavigationRail` | **0** | Bottom bar only on all screen sizes |
| `spring(` | **0** | Zero expressive Material motion physics |
| `AnimatedContent` | **0** | Abrupt loading/empty/error/content swaps |
| `Crossfade` | **0** | No smooth tab or state transitions |
| `tonalElevation` | **0** | Surface hierarchy relies purely on outlines & flat hex steps |
| `Brush.` / `drawBehind` | **0** | Zero atmospheric depth or subtle gradients |
| `LocalConfiguration` | **0** | **Good** — avoids hardcoded screen-dimension anti-pattern |
| `minimumInteractiveComponentSize` | **0** | Relies on M3 defaults and `defaultMinSize(minHeight = 48.dp)` |
| `tasks_filter_all` usages | **0** | Defined in EN/AR `strings.xml:15`, unused in UI |
| `ic_app_icon_1791026871458` usages | **0** | Unused 284 KB drawable alongside `ic_launcher_asset_1791115107820.jpg` (308 KB) |

---

## 3. Strengths Worth Preserving

1. **Cohesive Domain-Driven Palette (`AppThemeTokens.kt`)**: Night Desk (`#0F1416` slate + `#3DDC97` emerald) and Day Desk (`#F7F8F6` paper + `#0B7A55` forest) are calm, technical, and instantly distinct from boilerplate Material purple.
2. **Night Desk Contrast Excellence**: Body text is **15.67:1 (AAA)** on background and **13.98:1 (AAA)** on surface; primary emerald is **9.37:1 (AAA)**; warning amber is **9.25:1 (AAA)**; diff line tints hit **10.91–12.87:1 (AAA)**.
3. **First-Class Bidi & Developer Ergonomics**: Locking `LtrMonoText` and code blocks to `TextDirection.Ltr`, middle-ellipsizing long paths in `TaskDiffScreen.kt:462`, and handling first-strong-character direction in chat/markdown are genuinely rare engineering polish.
4. **High-Trust Operational Patterns**:
   - Approval storm protection (new cards appended with floating count pill rather than jumping under the user's finger).
   - Destructive confirmation dialogs on Cancel Task and Revoke Device.
   - Optimistic pending chat/reply states with tap-to-retry.
   - Lazy `LazyColumn` rendering for large diffs with >400-line files collapsed by default (`TaskDiffScreen.kt:197-286`).
   - Crash fallback (`FriendlyErrorScreen` + `RafiqCrashHandler` token redaction + crash-loop guard).
5. **Local Font Bundling**: Follows `android-typography` by avoiding downloadable fonts and bundling `.ttf` assets under `app/src/main/res/font/`.

---

## 4. Detailed Findings

### A. Visual Direction, Atmosphere & Impeccable Anti-Patterns

- **[HIGH] Wireframe & Nested Card-in-Card Soup (`ui/` — 79 `BorderStroke(` calls, 0 `tonalElevation`)**
  - **Where:** `TasksScreen.kt` (lines 128, 248, 275, 425, 445, 522, 641, 677, 737), `SettingsScreen.kt` (lines 107, 167, 193, 253, 296, 342, 390, 436, 502), `TaskDiffScreen.kt` (lines 330, 376, 427, 450, 579, 603, 760, 789), `TaskDetailComponents.kt`, `ApprovalCard.kt`, `SettingsSections.kt`, `DiagnosticsScreen.kt`, `FakeScenariosScreen.kt`.
  - **Issue:** Almost every container uses `BorderStroke(1.dp, tokens.border)` around child pills/banners that *also* use `BorderStroke(1.dp, ...)`. Combined with `tonalElevation = 0`, the UI resembles an engineering schematic instead of a calm, tactile workspace.
  - **Recommendation (`distill` / `quieter`):** Use **tonal surface separation** (`background` → `surface` → `surfaceElevated`) for grouping and reserve 1.dp borders strictly for interactive inputs, primary focus states, and floating overlays. Strip borders from inner chips/banners in favor of soft tinted fills (e.g., `color.copy(alpha = 0.12f)`).

- **[MEDIUM] Triple-Encoded Urgency on `NEEDS_YOU` Tasks (`TasksScreen.kt:425, 445, 522`)**
  - **Issue:** A `NEEDS_YOU` card renders a full amber outer border, an amber bordered state chip, *and* an amber bordered `needs_you_reason` banner simultaneously. When several tasks need attention, the screen shouts uniformly.
  - **Recommendation (`quieter`):** Keep one crisp focal signal (e.g., the state chip + subtle tinted reason strip, or a quiet left-edge dot/tint — avoiding Impeccable's heavy side-stripe anti-pattern) and return the card container to standard elevation.

- **[MEDIUM] Flat Atmosphere & Plain Empty / Onboarding States**
  - **Issue:** Zero `Brush.` or `drawBehind` accents across the app; `EmptyTabPlaceholder.kt` shows a plain bordered card with a single icon; `PairingScreen.kt` jumps straight into a bordered input field with no visual anchor or brand mark.
  - **Recommendation (`bolder`):** Add a subtle, low-contrast radial or linear surface glow behind the `PairingScreen` brand mark (reusing the launcher icon identity or bespoke static drawable), and craft friendlier empty states with larger tinted iconography and concise next-step actions without wrapping them in heavy outer borders.

- **[LOW] Status-Chip Density & Unused Assets**
  - **Where:** `app/src/main/res/drawable/ic_app_icon_1791026871458.jpg` (284 KB, 0 references); `app/src/main/res/values/colors.xml:3-7` (unused template `purple_200`/`purple_500`/`purple_700`/`teal_200`/`teal_700`).
  - **Recommendation (`polish`):** Verify and remove unused template color resources and the orphaned 284 KB drawable to keep the APK lean.

---

### B. Color System & WCAG 2.1 Contrast Audit

Computed directly from `app/src/main/java/app/rafiq/ui/theme/AppThemeTokens.kt` using the WCAG 2.1 relative luminance formula:

#### Night Desk (`NightDeskTokens`)

| Pair | Foreground | Background | Ratio | WCAG |
| --- | --- | --- | ---: | --- |
| `text / bg` | `#E6EDF0` | `#0F1416` | **15.67:1** | AAA |
| `text / surface` | `#E6EDF0` | `#172024` | **13.98:1** | AAA |
| `muted / bg` | `#8FA3AB` | `#0F1416` | **7.06:1** | AAA |
| `muted / surface` | `#8FA3AB` | `#172024` | **6.30:1** | AA |
| `muted / elev` | `#8FA3AB` | `#1E292E` | **5.66:1** | AA |
| `primary / surface` | `#3DDC97` | `#172024` | **9.37:1** | AAA |
| `onPrimary / primary` | `#00201A` | `#3DDC97` | **9.73:1** | AAA |
| `onPrimaryCont / primaryCont` | `#9DF4C9` | `#0D3829` | **10.04:1** | AAA |
| `primary / primaryCont` | `#3DDC97` | `#0D3829` | **7.36:1** | AAA |
| `warning / surface` | `#F2B84B` | `#172024` | **9.25:1** | AAA |
| `warning / elev` | `#F2B84B` | `#1E292E` | **8.31:1** | AAA |
| `onWarning / warning` | `#261900` | `#F2B84B` | **9.61:1** | AAA |
| `danger / surface` | `#F2685B` | `#172024` | **5.44:1** | AA |
| `danger / elev` | `#F2685B` | `#1E292E` | **4.89:1** | AA |
| `onDanger / danger` | `#2B0704` | `#F2685B` | **6.09:1** | AA |
| `text / diffAdd` | `#E6EDF0` | `#133829` | **10.91:1** | AAA |
| `text / diffRem` | `#E6EDF0` | `#3E1B1C` | **12.87:1** | AAA |
| `muted / diffHunk` | `#8FA3AB` | `#1A252B` | **5.95:1** | AA |
| `border / bg` *(non-text)* | `#2B3940` | `#0F1416` | **1.56:1** | FAIL (<3.0) |
| `border / surface` *(non-text)* | `#2B3940` | `#172024` | **1.39:1** | FAIL (<3.0) |

#### Day Desk (`DayDeskTokens`)

| Pair | Foreground | Background | Ratio | WCAG |
| --- | --- | --- | ---: | --- |
| `text / bg` | `#1A1F21` | `#F7F8F6` | **15.62:1** | AAA |
| `text / surface` | `#1A1F21` | `#FFFFFF` | **16.64:1** | AAA |
| `muted / bg` | `#56656B` | `#F7F8F6` | **5.68:1** | AA |
| `muted / surface` | `#56656B` | `#FFFFFF` | **6.05:1** | AA |
| `muted / elev` | `#56656B` | `#EEF1EE` | **5.32:1** | AA |
| `primary / surface` | `#0B7A55` | `#FFFFFF` | **5.34:1** | AA |
| `onPrimary / primary` | `#FFFFFF` | `#0B7A55` | **5.34:1** | AA |
| `onPrimaryCont / primaryCont` | `#053826` | `#D4F3E5` | **11.09:1** | AAA |
| `primary / primaryCont` | `#0B7A55` | `#D4F3E5` | **4.52:1** | AA *(tight)* |
| **`warning / surface`** | **`#A86A00`** | **`#FFFFFF`** | **4.44:1** | **FAIL normal (<4.5)** |
| **`warning / elev`** | **`#A86A00`** | **`#EEF1EE`** | **3.90:1** | **FAIL normal (<4.5)** |
| **`onWarning / warning`** | **`#FFFFFF`** | **`#A86A00`** | **4.44:1** | **FAIL normal (<4.5)** |
| `danger / surface` | `#B3261E` | `#FFFFFF` | **6.54:1** | AA |
| `danger / elev` | `#B3261E` | `#EEF1EE` | **5.74:1** | AA |
| `onDanger / danger` | `#FFFFFF` | `#B3261E` | **6.54:1** | AA |
| `text / diffAdd` | `#1A1F21` | `#E0F4EA` | **14.50:1** | AAA |
| `text / diffRem` | `#1A1F21` | `#FCE6E4` | **13.93:1** | AAA |
| `muted / diffHunk` | `#56656B` | `#E9EEEC` | **5.16:1** | AA |
| `border / bg` *(non-text)* | `#D5DDD9` | `#F7F8F6` | **1.30:1** | FAIL (<3.0) |
| `border / surface` *(non-text)* | `#D5DDD9` | `#FFFFFF` | **1.38:1** | FAIL (<3.0) |

- **[HIGH] Day Desk `warning` Fails WCAG AA (`AppThemeTokens.kt:80-81`)**
  - Impacts `NEEDS_YOU` chips, truncated diff warning (`TaskDiffScreen.kt:394`), `renamed` status badges (`TaskDiffScreen.kt:412`), `FakeScenariosScreen.kt:199`, and warning notices in `SettingsSections.kt`.
  - **Fix (`color`):** Darken `DayDeskTokens.warning` (e.g., to `#8A5500` → ~6.0:1 on white, ~5.3:1 on `#EEF1EE`, and ~6.0:1 with `#FFFFFF` `onWarning`), or introduce `warningContainer` / `onWarningContainer` tokens like `primaryContainer`.

- **[MEDIUM] `outline` and `outlineVariant` Are Conflated (`Theme.kt:129-130, 152-153`)**
  - Both Material 3 `outline` (meant for interactive component boundaries at ≥3:1) and `outlineVariant` (meant for subtle hairlines/dividers) are mapped to `tokens.border` (**1.30–1.56:1**). Unfocused `OutlinedTextField` and `OutlinedButton` borders become very faint, especially in Day Desk.
  - **Fix (`color`):** Split `border` into `borderSubtle` (`outlineVariant`) and `borderStrong` (`outline`, ≥3.0:1 against `surface`).

- **[LOW] `SYSTEM_DYNAMIC` Semantic Collision Risk (`Theme.kt:48-77`)**
  - Uses `dynamicScheme.primary` (arbitrary wallpaper hue) alongside fixed amber `warning` and dynamic `error` (and inherits Day Desk's failing `#A86A00` warning in light mode). If a user's wallpaper is warm amber/coral, `WORKING` tasks can visually resemble `NEEDS_YOU` or `FAILED`.

---

### C. Typography & Bundled Fonts

- **[HIGH] Single Font File Mapped to Multiple Weights (`Type.kt:12-23`)**
  - `res/font/noto_sans_arabic.ttf` is **21 KB** and `res/font/jetbrains_mono.ttf` is **57 KB**. `Type.kt` assigns the same `R.font.noto_sans_arabic` file to `Normal`, `Medium`, `SemiBold`, and `Bold`, and the same `R.font.jetbrains_mono` file to `Normal`, `Medium`, and `Bold` — without distinct static weight files or `variationSettings`.
  - **Risk:** Real weight hierarchy between `titleLarge` (`SemiBold`), `titleMedium` (`Medium`), and `bodyMedium` (`Normal`) collapses to flat/identical weight or synthetic faux-bolding, weakening scannability across every screen.
  - **Fix (`typography`):** Download and bundle true separate static `.ttf` weights (Regular, Medium, SemiBold, Bold) for both families using `font-util` (e.g. `noto_sans_arabic_regular.ttf`, `_medium.ttf`, `_semibold.ttf`, `_bold.ttf` and matching `jetbrains_mono_*.ttf`), and check Arabic + Latin glyph coverage.

- **[MEDIUM] Missing `headlineSmall` Override Causes System Font Fallback (`Type.kt:34-96`, `FriendlyErrorScreen.kt:94`)**
  - `RafiqTypography` skips `display*`, `headlineLarge`, and `headlineSmall`. `FriendlyErrorScreen.kt:94` explicitly uses `MaterialTheme.typography.headlineSmall`, so it falls back to Android's default system Roboto instead of `RafiqSansFamily`.
  - **Fix (`typography`):** Define the full M3 type scale (`display*`, `headlineLarge`, `headlineSmall`) explicitly in `RafiqTypography`.

- **[LOW] No Distinct Display / Body Contrast**
  - Both Arabic and Latin UI text share `noto_sans_arabic`. This keeps bilingual consistency strong, though adding intentional typographic contrast (tracking, tighter line heights, stronger weight contrast once real weight files are bundled) will lift editorial polish.

---

### D. Layout, Spacing, Adaptive Design & Modularity

- **[HIGH] Zero Canonical Tablet / Foldable Layouts (`WindowSizeClass: 0`, `NavigationRail: 0`)**
  - Every screen uses centered `widthIn(max = 520..820.dp)` single columns with a full-width bottom `NavigationBar`. On tablets, foldables unfolded, or ChromeOS, this leaves wide empty side gutters instead of switching to a `NavigationRail` and canonical **List-Detail** panes (`Tasks` + `TaskDetail`, or `TaskDetail` + `TaskDiff`).
  - **Fix (`layout`):** Introduce `currentWindowAdaptiveInfo()` / `WindowSizeClass` to swap bottom `NavigationBar` → `NavigationRail` on `Medium`/`Expanded`, and split `Tasks` + `TaskDetail` on `Expanded`.

- **[MEDIUM] 8 UI Files Exceed the 500-Line Modularity Guideline**
  - `TaskDiffScreen.kt` (**845 lines**), `TasksScreen.kt` (**808 lines**), `SettingsScreen.kt` (**726 lines**), `TaskDetailComponents.kt` (**633 lines**), `SettingsSections.kt` (**610 lines**), `ChatScreen.kt` (**605 lines**), `RafiqApp.kt` (**568 lines**), `TaskDetailScreen.kt` (**511 lines**).
  - Splitting diff row renderers, task row cards, and settings sub-sections into focused files will make theming and polish passes safer and easier to review.

- **[LOW] Potential Truncation Under Large Font Scaling (1.5x–2.0x)**
  - Dense `maxLines = 1` rows (e.g., `DiffFileHeaderRow` counts/path, `DiagnosticsScreen` label/value pairs, `SettingsSections` device metadata, `TaskDiffBottomBar` button labels) should be checked on device at 1.5x–2.0x system font scale so text wraps or reflows cleanly rather than clipping.

---

### E. Motion, Haptics & Micro-Interactions

- **[HIGH] Abrupt State Transitions (`spring(): 0`, `AnimatedContent: 0`, `Crossfade: 0`)**
  - Loading → content, empty → populated, tab switches, diff file expand/collapse (`TaskDiffScreen.kt`), and `ApprovalCard` moving from pending to history snap abruptly. Only 4 `AnimatedVisibility` and 3 `tween(` calls exist in the entire UI layer.
  - **Fix (`motion`):** Add crisp, fast (<300 ms) `AnimatedContent` for loading/error/content states, `animateContentSize(spring(...))` on collapsible diff files and `raw_input` expansions, and subtle press/state feedback on task/approval cards.

- **[MEDIUM] Weak & Sparse Haptics (Only 2 Call Sites)**
  - Only `ApprovalCard.kt:360,393` invoke haptics, and both use `HapticFeedbackType.TextHandleMove` (a delicate text-cursor tick meant for selection handles). There is no haptic confirmation on **Approve**, **Deny**, **Mark done**, **Send**, **Revoke device**, or **Cancel task**.
  - **Fix (`polish`):** Use semantic `HapticFeedbackType.Confirm` / `Reject` (or `LongPress` on API <30 fallback) on decisions and destructive confirmations.

---

### F. UX Flows, Information Architecture & Localization

- **[CRITICAL / HIGH] Destructive `Forget this server` Has No Confirmation Dialog (`SettingsScreen.kt:188`)**
  - Tapping **Forget this server** immediately calls `viewModel.forgetServer(onServerForgotten)` with zero confirmation step — clearing cached local data, sequence cursor, and session token. This is inconsistent with `RevokeDeviceDialog` and Cancel Task, both of which confirm before acting.
  - **Fix (`audit`):** Gate `forgetServer` behind an explicit destructive `AlertDialog` describing what will be cleared on the phone.

- **[HIGH] Whole Diff View Forces Localized Arabic Text Into LTR (`TaskDiffScreen.kt:196`)**
  - `LtrBlock` wraps the entire `LazyColumn`, including `DiffSummaryRow` (`TaskDiffScreen.kt:223`), `DiffTruncatedWarning` (`TaskDiffScreen.kt:231`), and rename/binary notices. In Arabic mode, sentences like the file count summary and truncation warning render in LTR order instead of natural RTL.
  - **Fix (`polish`):** Apply `LtrBlock` strictly to `DiffFileHeaderRow` file paths, `DiffHunkHeaderRow`, and `DiffCodeLineRow` — letting summary cards and warning banners respect the active locale direction.

- **[HIGH] Missing `.imePadding()` on `ChatScreen` & `PairingScreen`**
  - Only `TaskDetailScreen.kt:138` applies `.imePadding()`. Relying solely on root `Scaffold` insets risks the soft keyboard overlapping the chat composer or pairing URI input in edge-to-edge mode across Android API levels.
  - **Fix (`audit`):** Add explicit `.imePadding()` (and verify no double-insetting with `consumeWindowInsets`) on `ChatScreen` and `PairingScreen`.

- **[MEDIUM] No Live Connection / Reconnecting Indicator in App Chrome**
  - `ConnState` (`CONNECTING`, `CONNECTED`, `RECONNECTING`, `DISCONNECTED`) is tracked and shown in `DiagnosticsScreen`, yet the main tabs only surface an `UNAUTHORIZED` banner. Users cannot tell at a glance whether task/approval lists are live or stale offline.
  - **Fix (`polish`):** Add a subtle, compact top-bar status pill when `state != CONNECTED` (reconnecting / offline), keeping the header quiet when healthy.

- **[MEDIUM] Hardcoded English Strings in UI Code**
  - `DiagnosticsScreen.kt:342` (`formatPushStateLabel`) emits hardcoded English labels (`"Off"`, `"Registering"`, `"Active(...)"`, `"Failed(...)"`).
  - `FakeScenariosScreen.kt:258` formats `"tasks=... approvals=... events=..."` hardcoded in English.
  - **Fix (`audit`):** Move labels to `values/strings.xml` and `values-ar/strings.xml`.

- **[MEDIUM] Unused Planned Filter (`tasks_filter_all`) & Missing Task Search/Filter**
  - `tasks_filter_all` exists in both EN and AR `strings.xml:15` with 0 usages in Kotlin. Adding lightweight filter chips (`All`, `Needs you`, `Working`, `Done`) directly improves scanning during busy sessions.

- **[LOW] Long Single-Scroll `SettingsScreen` & Cryptic `CostsCard` Dates**
  - `SettingsScreen` stacks Server, Devices, Notifications, Costs, Appearance, Language, Security, About, and Developer in one long scroll. Grouping into clearer collapsible or sub-navigated rows reduces cognitive load.
  - `CostsCard` trims ISO dates to `"MM-DD"` (dropping weekday context); formatting with locale-aware short weekday (`Mon 18` / Arabic equivalent) improves scanability.

- **[LOW] `PairingScreen` Onboarding Friction & `ApprovalCard` Tap Affordance**
  - `PairingScreen` expects a pasted `rafiq://pair?...` URI with no quick "Paste from clipboard" button and no visual brand hero.
  - When `ApprovalCard` is clickable inside `TaskDetailComponents.kt`, there is no subtle chevron or affordance indicating tapping navigates to the Approvals tab.

- **[LOW] `TaskDiffScreen` Bulk Navigation Controls**
  - On 10+ file diffs, users lack a quick "Collapse all / Expand all" or "Next file" control.

---

### G. Accessibility (TalkBack & Contrast)

- **[HIGH] Missing `semantics { heading() }` on Section Headers**
  - Only **1** `heading()` call exists in the entire `ui/` directory (`ApprovalCard.kt:115`). Section headers on `TasksScreen`, `ApprovalsScreen`, `SettingsScreen`, `DiagnosticsScreen`, and `FakeScenariosScreen` lack `heading()`, slowing down TalkBack swipe-by-heading navigation.
- **[MEDIUM] Diff Line Accessibility Beyond Color**
  - `TaskDiffScreen.kt:673-689` uses green/red backgrounds + gutter tint + `line.displayText` (`+`/`-`/` ` prefix from `UnifiedDiffParser.kt:17`), which is **good** for color-blind users. Adding concise TalkBack labels ("Added line 42: ...") would elevate screen-reader parity further.
- **[MEDIUM] `TaskRowCard` Screen-Reader Announcement Grouping**
  - Consider `Modifier.semantics(mergeDescendants = true)` with a concise state/title/agent/time summary so TalkBack doesn't force 4–5 swipes per task card.
- **[PASS] Touch Targets**
  - Interactive rows, buttons, icon buttons, and chips generally honor `48.dp` minimum heights (`defaultMinSize(minHeight = 48.dp)`).

---

## 5. Screen-by-Screen Quick Audit

| Screen / Component | Lines | Key Strengths | Top Issue to Fix |
| --- | ---: | --- | --- |
| `RafiqApp.kt` | 568 | Clean `NavHost` startDestination gating; `UNAUTHORIZED` banner | No `NavigationRail`; no subtle offline/reconnecting badge |
| `PairingScreen.kt` | 328 | Clear instructions & URI validation | No brand hero visual, no "Paste" button, no `.imePadding()` |
| `TasksScreen.kt` | 808 | Strong semantic state badges; `NEEDS_YOU` surfacing | Triple-encoded urgency + nested `BorderStroke`; unused `tasks_filter_all` |
| `TaskDetailScreen.kt` + `Components` | 511 + 633 | Explicit `.imePadding()`; Markdown + Bidi; cost shown | Nested bubble/code borders; files >500 lines |
| `TaskDiffScreen.kt` | 845 | Lazy rendering; >400-line auto-collapse; middle ellipsis | `LtrBlock` wraps Arabic summary/warnings; no expand/collapse-all; Day Desk `warning` fail |
| `ApprovalsScreen.kt` + `ApprovalCard.kt` | 376 + 485 | Storm stability ("N new" pill); `heading()` on card; countdown | Weak `TextHandleMove` haptic; card-in-card border density; subtle nav affordance |
| `ChatScreen.kt` | 605 | Optimistic pending/retry; streaming cursor; first-strong Bidi | Missing explicit `.imePadding()`; abrupt message transitions |
| `SettingsScreen.kt` + `Sections` | 726 + 610 | Complete Server/Devices/Notifications/Costs/Security/About | **No confirm dialog on Forget Server**; long single scroll; cryptic `"MM-DD"` dates |
| `AboutScreen.kt` | 304 | Clean license, OSS list, GitHub link | Could feature subtle brand mark header |
| `FriendlyErrorScreen.kt` | 188 | Calm copy, token-redacted, crash-loop safe | `headlineSmall` falls back to default system font |
| `DiagnosticsScreen.kt` | 347 | Clear telemetry surface | Hardcoded English `formatPushStateLabel` |
| `FakeScenariosScreen.kt` | 326 | Helpful QA harness | Hardcoded `"tasks=... approvals=... events=..."`; Day Desk `warning` fail |
| `EmptyTabPlaceholder.kt` | 82 | Clear title + tip | Plain bordered box with small `28.dp` icon; lacks warmth |

---

## 6. Prioritized Action Plan (Mapped to Impeccable Commands)

### P0 — Safety, Accessibility & Correctness (Quick Wins)
1. **`audit`** Add confirmation `AlertDialog` before **Forget this server** (`SettingsScreen.kt:188`).
2. **`color`** Fix **Day Desk `warning`** contrast (`AppThemeTokens.kt:80-81`) to ≥4.5:1 on both `surface` and `surfaceElevated` (and `onWarning` ≥4.5:1).
3. **`polish`** Move `LtrBlock` inside `TaskDiffScreen.kt` so summary row, truncation warning, and notices follow locale RTL/LTR direction.
4. **`audit`** Add explicit `.imePadding()` to `ChatScreen` and `PairingScreen` and verify on edge-to-edge emulator with keyboard open.
5. **`audit`** Localize `formatPushStateLabel` (`DiagnosticsScreen.kt:342`) and `FakeScenariosScreen` counts in EN/AR `strings.xml`.
6. **`audit`** Add `semantics { heading() }` to all screen section headers.

### P1 — Craft, Hierarchy & Motion (High Visual Impact)
7. **`typography`** Bundle real static multi-weight `.ttf` files for `Noto Sans Arabic` and `JetBrains Mono` via `font-util`; define `display*`, `headlineLarge`, and `headlineSmall` in `RafiqTypography`.
8. **`distill` / `quieter`** Cut `BorderStroke(` count by ~60% — switch card groups and inner chips to tonal elevation (`surface`/`surfaceElevated`) and soft alpha fills; quiet triple-encoded `NEEDS_YOU` cards.
9. **`color`** Split `outline` (≥3:1 interactive) from `outlineVariant` (subtle decorative) in `AppThemeTokens.kt` and `Theme.kt`.
10. **`motion`** Replace abrupt swaps with `<300 ms` `AnimatedContent` and `animateContentSize(spring(...))`; upgrade `ApprovalCard` haptics from `TextHandleMove` to semantic feedback and add haptics to key confirmations.
11. **`polish`** Add subtle top-bar `ConnState` offline/reconnecting indicator, task filter chips (using existing `tasks_filter_all`), weekday-aware `CostsCard` labels, and a "Paste" button + hero graphic on `PairingScreen`.

### P2 — Adaptive Architecture & Cleanup
12. **`layout`** Add `WindowSizeClass` switching `NavigationBar` → `NavigationRail` on `Medium`/`Expanded` and **List-Detail** for `Tasks` + `TaskDetail` on `Expanded`.
13. **`polish`** Modularize the 8 files over 500 lines (`TaskDiffScreen`, `TasksScreen`, `SettingsScreen`, `TaskDetailComponents`, `SettingsSections`, `ChatScreen`, `RafiqApp`, `TaskDetailScreen`).
14. **`polish`** Remove unused `colors.xml` template colors and verify/remove orphaned `ic_app_icon_1791026871458.jpg`.
15. **`bolder`** Upgrade `EmptyTabPlaceholder` and `PairingScreen` with purposeful bespoke visual art and subtle atmospheric backdrop shading.
