# Rafiq — Sub-Agents & File Viewer Implementation Plan

Add first-class **sub-agent delegation & direct messaging** (combining a collapsed-by-default task tree in **Tasks** with drill-in sub-agent cards inside **Task Detail**) alongside a **unified file & artifact viewer** supporting rendered/raw **Markdown**, syntax-highlighted **code**, and zoomable **image previews**, powered by extended `AgentApi` contracts and rich fake-server scenarios.

## User Review & Critical Decisions

> [!IMPORTANT]
> **All product and architecture choices are confirmed** except one optional behavior default noted below. Review and click **Proceed** to start implementation, or request any adjustment first.

- **Confirmed — Sub-Agent Interaction (`A + C` Hybrid)**:
  - **Tasks list (`C`)**: Sub-agents nest under their parent task as indented tree rows, **collapsed by default** so the list stays compact on phones. A compact badge on the parent shows active/attention counts (e.g., `2 sub-agents · 1 needs you`), and tapping the chevron expands/collapses the children with a spring rotation.
  - **Task Detail (`A`)**: Each sub-agent appears as a clean drill-in card inside the parent task (`Sub-agents` sub-tab plus compact status strip on `Timeline`). Tapping any sub-agent — from either the `Tasks` tree or the `Task Detail` card — opens that exact sub-agent inside the same `TaskDetail` screen with a breadcrumb back to the parent, isolated timeline, isolated `Files` tab, and direct reply bar.
  - **Why A + C works so well together**: Both views read the exact same parent/child task model and navigate to the exact same destination, so there is **no duplicated UI or extra backend complexity** — you get home-screen visibility when you want it and focused, noise-free messaging when you reply.
- **Confirmed — File Entry Points (`Option 1`)**:
  - Clean segmented sub-tabs inside `TaskDetail`: **`Timeline` | `Sub-agents` | `Files`** (hiding `Sub-agents` when a task has none, or showing an empty hint only when explicitly desired — see default below).
  - Tappable artifact chips inline inside `Timeline` whenever an agent produces a file (e.g., `PLAN.md`, `SPEC.md`, `auth-flow.png`).
  - A **`Preview`** / **`Open`** action on file headers inside **View changes (`TaskDiff`)** so `.md` plans/specs open rendered full-screen instead of only as raw diffs.
- **Confirmed — Supported File Types**: Rendered + raw **Markdown** (`.md`, `.markdown`), syntax-highlighted **code/text** (`.kt`, `.ts`, `.py`, `.json`, `.sql`, `.yaml`, `.xml`, `.sh`, etc.), and pinch-to-zoom **image previews** (`.png`, `.jpg`, `.jpeg`, `.webp`, `.svg` fallback).
- **Confirmed — Backend Strategy**: Extend `AgentApi` (`HttpAgentApi` + `RoutingAgentApi` + `UnauthorizedReportingAgentApi` + `FakeAgentApi`) and add interactive fake-server demo scenarios so both features work end-to-end offline today and seamlessly against a real server later.
- **Default to note (tell me if you prefer otherwise)**:
  - Sub-agent rows in **Tasks** start **collapsed** by default, except when a child is `NEEDS_YOU` while the parent isn't — then a highlighted amber pill surfaces on the parent so nothing urgent is ever hidden.
  - On `TaskDetail`, the segmented sub-tab bar shows **`Timeline`** and **`Files`** on all tasks, and adds **`Sub-agents (N)`** whenever the task has children (keeps leaf tasks ultra-clean).
  - File fetches cap maximum inline text/image preview size via centralized constants (with a clear truncation/oversized message) to prevent memory spikes on mobile.

---

## 1. Overview & Core Concept

- **What It Does**:
  - Lets users monitor, expand, inspect, and directly message specialized sub-agents spawned by a lead task (such as `architect`, `test-runner`, or `docs-writer`).
  - Lets users open and read every document, spec, plan, source file, and diagram produced or referenced by a task or sub-agent in one unified, Arabic/English bidi-aware viewer.
- **Target Audience / Persona**: Developers supervising multi-agent coding sessions from their phone who need fast triage without drowning in interleaved logs, and comfortable reading Markdown plans/specs or architecture diagrams on the go.
- **Key Value**: Turns Rafiq from a flat single-task log viewer into a true multi-agent cockpit with zero extra bottom-navigation clutter and full compatibility with existing Night Desk / Day Desk themes and RTL Arabic layouts.

---

## 2. User Experience & Visual Design

### Key User Flows

1. **Monitoring & Messaging a Sub-Agent (from Tasks tab — C)**:
   - User sees parent task card (`Refactor Auth Flow`) with a compact pill: `2 sub-agents` (and an amber dot if any child needs attention).
   - Tap the `▾` toggle pill (`48.dp` target) to smoothly expand indented child rows connected by an RTL-aware vertical tree rail.
   - Tap a child row (e.g., `test-runner`) → navigates directly to `TaskDetail(childId)` with a subtle parent breadcrumb chip (`← Refactor Auth Flow`) so context is never lost.
   - Reply directly inside that sub-agent's composer without disturbing the parent task's thread.
2. **Delegating / Drilling In (from Parent Task Detail — A)**:
   - Parent task shows a segmented sub-tab bar: **`Timeline`** | **`Sub-agents (2)`** | **`Files (4)`**.
   - `Timeline` displays delegation milestones and tappable artifact chips inline as agents produce files.
   - `Sub-agents (2)` lists drill-in cards with breathing status dots (when `WORKING`), role label, live elapsed timer, latest summary, and quick chip for any file that child produced.
   - Tapping a card opens the child's focused `TaskDetail` screen (and the child can also spawn its own sub-agents or artifacts recursively).
3. **Opening Plans, Specs, Code & Images (Option 1)**:
   - User opens a file from **three natural entry points**:
     1. Parent or sub-agent **`Files`** sub-tab (grouped/filterable by `All`, `Docs`, `Code`, `Images`, showing filename, type badge, author agent, size, and relative timestamp).
     2. Inline **artifact chip** inside the task `Timeline` or `Sub-agent` card.
     3. **`Preview`** action on file headers inside **View changes (`TaskDiff`)**.
   - Tapping opens the full-screen **`TaskFileViewer`** screen:
     - **Markdown (`.md`)**: Segmented **`Rendered` | `Raw`** toggle, copy button, automatic per-block RTL/LTR direction (`BidiDirectionBlock`), headings/lists/fenced code blocks styled with theme tokens.
     - **Code / Text**: Always strictly LTR monospace, line numbers, horizontal scroll without wrapping, reusing `DiffSyntaxHighlighter`, plus copy action.
     - **Images (`.png`, `.jpg`, `.webp`)**: Authenticated byte fetch with smooth pinch-to-zoom, double-tap zoom, pan gestures, dimensions/size chip, and safe fallback card for unsupported or oversized binary formats.

### Visual Identity & Theme

- **Token Fidelity**: Zero hardcoded hex colors, timings, magic numbers, or copy. Every accent, surface, hairline sheen, border, syntax tint, spacing value, and duration comes from existing centralized tokens (`AppThemeTokens`, `RafiqDimens`, `RafiqMotionTokens`, `strings.xml` / `values-ar/strings.xml`).
- **Aesthetic Continuity**:
  - Tree rails and sub-agent cards reuse Rafiq's rounded RTL-aware accent stripe (`rafiqAccentStripe`), hairline top sheen (`rafiqTopSheen`), and `BreathingStatusDot` on active children.
  - Segmented sub-tabs use subtle surface elevation + primary accent indicator matching the existing `TaskFilterRow` tone.
  - Bilingual English + Arabic strings added in lockstep; code blocks, paths, filenames, and line numbers stay cleanly LTR even in Arabic.

### Interactive Feedback & Motion

- **Respects `LocalReducedMotion`**: All expand/collapse animations, sub-tab crossfades, breathing dots, and press scales automatically fall back to calm fades or instant states when **Reduce motion** or system animator scale is active.
- **Loading, Empty & Error States**:
  - Shimmer skeleton rows while fetching artifact lists or file contents (`rafiqShimmer()`).
  - Friendly empty state inside `Files` when a task has not generated any artifacts yet.
  - Clear retryable error banners for network/404/timeout failures, and an explicit size-limit notice for oversized files or binary formats.
  - Copy feedback transitions cleanly (`Copy` → `Copied ✓`) using existing motion timing tokens.
- **Accessibility**: Minimum `48.dp` touch targets on tree toggles, sub-tabs, file rows, and copy/zoom controls; explicit `contentDescription` labels on tree carets, parent breadcrumbs, file badges, and image zoom controls; consistent `snake_case` `testTag`s for automated UI verification.

---

## 3. Key Product Decisions & Trade-Offs

- **Model Sub-Agents as First-Class `Task` Records with `parentTaskId` & `agentRole`**
  - *Chosen Approach*: Add optional nullable `parentTaskId` and `agentRole` fields to the existing `Task` model rather than introducing a separate parallel `SubAgent` entity.
  - *Why*: Reuses existing task states (`WORKING`, `NEEDS_YOU`, `DONE`, `FAILED`, etc.), approvals, costs, diffs, live SSE/polling sync, Room caching, and the entire `TaskDetail` screen with minimal surface area.
  - *Alternatives Considered*: Separate `SubAgent` table and chat screen — rejected because it would duplicate sync logic, approval routing, diff viewing, and cost tracking.
- **Non-Destructive Room Schema Migration (`v1 → v2`)**
  - *Chosen Approach*: Add nullable `parentTaskId` and `agentRole` columns with an explicit `Migration(1, 2)` and an index on `parentTaskId` while keeping `exportSchema = true`.
  - *Why*: Preserves existing cached tasks and messages on upgrade without wiping local data.
- **Dedicated `artifacts` + `file` Read Endpoints (with Safe Path Validation)**
  - *Chosen Approach*: Add `taskArtifacts(taskId)` returning lightweight metadata (`TaskArtifact`: path, kind, mimeType, sizeBytes, createdByAgent, updatedAt) and `taskFile(taskId, path)` returning `TaskFileContent` (UTF-8 text, base64/binary indicator, truncation flag, MIME type) with strict client/URL path-segment encoding and a configurable byte cap.
  - *Why*: Keeps timeline payloads small while letting users inspect both generated docs (e.g., `PLAN.md`) and repo files referenced in diffs or approvals. For authenticated images, fetch bytes via the existing `OkHttpClient` (bearing auth token + cleartext guard) rather than exposing unauthenticated URLs.
- **Reuse Existing Diff Syntax Highlighter & Markdown Renderer**
  - *Chosen Approach*: Extract/reuse `MarkdownText`, `BidiDirectionBlock`, and `DiffSyntaxHighlighter` inside the new file viewer.
  - *Why*: Guarantees visual consistency between Timeline, Diff, and File Viewer, and keeps APK size lean with zero new Maven dependencies.
- **Inline Sub-Tab Navigation Over a 5th Bottom Nav Tab**
  - *Chosen Approach*: `Timeline | Sub-agents | Files` segmented bar inside `TaskDetail`.
  - *Why*: Preserves Rafiq's clean 4-tab bottom bar on compact phones and keeps files and sub-agents anchored to their owning task.
- **Test Compatibility Guarantee**
  - *Chosen Approach*: Keep all new fields on `Task` and `AgentApi` methods backward-compatible (nullable defaults / default implementations where appropriate so existing test fakes remain stable), and add dedicated unit/Robolectric tests for tree grouping, Room migration, file classification, and viewer states.

---

## 4. Technical Architecture & Data Strategy *(Technical Reference)*

### System & Navigation Flow

```text
┌──────────────────────────────────────────────────────────────────────┐
│                         AgentApi Contract                            │
│  • Existing task/diff/chat/event endpoints                           │
│  • Task gains optional: parent_task_id, agent_role                   │
│  • New: taskArtifacts(taskId) → List<TaskArtifact>                   │
│  • New: taskFile(taskId, path) → TaskFileContent                     │
│  • New: taskFileBytes(taskId, path) → ByteArray (auth image fetch)   │
└───────────────┬───────────────────────────────────┬──────────────────┘
                │                                   │
                ▼                                   ▼
   ┌────────────────────────┐          ┌────────────────────────┐
   │  HttpAgentApi (live)   │          │  FakeAgentApi (demo)   │
   │  • Safe query/path     │          │  • Multi-agent auth    │
   │    encoding + size cap │          │    refactor scenario   │
   │  • Authed byte fetch   │          │  • PLAN.md, SPEC.md,   │
   │    for image previews  │          │    code, PNG diagram   │
   └────────────┬───────────┘          └────────────┬───────────┘
                └─────────────────┬─────────────────┘
                                  ▼
                  ┌───────────────────────────────┐
                  │ SyncRepository + Room DB (v2) │
                  │ • Migration(1→2): parentTaskId│
                  │   & agentRole + index         │
                  │ • Event kind: task.artifact   │
                  └───────────────┬───────────────┘
                                  │
          ┌───────────────────────┼───────────────────────┐
          ▼                       ▼                       ▼
┌───────────────────┐   ┌───────────────────┐   ┌───────────────────┐
│   TasksScreen     │   │  TaskDetailScreen │   │  TaskDiffScreen   │
│  (Option C Tree)  │   │  (A + Option 1)   │   │  (Preview action) │
│                   │   │                   │   │                   │
│ • Parent rows +   │   │ • Parent crumb    │   │ • Preview button  │
│   sub-agent pill  │   │ • Sub-tabs:       │   │   on diff headers │
│ • Collapsed by    │   │   Timeline |      │   │   opens file in   │
│   default; child  │   │   Sub-agents(N) | │   │   full viewer     │
│   urgency badge   │   │   Files(M)        │   │                   │
│ • Tap child ──────┼──►│ • Drill-in card   │   │                   │
└───────────────────┘   │   opens child     │   └─────────┬─────────┘
                        │ • Inline artifact │             │
                        │   chips in log    │             │
                        └─────────┬─────────┘             │
                                  └───────────┬───────────┘
                                              ▼
                              ┌───────────────────────────────┐
                              │     TaskFileViewerScreen      │
                              │  Route: TaskFile(taskId, path)│
                              │  • MD: Rendered / Raw toggle  │
                              │    + BidiDirectionBlock       │
                              │  • Code: LTR mono + line nums │
                              │    + DiffSyntaxHighlighter    │
                              │  • Image: pinch/pan + zoom    │
                              │  • Copy, retry & size guard   │
                              └───────────────────────────────┘
```

### Data Model & State Strategy

- **Extended Contract Models**:
  - `Task`: add `parentTaskId: String? = null` and `agentRole: String? = null`.
  - `ArtifactKind`: `MARKDOWN`, `CODE`, `IMAGE`, `BINARY` (derived safely from server metadata or extension fallback).
  - `TaskArtifact`: `path`, `title?`, `kind`, `mimeType?`, `sizeBytes`, `createdByAgent?`, `updatedAt`.
  - `TaskFileContent`: `path`, `kind`, `mimeType`, `textContent?`, `sizeBytes`, `truncated`, `isBinary`.
  - `EventKinds.TASK_ARTIFACT = "task.artifact"`: lets agents emit live artifact notifications into the task timeline so inline chips appear in real time without manual refresh.
- **Persistent Cache (Room v2)**:
  - Add nullable `parentTaskId` and `agentRole` columns to the `tasks` table with a safe `Migration(1, 2)` and an index on `parentTaskId`.
  - Keep artifact listings and file content cached lightly in memory per open screen (avoiding bloating SQLite with multi-megabyte source files or images).
- **Navigation Routes**:
  - Reuse existing `TaskDetail(taskId)` for both parent and sub-agent tasks (breadcrumb back automatically reflects `parentTaskId`).
  - Add `TaskFile(taskId: String, path: String)` destination for the unified document/code/image viewer.
- **Centralized Configuration & Tokens**:
  - Add file preview limits (max text bytes, max image bytes, zoom min/max bounds), tree indentation width, sub-tab heights, and file-type badge dimensions to `RafiqDimens` / viewer config constants — zero magic numbers inside composables.

### Interactive Component & State Mapping

| User Action | State / Navigation Effect | Error & Edge Handling |
| :--- | :--- | :--- |
| Tap `N sub-agents` toggle on parent card in **Tasks** | Updates `expandedParentIds: Set<String>` in `TasksViewModel`; smoothly expands/collapses indented child rows | If a child is `NEEDS_YOU` while collapsed, amber pill remains visible on parent |
| Tap child row in **Tasks** tree or drill-in card in **Sub-agents** tab | Navigates to `TaskDetail(childId)`; loads child timeline, files, and parent summary title | If parent metadata is missing locally, safely omits breadcrumb label |
| Tap `Timeline` / `Sub-agents` / `Files` sub-tab in **TaskDetail** | Updates `selectedTab` in `TaskDetailViewModel`; triggers lazy `taskArtifacts(taskId)` fetch on first `Files` visit | Shows shimmer skeleton while loading; empty card if 0 files; retry button on failure |
| Tap inline artifact chip, **Files** row, or **Diff** `Preview` | Navigates to `TaskFile(taskId, path)` and fetches text or authenticated image bytes | Path-encodes safely, blocks path traversal strings, surfaces truncated/oversized/binary notices |
| Toggle `Rendered` / `Raw` on Markdown file | Switches local `showRaw` state in `TaskFileViewerViewModel` without re-fetching | Preserves scroll readability & bidi rules in both modes |
| Pinch / double-tap / reset zoom on image | Updates local `scale` & `offset` transform bounded by centralized zoom tokens | Decodes safely off the main thread; falls back to metadata notice if unsupported |
| Tap **Copy** inside file viewer | Copies file text (or path for images) to clipboard and shows timed confirmation label | Disabled while loading or for binary/empty content |

### Built-In Demo Scenario & Verification Plan

- Add a new fake-server scenario (**Multi-Agent + Artifacts**) demonstrating:
  - A parent task (`Refactor Auth Flow`) with two sub-agents (`architect` — `DONE`, produced `PLAN.md`, `SPEC.md`, and an inline generated PNG architecture diagram; `test-runner` — `NEEDS_YOU`, produced `AuthService.kt` + failing test note).
  - Real-time `task.artifact` event emission so inline timeline chips appear dynamically.
  - Arabic + English mixed Markdown spec so RTL/LTR bidi switching is testable immediately in-app.
- Verify after implementation with `compile_applet` and `./gradlew :app:testDebugUnitTest --no-daemon --console=plain`, adding targeted JVM/Robolectric tests for:
  - Parent/child tree grouping, collapse/expand, and attention rollup in `TasksViewModel` / `TasksScreen`.
  - Room `v1 → v2` migration preserving existing rows.
  - `TaskTimelineMapper` handling `task.artifact` events.
  - `TaskFileViewer` rendering Markdown (Rendered + Raw + RTL), syntax-highlighted code (LTR), image preview state, oversized/binary fallback, and path safety.
