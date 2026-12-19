# Hybrid Chat Assistant & BYOK Provider Support

Add an optional, user-controlled **BYOK (Bring Your Own Key) AI Assistant** inside Rafiq's Chat tab alongside the existing **Server Coordinator** mode. Users can plug in their own OpenAI-compatible (OpenAI, OpenCode Go, OpenRouter, Ollama, etc.) or Anthropic API credentials and ask the assistant in natural language (English or Arabic) to inspect tasks, diffs, files, agents, costs, or trigger and schedule app actions—always gated by inline confirmation cards and existing security controls.

## User Review & Critical Decisions

> [!IMPORTANT]
> Confirmed choices from our discussion are locked in below. Review the two remaining defaults before approving so we can build straight away.

- **Confirmed — Hybrid Architecture (Option C):** Existing **Server Coordinator** chat stays the default mode; an optional **BYOK Assistant** mode runs directly from the app against the same backend tools when configured.
- **Confirmed — Dual Provider Adapters:** Built directly on existing networking and serialization libraries with zero heavy third-party AI SDKs:
  - **OpenAI-compatible** (`/chat/completions` with configurable base URL, model ID, and API key — covering OpenAI, OpenCode Go, OpenRouter, Groq, Ollama, LM Studio, vLLM).
  - **Anthropic native** (`/v1/messages` with `x-api-key`, `anthropic-version: 2023-06-01`, and native `tool_use` / `tool_result` blocks).
- **Confirmed — Recommended Safety & Scheduling Defaults:**
  - Read-only tools run automatically; action tools (`start`, `cancel`, `mark done`, `schedule`, `revoke`) show an inline **Confirm / Cancel** card in Chat; `approve` decisions always require explicit user confirmation and respect the existing **Confirm before approve** device-lock prompt.
  - Local **WorkManager** scheduling runs tasks when due (labeled "Runs on this phone" so expectations are clear), backed by optional contract hooks for future server-side scheduling.
- **Default to Confirm — Separate BYOK Chat History:** BYOK Assistant messages, tool-call logs, and confirmation cards are stored separately from Server Coordinator chat history so server sync sequences (`lastSeq`) and server-side transcripts are never polluted or overwritten. *(Alternative: merge into one shared thread.)*
- **Default to Confirm — No Background Key Validation Calls:** API keys are sent only to the exact provider URL the user configures, never to the paired Rafiq server, never logged, and cleared immediately on "Remove key" or "Forget this server".

## 1. Overview & Core Concept

- **What It Does:** Upgrades the Chat tab with a lightweight mode switcher (`Coordinator` | `Assistant`) once a BYOK provider is set up. In `Assistant` mode, users can converse in English or Arabic and delegate everyday Rafiq actions—checking status, summarizing diffs or logs, inspecting available agents/repos/costs, starting or scheduling tasks, cancelling work, or reviewing pending approvals—without leaving Chat.
- **Target Audience / Persona:** Self-hosted developers monitoring and steering coding agents (`dsh`, `claude-code`, etc.) from their phone who want hands-free orchestration using their own LLM subscriptions or local models.
- **Key Value:** Immediate, private, provider-agnostic control over the entire app without waiting on server-side LLM orchestration or locking into a single AI vendor.

## 2. User Experience & Visual Design

- **Key User Flows:**
  1. **Configure Provider (`Settings > AI Provider`):** User chooses a preset (**OpenAI**, **OpenCode Go**, **OpenRouter**, **Ollama (debug/local)**, **Anthropic**, or **Custom OpenAI-compatible**), enters the base URL (pre-filled for presets), model ID, and API key (masked with show/hide toggle), optionally sets a default Chat mode, and taps **Test connection** to verify credentials before saving.
  2. **Switch Modes in Chat:** When a provider is configured, a compact two-pill toggle sits cleanly under the Chat header (`Coordinator` | `Assistant`) plus a subtle model badge (e.g., `kimi-k3` or `claude-sonnet-4-5`) and a **Clear thread** action in `Assistant` mode.
  3. **Natural Language Requests & Tool Transparency:** User types a request (e.g., *"Which tasks need me?"* or *"جدول مهمة لإصلاح الاختبارات غداً الساعة 9"*). Read-only tools execute automatically and display compact collapsible tool status chips (`Running` → `Done` / `Failed`) directly in the reply turn before the assistant's markdown answer renders.
  4. **Safe Action Confirmation Cards:** When the assistant proposes an action (`start_task`, `cancel_task`, `mark_done`, `schedule_task`, `cancel_scheduled_task`, `revoke_device`, or `decide_approval`), the loop pauses and displays a styled inline confirmation card summarizing the exact parameters. Tapping **Confirm** (or **Approve / Deny** for approvals, triggering device lock if enabled) executes the action and reports the real result back to the assistant.
  5. **Manage Scheduled Tasks:** Users can ask the assistant to list or cancel scheduled tasks, or open a compact **Scheduled** section inside Settings/Tasks to inspect upcoming runs, run status (`Scheduled`, `Running`, `Completed`, `Failed`, `Cancelled`), and cancel them manually.
  6. **Stop & Error Recovery:** While streaming/looping, the send button becomes a **Stop** button. Errors (401 invalid key, 403 tier restriction such as OpenCode Go free-tier limitation, 429 rate limit, timeout, network offline, cleartext blocked in release) surface in plain English and Arabic with a **Retry** action.

- **Visual Identity & Theme:**
  - *Aesthetic Direction:* Consistent with Rafiq's **Night Desk** (dark slate terminal) / **Day Desk** (warm paper light) / **System dynamic** utilitarian coding aesthetic—no separate flashy "AI chatbot" gradients or purple themes.
  - *Color Palette & Mood:* Reuses centralized semantic theme tokens (`background`, `surface`, `surfaceElevated`, `border`, `primary` / `primaryContainer`, `warning` / `warningContainer` for pending confirmations, `danger` / `dangerContainer` for destructive actions like cancel/revoke/deny, `text`, `mutedText`).
  - *Typography & Hierarchy:* Existing app typography pairs clean body text with monospace styling strictly for URLs, model IDs, tool names, and JSON payloads. Automatic per-block RTL/LTR detection via existing bidirectional Markdown rendering.
  - *Component Styling & Layout:* Material 3 `Surface` cards with subtle top sheen, accent side stripes on confirmation cards (amber for approval/pending, danger for cancel/revoke, primary for start/schedule), `48.dp` minimum touch targets on every chip, icon button, and action button, and adaptive `maxWidth` centering on tablets/foldables.

- **Interactive Feedback & Motion:**
  - Animated transitions between `Coordinator` and `Assistant` threads (respecting **Reduce motion**).
  - Subtle shimmer/typing pulse while waiting on the LLM or executing a tool; haptic feedback on confirm/deny actions; brief confirmation toast when keys are saved, removed, or a task is scheduled.
  - Helpful empty state in `Assistant` mode with 3–4 tappable bilingual starter prompts (e.g., *"What needs my attention?"*, *"List available agents"*, *"Show last 7 days cost"*).

## 3. Key Product Decisions & Trade-Offs

- **Lightweight Custom HTTP Adapters vs. Heavy Vendor SDKs:**
  - *Chosen Approach:* Small provider interface over existing `OkHttp` + `kotlinx.serialization` with two clean adapters (OpenAI-compatible and Anthropic native).
  - *Why:* Keeps APK size small, works uniformly across OpenCode Go, OpenRouter, Ollama, OpenAI, and Anthropic without vendor version churn, and shares existing security interceptors (cleartext guard, timeouts, redacted logging).
  - *Alternatives Considered:* Official OpenAI/Anthropic/Firebase AI SDKs add heavy transitive dependencies, don't cleanly unify arbitrary OpenAI-compatible endpoints like OpenCode Go, or require cloud provisioning.
- **On-Device Encrypted Storage for BYOK Keys:**
  - *Chosen Approach:* Dedicated AES-GCM Android Keystore-encrypted preferences store (separate alias from pairing session).
  - *Why:* Prevents plaintext key storage on disk, keeps API keys strictly off the Rafiq server, and guarantees keys are never leaked into diagnostics or logs.
  - *Alternatives Considered:* Storing keys on the paired server belongs to Option A (server-side agent), which requires server changes first.
- **Hard Safety Boundary on Approvals & Destructive Tools:**
  - *Chosen Approach:* Split tools into **read-only (auto-run)**, **mutating actions (inline confirm card)**, and **approvals (explicit Approve/Deny + optional device lock)**.
  - *Why:* Prevents prompt injection from untrusted task outputs, diffs, or file contents from silently approving dangerous commands or cancelling live work.
  - *Alternatives Considered:* Full autonomous execution without confirmation creates unacceptable risk when the LLM reads untrusted repository content.
- **Local WorkManager Scheduling + Server-Ready Contract:**
  - *Chosen Approach:* Persist scheduled tasks locally in Room (non-destructive migration `v2 → v3`) and dispatch them via Android `WorkManager`, while reserving optional server-side schedule hooks in the API contract.
  - *Why:* Delivers real working scheduling today without breaking compatibility with existing servers, while keeping a clean upgrade path to PC-side cron later.
  - *Alternatives Considered:* Wait until the server implements scheduling endpoints (leaves users without the feature today).
- **Cleartext & Privacy Guardrails:**
  - *Chosen Approach:* Enforce HTTPS for all provider endpoints in release builds; allow local HTTP (e.g., Ollama on `10.0.2.2`, `localhost`, or LAN IPv4) only in debug builds via the existing network policy. Keep **tool result truncation** (e.g., capping diff/file content sent to the LLM) and **max 6 tool turns per user message** to control cost and latency.

## 4. Technical Architecture & Data Strategy *(Technical Reference)*

- **Architecture & Component Diagram:**

```
┌──────────────────────────────────────────────────────────────────────┐
│                         UI Layer (Compose M3)                        │
│  ┌───────────────────────┐   ┌────────────────────────────────────┐  │
│  │  Chat Screen          │   │  Settings > AI Provider            │  │
│  │  [Coordinator|Assist] │   │  Preset · BaseURL · Model · Key    │  │
│  │  Tool chips           │   │  Test connection · Default mode    │  │
│  │  Confirm/Approve card │   └─────────────────┬──────────────────┘  │
│  └──────────┬────────────┘                     │                     │
│             │                                  ▼                     │
│  ┌──────────▼─────────────────────────────────────────────────────┐  │
│  │          Assistant ViewModel / Orchestrator                    │  │
│  │  Loop (max 6 turns) · Stop/Retry · Pending confirmations       │  │
│  └───┬──────────────────────────┬──────────────────────────────┬──┘  │
└──────┼──────────────────────────┼──────────────────────────────┼─────┘
       │                          │                              │
       ▼                          ▼                              ▼
┌─────────────────┐    ┌──────────────────────┐    ┌───────────────────┐
│ Provider Router │    │   App Tool Registry  │    │  Encrypted BYOK   │
│ (LlmClient)     │    │  Read (auto)         │    │  Credential Store │
│ ├─ OpenAI-compat│    │  Action (confirm)    │    │  (Keystore        │
│ └─ Anthropic    │    │  Approve (lock gate) │    │   AES-GCM)        │
└────────┬────────┘    └────┬────────────┬────┘    └───────────────────┘
         │                  │            │
         ▼                  ▼            ▼
  External LLM API     Paired Server   Local Room (v3) + WorkManager
  (HTTPS / debug LAN)  (AgentApi)      (Assistant history & schedules)
```

- **Data Model & State:**
  - **AI Provider Config (encrypted):** `providerKind` (`OPENAI_COMPAT` | `ANTHROPIC`), `presetId`, `baseUrl`, `model`, `apiKey`, `defaultChatMode` (`COORDINATOR` | `ASSISTANT`), `maxOutputTokens`.
  - **Assistant Thread Storage (Room v3, isolated from server sync):**
    - `assistant_messages`: `id`, `role` (`user` | `assistant` | `tool`), `text`, `toolCallId`, `toolName`, `toolArgsJson`, `toolStatus` (`running` | `awaiting_confirmation` | `confirmed` | `cancelled` | `done` | `failed`), `createdAt`.
  - **Scheduled Tasks Storage (Room v3):**
    - `scheduled_tasks`: `id`, `title`, `prompt`, `agent`, `repo`, `runAtEpochMs`, `workManagerId`, `status` (`scheduled` | `running` | `completed` | `failed` | `cancelled`), `createdTaskId`, `errorMessage`, `createdAt`.
  - **Non-Destructive Migration (`v2 → v3`):** Preserves all existing tasks, sub-agents, approvals, chat messages, and events; adds only the two new tables and indices (schema exported).

- **Interactive Component & State Mapping:**
  - *Provider Setup:* Input validation checks valid URL scheme (HTTPS in release, debug LAN allowed per network policy), non-blank model ID, and optional key for local Ollama vs. required key for cloud presets. **Test connection** sends a minimal 1-token / lightweight probe and displays plain-language status (OK, 401 invalid key, 403 tier restricted, unreachable, wrong path).
  - *Assistant Turn Loop:* User submit → persist user message → send bounded recent context + tool schemas to active `LlmClient` → for each returned tool call:
    - Read-only tool → execute immediately against `AgentApi` / scheduled store → persist result → continue loop (up to 6 turns).
    - Mutating / Approval tool → persist card in `awaiting_confirmation` state → pause loop and wait for explicit user tap.
  - *Confirmation Resolution:* User taps **Confirm** (or **Approve** with device-lock verification when enabled) → run real action → update card state → append tool result and ask the LLM for a concise follow-up summary. **Cancel / Deny** skips execution and records the decision cleanly.
  - *Scheduled Execution:* `WorkManager` one-time worker checks session state, calls `AgentApi.startTask(...)`, triggers cache refresh, and updates the schedule row to `completed` (with `createdTaskId` link) or `failed` (with error message).
  - *Error & Revocation Handling:* Any `401 unauthorized` from `AgentApi` during tool execution still triggers the app-wide unauthorized banner; LLM provider errors stay scoped to the Assistant thread without disrupting server sync.

- **Key Integrations & Provider Details:**
  - **OpenAI-compatible:** `POST {baseUrl}/chat/completions` with `Authorization: Bearer <key>`, `tools` (OpenAI function schema), and `tool_calls` response parsing. Default presets include OpenAI (`https://api.openai.com/v1`), OpenCode Go (`https://opencode.ai/inference/openai/v1`), OpenRouter (`https://openrouter.ai/api/v1`), and Ollama (`http://10.0.2.2:11434/v1` in debug).
  - **Anthropic native:** `POST {baseUrl}/v1/messages` (default `https://api.anthropic.com`) with `x-api-key`, `anthropic-version: 2023-06-01`, `tools` (`input_schema`), and `tool_use` / `tool_result` message blocks.
  - **Safety Against Prompt Injection:** System prompt explicitly treats all tool outputs (task titles, diffs, file contents, logs) as untrusted data and instructs the model never to bypass confirmation cards or disclose secrets.
  - **Verification Strategy:** Unit tests with `MockWebServer` for both OpenAI-compatible (including error codes 401/403/429 and multi-step tool calls) and Anthropic native (`x-api-key`, `tool_use`/`tool_result` round-trip); unit tests for encrypted credential storage, tool permission classification, Room `v2 → v3` migration, and local scheduler state transitions; Compose UI tests for mode switching, tool status chips, inline confirmation/approval cards, and bilingual RTL layout.
