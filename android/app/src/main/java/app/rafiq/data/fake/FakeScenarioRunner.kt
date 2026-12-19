package app.rafiq.data.fake

import app.rafiq.core.contracts.ApiException
import app.rafiq.core.contracts.Approval
import app.rafiq.core.contracts.ApprovalKind
import app.rafiq.core.contracts.ApprovalState
import app.rafiq.core.contracts.ArtifactKind
import app.rafiq.core.contracts.ChatMessage
import app.rafiq.core.contracts.DiffFile
import app.rafiq.core.contracts.EventKinds
import app.rafiq.core.contracts.Location
import app.rafiq.core.contracts.Task
import app.rafiq.core.contracts.TaskArtifact
import app.rafiq.core.contracts.TaskDiff
import app.rafiq.core.contracts.TaskState
import app.rafiq.data.RafiqLog
import app.rafiq.data.SyncRepository
import app.rafiq.domain.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.temporal.ChronoUnit

enum class FakeScenario {
    BUSY_DAY,
    ARABIC_AND_ENGLISH,
    BIG_DIFF,
    APPROVAL_STORM,
    DISCONNECTS,
    SERVER_REVOKED_ME,
    MULTI_AGENT_ARTIFACTS,
}

data class ScenarioRunnerState(
    val runningScenario: FakeScenario? = null,
    val lastCompletedScenario: FakeScenario? = null,
    val lastError: String? = null,
)

class FakeScenarioRunner(
    private val backend: FakeBackendState,
    private val syncRepository: SyncRepository,
    private val settingsRepository: SettingsRepository,
    private val log: RafiqLog,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val stepDelayMs: Long = 180L,
    private val stormStepDelayMs: Long = 500L,
    private val disconnectIntervalMs: Long = 20_000L,
    private val onScenarioReset: () -> Unit = {},
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private var activeJob: Job? = null

    private val _state = MutableStateFlow(ScenarioRunnerState())
    val state: StateFlow<ScenarioRunnerState> = _state.asStateFlow()

    fun runAsync(scenario: FakeScenario): Job? {
        activeJob?.cancel()
        val job = scope.launch {
            run(scenario)
        }
        activeJob = job
        return job
    }

    suspend fun run(scenario: FakeScenario) {
        val currentSettings = settingsRepository.settings.first()
        if (!currentSettings.useFakeServer) {
            log.warn(TAG, "Ignored scenario $scenario because useFakeServer is false")
            return
        }

        _state.value = ScenarioRunnerState(runningScenario = scenario)
        log.info(TAG, "Resetting fake server and starting scenario: $scenario")

        syncRepository.clearCacheForReset()
        backend.clearAll()
        onScenarioReset()

        try {
            when (scenario) {
                FakeScenario.BUSY_DAY -> playBusyDay()
                FakeScenario.ARABIC_AND_ENGLISH -> playArabicAndEnglish()
                FakeScenario.BIG_DIFF -> playBigDiff()
                FakeScenario.APPROVAL_STORM -> playApprovalStorm()
                FakeScenario.DISCONNECTS -> playDisconnects()
                FakeScenario.SERVER_REVOKED_ME -> playServerRevokedMe()
                FakeScenario.MULTI_AGENT_ARTIFACTS -> playMultiAgentArtifacts()
            }
            _state.value = ScenarioRunnerState(
                runningScenario = null,
                lastCompletedScenario = scenario,
            )
            log.info(TAG, "Completed scenario: $scenario")
        } catch (c: CancellationException) {
            _state.value = ScenarioRunnerState(runningScenario = null)
            throw c
        } catch (e: ApiException) {
            _state.value = ScenarioRunnerState(
                runningScenario = null,
                lastCompletedScenario = scenario,
                lastError = "${e.httpStatus} ${e.code}: ${e.message}",
            )
            log.warn(TAG, "Scenario $scenario raised ApiException(${e.httpStatus} ${e.code})")
        } catch (t: Throwable) {
            _state.value = ScenarioRunnerState(
                runningScenario = null,
                lastError = t.message ?: t::class.simpleName,
            )
            log.error(TAG, "Scenario $scenario failed", t)
        }
    }

    private suspend fun playBusyDay() {
        syncRepository.refresh()

        val now = Instant.now()
        val tasks = listOf(
            Task(
                id = "busy_1",
                title = "Implement OAuth token rotation",
                state = TaskState.WORKING,
                agent = "claude-code",
                repo = "~/projects/rafiq-server",
                branch = "feat/token-rotation",
                createdAt = now.minus(40, ChronoUnit.MINUTES).toString(),
                updatedAt = now.minus(1, ChronoUnit.MINUTES).toString(),
                costUsd = 0.64,
            ),
            Task(
                id = "busy_2",
                title = "Refactor database pool settings",
                state = TaskState.NEEDS_YOU,
                agent = "dsh",
                repo = "~/projects/rafiq-server",
                branch = "fix/pg-pool",
                createdAt = now.minus(35, ChronoUnit.MINUTES).toString(),
                updatedAt = now.minus(2, ChronoUnit.MINUTES).toString(),
                needsYouReason = "Approve schema config edit",
                costUsd = 0.31,
            ),
            Task(
                id = "busy_3",
                title = "Run nightly cleanup migration",
                state = TaskState.BLOCKED,
                agent = "dsh",
                repo = "~/projects/rafiq-ops",
                branch = "ops/cleanup",
                createdAt = now.minus(90, ChronoUnit.MINUTES).toString(),
                updatedAt = now.minus(15, ChronoUnit.MINUTES).toString(),
                needsYouReason = "Blocked by missing staging lock",
                costUsd = 0.14,
            ),
            Task(
                id = "busy_4",
                title = "Add WebSocket heartbeat frame",
                state = TaskState.DONE,
                agent = "claude-code",
                repo = "~/projects/rafiq-server",
                branch = "main",
                createdAt = now.minus(180, ChronoUnit.MINUTES).toString(),
                updatedAt = now.minus(60, ChronoUnit.MINUTES).toString(),
                summary = "Added 30s ping/pong frames with timeout cleanup.",
                costUsd = 0.22,
            ),
            Task(
                id = "busy_5",
                title = "Build Docker release image",
                state = TaskState.FAILED,
                agent = "dsh",
                repo = "~/projects/rafiq-ops",
                branch = "release/v0.4",
                createdAt = now.minus(120, ChronoUnit.MINUTES).toString(),
                updatedAt = now.minus(45, ChronoUnit.MINUTES).toString(),
                summary = "Exit code 1: cargo build failed on musl target.",
                costUsd = 0.19,
            ),
            Task(
                id = "busy_6",
                title = "Experiment with legacy XML parser",
                state = TaskState.CANCELLED,
                agent = "claude-code",
                repo = "~/projects/rafiq-android",
                branch = "spike/xml",
                createdAt = now.minus(240, ChronoUnit.MINUTES).toString(),
                updatedAt = now.minus(200, ChronoUnit.MINUTES).toString(),
                costUsd = 0.05,
            ),
        )

        for (task in tasks) {
            backend.upsertTaskAndEmit(task, EventKinds.TASK_CREATED)
            delayStep()
        }

        val longRawInput = buildString(6000) {
            val prefix = "psql -d rafiq -c \"-- long diagnostic batch payload -- "
            append(prefix)
            while (length < 5999) {
                append("SELECT seq, kind FROM events WHERE task_id = 'busy_2'; ")
            }
        }.take(5999) + "\""

        val approvals = listOf(
            Approval(
                id = "busy_appr_edit",
                taskId = "busy_2",
                agent = "dsh",
                title = "Edit 4 configuration files for pool limits",
                kind = ApprovalKind.EDIT,
                rawInput = "Apply connection pool patch across 4 config files",
                locations = listOf(
                    Location("config/prod.toml", 18),
                    Location("config/staging.toml", 18),
                    Location("internal/db/pool.go", 42),
                    Location("internal/db/pool_test.go", 11),
                ),
                state = ApprovalState.PENDING,
                createdAt = now.minus(3, ChronoUnit.MINUTES).toString(),
                expiresAt = now.plus(30, ChronoUnit.MINUTES).toString(),
            ),
            Approval(
                id = "busy_appr_exec",
                taskId = "busy_2",
                agent = "dsh",
                title = "Execute 6000-char SQL verification batch",
                kind = ApprovalKind.EXECUTE,
                rawInput = longRawInput,
                locations = listOf(Location("scripts/verify_pool.sql", 1)),
                state = ApprovalState.PENDING,
                createdAt = now.minus(2, ChronoUnit.MINUTES).toString(),
                expiresAt = now.plus(30, ChronoUnit.MINUTES).toString(),
            ),
            Approval(
                id = "busy_appr_del",
                taskId = "busy_1",
                agent = "claude-code",
                title = "Delete deprecated static token store",
                kind = ApprovalKind.DELETE,
                rawInput = "rm -rf internal/auth/legacy_tokens.go",
                locations = listOf(Location("internal/auth/legacy_tokens.go", 1)),
                state = ApprovalState.PENDING,
                createdAt = now.minus(1, ChronoUnit.MINUTES).toString(),
                expiresAt = now.plus(30, ChronoUnit.MINUTES).toString(),
            ),
        )

        for (approval in approvals) {
            backend.upsertApprovalAndEmit(approval, EventKinds.APPROVAL_REQUESTED)
            delayStep()
        }
        awaitCacheCaughtUp()
    }

    private suspend fun playArabicAndEnglish() {
        syncRepository.refresh()
        val now = Instant.now()

        val tMixed = Task(
            id = "bilingual_1",
            title = "أصلح الـ crash في MainActivity.kt",
            state = TaskState.WORKING,
            agent = "claude-code",
            repo = "~/projects/rafiq-android",
            branch = "fix/rtl-crash",
            createdAt = now.minus(10, ChronoUnit.MINUTES).toString(),
            updatedAt = now.minus(1, ChronoUnit.MINUTES).toString(),
            costUsd = 0.27,
        )
        val tArabic = Task(
            id = "bilingual_2",
            title = "ترجمة شاشات الإعدادات والموافقات إلى العربية",
            state = TaskState.DONE,
            agent = "dsh",
            repo = "~/projects/rafiq-android",
            branch = "feat/ar-l10n",
            createdAt = now.minus(30, ChronoUnit.MINUTES).toString(),
            updatedAt = now.minus(5, ChronoUnit.MINUTES).toString(),
            summary = "تم تحديث strings.xml وإضافة دعم RTL الكامل.",
            costUsd = 0.16,
        )
        val tEnglish = Task(
            id = "bilingual_3",
            title = "Verify JetBrains Mono LTR rendering inside RTL cards",
            state = TaskState.NEEDS_YOU,
            agent = "claude-code",
            repo = "~/projects/rafiq-android",
            branch = "fix/bidi-paths",
            createdAt = now.minus(15, ChronoUnit.MINUTES).toString(),
            updatedAt = now.toString(),
            needsYouReason = "تأكد من اتجاه المسارات في الشاشة العربية",
            costUsd = 0.11,
        )

        for (task in listOf(tMixed, tArabic, tEnglish)) {
            backend.upsertTaskAndEmit(task, EventKinds.TASK_CREATED)
            delayStep()
        }

        val arabicReport = """
            تم فحص الانهيار في `MainActivity.kt` وتحديد السبب في قراءة `savedInstanceState` قبل تهيئة `AppContainer`.

            ```kotlin
            override fun onCreate(savedInstanceState: Bundle?) {
                super.onCreate(savedInstanceState)
                val container = (application as RafiqApplication).container
                setContent { RafiqApp(container = container) }
            }
            ```

            الحالة: تم تطبيق الإصلاح وتشغيل `./gradlew :app:testDebugUnitTest` بنجاح.
        """.trimIndent()

        backend.emitEvent(
            kind = EventKinds.TASK_REPORT,
            taskId = tMixed.id,
            data = buildJsonObject {
                put("title", "تقرير الوكيل حول MainActivity.kt")
                put("markdown", arabicReport)
            },
        )
        delayStep()

        val messages = listOf(
            ChatMessage(
                id = "bi_msg_1",
                role = "user",
                text = "أصلح الـ crash في MainActivity.kt وتأكد من RTL",
                createdAt = now.minus(4, ChronoUnit.MINUTES).toString(),
                taskId = tMixed.id,
            ),
            ChatMessage(
                id = "bi_msg_2",
                role = "assistant",
                text = arabicReport,
                createdAt = now.minus(3, ChronoUnit.MINUTES).toString(),
                taskId = tMixed.id,
            ),
            ChatMessage(
                id = "bi_msg_3",
                role = "user",
                text = "Great, keep paths like app/src/main/java/app/rafiq/MainActivity.kt left-to-right.",
                createdAt = now.minus(2, ChronoUnit.MINUTES).toString(),
            ),
            ChatMessage(
                id = "bi_msg_4",
                role = "assistant",
                text = "تم التأكيد — جميع المسارات مثل `app/src/main/java/app/rafiq/MainActivity.kt` تُعرض LTR دائماً.",
                createdAt = now.minus(1, ChronoUnit.MINUTES).toString(),
            ),
        )

        for (msg in messages) {
            backend.addChatAndEmit(msg)
            delayStep()
        }
        awaitCacheCaughtUp()
    }

    private suspend fun playBigDiff() {
        syncRepository.refresh()
        val now = Instant.now()

        val task = Task(
            id = "bigdiff_1",
            title = "Large coordinator protocol migration (12 files)",
            state = TaskState.NEEDS_YOU,
            agent = "claude-code",
            repo = "~/projects/rafiq-server",
            branch = "feat/protocol-v2",
            createdAt = now.minus(25, ChronoUnit.MINUTES).toString(),
            updatedAt = now.toString(),
            needsYouReason = "Review 12-file diff (includes 3000-line generated schema & 400-char line)",
            costUsd = 1.24,
        )

        val long3000LinePatch = buildString {
            append("@@ -1,3 +1,3000 @@\n")
            for (i in 1..2999) {
                append("+val generatedEntry$i = \"entry_$i\"\n")
            }
        }.trimEnd('\n')

        val line400Chars = "+" + "a".repeat(399)

        val diffFiles = listOf(
            DiffFile(
                path = "internal/protocol/v2_types.go",
                status = "added",
                additions = 84,
                deletions = 0,
                patch = "@@ -0,0 +1,5 @@\n+package protocol\n+\n+type EventV2 struct {\n+    Seq int64 `json:\"seq\"`\n+}",
            ),
            DiffFile(
                path = "internal/protocol/v1_legacy.go",
                status = "deleted",
                additions = 0,
                deletions = 120,
                patch = "@@ -1,4 +0,0 @@\n-package protocol\n-\n-// Deprecated v1 framing\n-type LegacyFrame struct{}",
            ),
            DiffFile(
                path = "internal/transport/ws_stream.go",
                status = "renamed",
                additions = 18,
                deletions = 12,
                patch = "@@ -10,4 +10,4 @@\n-func NewLegacyWS() {}\n+func NewEventStream() {}",
            ),
            DiffFile(
                path = "generated/SchemaTable.kt",
                status = "modified",
                additions = 2999,
                deletions = 2,
                patch = long3000LinePatch,
            ),
            DiffFile(
                path = "internal/fixtures/long_line.txt",
                status = "modified",
                additions = 1,
                deletions = 0,
                patch = "@@ -1,1 +1,2 @@\n header\n$line400Chars",
            ),
        ) + (6..12).map { index ->
            DiffFile(
                path = "internal/handlers/handler_$index.go",
                status = "modified",
                additions = 6 + index,
                deletions = 2,
                patch = "@@ -12,3 +12,4 @@\n-oldHandler($index)\n+newHandler($index, ctx)",
            )
        }

        backend.mutex.withLock {
            backend.diffs[task.id] = TaskDiff(
                taskId = task.id,
                files = diffFiles,
                truncated = false,
            )
        }

        backend.upsertTaskAndEmit(task, EventKinds.TASK_CREATED)
        delayStep()

        backend.upsertApprovalAndEmit(
            Approval(
                id = "bigdiff_appr_1",
                taskId = task.id,
                agent = "claude-code",
                title = "Approve 12-file protocol v2 diff",
                kind = ApprovalKind.EDIT,
                rawInput = "git apply protocol_v2.patch (12 files)",
                locations = listOf(
                    Location("internal/protocol/v2_types.go", 1),
                    Location("generated/SchemaTable.kt", 1),
                ),
                state = ApprovalState.PENDING,
                createdAt = now.toString(),
                expiresAt = now.plus(30, ChronoUnit.MINUTES).toString(),
            ),
            EventKinds.APPROVAL_REQUESTED,
        )
        awaitCacheCaughtUp()
    }

    private suspend fun playApprovalStorm() {
        syncRepository.refresh()
        val now = Instant.now()

        val stormTasks = listOf(
            Task(
                id = "storm_1",
                title = "Migrate API endpoints",
                state = TaskState.WORKING,
                agent = "claude-code",
                repo = "~/projects/rafiq-server",
                branch = "feat/api-v2",
                createdAt = now.minus(10, ChronoUnit.MINUTES).toString(),
                updatedAt = now.toString(),
                costUsd = 0.35,
            ),
            Task(
                id = "storm_2",
                title = "Clean temporary build artifacts",
                state = TaskState.WORKING,
                agent = "dsh",
                repo = "~/projects/rafiq-android",
                branch = "chore/cleanup",
                createdAt = now.minus(8, ChronoUnit.MINUTES).toString(),
                updatedAt = now.toString(),
                costUsd = 0.14,
            ),
            Task(
                id = "storm_3",
                title = "Verify push webhook signatures",
                state = TaskState.WORKING,
                agent = "claude-code",
                repo = "~/projects/rafiq-server",
                branch = "feat/push-sig",
                createdAt = now.minus(5, ChronoUnit.MINUTES).toString(),
                updatedAt = now.toString(),
                costUsd = 0.21,
            ),
        )

        for (task in stormTasks) {
            backend.upsertTaskAndEmit(task, EventKinds.TASK_CREATED)
            delayStep()
        }

        val kinds = listOf(
            ApprovalKind.EDIT,
            ApprovalKind.EXECUTE,
            ApprovalKind.DELETE,
            ApprovalKind.FETCH,
        )

        for (i in 1..10) {
            val targetTask = stormTasks[(i - 1) % stormTasks.size]
            val kind = kinds[(i - 1) % kinds.size]
            backend.upsertTaskAndEmit(
                targetTask.copy(
                    state = TaskState.NEEDS_YOU,
                    needsYouReason = "Approval #$i requested",
                    updatedAt = Instant.now().toString(),
                ),
                EventKinds.TASK_UPDATED,
            )
            backend.upsertApprovalAndEmit(
                Approval(
                    id = "storm_appr_$i",
                    taskId = targetTask.id,
                    agent = targetTask.agent,
                    title = "Storm approval #$i (${kind.name.lowercase()})",
                    kind = kind,
                    rawInput = "rafiq-tool --step=$i --task=${targetTask.id}",
                    locations = listOf(Location("src/step_$i.kt", i * 3)),
                    state = ApprovalState.PENDING,
                    createdAt = Instant.now().toString(),
                    expiresAt = Instant.now().plus(15, ChronoUnit.MINUTES).toString(),
                ),
                EventKinds.APPROVAL_REQUESTED,
            )
            if (i < 10 && stormStepDelayMs > 0L) {
                delay(stormStepDelayMs)
            }
        }
        awaitCacheCaughtUp()
    }

    private suspend fun playDisconnects() {
        backend.disconnectIntervalMs = disconnectIntervalMs
        syncRepository.refresh()

        val now = Instant.now()
        val task = Task(
            id = "disc_1",
            title = "Stream resilience check (20s drop cycle)",
            state = TaskState.WORKING,
            agent = "dsh",
            repo = "~/projects/rafiq-server",
            branch = "feat/ws-resume",
            createdAt = now.minus(5, ChronoUnit.MINUTES).toString(),
            updatedAt = now.toString(),
            costUsd = 0.12,
        )

        val emitted = backend.upsertTaskAndEmit(task, EventKinds.TASK_CREATED)
        awaitSeq(emitted.seq)
        delayStep()

        // Emit the exact same event a second time to verify SyncRepository dedupes it.
        log.info(TAG, "Emitting duplicate event seq=${emitted.seq} (${emitted.id})")
        backend.emitDuplicate(emitted)
        delayStep()

        backend.upsertTaskAndEmit(
            task.copy(
                updatedAt = Instant.now().toString(),
                summary = "Resuming from lastSeq every ${disconnectIntervalMs / 1000}s.",
            ),
            EventKinds.TASK_UPDATED,
        )
        awaitCacheCaughtUp()
    }

    private suspend fun playServerRevokedMe() {
        backend.isRevoked = true
        syncRepository.refresh()
    }

    private suspend fun playMultiAgentArtifacts() {
        syncRepository.refresh()
        val now = Instant.now()

        val parentTask = Task(
            id = "ma_parent",
            title = "Refactor Auth Flow",
            state = TaskState.WORKING,
            agent = "claude-code",
            repo = "~/projects/rafiq-server",
            branch = "feat/auth-v2",
            createdAt = now.minus(28, ChronoUnit.MINUTES).toString(),
            updatedAt = now.minus(2, ChronoUnit.MINUTES).toString(),
            summary = "Coordinating architect and test-runner sub-agents for token rotation.",
            costUsd = 0.84,
        )
        val architectSub = Task(
            id = "ma_architect",
            title = "Design token rotation & keystore contract",
            state = TaskState.DONE,
            agent = "claude-code",
            repo = "~/projects/rafiq-server",
            branch = "feat/auth-v2",
            createdAt = now.minus(26, ChronoUnit.MINUTES).toString(),
            updatedAt = now.minus(9, ChronoUnit.MINUTES).toString(),
            summary = "Drafted PLAN.md, bilingual SPEC.md, and auth-flow.png diagram.",
            costUsd = 0.36,
            parentTaskId = parentTask.id,
            agentRole = "architect",
        )
        val testRunnerSub = Task(
            id = "ma_tests",
            title = "Verify AuthService refresh edge cases",
            state = TaskState.NEEDS_YOU,
            agent = "dsh",
            repo = "~/projects/rafiq-server",
            branch = "feat/auth-v2",
            createdAt = now.minus(14, ChronoUnit.MINUTES).toString(),
            updatedAt = now.minus(1, ChronoUnit.MINUTES).toString(),
            needsYouReason = "Review failing clock-skew test and approve AuthService.kt change",
            summary = "1 test failed: refresh token skew tolerance exceeded by 15s.",
            costUsd = 0.29,
            parentTaskId = parentTask.id,
            agentRole = "test-runner",
        )

        backend.upsertTaskAndEmit(parentTask, EventKinds.TASK_CREATED)
        delayStep()
        backend.upsertTaskAndEmit(architectSub, EventKinds.TASK_CREATED)
        delayStep()
        backend.upsertTaskAndEmit(testRunnerSub, EventKinds.TASK_CREATED)
        delayStep()

        val planMarkdown = """
            # Token Rotation Plan

            Refactors session auth from static bearer tokens to rotating short-lived access tokens backed by Android Keystore.

            ## Milestones
            1. Add `RefreshTokenStore` interface with atomic swap
            2. Enforce **30-second clock skew** tolerance in `AuthService.kt`
            3. Emit audit event on revoked token reuse

            ## Rollout Notes
            - Keep existing paired sessions valid during migration window
            - Return HTTP `401` with `{"error": {"code": "unauthorized"}}` on revocation

            ```kotlin
            data class TokenPair(
                val accessToken: String,
                val expiresAtEpochSec: Long,
                val rotationId: String,
            )
            ```
        """.trimIndent()

        val specMarkdown = """
            # Auth Spec · مواصفات المصادقة

            توثّق هذه الصفحة عقد تحديث الرموز بين تطبيق Android وخادم `rafiq-server` مع دعم كامل للاتجاهين العربي والإنجليزي.

            ## Security Rules
            - Never log bearer tokens or pairing codes in `RafiqLog`.
            - يُحفظ مفتاح التشفير داخل **Android Keystore** تحت الاسم `rafiq_session`.
            - Close WebSocket with code `4401` immediately when a device is revoked.

            ## التدفق المقترح
            1. يرسل العميل الطلب مع الترويسة `Authorization: Bearer <token>`.
            2. يتحقق الخادم من `rotation_id` وصلاحية الوقت.
            3. في حال الإلغاء، تُعرض رسالة *This phone was removed from the server*.

            ```json
            {
              "error": {
                "code": "unauthorized",
                "message": "Device token revoked"
              }
            }
            ```
        """.trimIndent()

        val authServiceKotlin = """
            package app.rafiq.server.auth

            import java.time.Instant

            /**
             * Coordinates rotating bearer tokens and enforces revocation checks.
             */
            class AuthService(
                private val store: TokenStore,
                private val clockSkewSeconds: Long = 30L,
                private val nowProvider: () -> Instant = { Instant.now() },
            ) {
                fun verify(bearerToken: String): AuthResult {
                    if (bearerToken.isBlank()) return AuthResult.Unauthorized("empty_token")
                    val record = store.findByHash(sha256(bearerToken))
                        ?: return AuthResult.Unauthorized("unknown_token")
                    if (record.revoked) {
                        return AuthResult.Unauthorized("revoked")
                    }
                    val cutoff = nowProvider().minusSeconds(clockSkewSeconds)
                    if (record.expiresAt.isBefore(cutoff)) {
                        return AuthResult.Expired(record.deviceId)
                    }
                    return AuthResult.Ok(record.deviceId, record.rotationId)
                }

                sealed interface AuthResult {
                    data class Ok(val deviceId: String, val rotationId: String) : AuthResult
                    data class Expired(val deviceId: String) : AuthResult
                    data class Unauthorized(val reason: String) : AuthResult
                }
            }
        """.trimIndent()

        val diagramBytes = FakeDiagramPngGenerator.generateAuthFlowDiagram()

        val planArtifact = TaskArtifact(
            path = "docs/PLAN.md",
            title = "Token Rotation Plan",
            kind = ArtifactKind.MARKDOWN,
            mimeType = "text/markdown",
            sizeBytes = planMarkdown.toByteArray(Charsets.UTF_8).size.toLong(),
            createdAt = now.minus(12, ChronoUnit.MINUTES).toString(),
            agent = "architect",
        )
        val specArtifact = TaskArtifact(
            path = "docs/SPEC.md",
            title = "Auth Spec (AR/EN)",
            kind = ArtifactKind.MARKDOWN,
            mimeType = "text/markdown",
            sizeBytes = specMarkdown.toByteArray(Charsets.UTF_8).size.toLong(),
            createdAt = now.minus(10, ChronoUnit.MINUTES).toString(),
            agent = "architect",
        )
        val diagramArtifact = TaskArtifact(
            path = "docs/auth-flow.png",
            title = "Auth Flow Diagram",
            kind = ArtifactKind.IMAGE,
            mimeType = "image/png",
            sizeBytes = diagramBytes.size.toLong(),
            createdAt = now.minus(9, ChronoUnit.MINUTES).toString(),
            agent = "architect",
        )
        val codeArtifact = TaskArtifact(
            path = "src/auth/AuthService.kt",
            title = "AuthService.kt",
            kind = ArtifactKind.CODE,
            mimeType = "text/x-kotlin",
            sizeBytes = authServiceKotlin.toByteArray(Charsets.UTF_8).size.toLong(),
            createdAt = now.minus(2, ChronoUnit.MINUTES).toString(),
            agent = "test-runner",
        )

        backend.mutex.withLock {
            backend.diffs[testRunnerSub.id] = TaskDiff(
                taskId = testRunnerSub.id,
                files = listOf(
                    DiffFile(
                        path = "src/auth/AuthService.kt",
                        status = "modified",
                        additions = 8,
                        deletions = 3,
                        patch = "@@ -10,5 +10,10 @@\n-    private val clockSkewSeconds: Long = 5L,\n+    private val clockSkewSeconds: Long = 30L,\n     private val nowProvider: () -> Instant = { Instant.now() },",
                    ),
                ),
            )
            backend.diffs[parentTask.id] = backend.diffs[testRunnerSub.id]!!
        }

        backend.addArtifactAndEmit(architectSub.id, planArtifact, textContent = planMarkdown)
        delayStep()
        backend.addArtifactAndEmit(architectSub.id, specArtifact, textContent = specMarkdown)
        delayStep()
        backend.addArtifactAndEmit(architectSub.id, diagramArtifact, binaryContent = diagramBytes)
        delayStep()
        backend.addArtifactAndEmit(testRunnerSub.id, codeArtifact, textContent = authServiceKotlin)
        delayStep()

        // Emit parent timeline artifact references so chips also appear directly in parent Timeline.
        backend.emitEvent(
            kind = EventKinds.TASK_OUTPUT,
            taskId = parentTask.id,
            data = buildJsonObject {
                put("role", "assistant")
                put("text", "Spawned **architect** and **test-runner** sub-agents to parallelize the auth refactor.")
            },
        )
        backend.emitEvent(
            kind = EventKinds.TASK_ARTIFACT,
            taskId = parentTask.id,
            data = buildJsonObject {
                put("path", planArtifact.path)
                put("title", planArtifact.title)
                put("kind", "markdown")
                put("mime_type", "text/markdown")
                put("size_bytes", planArtifact.sizeBytes)
                put("agent", "architect")
            },
        )
        backend.emitEvent(
            kind = EventKinds.TASK_ARTIFACT,
            taskId = parentTask.id,
            data = buildJsonObject {
                put("path", diagramArtifact.path)
                put("title", diagramArtifact.title)
                put("kind", "image")
                put("mime_type", "image/png")
                put("size_bytes", diagramArtifact.sizeBytes)
                put("agent", "architect")
            },
        )
        backend.emitEvent(
            kind = EventKinds.TASK_OUTPUT,
            taskId = testRunnerSub.id,
            data = buildJsonObject {
                put("role", "assistant")
                put("text", "Clock-skew test failed by `15s` when validating a rotated token. Updated `AuthService.kt` for review.")
            },
        )
        awaitCacheCaughtUp()
    }

    private suspend fun awaitCacheCaughtUp() {
        awaitSeq(backend.latestSeq())
    }

    private suspend fun awaitSeq(targetSeq: Long) {
        if (targetSeq <= 0L) return
        withContext(Dispatchers.Default) {
            withTimeout(10_000L) {
                settingsRepository.settings.first { it.lastSeq >= targetSeq }
            }
        }
    }

    private suspend fun delayStep() {
        if (stepDelayMs > 0L) {
            delay(stepDelayMs)
        }
    }

    companion object {
        private const val TAG = "FakeScenarioRunner"
    }
}
