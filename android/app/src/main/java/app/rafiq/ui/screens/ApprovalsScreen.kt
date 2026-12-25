package app.rafiq.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rafiq.R
import app.rafiq.core.contracts.Approval
import app.rafiq.core.contracts.Decision
import app.rafiq.ui.components.ApprovalCard
import app.rafiq.ui.components.ApprovalOutcome
import app.rafiq.ui.components.LocalDeviceLockAuthenticator
import app.rafiq.ui.components.findFragmentActivity
import app.rafiq.ui.components.labelRes
import app.rafiq.ui.components.rafiqTopSheen
import app.rafiq.ui.components.text
import app.rafiq.ui.theme.LocalReducedMotion
import app.rafiq.ui.theme.RafiqDimens
import app.rafiq.ui.theme.RafiqMotionTokens
import app.rafiq.ui.theme.RafiqTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ApprovalsScreen(
    viewModel: ApprovalsViewModel,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val tokens = RafiqTheme.tokens
    val context = LocalContext.current
    val activity = remember(context) { context.findFragmentActivity() }
    val deviceLockAuthenticator = LocalDeviceLockAuthenticator.current
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val reducedMotion = LocalReducedMotion.current

    var now by remember(viewModel) { mutableStateOf(viewModel.currentNow()) }
    LaunchedEffect(viewModel) {
        while (true) {
            delay(COUNTDOWN_TICK_MS)
            now = viewModel.currentNow()
        }
    }

    // Track newly appended pending cards during an approval storm without shifting cards above.
    var baselineCaptured by remember { mutableStateOf(false) }
    var knownPendingIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var unseenNewIds by remember { mutableStateOf<List<String>>(emptyList()) }

    LaunchedEffect(uiState.isLoaded, uiState.pending) {
        if (!uiState.isLoaded) return@LaunchedEffect
        val currentIds = uiState.pending.map { it.id }
        val currentIdSet = currentIds.toSet()
        if (!baselineCaptured) {
            knownPendingIds = currentIdSet
            baselineCaptured = true
            unseenNewIds = emptyList()
        } else {
            val added = currentIds.filter { it !in knownPendingIds }
            knownPendingIds = knownPendingIds + currentIdSet
            val remainingUnseen = unseenNewIds.filter { it in currentIdSet }
            unseenNewIds = (remainingUnseen + added).distinct()
        }
    }

    LaunchedEffect(
        uiState.pending,
        listState.firstVisibleItemIndex,
        listState.firstVisibleItemScrollOffset,
        listState.layoutInfo.visibleItemsInfo,
    ) {
        val visibleItems = listState.layoutInfo.visibleItemsInfo
        if (visibleItems.isEmpty() || unseenNewIds.isEmpty()) return@LaunchedEffect
        val visibleKeys = visibleItems.map { it.key }.toSet()
        val filtered = unseenNewIds.filter { id ->
            pendingItemKey(id) !in visibleKeys
        }
        if (filtered.size != unseenNewIds.size) {
            unseenNewIds = filtered
        }
    }

    val handleDecision: (Approval, Decision) -> Unit = { approval, decision ->
        val authTitle = context.getString(R.string.approval_auth_title)
        val authSubtitle = context.getString(R.string.approval_auth_subtitle, approval.title)
        viewModel.submitDecision(
            approval = approval,
            decision = decision,
            verifyDeviceLock = {
                deviceLockAuthenticator.authenticate(
                    activity = activity,
                    title = authTitle,
                    subtitle = authSubtitle,
                )
            },
            onOutcome = { outcome ->
                when (outcome) {
                    is ApprovalOutcome.ConflictResolved -> {
                        val stateText = context.getString(outcome.approval.state.labelRes())
                        val msg = context.getString(R.string.approval_conflict_updated, stateText)
                        scope.launch { snackbarHostState.showSnackbar(msg) }
                    }
                    is ApprovalOutcome.Expired -> {
                        val msg = context.getString(R.string.approval_expired_message)
                        scope.launch { snackbarHostState.showSnackbar(msg) }
                    }
                    else -> Unit
                }
            },
        )
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag("approvals_screen"),
        contentAlignment = Alignment.TopCenter,
    ) {
        PullToRefreshBox(
            isRefreshing = uiState.isRefreshing,
            onRefresh = viewModel::refresh,
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 600.dp)
                .testTag("approvals_pull_refresh"),
        ) {
            if (uiState.isLoaded && uiState.isEmpty && !uiState.isRefreshing) {
                EmptyTabPlaceholder(
                    icon = Icons.Outlined.VerifiedUser,
                    title = stringResource(R.string.approvals_empty_title),
                    subtitle = stringResource(R.string.approvals_empty_subtitle),
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("approvals_list"),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = 12.dp,
                        bottom = 84.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (uiState.refreshError != null) {
                        item(key = "approvals_refresh_error") {
                            Surface(
                                shape = MaterialTheme.shapes.medium,
                                color = tokens.surfaceElevated,
                                border = BorderStroke(1.dp, tokens.danger),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .rafiqTopSheen(tokens.sheen)
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = if (uiState.isOfflineRefresh) {
                                            stringResource(R.string.refresh_offline)
                                        } else {
                                            uiState.refreshError?.text().orEmpty()
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = tokens.danger,
                                        modifier = Modifier.weight(1f),
                                    )
                                    TextButton(
                                        onClick = viewModel::refresh,
                                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                                    ) {
                                        Text(
                                            text = stringResource(R.string.new_task_retry),
                                            color = tokens.primary,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (uiState.pending.isNotEmpty()) {
                        item(key = "header_pending") {
                            ApprovalSectionHeader(
                                title = stringResource(R.string.approvals_section_pending),
                                count = uiState.pending.size,
                                accentColor = tokens.warning,
                                testTag = "approvals_section_pending",
                            )
                        }
                        items(
                            items = uiState.pending,
                            key = { pendingItemKey(it.id) },
                        ) { approval ->
                            ApprovalCard(
                                approval = approval,
                                taskTitle = uiState.taskTitlesById[approval.taskId],
                                isInFlight = approval.id in uiState.inFlightIds,
                                errorMessage = uiState.errorsById[approval.id]?.text(),
                                now = now,
                                onDeny = { target -> handleDecision(target, Decision.DENY) },
                                onApprove = { target -> handleDecision(target, Decision.APPROVE) },
                                modifier = Modifier.animateItem(),
                            )
                        }
                    }

                    if (uiState.history.isNotEmpty()) {
                        item(key = "header_history") {
                            ApprovalSectionHeader(
                                title = stringResource(R.string.approvals_section_history),
                                count = uiState.history.size,
                                accentColor = tokens.mutedText,
                                testTag = "approvals_section_history",
                            )
                        }
                        items(
                            items = uiState.history,
                            key = { "history_${it.id}" },
                        ) { approval ->
                            ApprovalCard(
                                approval = approval,
                                taskTitle = uiState.taskTitlesById[approval.taskId],
                                isInFlight = false,
                                errorMessage = null,
                                now = now,
                                onDeny = {},
                                onApprove = {},
                                modifier = Modifier.animateItem(),
                            )
                        }
                    }
                }
            }
        }

        // Floating pill showing newly added off-screen pending approvals ("3 new")
        AnimatedVisibility(
            visible = unseenNewIds.isNotEmpty(),
            enter = if (reducedMotion) fadeIn() else fadeIn() + slideInVertically(
                animationSpec = RafiqMotionTokens.snappySpring(),
                initialOffsetY = { it / 2 },
            ),
            exit = if (reducedMotion) fadeOut() else fadeOut() + slideOutVertically(
                targetOffsetY = { it / 2 },
            ),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = RafiqDimens.ScreenPaddingH),
        ) {
            val newCount = unseenNewIds.size
            val pillCd = pluralStringResource(R.plurals.approvals_new_pill_cd, newCount, newCount)
            FilledTonalButton(
                onClick = {
                    val firstNewId = unseenNewIds.firstOrNull() ?: return@FilledTonalButton
                    val errorOffset = if (uiState.refreshError != null) 1 else 0
                    val pendingHeaderOffset = if (uiState.pending.isNotEmpty()) 1 else 0
                    val idxInPending = uiState.pending.indexOfFirst { it.id == firstNewId }
                    if (idxInPending >= 0) {
                        val targetIndex = errorOffset + pendingHeaderOffset + idxInPending
                        unseenNewIds = emptyList()
                        scope.launch {
                            listState.animateScrollToItem(targetIndex)
                        }
                    }
                },
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = tokens.primary,
                    contentColor = tokens.onPrimary,
                ),
                shape = CircleShape,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .semantics { contentDescription = pillCd }
                    .testTag("approvals_new_pill"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.ArrowDownward,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = pluralStringResource(R.plurals.approvals_new_pill, newCount, newCount),
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = if (unseenNewIds.isNotEmpty()) 72.dp else 12.dp),
        )
    }
}

@Composable
private fun ApprovalSectionHeader(
    title: String,
    count: Int,
    accentColor: Color,
    testTag: String,
) {
    val tokens = RafiqTheme.tokens
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp, bottom = 2.dp, start = 4.dp, end = 4.dp)
            .semantics { heading() }
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(accentColor),
        )
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            color = tokens.text,
        )
        Text(
            text = count.toString(),
            style = tokens.codeTextStyle.copy(color = tokens.mutedText),
        )
    }
}

private fun pendingItemKey(id: String): String = "pending_$id"

private const val COUNTDOWN_TICK_MS = 15_000L
