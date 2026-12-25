package app.rafiq.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.rafiq.R
import app.rafiq.core.contracts.Approval
import app.rafiq.core.contracts.Decision
import app.rafiq.data.local.AssistantMessageEntity
import app.rafiq.data.local.AssistantMessageRole
import app.rafiq.data.local.AssistantToolStatus
import app.rafiq.domain.ai.AiToolRisk
import app.rafiq.domain.ai.ChatMode
import app.rafiq.ui.components.BidiDirectionBlock
import app.rafiq.ui.components.DeviceAuthResult
import app.rafiq.ui.components.LocalDeviceLockAuthenticator
import app.rafiq.ui.components.LtrMonoText
import app.rafiq.ui.components.MarkdownText
import app.rafiq.ui.components.findFragmentActivity
import app.rafiq.ui.components.performConfirmHaptic
import app.rafiq.ui.components.performRejectHaptic
import app.rafiq.ui.components.rafiqAccentStripe
import app.rafiq.ui.theme.RafiqDimens
import app.rafiq.ui.theme.RafiqTheme
import kotlinx.coroutines.launch
import java.time.Instant

@Composable
fun ChatModeSwitcherBar(
    selectedMode: ChatMode,
    modelBadge: String?,
    onSelectMode: (ChatMode) -> Unit,
    onClearAssistant: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val tokens = RafiqTheme.tokens
    Surface(
        color = tokens.background,
        modifier = modifier
            .fillMaxWidth()
            .testTag("chat_mode_switcher"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = RafiqDimens.ScreenPaddingH, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listOf(
                ChatMode.COORDINATOR to R.string.chat_mode_coordinator,
                ChatMode.ASSISTANT to R.string.chat_mode_assistant,
            ).forEach { (mode, labelRes) ->
                val selected = mode == selectedMode
                Surface(
                    shape = CircleShape,
                    color = if (selected) tokens.primaryContainer else tokens.surface,
                    border = BorderStroke(
                        1.dp,
                        if (selected) tokens.primary.copy(alpha = 0.6f) else tokens.border,
                    ),
                    modifier = Modifier
                        .defaultMinSize(minHeight = RafiqDimens.MinTouchTarget)
                        .clip(CircleShape)
                        .clickable { onSelectMode(mode) }
                        .testTag("chat_mode_${mode.name.lowercase()}"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (mode == ChatMode.ASSISTANT) {
                            Icon(
                                imageVector = Icons.Outlined.AutoAwesome,
                                contentDescription = null,
                                tint = if (selected) tokens.primary else tokens.mutedText,
                                modifier = Modifier.size(RafiqDimens.IconSmall),
                            )
                        }
                        Text(
                            text = stringResource(labelRes),
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                            color = if (selected) tokens.onPrimaryContainer else tokens.mutedText,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.weight(1f))

            if (selectedMode == ChatMode.ASSISTANT && !modelBadge.isNullOrBlank()) {
                Surface(
                    shape = CircleShape,
                    color = tokens.surfaceElevated,
                    border = BorderStroke(1.dp, tokens.border),
                ) {
                    LtrMonoText(
                        text = modelBadge,
                        style = MaterialTheme.typography.labelSmall.copy(color = tokens.mutedText),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .widthIn(max = 120.dp)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }

            if (selectedMode == ChatMode.ASSISTANT && onClearAssistant != null) {
                IconButton(
                    onClick = onClearAssistant,
                    modifier = Modifier.testTag("assistant_clear_button"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.DeleteSweep,
                        contentDescription = stringResource(R.string.assistant_clear_cd),
                        tint = tokens.mutedText,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AssistantChatBody(
    uiState: AssistantUiState,
    onDraftChange: (String) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onRetry: () -> Unit,
    onDismissError: () -> Unit,
    onStarterClick: (String) -> Unit,
    onConfirmAction: (String) -> Unit,
    onCancelAction: (String) -> Unit,
    onDecideApproval: (String, Approval, Decision) -> Unit,
    onRetryApprovals: () -> Unit,
    nowProvider: () -> Instant,
    modifier: Modifier = Modifier,
) {
    val tokens = RafiqTheme.tokens
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val authenticator = LocalDeviceLockAuthenticator.current
    var authErrorMessage by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(uiState.messages.size, uiState.isRunning) {
        if (uiState.messages.isNotEmpty()) {
            listState.animateScrollToItem(uiState.messages.lastIndex)
        }
    }

    val visibleItems = remember(uiState.messages) {
        uiState.messages.filter { row ->
            !(row.role == AssistantMessageRole.ASSISTANT && row.text.isNullOrBlank())
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .testTag("assistant_chat_body"),
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.TopCenter,
        ) {
            if (visibleItems.isEmpty() && !uiState.isRunning) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .widthIn(max = RafiqDimens.MaxContentWidth)
                        .padding(24.dp)
                        .testTag("assistant_empty_state"),
                    verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Surface(
                        shape = CircleShape,
                        color = tokens.primaryContainer,
                        modifier = Modifier.size(52.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Outlined.AutoAwesome,
                                contentDescription = null,
                                tint = tokens.primary,
                                modifier = Modifier.size(26.dp),
                            )
                        }
                    }
                    Text(
                        text = stringResource(R.string.assistant_empty_title),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = tokens.text,
                    )
                    Text(
                        text = stringResource(R.string.assistant_empty_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.mutedText,
                    )
                    val starters = listOf(
                        stringResource(R.string.assistant_starter_needs_you),
                        stringResource(R.string.assistant_starter_agents),
                        stringResource(R.string.assistant_starter_costs),
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        starters.forEachIndexed { idx, prompt ->
                            Surface(
                                shape = CircleShape,
                                color = tokens.surface,
                                border = BorderStroke(1.dp, tokens.borderStrong),
                                modifier = Modifier
                                    .defaultMinSize(minHeight = RafiqDimens.MinTouchTarget)
                                    .clip(CircleShape)
                                    .clickable { onStarterClick(prompt) }
                                    .testTag("assistant_starter_$idx"),
                            ) {
                                Box(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = prompt,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = tokens.primary,
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .widthIn(max = 720.dp)
                        .testTag("assistant_message_list"),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(items = visibleItems, key = { it.id }) { row ->
                        when (row.role) {
                            AssistantMessageRole.USER -> AssistantTextBubble(
                                text = row.text.orEmpty(),
                                isUser = true,
                            )

                            AssistantMessageRole.ASSISTANT -> AssistantTextBubble(
                                text = row.text.orEmpty(),
                                isUser = false,
                            )

                            AssistantMessageRole.TOOL -> {
                                val isConfirmCard = row.toolRisk == AiToolRisk.CONFIRM_ACTION.name ||
                                    row.toolRisk == AiToolRisk.CONFIRM_APPROVAL.name
                                val approvalCard = approvalToShow(row, uiState.approvalCards[row.id])
                                if (approvalCard != null) {
                                    AssistantApprovalCard(
                                        row = row,
                                        card = approvalCard,
                                        isBusy = uiState.isRunning,
                                        confirmBeforeApprove = uiState.confirmBeforeApprove,
                                        nowProvider = nowProvider,
                                        onDecide = { approval, decision ->
                                            if (decision == Decision.APPROVE && uiState.confirmBeforeApprove) {
                                                scope.launch {
                                                    when (
                                                        val res = authenticator.authenticate(
                                                            activity = context.findFragmentActivity(),
                                                            title = context.getString(R.string.approval_auth_title),
                                                            subtitle = context.getString(
                                                                R.string.approval_auth_subtitle,
                                                                approval.title,
                                                            ),
                                                        )
                                                    ) {
                                                        is DeviceAuthResult.Authenticated -> {
                                                            authErrorMessage = null
                                                            onDecideApproval(row.id, approval, decision)
                                                        }

                                                        is DeviceAuthResult.Error -> {
                                                            authErrorMessage = res.message
                                                        }

                                                        DeviceAuthResult.Cancelled -> Unit
                                                    }
                                                }
                                            } else {
                                                onDecideApproval(row.id, approval, decision)
                                            }
                                        },
                                        onClose = { onCancelAction(row.id) },
                                        onRetry = onRetryApprovals,
                                    )
                                } else if (isConfirmCard) {
                                    AssistantConfirmationCard(
                                        row = row,
                                        isApproval = row.toolRisk == AiToolRisk.CONFIRM_APPROVAL.name,
                                        onConfirm = { onConfirmAction(row.id) },
                                        onCancel = { onCancelAction(row.id) },
                                    )
                                } else {
                                    AssistantToolStatusChip(row = row)
                                }
                            }
                        }
                    }

                    if (uiState.isRunning) {
                        item(key = "assistant_running_indicator") {
                            Row(
                                modifier = Modifier
                                    .padding(vertical = 4.dp)
                                    .testTag("assistant_thinking_indicator"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                CircularProgressIndicator(
                                    strokeWidth = 2.dp,
                                    color = tokens.primary,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = stringResource(R.string.task_detail_thinking),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = tokens.mutedText,
                                )
                            }
                        }
                    }
                }
            }
        }

        val bannerError = authErrorMessage ?: uiState.errorMessage
        if (bannerError != null) {
            val localizedError = when (uiState.errorCode) {
                "unauthorized" -> stringResource(R.string.ai_error_unauthorized)
                "forbidden" -> stringResource(R.string.ai_error_forbidden)
                "rate_limited" -> stringResource(R.string.ai_error_rate_limited)
                "cleartext_blocked" -> stringResource(R.string.ai_error_cleartext)
                "invalid_url" -> stringResource(R.string.ai_error_invalid_url)
                "network_error" -> stringResource(R.string.ai_error_unreachable)
                "unknown_model" -> stringResource(R.string.ai_error_unknown_model)
                else -> bannerError
            }
            Surface(
                color = tokens.dangerContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("assistant_error_banner"),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ErrorOutline,
                        contentDescription = null,
                        tint = tokens.danger,
                        modifier = Modifier.size(RafiqDimens.IconMedium),
                    )
                    Text(
                        text = localizedError,
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.onDangerContainer,
                        modifier = Modifier.weight(1f),
                    )
                    if (authErrorMessage == null) {
                        TextButton(onClick = onRetry) {
                            Text(stringResource(R.string.task_files_retry), color = tokens.danger)
                        }
                    }
                    IconButton(
                        onClick = {
                            authErrorMessage = null
                            onDismissError()
                        },
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = stringResource(R.string.new_task_close_cd),
                            tint = tokens.onDangerContainer,
                        )
                    }
                }
            }
        }

        // Composer bar
        Surface(
            color = tokens.surface,
            tonalElevation = RafiqDimens.ElevationBar,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = uiState.draft,
                    onValueChange = onDraftChange,
                    placeholder = { Text(stringResource(R.string.assistant_input_placeholder)) },
                    maxLines = 4,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = tokens.primary,
                        unfocusedBorderColor = tokens.border,
                        focusedTextColor = tokens.text,
                        unfocusedTextColor = tokens.text,
                        cursorColor = tokens.primary,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("assistant_input"),
                )
                if (uiState.isRunning) {
                    IconButton(
                        onClick = onStop,
                        modifier = Modifier
                            .size(RafiqDimens.MinTouchTarget)
                            .clip(CircleShape)
                            .background(tokens.dangerContainer)
                            .testTag("assistant_stop_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Stop,
                            contentDescription = stringResource(R.string.assistant_stop_cd),
                            tint = tokens.danger,
                        )
                    }
                } else {
                    val canSend = uiState.draft.isNotBlank()
                    IconButton(
                        onClick = onSend,
                        enabled = canSend,
                        modifier = Modifier
                            .size(RafiqDimens.MinTouchTarget)
                            .clip(CircleShape)
                            .background(if (canSend) tokens.primary else tokens.surfaceElevated)
                            .testTag("assistant_send_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Send,
                            contentDescription = stringResource(R.string.chat_send_cd),
                            tint = if (canSend) tokens.onPrimary else tokens.mutedText,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AssistantTextBubble(
    text: String,
    isUser: Boolean,
) {
    val tokens = RafiqTheme.tokens
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
    ) {
        Surface(
            shape = RoundedCornerShape(
                topStart = 16.dp,
                topEnd = 16.dp,
                bottomStart = if (isUser) 16.dp else 4.dp,
                bottomEnd = if (isUser) 4.dp else 16.dp,
            ),
            color = if (isUser) tokens.primaryContainer else tokens.surface,
            border = if (isUser) null else BorderStroke(1.dp, tokens.border),
            modifier = Modifier.widthIn(max = RafiqDimens.MaxChatBubbleWidth + 40.dp),
        ) {
            Box(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                BidiDirectionBlock(text = text) {
                    if (isUser) {
                        Text(
                            text = text,
                            style = MaterialTheme.typography.bodyMedium,
                            color = tokens.onPrimaryContainer,
                        )
                    } else {
                        MarkdownText(markdown = text)
                    }
                }
            }
        }
    }
}

@Composable
private fun AssistantToolStatusChip(row: AssistantMessageEntity) {
    val tokens = RafiqTheme.tokens
    var expanded by remember(row.id) { mutableStateOf(false) }
    val (statusLabelRes, tint) = when (row.toolStatus) {
        AssistantToolStatus.RUNNING -> R.string.task_detail_tool_running to tokens.primary
        AssistantToolStatus.FAILED -> R.string.task_detail_tool_failed to tokens.danger
        AssistantToolStatus.CANCELLED -> R.string.assistant_action_cancelled to tokens.mutedText
        AssistantToolStatus.INTERRUPTED -> R.string.assistant_tool_stopped to tokens.mutedText
        else -> R.string.task_detail_tool_done to tokens.primary
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Surface(
            shape = CircleShape,
            color = tokens.surfaceElevated,
            border = BorderStroke(1.dp, tokens.border),
            modifier = Modifier
                .defaultMinSize(minHeight = RafiqDimens.MinTouchTarget)
                .clip(CircleShape)
                .clickable { expanded = !expanded }
                .testTag("assistant_tool_chip_${row.id}"),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = if (row.toolStatus == AssistantToolStatus.DONE) {
                        Icons.Outlined.CheckCircle
                    } else {
                        Icons.Outlined.Build
                    },
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(RafiqDimens.IconSmall),
                )
                LtrMonoText(
                    text = row.toolName.orEmpty(),
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = tokens.codeTextStyle.fontFamily,
                        color = tokens.text,
                    ),
                )
                Text(
                    text = "· ${stringResource(statusLabelRes)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = tint,
                )
            }
        }
        AnimatedVisibility(visible = expanded && !row.toolArgsJson.isNullOrBlank()) {
            Surface(
                shape = MaterialTheme.shapes.small,
                color = tokens.surface,
                border = BorderStroke(1.dp, tokens.border),
            ) {
                LtrMonoText(
                    text = row.toolArgsJson.orEmpty(),
                    style = tokens.codeTextStyle.copy(color = tokens.mutedText),
                    maxLines = 8,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(10.dp),
                )
            }
        }
    }
}

@Composable
private fun AssistantConfirmationCard(
    row: AssistantMessageEntity,
    isApproval: Boolean,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    val tokens = RafiqTheme.tokens
    val view = LocalView.current
    val isPending = row.toolStatus == AssistantToolStatus.AWAITING_CONFIRMATION
    val isDestructive = row.toolName == "cancel_task" ||
        row.toolName == "revoke_device" ||
        row.toolName == "cancel_scheduled_task"
    val stripeColor = when {
        row.toolStatus == AssistantToolStatus.FAILED -> tokens.danger
        row.toolStatus == AssistantToolStatus.CONFIRMED -> tokens.primary
        row.toolStatus == AssistantToolStatus.CANCELLED -> tokens.mutedText
        row.toolStatus == AssistantToolStatus.INTERRUPTED -> tokens.warning
        isApproval -> tokens.warning
        isDestructive -> tokens.danger
        else -> tokens.primary
    }
    val params = remember(row.toolArgsJson) { AssistantViewModel.summarizeArgs(row.toolArgsJson) }

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = tokens.surface,
        border = BorderStroke(1.dp, stripeColor.copy(alpha = 0.45f)),
        tonalElevation = RafiqDimens.ElevationCard,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("assistant_confirm_card_${row.id}"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .rafiqAccentStripe(stripeColor)
                .padding(RafiqDimens.CardPadding),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = if (isApproval) Icons.Outlined.Lock else Icons.Outlined.Build,
                    contentDescription = null,
                    tint = stripeColor,
                    modifier = Modifier.size(RafiqDimens.IconMedium),
                )
                Text(
                    text = stringResource(
                        if (isApproval) {
                            R.string.assistant_confirm_approval_title
                        } else {
                            R.string.assistant_confirm_action_title
                        },
                    ),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = tokens.text,
                    modifier = Modifier.weight(1f),
                )
                LtrMonoText(
                    text = row.toolName.orEmpty(),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = tokens.codeTextStyle.fontFamily,
                        color = stripeColor,
                    ),
                )
            }

            params.forEach { (key, value) ->
                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    LtrMonoText(
                        text = key,
                        style = MaterialTheme.typography.labelSmall.copy(color = tokens.mutedText),
                    )
                    ConfirmationValue(rowId = row.id, name = key, value = value)
                }
            }

            // An approval that still waits has its own card, so it never gets these buttons.
            if (isPending && !isApproval) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = {
                            view.performRejectHaptic()
                            onCancel()
                        },
                        border = BorderStroke(1.dp, tokens.borderStrong),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = tokens.danger),
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = RafiqDimens.MinTouchTarget)
                            .testTag("assistant_action_cancel_${row.id}"),
                    ) {
                        Text(stringResource(R.string.task_detail_action_cancel))
                    }
                    Button(
                        onClick = {
                            view.performConfirmHaptic()
                            onConfirm()
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isDestructive) tokens.danger else tokens.primary,
                            contentColor = if (isDestructive) tokens.onDanger else tokens.onPrimary,
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = RafiqDimens.MinTouchTarget)
                            .testTag("assistant_action_confirm_${row.id}"),
                    ) {
                        Text(stringResource(R.string.assistant_action_confirm))
                    }
                }
            } else {
                val statusRes = when (row.toolStatus) {
                    AssistantToolStatus.RUNNING -> R.string.task_detail_tool_running
                    AssistantToolStatus.CONFIRMED -> R.string.assistant_action_confirmed
                    AssistantToolStatus.CANCELLED -> R.string.assistant_action_cancelled
                    AssistantToolStatus.INTERRUPTED -> R.string.assistant_action_interrupted
                    AssistantToolStatus.FAILED -> R.string.task_detail_tool_failed
                    else -> R.string.task_detail_tool_done
                }
                Text(
                    text = stringResource(statusRes),
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = stripeColor,
                )
            }
        }
    }
}

/** Long values start with four lines, and the user can open the rest before they confirm. */
@Composable
private fun ConfirmationValue(rowId: String, name: String, value: String) {
    val tokens = RafiqTheme.tokens
    var expanded by rememberSaveable(rowId, name) { mutableStateOf(false) }
    var isLong by remember(rowId, name, value) { mutableStateOf(false) }
    Text(
        text = value,
        style = MaterialTheme.typography.bodySmall,
        color = tokens.text,
        maxLines = if (expanded) Int.MAX_VALUE else 4,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { layout -> if (layout.hasVisualOverflow) isLong = true },
    )
    if (isLong || expanded) {
        TextButton(
            onClick = { expanded = !expanded },
            modifier = Modifier
                .defaultMinSize(minHeight = RafiqDimens.MinTouchTarget)
                .testTag("assistant_value_show_all_${rowId}_$name"),
        ) {
            Text(
                text = stringResource(if (expanded) R.string.approval_show_less else R.string.approval_show_all),
                style = MaterialTheme.typography.labelMedium,
                color = tokens.primary,
            )
        }
    }
}
