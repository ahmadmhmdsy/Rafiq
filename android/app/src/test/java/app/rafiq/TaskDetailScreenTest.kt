package app.rafiq

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.LayoutDirection
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.rafiq.core.contracts.ApprovalKind
import app.rafiq.core.contracts.ApprovalState
import app.rafiq.core.contracts.Event
import app.rafiq.core.contracts.EventKinds
import app.rafiq.core.contracts.PushMode
import app.rafiq.core.contracts.Task
import app.rafiq.core.contracts.TaskState
import app.rafiq.data.SyncRepository
import app.rafiq.data.fake.FakeAgentApi
import app.rafiq.data.fake.FakeBackendState
import app.rafiq.data.fake.FakeEventStream
import app.rafiq.data.local.RafiqDatabase
import app.rafiq.data.repository.ApprovalsRepository
import app.rafiq.data.repository.TaskEventsRepository
import app.rafiq.data.repository.TasksRepository
import app.rafiq.domain.AppLanguage
import app.rafiq.domain.AppSettings
import app.rafiq.domain.SettingsRepository
import app.rafiq.domain.ThemePreset
import app.rafiq.ui.components.firstStrongDirection
import app.rafiq.ui.screens.PlanStepStatus
import app.rafiq.ui.screens.TaskDetailScreen
import app.rafiq.ui.screens.TaskDetailViewModel
import app.rafiq.ui.screens.TaskTimelineMapper
import app.rafiq.ui.screens.TimelineItem
import app.rafiq.ui.screens.ToolCallStatus
import app.rafiq.ui.theme.RafiqTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TaskDetailScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var database: RafiqDatabase
    private lateinit var backend: FakeBackendState
    private lateinit var api: FakeAgentApi
    private lateinit var syncRepository: SyncRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, RafiqDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        backend = FakeBackendState()
        api = FakeAgentApi(backend, Dispatchers.Unconfined)
        val stream = FakeEventStream(backend, Dispatchers.Unconfined)
        syncRepository = SyncRepository(
            database = database,
            settingsRepository = InMemorySettings(),
            agentApi = api,
            eventStream = stream,
            ioDispatcher = Dispatchers.Unconfined,
        )
    }

    @After
    fun tearDown() {
        syncRepository.stop()
        database.close()
    }

    @Test
    fun `firstStrongDirection detects rtl and ltr across mixed arabic and english text`() {
        assertEquals(
            LayoutDirection.Rtl,
            firstStrongDirection("أصلح الـ crash في MainActivity.kt"),
        )
        assertEquals(
            LayoutDirection.Ltr,
            firstStrongDirection("Fix the crash in MainActivity.kt"),
        )
        assertEquals(
            LayoutDirection.Rtl,
            firstStrongDirection("123 - تحديث الملف"),
        )
        assertEquals(
            LayoutDirection.Ltr,
            firstStrongDirection("123 - Update file"),
        )
    }

    @Test
    fun `timeline mapper extracts output thought plan tool_call approval and report`() {
        val events = listOf(
            Event(
                seq = 1L,
                id = "e1",
                ts = "2026-12-17T10:00:00Z",
                kind = EventKinds.TASK_OUTPUT,
                taskId = "t1",
                data = buildJsonObject {
                    put("parts", buildJsonArray {
                        add(buildJsonObject {
                            put("type", "thought")
                            put("text", "Checking middleware chain first.")
                        })
                        add(buildJsonObject {
                            put("type", "plan")
                            put("steps", buildJsonArray {
                                add(buildJsonObject {
                                    put("title", "Inspect middleware")
                                    put("status", "done")
                                })
                                add(buildJsonObject {
                                    put("title", "Run tests")
                                    put("status", "in_progress")
                                })
                            })
                        })
                        add(buildJsonObject {
                            put("type", "text")
                            put("text", "# Summary\n- Updated `auth.go`")
                        })
                    })
                },
            ),
            Event(
                seq = 2L,
                id = "e2",
                ts = "2026-12-17T10:01:00Z",
                kind = EventKinds.TASK_TOOL_CALL,
                taskId = "t1",
                data = buildJsonObject {
                    put("kind", "execute")
                    put("title", "go test ./...")
                    put("status", "done")
                },
            ),
            Event(
                seq = 3L,
                id = "e3",
                ts = "2026-12-17T10:02:00Z",
                kind = EventKinds.TASK_REPORT,
                taskId = "t1",
                data = buildJsonObject {
                    put("title", "Final Report")
                    put("markdown", "All checks passed.")
                },
            ),
        )

        val mapped = TaskTimelineMapper.map(events, emptyMap(), emptyList())
        assertTrue(mapped[0] is TimelineItem.ThinkingBlock)
        assertTrue(mapped[1] is TimelineItem.PlanChecklist)
        assertTrue(mapped[2] is TimelineItem.OutputMessage)
        assertTrue(mapped[3] is TimelineItem.ToolCallRow)
        assertEquals(ApprovalKind.EXECUTE, (mapped[3] as TimelineItem.ToolCallRow).kind)
        assertTrue(mapped[4] is TimelineItem.ReportCard)
    }

    @Test
    fun `server task_output part payloads map thought plan and text`() {
        val events = listOf(
            Event(
                seq = 1L,
                id = "e1",
                ts = "2026-12-17T10:00:00Z",
                kind = EventKinds.TASK_OUTPUT,
                taskId = "t1",
                data = buildJsonObject {
                    put("part_id", "prt_1")
                    put("part", "thought")
                    put("text", "Inspecting the repository.")
                },
            ),
            Event(
                seq = 2L,
                id = "e2",
                ts = "2026-12-17T10:00:05Z",
                kind = EventKinds.TASK_OUTPUT,
                taskId = "t1",
                data = buildJsonObject {
                    put("part_id", "prt_2")
                    put("part", "plan")
                    put("text", "[pending] Read schema\n[in_progress] Patch route\n[completed] Run tests")
                },
            ),
            Event(
                seq = 3L,
                id = "e3",
                ts = "2026-12-17T10:00:10Z",
                kind = EventKinds.TASK_OUTPUT,
                taskId = "t1",
                data = buildJsonObject {
                    put("part_id", "prt_3")
                    put("part", "text")
                    put("text", "All done.")
                },
            ),
        )

        val mapped = TaskTimelineMapper.map(events, emptyMap(), emptyList())

        assertEquals(3, mapped.size)
        assertTrue(mapped[0] is TimelineItem.ThinkingBlock)
        assertEquals("Inspecting the repository.", (mapped[0] as TimelineItem.ThinkingBlock).text)
        val plan = mapped[1] as TimelineItem.PlanChecklist
        assertEquals(
            listOf(PlanStepStatus.PENDING, PlanStepStatus.IN_PROGRESS, PlanStepStatus.COMPLETED),
            plan.steps.map { it.status },
        )
        assertEquals(listOf("Read schema", "Patch route", "Run tests"), plan.steps.map { it.title })
        assertTrue(mapped[2] is TimelineItem.OutputMessage)
        assertEquals("All done.", (mapped[2] as TimelineItem.OutputMessage).markdown)
    }

    @Test
    fun `streamed task_output chunks with the same part_id merge into one timeline item`() {
        val events = listOf(
            Event(
                seq = 1L,
                id = "e1",
                ts = "2026-12-17T10:00:00Z",
                kind = EventKinds.TASK_OUTPUT,
                taskId = "t1",
                data = buildJsonObject {
                    put("part_id", "prt_1")
                    put("part", "thought")
                    put("text", "Checking ")
                },
            ),
            Event(
                seq = 2L,
                id = "e2",
                ts = "2026-12-17T10:00:01Z",
                kind = EventKinds.TASK_OUTPUT,
                taskId = "t1",
                data = buildJsonObject {
                    put("part_id", "prt_1")
                    put("part", "thought")
                    put("text", "the middleware.")
                },
            ),
            Event(
                seq = 3L,
                id = "e3",
                ts = "2026-12-17T10:00:02Z",
                kind = EventKinds.TASK_OUTPUT,
                taskId = "t1",
                data = buildJsonObject {
                    put("part_id", "prt_2")
                    put("part", "text")
                    put("text", "First ")
                },
            ),
            Event(
                seq = 4L,
                id = "e4",
                ts = "2026-12-17T10:00:03Z",
                kind = EventKinds.TASK_OUTPUT,
                taskId = "t1",
                data = buildJsonObject {
                    put("part_id", "prt_2")
                    put("part", "text")
                    put("text", "second.")
                },
            ),
            Event(
                seq = 5L,
                id = "e5",
                ts = "2026-12-17T10:00:04Z",
                kind = EventKinds.TASK_OUTPUT,
                taskId = "t1",
                data = buildJsonObject {
                    put("part_id", "prt_3")
                    put("part", "plan")
                    put("text", "[pending] Write tests")
                },
            ),
            Event(
                seq = 6L,
                id = "e6",
                ts = "2026-12-17T10:00:05Z",
                kind = EventKinds.TASK_OUTPUT,
                taskId = "t1",
                data = buildJsonObject {
                    put("part_id", "prt_4")
                    put("part", "text")
                    put("text", "After plan.")
                },
            ),
        )

        val mapped = TaskTimelineMapper.map(events, emptyMap(), emptyList())

        assertEquals(4, mapped.size)
        val thinking = mapped[0] as TimelineItem.ThinkingBlock
        assertEquals("Checking the middleware.", thinking.text)
        assertEquals(1L, thinking.seq)
        val output = mapped[1] as TimelineItem.OutputMessage
        assertEquals("First second.", output.markdown)
        assertEquals(3L, output.seq)
        assertEquals("evt_3_msg", output.key)
        assertTrue(mapped[2] is TimelineItem.PlanChecklist)
        assertEquals("After plan.", (mapped[3] as TimelineItem.OutputMessage).markdown)
    }

    @Test
    fun `tool_call updates with the same tool_call_id update one row in place`() {
        val events = listOf(
            Event(
                seq = 1L,
                id = "e1",
                ts = "2026-12-17T10:00:00Z",
                kind = EventKinds.TASK_TOOL_CALL,
                taskId = "t1",
                data = buildJsonObject {
                    put("tool_call_id", "tc_1")
                    put("title", "Edit notes.md")
                    put("kind", "edit")
                    put("status", "pending")
                },
            ),
            Event(
                seq = 2L,
                id = "e2",
                ts = "2026-12-17T10:00:01Z",
                kind = EventKinds.TASK_TOOL_CALL,
                taskId = "t1",
                data = buildJsonObject {
                    put("tool_call_id", "tc_1")
                    put("title", "Edit notes.md")
                    put("kind", "edit")
                    put("status", "in_progress")
                },
            ),
            Event(
                seq = 3L,
                id = "e3",
                ts = "2026-12-17T10:00:02Z",
                kind = EventKinds.TASK_TOOL_CALL,
                taskId = "t1",
                data = buildJsonObject {
                    put("tool_call_id", "tc_1")
                    put("title", "Edit notes.md")
                    put("kind", "edit")
                    put("status", "completed")
                },
            ),
            Event(
                seq = 4L,
                id = "e4",
                ts = "2026-12-17T10:00:03Z",
                kind = EventKinds.TASK_TOOL_CALL,
                taskId = "t1",
                data = buildJsonObject {
                    put("tool_call_id", "tc_2")
                    put("title", "Run tests")
                    put("kind", "execute")
                    put("status", "running")
                },
            ),
        )

        val mapped = TaskTimelineMapper.map(events, emptyMap(), emptyList())

        assertEquals(2, mapped.size)
        val first = mapped[0] as TimelineItem.ToolCallRow
        assertEquals("tool_tc_1", first.key)
        assertEquals("Edit notes.md", first.title)
        assertEquals(ToolCallStatus.DONE, first.status)
        assertEquals(3L, first.seq)
        val second = mapped[1] as TimelineItem.ToolCallRow
        assertEquals("tool_tc_2", second.key)
        assertEquals("Run tests", second.title)
        assertEquals(ToolCallStatus.RUNNING, second.status)
    }

    @Test
    fun `plan snapshots replace the earlier checklist in place`() {
        val events = listOf(
            Event(
                seq = 1L,
                id = "e1",
                ts = "2026-12-17T10:00:00Z",
                kind = EventKinds.TASK_OUTPUT,
                taskId = "t1",
                data = buildJsonObject {
                    put("part_id", "prt_p1")
                    put("part", "plan")
                    put("text", "[in_progress] Step one\n[pending] Step two")
                },
            ),
            Event(
                seq = 2L,
                id = "e2",
                ts = "2026-12-17T10:00:01Z",
                kind = EventKinds.TASK_TOOL_CALL,
                taskId = "t1",
                data = buildJsonObject {
                    put("tool_call_id", "tc_1")
                    put("title", "Step one")
                    put("kind", "execute")
                    put("status", "completed")
                },
            ),
            Event(
                seq = 3L,
                id = "e3",
                ts = "2026-12-17T10:00:02Z",
                kind = EventKinds.TASK_OUTPUT,
                taskId = "t1",
                data = buildJsonObject {
                    put("part_id", "prt_p2")
                    put("part", "plan")
                    put("text", "[completed] Step one\n[in_progress] Step two")
                },
            ),
            Event(
                seq = 4L,
                id = "e4",
                ts = "2026-12-17T10:00:03Z",
                kind = EventKinds.TASK_OUTPUT,
                taskId = "t1",
                data = buildJsonObject {
                    put("part_id", "prt_t")
                    put("part", "text")
                    put("text", "Waiting on step two.")
                },
            ),
        )

        val mapped = TaskTimelineMapper.map(events, emptyMap(), emptyList())

        assertEquals(3, mapped.size)
        val plan = mapped[0] as TimelineItem.PlanChecklist
        assertEquals("evt_1_plan_text", plan.key)
        assertEquals(1L, plan.seq)
        assertEquals(
            listOf(PlanStepStatus.COMPLETED, PlanStepStatus.IN_PROGRESS),
            plan.steps.map { it.status },
        )
        assertEquals(listOf("Step one", "Step two"), plan.steps.map { it.title })
        assertTrue(mapped[1] is TimelineItem.ToolCallRow)
        assertTrue(mapped[2] is TimelineItem.OutputMessage)
    }

    @Test
    fun `plan text keeps unmarked continuation lines inside the previous step`() {
        val events = listOf(
            Event(
                seq = 1L,
                id = "e1",
                ts = "2026-12-17T10:00:00Z",
                kind = EventKinds.TASK_OUTPUT,
                taskId = "t1",
                data = buildJsonObject {
                    put("part_id", "prt_1")
                    put("part", "plan")
                    put(
                        "text",
                        "[in_progress] Inspect the middleware\nand report findings\n[pending] Patch route",
                    )
                },
            ),
        )

        val mapped = TaskTimelineMapper.map(events, emptyMap(), emptyList())

        val plan = mapped.single() as TimelineItem.PlanChecklist
        assertEquals(
            listOf("Inspect the middleware\nand report findings", "Patch route"),
            plan.steps.map { it.title },
        )
        assertEquals(listOf(PlanStepStatus.IN_PROGRESS, PlanStepStatus.PENDING), plan.steps.map { it.status })
    }

    @Test
    fun `task detail renders timeline items and links inline approval to approvals tab`() = runTest {
        syncRepository.refresh()
        backend.emitEvent(
            kind = EventKinds.TASK_OUTPUT,
            taskId = "task_2",
            data = buildJsonObject {
                put("parts", buildJsonArray {
                    add(buildJsonObject {
                        put("type", "thought")
                        put("text", "Hidden reasoning trace")
                    })
                    add(buildJsonObject {
                        put("type", "text")
                        put("text", "Migration script prepared.")
                    })
                })
            },
        )
        backend.emitEvent(
            kind = EventKinds.TASK_TOOL_CALL,
            taskId = "task_2",
            data = buildJsonObject {
                put("kind", "read")
                put("title", "migrations/004_events_seq.sql")
                put("status", "done")
            },
        )
        backend.emitEvent(
            kind = EventKinds.TASK_REPORT,
            taskId = "task_2",
            data = buildJsonObject {
                put("title", "Migration Check")
                put("markdown", "Ready for approval.")
            },
        )

        var openedDiffTaskId: String? = null
        var openedApprovals = false
        val vm = TaskDetailViewModel(
            taskId = "task_2",
            tasksRepository = TasksRepository(database.taskDao()),
            taskEventsRepository = TaskEventsRepository(database.eventDao(), Dispatchers.Unconfined),
            approvalsRepository = ApprovalsRepository(database.approvalDao()),
            agentApi = api,
            syncRepository = syncRepository,
            computeDispatcher = Dispatchers.Unconfined,
        )

        composeTestRule.setContent {
            RafiqTheme {
                TaskDetailScreen(
                    viewModel = vm,
                    onBack = {},
                    onOpenDiff = { openedDiffTaskId = it },
                    onOpenApprovals = { openedApprovals = true },
                )
            }
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("timeline_report_8"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        // Needs you actions visible
        composeTestRule.onNodeWithTag("task_detail_view_changes_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_detail_reply_action_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_detail_mark_done_button").assertIsDisplayed()

        // Thinking is collapsed until clicked
        composeTestRule.onNodeWithTag("task_detail_timeline")
            .performScrollToNode(hasTestTag("timeline_thinking_6"))
        composeTestRule.onNodeWithText("Hidden reasoning trace").assertDoesNotExist()
        composeTestRule.onNodeWithText("Thinking").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Hidden reasoning trace").assertIsDisplayed()

        // Inline approval links to Approvals tab
        composeTestRule.onNodeWithTag("task_detail_timeline")
            .performScrollToNode(hasTestTag("timeline_approval_appr_1"))
        composeTestRule.onNodeWithTag("timeline_approval_appr_1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("timeline_approval_appr_1").performClick()
        assertTrue(openedApprovals)

        // View changes triggers diff navigation
        composeTestRule.onNodeWithTag("task_detail_view_changes_button").performClick()
        assertEquals("task_2", openedDiffTaskId)
    }

    @Test
    fun `task detail backfills history events missing from the trimmed room cache`() = runTest {
        syncRepository.refresh()
        val recovered = Event(
            seq = 50L,
            id = "evt_recovered",
            ts = "2026-12-19T08:00:00Z",
            kind = EventKinds.TASK_OUTPUT,
            taskId = "task_1",
            data = buildJsonObject {
                put("parts", buildJsonArray {
                    add(buildJsonObject {
                        put("type", "text")
                        put("text", "Recovered from history")
                    })
                })
            },
        )
        val backfillApi = object : app.rafiq.core.contracts.AgentApi by api {
            override suspend fun taskEvents(id: String, since: Long): List<Event> =
                if (id == "task_1") listOf(recovered) else emptyList()
        }
        val vm = TaskDetailViewModel(
            taskId = "task_1",
            tasksRepository = TasksRepository(database.taskDao()),
            taskEventsRepository = TaskEventsRepository(database.eventDao(), Dispatchers.Unconfined),
            approvalsRepository = ApprovalsRepository(database.approvalDao()),
            agentApi = backfillApi,
            syncRepository = syncRepository,
            computeDispatcher = Dispatchers.Unconfined,
        )

        composeTestRule.setContent {
            RafiqTheme {
                TaskDetailScreen(
                    viewModel = vm,
                    onBack = {},
                    onOpenDiff = {},
                    onOpenApprovals = {},
                )
            }
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            vm.uiState.value.timeline.any {
                it is TimelineItem.OutputMessage && it.markdown.contains("Recovered from history")
            }
        }
        composeTestRule.onNodeWithTag("task_detail_timeline")
            .performScrollToNode(hasText("Recovered from history"))
        composeTestRule.onNodeWithText("Recovered from history").assertIsDisplayed()
    }

    @Test
    fun `working task shows cancel confirmation and cancels task`() = runTest {
        syncRepository.refresh()
        val vm = TaskDetailViewModel(
            taskId = "task_1",
            tasksRepository = TasksRepository(database.taskDao()),
            taskEventsRepository = TaskEventsRepository(database.eventDao(), Dispatchers.Unconfined),
            approvalsRepository = ApprovalsRepository(database.approvalDao()),
            agentApi = api,
            syncRepository = syncRepository,
            computeDispatcher = Dispatchers.Unconfined,
        )

        composeTestRule.setContent {
            RafiqTheme {
                TaskDetailScreen(
                    viewModel = vm,
                    onBack = {},
                    onOpenDiff = {},
                    onOpenApprovals = {},
                )
            }
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("task_detail_cancel_button"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        composeTestRule.onNodeWithTag("task_detail_cancel_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_detail_cancel_confirm").performClick()

        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("task_detail_cancel_button"))
                .fetchSemanticsNodes()
                .isEmpty()
        }
        assertEquals(TaskState.CANCELLED, api.task("task_1").state)
    }

    @Test
    fun `reply shows pending bubble until next event arrives`() = runTest {
        syncRepository.refresh()
        val releaseSend = CompletableDeferred<Unit>()
        val gatingApi = object : app.rafiq.core.contracts.AgentApi by api {
            override suspend fun sendToTask(taskId: String, text: String) {
                releaseSend.await()
                api.sendToTask(taskId, text)
            }
        }
        val vm = TaskDetailViewModel(
            taskId = "task_3",
            tasksRepository = TasksRepository(database.taskDao()),
            taskEventsRepository = TaskEventsRepository(database.eventDao(), Dispatchers.Unconfined),
            approvalsRepository = ApprovalsRepository(database.approvalDao()),
            agentApi = gatingApi,
            syncRepository = syncRepository,
            computeDispatcher = Dispatchers.Unconfined,
        )

        composeTestRule.setContent {
            RafiqTheme {
                TaskDetailScreen(
                    viewModel = vm,
                    onBack = {},
                    onOpenDiff = {},
                    onOpenApprovals = {},
                )
            }
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("task_detail_reply_input"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        composeTestRule.onNodeWithTag("task_detail_reply_input").performTextInput("Please verify headers")
        composeTestRule.onNodeWithTag("task_detail_send_button").performClick()

        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("timeline_pending_reply"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeTestRule.onNodeWithTag("timeline_pending_reply").assertIsDisplayed()

        // Release send -> next event arrives and clears pending bubble
        releaseSend.complete(Unit)
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("timeline_pending_reply"))
                .fetchSemanticsNodes()
                .isEmpty()
        }
        composeTestRule.onNodeWithText("Please verify headers").assertIsDisplayed()
    }

    @Test
    fun `blocked task displays blocked reason banner`() = runTest {
        backend.clearAll()
        backend.upsertTaskAndEmit(
            Task(
                id = "blocked_1",
                title = "Deploy staging",
                state = TaskState.BLOCKED,
                agent = "dsh",
                repo = "~/projects/rafiq-ops",
                createdAt = "2026-12-17T08:00:00Z",
                updatedAt = "2026-12-17T08:30:00Z",
                needsYouReason = "Missing staging deploy lock",
            ),
            EventKinds.TASK_CREATED,
        )
        syncRepository.refresh()

        val vm = TaskDetailViewModel(
            taskId = "blocked_1",
            tasksRepository = TasksRepository(database.taskDao()),
            taskEventsRepository = TaskEventsRepository(database.eventDao(), Dispatchers.Unconfined),
            approvalsRepository = ApprovalsRepository(database.approvalDao()),
            agentApi = api,
            syncRepository = syncRepository,
            computeDispatcher = Dispatchers.Unconfined,
        )

        composeTestRule.setContent {
            RafiqTheme {
                TaskDetailScreen(
                    viewModel = vm,
                    onBack = {},
                    onOpenDiff = {},
                    onOpenApprovals = {},
                )
            }
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("task_detail_blocked_reason"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeTestRule.onNodeWithText("Missing staging deploy lock").assertIsDisplayed()
    }


    @Test
    fun `queued task detail shows queued header without pulse and keeps cancel`() = runTest {
        val now = Instant.parse("2026-12-17T10:00:00Z")
        backend.clearAll()
        backend.upsertTaskAndEmit(
            Task(
                id = "queued_1",
                title = "Queued migration",
                state = TaskState.WORKING,
                summary = "Queued",
                agent = "claude-code",
                repo = "~/projects/rafiq",
                createdAt = now.minusSeconds(120).toString(),
                updatedAt = now.minusSeconds(30).toString(),
            ),
            EventKinds.TASK_CREATED,
        )
        syncRepository.refresh()
        val vm = TaskDetailViewModel(
            taskId = "queued_1",
            tasksRepository = TasksRepository(database.taskDao()),
            taskEventsRepository = TaskEventsRepository(database.eventDao(), Dispatchers.Unconfined),
            approvalsRepository = ApprovalsRepository(database.approvalDao()),
            agentApi = api,
            syncRepository = syncRepository,
            computeDispatcher = Dispatchers.Unconfined,
            nowProvider = { now },
        )
        composeTestRule.setContent {
            RafiqTheme {
                TaskDetailScreen(
                    viewModel = vm,
                    onBack = {},
                    onOpenDiff = {},
                    onOpenApprovals = {},
                )
            }
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("task_detail_cancel_button"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeTestRule.onNodeWithTag("task_detail_header").assertIsDisplayed()
        composeTestRule.onNodeWithText("Queued").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_state_queued_icon_queued_1", useUnmergedTree = true)
            .assertExists()
        composeTestRule.onNodeWithTag("task_state_pulse_queued_1", useUnmergedTree = true)
            .assertDoesNotExist()
        composeTestRule.onNodeWithTag("task_detail_cancel_button").assertIsDisplayed()

        composeTestRule.onNodeWithTag("task_detail_cancel_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("This task has not started yet. It will be removed from the queue.")
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("Keep in queue").assertIsDisplayed()
        composeTestRule.onNodeWithText("This will stop the running agent for this task.")
            .assertDoesNotExist()
    }

    @Test
    fun `queued sub-agent card has no elapsed timer while a running child keeps its timer`() = runTest {
        val now = Instant.parse("2026-12-17T10:00:00Z")
        backend.clearAll()
        backend.upsertTaskAndEmit(
            Task(
                id = "parent_1",
                title = "Parent orchestration",
                state = TaskState.WORKING,
                summary = "Coordinating sub-agents",
                agent = "claude-code",
                repo = "~/projects/rafiq",
                createdAt = now.minusSeconds(900).toString(),
                updatedAt = now.minusSeconds(10).toString(),
            ),
            EventKinds.TASK_CREATED,
        )
        backend.upsertTaskAndEmit(
            Task(
                id = "child_run",
                title = "Running child",
                state = TaskState.WORKING,
                summary = "Executing checks",
                agent = "claude-code",
                parentTaskId = "parent_1",
                agentRole = "tester",
                createdAt = now.minusSeconds(90).toString(),
                updatedAt = now.minusSeconds(5).toString(),
            ),
            EventKinds.TASK_CREATED,
        )
        backend.upsertTaskAndEmit(
            Task(
                id = "child_q",
                title = "Queued child",
                state = TaskState.WORKING,
                summary = "Queued",
                agent = "claude-code",
                parentTaskId = "parent_1",
                agentRole = "reviewer",
                createdAt = now.minusSeconds(600).toString(),
                updatedAt = now.minusSeconds(300).toString(),
            ),
            EventKinds.TASK_CREATED,
        )
        syncRepository.refresh()
        val vm = TaskDetailViewModel(
            taskId = "parent_1",
            tasksRepository = TasksRepository(database.taskDao()),
            taskEventsRepository = TaskEventsRepository(database.eventDao(), Dispatchers.Unconfined),
            approvalsRepository = ApprovalsRepository(database.approvalDao()),
            agentApi = api,
            syncRepository = syncRepository,
            computeDispatcher = Dispatchers.Unconfined,
            nowProvider = { now },
        )
        composeTestRule.setContent {
            RafiqTheme {
                TaskDetailScreen(
                    viewModel = vm,
                    onBack = {},
                    onOpenDiff = {},
                    onOpenApprovals = {},
                )
            }
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("task_detail_tab_sub_agents"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeTestRule.onNodeWithTag("task_detail_tab_sub_agents").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            composeTestRule
                .onAllNodes(hasTestTag("sub_agent_card_child_q"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        composeTestRule.onNodeWithTag("task_detail_sub_agents_list")
            .performScrollToNode(hasTestTag("sub_agent_card_child_run"))
        composeTestRule.onNodeWithTag("task_state_pulse_child_run", useUnmergedTree = true)
            .assertExists()
        composeTestRule.onNodeWithTag("sub_agent_elapsed_child_run", useUnmergedTree = true)
            .assertTextEquals("1:30")
        composeTestRule.onNodeWithTag("task_detail_sub_agents_list")
            .performScrollToNode(hasTestTag("sub_agent_card_child_q"))
        composeTestRule.onNodeWithTag("task_state_queued_icon_child_q", useUnmergedTree = true)
            .assertExists()
        composeTestRule.onNodeWithTag("task_state_pulse_child_q", useUnmergedTree = true)
            .assertDoesNotExist()
        composeTestRule.onNodeWithTag("sub_agent_elapsed_child_q", useUnmergedTree = true)
            .assertDoesNotExist()
        composeTestRule.onNodeWithTag("sub_agent_time_child_q", useUnmergedTree = true)
            .assertTextEquals("5m ago")
        assertTrue(
            composeTestRule.onAllNodesWithText("Queued", useUnmergedTree = true)
                .fetchSemanticsNodes()
                .isNotEmpty(),
        )
    }

    private class InMemorySettings : SettingsRepository {
        private val flow = MutableStateFlow(AppSettings(confirmBeforeApprove = false))
        override val settings: Flow<AppSettings> = flow.asStateFlow()
        override suspend fun getLastSeq(): Long = flow.value.lastSeq
        override suspend fun setLastSeq(seq: Long) {
            flow.value = flow.value.copy(lastSeq = seq)
        }
        override suspend fun setThemePreset(preset: ThemePreset) {
            flow.value = flow.value.copy(themePreset = preset)
        }
        override suspend fun syncLanguageFromSystem(language: AppLanguage) {
            flow.value = flow.value.copy(language = language)
        }
        override suspend fun setPushMode(mode: PushMode) {
            flow.value = flow.value.copy(pushMode = mode)
        }
        override suspend fun setUseFakeServer(enabled: Boolean) {
            flow.value = flow.value.copy(useFakeServer = enabled)
        }
        override suspend fun setConfirmBeforeApprove(confirm: Boolean) {
            flow.value = flow.value.copy(confirmBeforeApprove = confirm)
        }
    }
}
