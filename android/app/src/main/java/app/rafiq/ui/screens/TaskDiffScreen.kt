package app.rafiq.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.UnfoldLess
import androidx.compose.material.icons.outlined.UnfoldMore
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rafiq.R
import app.rafiq.core.contracts.TaskState
import app.rafiq.ui.components.LtrBlock
import app.rafiq.ui.components.text
import app.rafiq.ui.theme.RafiqTheme

private enum class DiffScreenState { LOADING, ERROR, EMPTY, CONTENT }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TaskDiffScreen(
    viewModel: TaskDiffViewModel,
    onBack: () -> Unit,
    onReply: () -> Unit,
    onMarkedDone: () -> Unit,
    modifier: Modifier = Modifier,
    onPreviewFile: (String) -> Unit = {},
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val taskState by viewModel.taskState.collectAsStateWithLifecycle()
    val tokens = RafiqTheme.tokens
    val listState = rememberLazyListState()
    val fileScrollStates = remember { mutableMapOf<String, ScrollState>() }
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val codeStyle = tokens.codeTextStyle.copy(textDirection = TextDirection.Ltr)

    val viewState = when {
        uiState.isLoading -> DiffScreenState.LOADING
        uiState.errorMessage != null -> DiffScreenState.ERROR
        uiState.files.isEmpty() -> DiffScreenState.EMPTY
        else -> DiffScreenState.CONTENT
    }

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .testTag("task_diff_screen"),
        containerColor = tokens.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.task_diff_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = tokens.text,
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("task_diff_back_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.task_detail_back_cd),
                            tint = tokens.text,
                        )
                    }
                },
                actions = {
                    if (uiState.files.size > 1) {
                        val allExpanded = uiState.allFilesExpanded
                        IconButton(
                            onClick = { viewModel.setAllExpanded(!allExpanded) },
                            modifier = Modifier.testTag("task_diff_toggle_all_button"),
                        ) {
                            Icon(
                                imageVector = if (allExpanded) {
                                    Icons.Outlined.UnfoldLess
                                } else {
                                    Icons.Outlined.UnfoldMore
                                },
                                contentDescription = stringResource(
                                    if (allExpanded) {
                                        R.string.task_diff_collapse_all
                                    } else {
                                        R.string.task_diff_expand_all
                                    },
                                ),
                                tint = tokens.mutedText,
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = tokens.background,
                    titleContentColor = tokens.text,
                ),
            )
        },
        bottomBar = {
            TaskDiffBottomBar(
                // The server refuses messages to a cancelled task. Marking a working task done
                // here would stop its agent without asking.
                canReply = taskState != TaskState.CANCELLED,
                canMarkDone = uiState.isMarkingDone || when (taskState) {
                    TaskState.WORKING, TaskState.DONE, TaskState.CANCELLED -> false
                    TaskState.NEEDS_YOU, TaskState.BLOCKED, TaskState.FAILED, null -> true
                },
                isMarkingDone = uiState.isMarkingDone,
                actionError = uiState.actionError,
                onReply = onReply,
                onMarkDone = { viewModel.markDone(onMarkedDone) },
            )
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter,
        ) {
            AnimatedContent(
                targetState = viewState,
                transitionSpec = {
                    fadeIn(tween(180)) togetherWith fadeOut(tween(120))
                },
                label = "diff_content_state",
            ) { state ->
                when (state) {
                    DiffScreenState.LOADING -> {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(
                                color = tokens.primary,
                                modifier = Modifier.testTag("task_diff_loading"),
                            )
                        }
                    }

                    DiffScreenState.ERROR -> {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(24.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = uiState.errorMessage?.text().orEmpty(),
                                style = MaterialTheme.typography.bodyMedium,
                                color = tokens.danger,
                                textAlign = TextAlign.Center,
                            )
                            OutlinedButton(
                                onClick = viewModel::loadDiff,
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("task_diff_retry_button"),
                            ) {
                                Text(text = stringResource(R.string.task_diff_retry))
                            }
                        }
                    }

                    DiffScreenState.EMPTY -> {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(24.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = stringResource(R.string.task_diff_empty),
                                style = MaterialTheme.typography.bodyMedium,
                                color = tokens.mutedText,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }

                    DiffScreenState.CONTENT -> {
                        LtrBlock {
                            LazyColumn(
                                state = listState,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .widthIn(max = 820.dp)
                                    .testTag("task_diff_list"),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                            ) {
                            items(
                                items = uiState.rows,
                                key = { it.key },
                                contentType = { row ->
                                    when (row) {
                                        is DiffListRow.Summary -> 0
                                        is DiffListRow.TruncatedWarning -> 1
                                        is DiffListRow.FileHeader -> 2
                                        is DiffListRow.RenameNotice -> 3
                                        is DiffListRow.EmptyOrBinaryNotice -> 4
                                        is DiffListRow.HunkHeader -> 5
                                        is DiffListRow.CodeLine -> 6
                                        is DiffListRow.FileEndSpacer -> 7
                                    }
                                },
                            ) { row ->
                                when (row) {
                                    is DiffListRow.Summary -> {
                                        DiffSummaryRow(
                                            fileCount = row.fileCount,
                                            totalAdditions = row.totalAdditions,
                                            totalDeletions = row.totalDeletions,
                                        )
                                    }

                                    is DiffListRow.TruncatedWarning -> {
                                        DiffTruncatedWarning()
                                    }

                                    is DiffListRow.FileHeader -> {
                                        val isDeleted = row.entry.file.status.equals("deleted", ignoreCase = true)
                                        DiffFileHeaderRow(
                                            entry = row.entry,
                                            isExpanded = row.isExpanded,
                                            onToggle = { viewModel.toggleFileExpanded(row.entry.fileKey) },
                                            onPreviewFile = if (isDeleted) {
                                                null
                                            } else {
                                                { onPreviewFile(row.entry.file.path) }
                                            },
                                        )
                                    }

                                    is DiffListRow.RenameNotice -> {
                                        DiffRenameRow(from = row.from, to = row.to)
                                    }

                                    is DiffListRow.EmptyOrBinaryNotice -> {
                                        DiffEmptyOrBinaryRow(
                                            isBinary = row.isBinary,
                                            detail = row.detail,
                                        )
                                    }

                                    is DiffListRow.HunkHeader -> {
                                        val scrollState = remember(row.fileKey) {
                                            fileScrollStates.getOrPut(row.fileKey) { ScrollState(0) }
                                        }
                                        val maxWidthDp = remember(row.fileKey, row.longestLineText, codeStyle) {
                                            measureLongestWidthDp(row.longestLineText, codeStyle, textMeasurer, density)
                                        }
                                        DiffHunkHeaderRow(
                                            header = row.header,
                                            scrollState = scrollState,
                                            minCodeWidthDp = maxWidthDp,
                                        )
                                    }

                                    is DiffListRow.CodeLine -> {
                                        val scrollState = remember(row.fileKey) {
                                            fileScrollStates.getOrPut(row.fileKey) { ScrollState(0) }
                                        }
                                        val maxWidthDp = remember(row.fileKey, row.longestLineText, codeStyle) {
                                            measureLongestWidthDp(row.longestLineText, codeStyle, textMeasurer, density)
                                        }
                                        DiffCodeLineRow(
                                            row = row,
                                            scrollState = scrollState,
                                            minCodeWidthDp = maxWidthDp,
                                            codeStyle = codeStyle,
                                        )
                                    }

                                    is DiffListRow.FileEndSpacer -> {
                                        Spacer(modifier = Modifier.padding(bottom = 10.dp))
                                    }
                                }
                            }
                            }
                        }
                    }
                }
            }
        }
    }
}
