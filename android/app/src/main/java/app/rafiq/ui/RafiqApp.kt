package app.rafiq.ui

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import app.rafiq.BuildConfig
import app.rafiq.R
import app.rafiq.core.contracts.ConnState
import app.rafiq.data.push.AlertPlace
import app.rafiq.data.push.AlertTarget
import app.rafiq.data.push.RafiqNotifier
import app.rafiq.data.push.findPlace
import app.rafiq.di.AppContainer
import app.rafiq.ui.navigation.RafiqRoute
import app.rafiq.ui.screens.AboutScreen
import app.rafiq.ui.screens.AiProviderSettingsScreen
import app.rafiq.ui.screens.AiProviderSettingsViewModel
import app.rafiq.ui.screens.ApprovalsScreen
import app.rafiq.ui.screens.ApprovalsViewModel
import app.rafiq.ui.screens.AssistantViewModel
import app.rafiq.ui.screens.ChatScreen
import app.rafiq.ui.screens.ChatViewModel
import app.rafiq.ui.screens.DiagnosticsScreen
import app.rafiq.ui.screens.DiagnosticsViewModel
import app.rafiq.ui.screens.EmptyTabPlaceholder
import app.rafiq.ui.screens.FakeScenariosScreen
import app.rafiq.ui.screens.FakeScenariosViewModel
import app.rafiq.ui.screens.PairingScreen
import app.rafiq.ui.screens.PairingViewModel
import app.rafiq.ui.screens.SettingsScreen
import app.rafiq.ui.screens.SettingsViewModel
import app.rafiq.ui.screens.TaskDetailScreen
import app.rafiq.ui.screens.TaskDetailViewModel
import app.rafiq.ui.screens.TaskDiffScreen
import app.rafiq.ui.screens.TaskDiffViewModel
import app.rafiq.ui.screens.TaskFileViewerScreen
import app.rafiq.ui.screens.TaskFileViewerViewModel
import app.rafiq.ui.screens.TasksScreen
import app.rafiq.ui.screens.TasksViewModel
import app.rafiq.ui.components.NotificationPermissionEffect
import app.rafiq.ui.components.rafiqAtmosphereWash
import app.rafiq.ui.components.rememberNotificationPermissionController
import app.rafiq.ui.theme.LocalReducedMotion
import app.rafiq.ui.theme.RafiqMotionTokens
import app.rafiq.ui.theme.RafiqTheme
import app.rafiq.ui.theme.RafiqWindowSize
import app.rafiq.ui.theme.rafiqWindowSizeFor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Set on the page under Changes: the task whose reply field gets the cursor. */
private const val FOCUS_REPLY_TASK = "focus_reply_task"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RafiqApp(
    container: AppContainer,
    openTarget: AlertTarget? = null,
    onOpenTargetHandled: () -> Unit = {},
) {
    val settingsViewModel: SettingsViewModel = viewModel(
        factory = SettingsViewModel.factory(
            settingsRepository = container.settingsRepository,
            sessionMonitor = container.sessionMonitor,
            syncRepository = container.syncRepository,
            agentApi = container.agentApi,
            pushController = container.pushController,
            pushDelivery = container.unifiedPushPushController,
            aiProviderStore = container.aiProviderStore,
            cancelNotifications = { container.rafiqNotifier.cancelAll() },
            clearScheduledTasks = { container.taskScheduler.clearAll() },
            clearAssistantMessages = { container.database.assistantMessageDao().clear() },
            log = container.rafiqLog,
            stayConnected = container.stayConnectedController.state,
        ),
    )
    val settingsUiState by settingsViewModel.uiState.collectAsStateWithLifecycle()
    val pendingApprovalsCount by remember(container) {
        container.approvalsRepository.observePending().map { it.size }
    }.collectAsStateWithLifecycle(initialValue = 0)
    val connState by container.eventStream.state.collectAsStateWithLifecycle()
    val sessionInitialized by container.sessionMonitor.initialized.collectAsStateWithLifecycle()
    val isUnauthorized by container.sessionMonitor.isUnauthorized.collectAsStateWithLifecycle()
    val serverNotices by container.syncRepository.serverNotices.collectAsStateWithLifecycle()
    val isOnline by container.networkMonitor.isOnline.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val firstServerNotice = serverNotices.firstOrNull()
    var isPaired by remember { mutableStateOf<Boolean?>(null) }

    LaunchedEffect(firstServerNotice?.seq) {
        val notice = firstServerNotice ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(notice.text)
        container.syncRepository.dismissServerNotice(notice.seq)
    }

    LaunchedEffect(container) {
        val loaded = container.sessionMonitor.load()
        if (isPaired == null) {
            isPaired = loaded != null
        }
    }

    // Effective connectivity drives the back-online toast: losing the radio makes the
    // stream state DISCONNECTED too, so a later CONNECTED transition means we truly returned.
    val effectiveConnState = when {
        connState == ConnState.UNAUTHORIZED -> ConnState.UNAUTHORIZED
        !isOnline -> ConnState.DISCONNECTED
        else -> connState
    }
    var previousConnState by remember { mutableStateOf<ConnState?>(null) }
    var showBackOnlineToast by remember { mutableStateOf(false) }

    LaunchedEffect(effectiveConnState) {
        if (connState == ConnState.UNAUTHORIZED) {
            container.sessionMonitor.reportUnauthorized()
        }
        val prev = previousConnState
        if (prev != null &&
            (prev == ConnState.DISCONNECTED || prev == ConnState.CONNECTING) &&
            effectiveConnState == ConnState.CONNECTED
        ) {
            showBackOnlineToast = true
        }
        previousConnState = effectiveConnState
    }

    LaunchedEffect(showBackOnlineToast) {
        if (showBackOnlineToast) {
            delay(RafiqMotionTokens.RECONNECT_TOAST_MS)
            showBackOnlineToast = false
        }
    }

    RafiqTheme(
        preset = settingsUiState.appSettings.themePreset,
        reducedMotion = settingsUiState.appSettings.reducedMotion,
    ) {
        val tokens = RafiqTheme.tokens
        val reducedMotion = LocalReducedMotion.current
        val paired = isPaired
        if (!sessionInitialized || paired == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(tokens.background),
            )
            return@RafiqTheme
        }

        if (!paired) {
            val pairingViewModel: PairingViewModel = viewModel(
                key = "root_pairing",
                factory = PairingViewModel.factory(
                    parser = container.pairingLinkParser,
                    pairingScanner = container.pairingScanner,
                    agentApi = container.agentApi,
                    sessionStore = container.sessionStore,
                    syncRepository = container.syncRepository,
                    settingsRepository = container.settingsRepository,
                ),
            )
            PairingScreen(
                viewModel = pairingViewModel,
                canNavigateBack = false,
                onBack = {},
                onPaired = { isPaired = true },
            )
            return@RafiqTheme
        }

        val navController = rememberNavController()
        val notificationPermissionController = rememberNotificationPermissionController(container.rafiqLog)
        NotificationPermissionEffect(
            enabled = paired == true,
            controller = notificationPermissionController,
            log = container.rafiqLog,
        )
        LaunchedEffect(openTarget) {
            val target = openTarget ?: return@LaunchedEffect
            // Emits once the screens exist, which on a cold start can be after this runs.
            navController.currentBackStackEntryFlow.first()
            val place = target.findPlace(
                taskOfApproval = { container.database.approvalDao().getById(it)?.taskId },
                awaitTask = { taskId ->
                    withTimeoutOrNull(ALERT_TASK_WAIT_MS) {
                        container.database.taskDao().observeById(taskId).first { it != null }
                    } != null
                },
            )
            // The database can answer on a thread of its own; screens change only on the main one.
            withContext(Dispatchers.Main.immediate) {
                navController.openAlertPlace(place)
                onOpenTargetHandled()
            }
        }
        val backStackEntry by navController.currentBackStackEntryAsState()
        val currentDestination = backStackEntry?.destination
        val activeTab = TopLevelTabs.firstOrNull { tab ->
            currentDestination?.hasRoute(tab.route::class) == true
        }
        val isOnPairing = currentDestination?.hasRoute(RafiqRoute.Pairing::class) == true
        val showChrome = activeTab != null
        var expandedSelectedTaskId by rememberSaveable { mutableStateOf<String?>(null) }

        val onSelectTab: (TopLevelTab) -> Unit = { tab ->
            navController.navigate(tab.route) {
                popUpTo<RafiqRoute.Tasks> {
                    saveState = true
                }
                launchSingleTop = true
                restoreState = true
            }
        }

        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val windowSize = rafiqWindowSizeFor(maxWidth)
            val useRail = windowSize != RafiqWindowSize.COMPACT
            val useListDetail = windowSize == RafiqWindowSize.EXPANDED

            Row(modifier = Modifier.fillMaxSize()) {
                if (showChrome && useRail) {
                    RafiqNavigationRail(
                        currentDestination = currentDestination,
                        pendingApprovalsCount = pendingApprovalsCount,
                        onSelectTab = onSelectTab,
                    )
                }

                Scaffold(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .testTag("rafiq_root_scaffold"),
                    containerColor = tokens.background,
                    contentWindowInsets = WindowInsets.safeDrawing,
                    snackbarHost = { SnackbarHost(snackbarHostState) },
                    topBar = {
                        if (showChrome) {
                            TopAppBar(
                                title = {
                                    Crossfade(
                                        targetState = activeTab!!.headerRes,
                                        animationSpec = tween(160),
                                        label = "top_bar_title",
                                    ) { headerRes ->
                                        Text(
                                            text = stringResource(headerRes),
                                            style = MaterialTheme.typography.titleLarge,
                                            color = tokens.text,
                                        )
                                    }
                                },
                                actions = {
                                    ConnectionStatusPill(connState = connState, isOnline = isOnline)
                                },
                                colors = TopAppBarDefaults.topAppBarColors(
                                    containerColor = tokens.background,
                                    titleContentColor = tokens.text,
                                ),
                            )
                        }
                    },
                    bottomBar = {
                        if (showChrome && !useRail) {
                            RafiqBottomBar(
                                currentDestination = currentDestination,
                                pendingApprovalsCount = pendingApprovalsCount,
                                onSelectTab = onSelectTab,
                            )
                        }
                    },
                ) { innerPadding ->
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .rafiqAtmosphereWash(tokens.atmosphereGlow)
                            .padding(innerPadding)
                            // The screens inside must not add the same bars and keyboard again.
                            .consumeWindowInsets(innerPadding),
                    ) {
                        if (isUnauthorized && !isOnPairing) {
                            UnauthorizedBanner(
                                onPairAgain = {
                                    navController.navigate(RafiqRoute.Pairing(canNavigateBack = true)) {
                                        launchSingleTop = true
                                    }
                                },
                            )
                        }
                        if (shouldShowOfflineBanner(paired, isOnline, isUnauthorized, isOnPairing)) {
                            OfflineBanner()
                        }

                        Box(modifier = Modifier.weight(1f)) {
                            val fadeMs = if (reducedMotion) 0 else RafiqMotionTokens.STANDARD_FADE_MS
                            val exitMs = if (reducedMotion) 0 else RafiqMotionTokens.EXIT_FADE_MS
                            val slideMs = if (reducedMotion) 0 else RafiqMotionTokens.PUSH_SLIDE_MS
                            NavHost(
                                navController = navController,
                                startDestination = RafiqRoute.Tasks,
                                enterTransition = {
                                    if (reducedMotion) {
                                        fadeIn(tween(0))
                                    } else {
                                        slideIntoContainer(
                                            towards = AnimatedContentTransitionScope.SlideDirection.Start,
                                            animationSpec = tween(slideMs),
                                            initialOffset = { it / 6 },
                                        ) + fadeIn(tween(fadeMs))
                                    }
                                },
                                exitTransition = { fadeOut(tween(exitMs)) },
                                popEnterTransition = { fadeIn(tween(fadeMs)) },
                                popExitTransition = {
                                    if (reducedMotion) {
                                        fadeOut(tween(0))
                                    } else {
                                        slideOutOfContainer(
                                            towards = AnimatedContentTransitionScope.SlideDirection.End,
                                            animationSpec = tween(slideMs),
                                            targetOffset = { it / 6 },
                                        ) + fadeOut(tween(exitMs))
                                    }
                                },
                            ) {
                                composable<RafiqRoute.Pairing> { entry ->
                                    val args = entry.toRoute<RafiqRoute.Pairing>()
                                    val pairingViewModel: PairingViewModel = viewModel(
                                        factory = PairingViewModel.factory(
                                            parser = container.pairingLinkParser,
                                            pairingScanner = container.pairingScanner,
                                            agentApi = container.agentApi,
                                            sessionStore = container.sessionStore,
                                            syncRepository = container.syncRepository,
                                            settingsRepository = container.settingsRepository,
                                        ),
                                    )
                                    PairingScreen(
                                        viewModel = pairingViewModel,
                                        canNavigateBack = args.canNavigateBack,
                                        onBack = { navController.popBackStack() },
                                        onPaired = {
                                            navController.navigate(RafiqRoute.Tasks) {
                                                popUpTo<RafiqRoute.Tasks> { inclusive = true }
                                                launchSingleTop = true
                                            }
                                        },
                                    )
                                }
                                composable<RafiqRoute.Tasks> { entry ->
                                    val replyTaskId by entry.savedStateHandle
                                        .getStateFlow<String?>(FOCUS_REPLY_TASK, null)
                                        .collectAsStateWithLifecycle()
                                    val tasksViewModel: TasksViewModel = viewModel(
                                        factory = TasksViewModel.factory(
                                            tasksRepository = container.tasksRepository,
                                            approvalsRepository = container.approvalsRepository,
                                            syncRepository = container.syncRepository,
                                            agentApi = container.agentApi,
                                        ),
                                    )
                                    if (useListDetail) {
                                        Row(modifier = Modifier.fillMaxSize()) {
                                            Box(
                                                modifier = Modifier
                                                    .weight(0.44f)
                                                    .fillMaxHeight(),
                                            ) {
                                                TasksScreen(
                                                    viewModel = tasksViewModel,
                                                    selectedTaskId = expandedSelectedTaskId,
                                                    onTaskClick = { taskId ->
                                                        expandedSelectedTaskId = taskId
                                                    },
                                                )
                                            }
                                            Box(
                                                modifier = Modifier
                                                    .width(1.dp)
                                                    .fillMaxHeight()
                                                    .background(tokens.border),
                                            )
                                            Box(
                                                modifier = Modifier
                                                    .weight(0.56f)
                                                    .fillMaxHeight(),
                                            ) {
                                                val selectedId = expandedSelectedTaskId
                                                if (selectedId != null) {
                                                    WhenRead(selectedId) {
                                                        container.rafiqNotifier.clearTaskAlerts(selectedId)
                                                    }
                                                    val detailVm: TaskDetailViewModel = viewModel(
                                                        key = "pane_task_detail_$selectedId",
                                                        factory = TaskDetailViewModel.factory(
                                                            taskId = selectedId,
                                                            tasksRepository = container.tasksRepository,
                                                            taskEventsRepository = container.taskEventsRepository,
                                                            approvalsRepository = container.approvalsRepository,
                                                            agentApi = container.agentApi,
                                                            syncRepository = container.syncRepository,
                                                            settingsRepository = container.settingsRepository,
                                                        ),
                                                    )
                                                    TaskDetailScreen(
                                                        viewModel = detailVm,
                                                        onBack = { expandedSelectedTaskId = null },
                                                        onOpenDiff = { taskId ->
                                                            navController.navigate(RafiqRoute.TaskDiff(taskId))
                                                        },
                                                        onOpenApprovals = {
                                                            navController.navigate(RafiqRoute.Approvals) {
                                                                popUpTo<RafiqRoute.Tasks> { saveState = true }
                                                                launchSingleTop = true
                                                                restoreState = true
                                                            }
                                                        },
                                                        focusReplyRequest = replyTaskId == selectedId,
                                                        onFocusReplyHandled = {
                                                            entry.savedStateHandle[FOCUS_REPLY_TASK] = null
                                                        },
                                                        onOpenTask = { taskId ->
                                                            expandedSelectedTaskId = taskId
                                                        },
                                                        onOpenFile = { taskId, path ->
                                                            navController.navigate(RafiqRoute.TaskFile(taskId, path))
                                                        },
                                                    )
                                                } else {
                                                    EmptyTabPlaceholder(
                                                        icon = Icons.Outlined.Terminal,
                                                        title = stringResource(R.string.tasks_title),
                                                        subtitle = stringResource(R.string.tasks_select_prompt),
                                                    )
                                                }
                                            }
                                        }
                                    } else {
                                        TasksScreen(
                                            viewModel = tasksViewModel,
                                            onTaskClick = { taskId ->
                                                navController.navigate(RafiqRoute.TaskDetail(taskId))
                                            },
                                        )
                                    }
                                }
                                composable<RafiqRoute.TaskDetail> { entry ->
                                    val args = entry.toRoute<RafiqRoute.TaskDetail>()
                                    WhenRead(args.taskId) { container.rafiqNotifier.clearTaskAlerts(args.taskId) }
                                    val focusApprovalId by entry.savedStateHandle
                                        .getStateFlow<String?>(FOCUS_APPROVAL_KEY, null)
                                        .collectAsStateWithLifecycle()
                                    val replyTaskId by entry.savedStateHandle
                                        .getStateFlow<String?>(FOCUS_REPLY_TASK, null)
                                        .collectAsStateWithLifecycle()
                                    val detailViewModel: TaskDetailViewModel = viewModel(
                                        key = "task_detail_${args.taskId}",
                                        factory = TaskDetailViewModel.factory(
                                            taskId = args.taskId,
                                            tasksRepository = container.tasksRepository,
                                            taskEventsRepository = container.taskEventsRepository,
                                            approvalsRepository = container.approvalsRepository,
                                            agentApi = container.agentApi,
                                            syncRepository = container.syncRepository,
                                            settingsRepository = container.settingsRepository,
                                        ),
                                    )
                                    TaskDetailScreen(
                                        viewModel = detailViewModel,
                                        onBack = { navController.popBackStack() },
                                        onOpenDiff = { taskId ->
                                            navController.navigate(RafiqRoute.TaskDiff(taskId))
                                        },
                                        onOpenApprovals = {
                                            navController.navigate(RafiqRoute.Approvals) {
                                                popUpTo<RafiqRoute.Tasks> { saveState = true }
                                                launchSingleTop = true
                                                restoreState = true
                                            }
                                        },
                                        focusReplyRequest = replyTaskId == args.taskId,
                                        onFocusReplyHandled = {
                                            entry.savedStateHandle[FOCUS_REPLY_TASK] = null
                                        },
                                        focusApprovalId = focusApprovalId,
                                        onFocusApprovalHandled = {
                                            entry.savedStateHandle[FOCUS_APPROVAL_KEY] = null as String?
                                        },
                                        onOpenTask = { taskId ->
                                            navController.navigate(RafiqRoute.TaskDetail(taskId))
                                        },
                                        onOpenFile = { taskId, path ->
                                            navController.navigate(RafiqRoute.TaskFile(taskId, path))
                                        },
                                    )
                                }
                                composable<RafiqRoute.TaskDiff> { entry ->
                                    val args = entry.toRoute<RafiqRoute.TaskDiff>()
                                    val diffViewModel: TaskDiffViewModel = viewModel(
                                        key = "task_diff_${args.taskId}",
                                        factory = TaskDiffViewModel.factory(
                                            taskId = args.taskId,
                                            agentApi = container.agentApi,
                                            syncRepository = container.syncRepository,
                                            tasksRepository = container.tasksRepository,
                                        ),
                                    )
                                    TaskDiffScreen(
                                        viewModel = diffViewModel,
                                        onBack = { navController.popBackStack() },
                                        onReply = {
                                            navController.previousBackStackEntry
                                                ?.savedStateHandle
                                                ?.set(FOCUS_REPLY_TASK, args.taskId)
                                            navController.popBackStack()
                                        },
                                        onMarkedDone = { navController.popBackStack() },
                                        onPreviewFile = { path ->
                                            navController.navigate(RafiqRoute.TaskFile(args.taskId, path))
                                        },
                                    )
                                }
                                composable<RafiqRoute.TaskFile> { entry ->
                                    val args = entry.toRoute<RafiqRoute.TaskFile>()
                                    val fileViewerViewModel: TaskFileViewerViewModel = viewModel(
                                        key = "task_file_${args.taskId}_${args.path}",
                                        factory = TaskFileViewerViewModel.factory(
                                            taskId = args.taskId,
                                            path = args.path,
                                            agentApi = container.agentApi,
                                        ),
                                    )
                                    TaskFileViewerScreen(
                                        viewModel = fileViewerViewModel,
                                        onBack = { navController.popBackStack() },
                                    )
                                }
                                composable<RafiqRoute.Approvals> {
                                    val approvalsViewModel: ApprovalsViewModel = viewModel(
                                        factory = ApprovalsViewModel.factory(
                                            approvalsRepository = container.approvalsRepository,
                                            tasksRepository = container.tasksRepository,
                                            settingsRepository = container.settingsRepository,
                                            agentApi = container.agentApi,
                                            syncRepository = container.syncRepository,
                                        ),
                                    )
                                    ApprovalsScreen(viewModel = approvalsViewModel)
                                }
                                composable<RafiqRoute.Chat> {
                                    WhenRead(Unit) { container.rafiqNotifier.clearBriefAlerts() }
                                    val chatViewModel: ChatViewModel = viewModel(
                                        factory = ChatViewModel.factory(
                                            chatRepository = container.chatRepository,
                                            tasksRepository = container.tasksRepository,
                                            agentApi = container.agentApi,
                                            syncRepository = container.syncRepository,
                                        ),
                                    )
                                    val assistantViewModel: AssistantViewModel = viewModel(
                                        factory = AssistantViewModel.factory(
                                            dao = container.database.assistantMessageDao(),
                                            providerStore = container.aiProviderStore,
                                            settingsRepository = container.settingsRepository,
                                            llmClient = container.llmClient,
                                            toolRegistry = container.appToolRegistry,
                                        ),
                                    )
                                    ChatScreen(
                                        viewModel = chatViewModel,
                                        assistantViewModel = assistantViewModel,
                                        onOpenTask = { taskId ->
                                            navController.navigate(RafiqRoute.TaskDetail(taskId))
                                        },
                                    )
                                }
                                composable<RafiqRoute.Settings> {
                                    SettingsScreen(
                                        viewModel = settingsViewModel,
                                        onPairAgain = {
                                            navController.navigate(RafiqRoute.Pairing(canNavigateBack = true))
                                        },
                                        onServerForgotten = {
                                            expandedSelectedTaskId = null
                                            isPaired = false
                                        },
                                        onOpenAbout = { navController.navigate(RafiqRoute.About) },
                                        onOpenFakeScenarios = { navController.navigate(RafiqRoute.FakeScenarios) },
                                        onOpenDiagnostics = { navController.navigate(RafiqRoute.Diagnostics) },
                                        onOpenAiProvider = { navController.navigate(RafiqRoute.AiProviderSettings) },
                                        log = container.rafiqLog,
                                    )
                                }
                                composable<RafiqRoute.AiProviderSettings> {
                                    val aiProviderViewModel: AiProviderSettingsViewModel = viewModel(
                                        factory = AiProviderSettingsViewModel.factory(
                                            store = container.aiProviderStore,
                                            llmClient = container.llmClient,
                                            taskScheduler = container.taskScheduler,
                                        ),
                                    )
                                    AiProviderSettingsScreen(
                                        viewModel = aiProviderViewModel,
                                        onBack = { navController.popBackStack() },
                                        onOpenTask = { taskId ->
                                            navController.navigate(RafiqRoute.TaskDetail(taskId))
                                        },
                                    )
                                }
                                composable<RafiqRoute.About> {
                                    AboutScreen(
                                        onBack = { navController.popBackStack() },
                                    )
                                }
                                if (BuildConfig.DEBUG) {
                                    composable<RafiqRoute.FakeScenarios> {
                                        val scenariosViewModel: FakeScenariosViewModel = viewModel(
                                            factory = FakeScenariosViewModel.factory(
                                                settingsRepository = container.settingsRepository,
                                                scenarioRunner = container.fakeScenarioRunner,
                                                database = container.database,
                                            ),
                                        )
                                        FakeScenariosScreen(
                                            viewModel = scenariosViewModel,
                                            onBack = { navController.popBackStack() },
                                        )
                                    }
                                    composable<RafiqRoute.Diagnostics> {
                                        val diagnosticsViewModel: DiagnosticsViewModel = viewModel(
                                            factory = DiagnosticsViewModel.factory(
                                                settingsRepository = container.settingsRepository,
                                                sessionStore = container.sessionStore,
                                                eventStream = container.eventStream,
                                                pushController = container.pushController,
                                                database = container.database,
                                                rafiqLog = container.rafiqLog,
                                                fakeBackend = container.fakeBackend,
                                                pushDelivery = container.unifiedPushPushController,
                                                stayConnected = container.stayConnectedController.state,
                                                lastEventAtMs = container.lastEventAtMs,
                                            ),
                                        )
                                        DiagnosticsScreen(
                                            viewModel = diagnosticsViewModel,
                                            onBack = { navController.popBackStack() },
                                        )
                                    }
                                }
                            }
                            BackOnlineToast(
                                visible = showBackOnlineToast && !isOnPairing,
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .padding(top = 8.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

private const val ALERT_TASK_WAIT_MS = 5_000L
private const val FOCUS_APPROVAL_KEY = "focus_approval"

private fun NavController.openAlertPlace(place: AlertPlace) {
    when (place) {
        is AlertPlace.TaskPage -> {
            val open = currentBackStackEntry
                ?.takeIf { it.destination.hasRoute<RafiqRoute.TaskDetail>() }
                ?.toRoute<RafiqRoute.TaskDetail>()
            // Already on that page: stay, so a reply being typed there isn't lost.
            if (open?.taskId != place.taskId) {
                navigate(RafiqRoute.TaskDetail(place.taskId)) {
                    popUpTo<RafiqRoute.Tasks> { saveState = false }
                }
            }
            currentBackStackEntry?.savedStateHandle?.set(FOCUS_APPROVAL_KEY, place.approvalId)
        }

        is AlertPlace.Tab -> {
            val route: RafiqRoute = when (place.destination) {
                RafiqNotifier.DESTINATION_APPROVALS -> RafiqRoute.Approvals
                RafiqNotifier.DESTINATION_CHAT -> RafiqRoute.Chat
                else -> RafiqRoute.Tasks
            }
            navigate(route) {
                popUpTo<RafiqRoute.Tasks> { inclusive = route == RafiqRoute.Tasks }
                launchSingleTop = true
            }
        }
    }
}

/** Runs [onRead] each time the screen it sits on comes into view. */
@Composable
private fun WhenRead(key: Any, onRead: () -> Unit) {
    LifecycleStartEffect(key) {
        onRead()
        onStopOrDispose { }
    }
}

/**
 * The offline strip belongs to the paired shell only: never on the pairing flow, and never
 * while the revoked banner (which already explains the state) is showing.
 */
internal fun shouldShowOfflineBanner(
    isPaired: Boolean,
    isOnline: Boolean,
    isUnauthorized: Boolean,
    isOnPairing: Boolean,
): Boolean = isPaired && !isOnline && !isUnauthorized && !isOnPairing
