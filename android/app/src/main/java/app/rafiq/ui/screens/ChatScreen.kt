package app.rafiq.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rafiq.R
import app.rafiq.data.repository.ChatRepository
import app.rafiq.ui.components.BidiDirectionBlock
import app.rafiq.ui.components.MarkdownText
import app.rafiq.ui.components.rafiqAccentStripe
import app.rafiq.ui.components.rafiqTopSheen
import app.rafiq.domain.ai.ChatMode
import app.rafiq.ui.components.text
import app.rafiq.ui.theme.LocalReducedMotion
import app.rafiq.ui.theme.RafiqDimens
import app.rafiq.ui.theme.RafiqMotionTokens
import app.rafiq.ui.theme.RafiqTheme
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.launch

@Composable
fun ChatScreen(
    viewModel: ChatViewModel,
    onOpenTask: (String) -> Unit,
    modifier: Modifier = Modifier,
    assistantViewModel: AssistantViewModel? = null,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val assistantState = assistantViewModel?.uiState?.collectAsStateWithLifecycle()?.value
    val tokens = RafiqTheme.tokens
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val reducedMotion = LocalReducedMotion.current

    var initialScrollDone by remember { mutableStateOf(false) }
    var previousKeys by remember { mutableStateOf<List<String>>(emptyList()) }

    val showJumpToLatest by remember(uiState.items.size) {
        derivedStateOf {
            val total = listState.layoutInfo.totalItemsCount
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            total > 3 && lastVisible < total - 2
        }
    }

    // Scroll to newest at bottom initially, keep bottom anchored on new replies,
    // and preserve viewport anchor when older history pages prepend at top.
    LaunchedEffect(uiState.items) {
        val currentKeys = uiState.items.map { it.key }
        if (currentKeys.isEmpty()) {
            previousKeys = currentKeys
            return@LaunchedEffect
        }

        if (!initialScrollDone) {
            listState.scrollToItem(currentKeys.lastIndex)
            initialScrollDone = true
            previousKeys = currentKeys
            return@LaunchedEffect
        }

        val prevFirstKey = previousKeys.firstOrNull()
        if (prevFirstKey != null && currentKeys.firstOrNull() != prevFirstKey) {
            val prependedCount = currentKeys.indexOf(prevFirstKey)
            if (prependedCount > 0) {
                val anchorIdx = listState.firstVisibleItemIndex + prependedCount
                val anchorOffset = listState.firstVisibleItemScrollOffset
                listState.scrollToItem(anchorIdx, anchorOffset)
                previousKeys = currentKeys
                return@LaunchedEffect
            }
        }

        val wasNearBottom = previousKeys.isEmpty() ||
            (listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= previousKeys.lastIndex - 1
        if (currentKeys != previousKeys && wasNearBottom) {
            listState.animateScrollToItem(currentKeys.lastIndex)
        }
        previousKeys = currentKeys
    }

    // Trigger chatHistory(before) when the user scrolls up near the oldest cached message.
    LaunchedEffect(
        listState,
        initialScrollDone,
        uiState.hasMoreHistory,
        uiState.isLoadingHistory,
    ) {
        if (!initialScrollDone || !uiState.hasMoreHistory || uiState.isLoadingHistory) {
            return@LaunchedEffect
        }
        snapshotFlow {
            val info = listState.layoutInfo
            Triple(
                listState.firstVisibleItemIndex,
                info.visibleItemsInfo.size < info.totalItemsCount,
                listState.isScrollInProgress,
            )
        }.collect { (firstIdx, isScrollable, isScrolling) ->
            if (firstIdx <= 1 && (isScrollable || isScrolling)) {
                viewModel.loadOlderHistory()
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(tokens.background)
            .imePadding()
            .testTag("chat_screen"),
    ) {
        if (assistantViewModel != null && assistantState != null && assistantState.isProviderConfigured) {
            ChatModeSwitcherBar(
                selectedMode = assistantState.selectedMode,
                modelBadge = assistantState.providerConfig?.model,
                onSelectMode = assistantViewModel::selectMode,
                onClearAssistant = assistantViewModel::clearThread,
            )
        }
        if (assistantViewModel != null &&
            assistantState != null &&
            assistantState.isProviderConfigured &&
            assistantState.selectedMode == ChatMode.ASSISTANT
        ) {
            AssistantChatBody(
                uiState = assistantState,
                onDraftChange = assistantViewModel::onDraftChange,
                onSend = assistantViewModel::sendMessage,
                onStop = assistantViewModel::stopGeneration,
                onRetry = assistantViewModel::retryLastTurn,
                onDismissError = assistantViewModel::dismissError,
                onStarterClick = assistantViewModel::sendStarterPrompt,
                onConfirmAction = assistantViewModel::confirmToolAction,
                onCancelAction = assistantViewModel::cancelToolAction,
                onDecideApproval = assistantViewModel::decideApproval,
                onRetryApprovals = assistantViewModel::retryLoadingApprovals,
                nowProvider = assistantViewModel::currentNow,
                modifier = Modifier.weight(1f),
            )
            return@Column
        }
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.TopCenter,
        ) {
            if (uiState.items.isEmpty() && !uiState.isLoadingHistory) {
                EmptyTabPlaceholder(
                    icon = Icons.AutoMirrored.Outlined.Chat,
                    title = stringResource(R.string.chat_empty_title),
                    subtitle = stringResource(R.string.chat_empty_subtitle),
                    modifier = Modifier.testTag("chat_empty_placeholder"),
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .widthIn(max = 720.dp)
                        .testTag("chat_message_list"),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (uiState.isLoadingHistory) {
                        item(key = "chat_history_loading") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 6.dp)
                                    .testTag("chat_history_loading"),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                CircularProgressIndicator(
                                    color = tokens.primary,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(R.string.chat_loading_history),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = tokens.mutedText,
                                )
                            }
                        }
                    } else if (uiState.historyError != null) {
                        item(key = "chat_history_error") {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                TextButton(onClick = viewModel::loadOlderHistory) {
                                    Text(
                                        text = uiState.historyError?.text().orEmpty(),
                                        color = tokens.danger,
                                    )
                                }
                            }
                        }
                    }

                    itemsIndexed(
                        items = uiState.items,
                        key = { _, item -> item.key },
                    ) { index, displayItem ->
                        val prevRole = (uiState.items.getOrNull(index - 1) as? ChatDisplayItem.PersistedMessage)
                            ?.timelineItem?.message?.role
                        val nextRole = (uiState.items.getOrNull(index + 1) as? ChatDisplayItem.PersistedMessage)
                            ?.timelineItem?.message?.role
                        when (displayItem) {
                            is ChatDisplayItem.PersistedMessage -> {
                                val msg = displayItem.timelineItem.message
                                val isBrief = msg.role.equals(ChatRepository.ROLE_BRIEF, ignoreCase = true) ||
                                    msg.role.equals("brief.posted", ignoreCase = true)
                                if (isBrief) {
                                    MorningBriefCard(
                                        item = displayItem,
                                        onOpenTask = onOpenTask,
                                        modifier = Modifier.animateItem(),
                                    )
                                } else {
                                    val sameAsPrev = prevRole != null && prevRole.equals(msg.role, ignoreCase = true)
                                    val sameAsNext = nextRole != null && nextRole.equals(msg.role, ignoreCase = true)
                                    ChatMessageBubble(
                                        item = displayItem,
                                        sameAsPrev = sameAsPrev,
                                        sameAsNext = sameAsNext,
                                        onRetry = { viewModel.retryMessage(msg.id) },
                                        onOpenTask = onOpenTask,
                                        modifier = Modifier.animateItem(),
                                    )
                                }
                            }

                            is ChatDisplayItem.StreamingReply -> {
                                StreamingReplyBubble(
                                    item = displayItem,
                                    modifier = Modifier.animateItem(),
                                )
                            }
                        }
                    }
                }
            }

            androidx.compose.animation.AnimatedVisibility(
                visible = showJumpToLatest && uiState.items.isNotEmpty(),
                enter = if (reducedMotion) fadeIn() else fadeIn() + slideInVertically(
                    animationSpec = RafiqMotionTokens.snappySpring(),
                    initialOffsetY = { it / 2 },
                ),
                exit = if (reducedMotion) fadeOut() else fadeOut() + slideOutVertically(
                    targetOffsetY = { it / 2 },
                ),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 12.dp),
            ) {
                FilledTonalButton(
                    onClick = {
                        scope.launch {
                            listState.animateScrollToItem(uiState.items.lastIndex)
                        }
                    },
                    shape = CircleShape,
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = tokens.surfaceElevated,
                        contentColor = tokens.primary,
                    ),
                    border = BorderStroke(1.dp, tokens.primary.copy(alpha = 0.4f)),
                    modifier = Modifier
                        .defaultMinSize(minHeight = RafiqDimens.MinTouchTarget)
                        .testTag("chat_jump_to_latest"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ArrowDownward,
                        contentDescription = null,
                        modifier = Modifier.size(RafiqDimens.IconSmall),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.chat_jump_to_latest),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }

        ChatComposerBar(
            draft = uiState.draft,
            onDraftChange = viewModel::updateDraft,
            onSend = viewModel::sendMessage,
        )
    }
}

@Composable
private fun ChatMessageBubble(
    item: ChatDisplayItem.PersistedMessage,
    sameAsPrev: Boolean,
    sameAsNext: Boolean,
    onRetry: () -> Unit,
    onOpenTask: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = RafiqTheme.tokens
    val msg = item.timelineItem.message
    val isUser = msg.role.equals("user", ignoreCase = true)

    val containerColor = if (isUser) tokens.primaryContainer else tokens.surface
    val borderColor = when {
        item.isFailed -> tokens.danger
        isUser -> tokens.primary.copy(alpha = 0.45f)
        else -> tokens.border
    }
    val bubbleShape = if (isUser) {
        RoundedCornerShape(
            topStart = 16.dp,
            topEnd = if (sameAsPrev) 6.dp else 4.dp,
            bottomStart = 16.dp,
            bottomEnd = if (sameAsNext) 6.dp else 16.dp,
        )
    } else {
        RoundedCornerShape(
            topStart = if (sameAsPrev) 6.dp else 4.dp,
            topEnd = 16.dp,
            bottomStart = if (sameAsNext) 6.dp else 16.dp,
            bottomEnd = 16.dp,
        )
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = if (sameAsPrev) 0.dp else 2.dp)
            .testTag("chat_message_${msg.id}"),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Surface(
            modifier = Modifier.widthIn(max = RafiqDimens.MaxChatBubbleWidth),
            shape = bubbleShape,
            color = containerColor,
            border = BorderStroke(1.dp, borderColor),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                BidiDirectionBlock(msg.text) {
                    MarkdownText(
                        markdown = msg.text,
                        textColor = if (isUser) tokens.onPrimaryContainer else tokens.text,
                    )
                }

                if (item.isSending) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.testTag("chat_pending_${msg.id}"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Schedule,
                            contentDescription = null,
                            tint = tokens.mutedText,
                            modifier = Modifier.size(13.dp),
                        )
                        Text(
                            text = stringResource(R.string.chat_sending),
                            style = MaterialTheme.typography.labelSmall,
                            color = tokens.mutedText,
                        )
                    }
                } else if (item.isFailed) {
                    Row(
                        modifier = Modifier
                            .clip(MaterialTheme.shapes.extraSmall)
                            .defaultMinSize(minHeight = 48.dp)
                            .clickable(onClick = onRetry)
                            .padding(horizontal = 4.dp, vertical = 4.dp)
                            .testTag("chat_retry_${msg.id}"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ErrorOutline,
                            contentDescription = null,
                            tint = tokens.danger,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = stringResource(R.string.chat_not_sent_retry),
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = tokens.danger,
                        )
                    }
                }
            }
        }

        if (!item.timelineItem.pending && msg.taskId != null) {
            StartedTaskChip(
                messageId = msg.id,
                taskTitle = item.taskTitle ?: msg.taskId,
                onClick = { onOpenTask(msg.taskId) },
            )
        }
    }
}

@Composable
private fun StreamingReplyBubble(
    item: ChatDisplayItem.StreamingReply,
    modifier: Modifier = Modifier,
) {
    val tokens = RafiqTheme.tokens
    val reducedMotion = LocalReducedMotion.current
    val cursorAlpha = if (reducedMotion) {
        1f
    } else {
        val infiniteTransition = rememberInfiniteTransition(label = "chat_cursor")
        val anim by infiniteTransition.animateFloat(
            initialValue = 1f,
            targetValue = 0.12f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = RafiqMotionTokens.CURSOR_BLINK_MS),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "cursor_alpha",
        )
        anim
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("chat_streaming_${item.id}"),
        horizontalAlignment = Alignment.Start,
    ) {
        Surface(
            modifier = Modifier.widthIn(max = RafiqDimens.MaxChatBubbleWidth),
            shape = RoundedCornerShape(topStart = 4.dp, topEnd = 16.dp, bottomStart = 16.dp, bottomEnd = 16.dp),
            color = tokens.surface,
            border = BorderStroke(1.dp, tokens.primary.copy(alpha = 0.55f)),
        ) {
            Column(
                modifier = Modifier
                    .rafiqTopSheen(tokens.sheen)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                BidiDirectionBlock(item.text) {
                    MarkdownText(
                        markdown = item.text,
                        textColor = tokens.text,
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "▊",
                        style = tokens.codeTextStyle.copy(color = tokens.primary),
                        modifier = Modifier
                            .alpha(cursorAlpha)
                            .testTag("chat_streaming_cursor_${item.id}"),
                    )
                    Text(
                        text = stringResource(R.string.chat_streaming_label),
                        style = MaterialTheme.typography.labelSmall,
                        color = tokens.mutedText,
                    )
                }
            }
        }
    }
}

@Composable
private fun MorningBriefCard(
    item: ChatDisplayItem.PersistedMessage,
    onOpenTask: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = RafiqTheme.tokens
    val msg = item.timelineItem.message
    val dateLabel = remember(msg.createdAt) { formatBriefDate(msg.createdAt) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("chat_brief_card_${msg.id}"),
            shape = MaterialTheme.shapes.medium,
            color = tokens.surfaceElevated,
            border = BorderStroke(1.dp, tokens.warning.copy(alpha = 0.65f)),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(tokens.warningContainer.copy(alpha = 0.55f), tokens.surface),
                        ),
                    )
                    .rafiqTopSheen(tokens.sheen)
                    .rafiqAccentStripe(tokens.warning)
                    .padding(RafiqDimens.CardPadding),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.WbSunny,
                            contentDescription = null,
                            tint = tokens.warning,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = stringResource(R.string.chat_morning_list_title),
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = tokens.text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (dateLabel.isNotEmpty()) {
                        Text(
                            text = dateLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = tokens.mutedText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("chat_brief_date_${msg.id}"),
                        )
                    }
                }

                BidiDirectionBlock(msg.text) {
                    MarkdownText(
                        markdown = msg.text,
                        textColor = tokens.text,
                    )
                }
            }
        }

        if (msg.taskId != null) {
            StartedTaskChip(
                messageId = msg.id,
                taskTitle = item.taskTitle ?: msg.taskId,
                onClick = { onOpenTask(msg.taskId) },
            )
        }
    }
}

@Composable
private fun StartedTaskChip(
    messageId: String,
    taskTitle: String,
    onClick: () -> Unit,
) {
    val tokens = RafiqTheme.tokens
    Surface(
        modifier = Modifier
            .clip(MaterialTheme.shapes.small)
            .defaultMinSize(minHeight = 48.dp)
            .clickable(onClick = onClick)
            .testTag("chat_task_chip_$messageId"),
        shape = MaterialTheme.shapes.small,
        color = tokens.surfaceElevated,
        border = BorderStroke(1.dp, tokens.primary.copy(alpha = 0.6f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Terminal,
                contentDescription = null,
                tint = tokens.primary,
                modifier = Modifier.size(16.dp),
            )
            BidiDirectionBlock(taskTitle) {
                Text(
                    text = stringResource(R.string.chat_started_task, taskTitle),
                    style = MaterialTheme.typography.labelLarge,
                    color = tokens.primary,
                )
            }
        }
    }
}

@Composable
private fun ChatComposerBar(
    draft: String,
    onDraftChange: (String) -> Unit,
    onSend: () -> Unit,
) {
    val tokens = RafiqTheme.tokens
    val canSend = draft.isNotBlank()

    Surface(
        color = tokens.surface,
        border = BorderStroke(1.dp, tokens.border),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 720.dp)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = onDraftChange,
                    placeholder = {
                        Text(text = stringResource(R.string.chat_input_placeholder))
                    },
                    minLines = 1,
                    maxLines = 5,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = tokens.text,
                        unfocusedTextColor = tokens.text,
                        focusedBorderColor = tokens.primary,
                        unfocusedBorderColor = tokens.border,
                        cursorColor = tokens.primary,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("chat_input"),
                )

                val reducedMotion = LocalReducedMotion.current
                val sendScale by animateFloatAsState(
                    targetValue = if (!reducedMotion && canSend) RafiqMotionTokens.SEND_READY_SCALE else 1f,
                    animationSpec = RafiqMotionTokens.snappySpring(),
                    label = "chat_send_scale",
                )
                val sendRotation by animateFloatAsState(
                    targetValue = if (!reducedMotion && canSend) RafiqMotionTokens.SEND_READY_ROTATION else 0f,
                    animationSpec = RafiqMotionTokens.snappySpring(),
                    label = "chat_send_rot",
                )
                IconButton(
                    onClick = onSend,
                    enabled = canSend,
                    modifier = Modifier
                        .padding(bottom = 4.dp)
                        .graphicsLayer {
                            scaleX = sendScale
                            scaleY = sendScale
                            rotationZ = sendRotation
                        }
                        .testTag("chat_send_button"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = stringResource(R.string.chat_send_cd),
                        tint = if (canSend) tokens.primary else tokens.mutedText,
                    )
                }
            }
        }
    }
}

private fun formatBriefDate(createdAt: String): String {
    val localDate: LocalDate = runCatching {
        Instant.parse(createdAt).atZone(ZoneId.systemDefault()).toLocalDate()
    }.getOrElse {
        runCatching { LocalDate.parse(createdAt.take(10)) }.getOrNull() ?: return createdAt.take(10)
    }
    return DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).format(localDate)
}
