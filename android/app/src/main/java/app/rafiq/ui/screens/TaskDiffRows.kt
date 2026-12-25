package app.rafiq.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.CircleShape
import app.rafiq.R
import app.rafiq.ui.components.LtrBlock
import app.rafiq.ui.components.LtrMonoText
import app.rafiq.ui.components.RotatingChevron
import app.rafiq.ui.components.UiError
import app.rafiq.ui.components.performConfirmHaptic
import app.rafiq.ui.components.rafiqTopSheen
import app.rafiq.ui.components.text
import app.rafiq.ui.diff.DiffLineKind
import app.rafiq.ui.diff.DiffSyntaxHighlighter
import app.rafiq.ui.theme.RafiqDimens
import app.rafiq.ui.theme.RafiqTheme

internal fun measureLongestWidthDp(
    longestLineText: String,
    codeStyle: TextStyle,
    textMeasurer: TextMeasurer,
    density: Density,
): Dp {
    if (longestLineText.isEmpty()) return 0.dp
    val measuredPx = textMeasurer.measure(
        text = AnnotatedString(longestLineText),
        style = codeStyle,
        softWrap = false,
        maxLines = 1,
    ).size.width
    return with(density) { measuredPx.toDp() + 24.dp }
}

@Composable
internal fun DiffSummaryRow(
    fileCount: Int,
    totalAdditions: Int,
    totalDeletions: Int,
) {
    val tokens = RafiqTheme.tokens
    val fileCountLabel = pluralStringResource(R.plurals.task_diff_summary_files, fileCount, fileCount)
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 10.dp)
            .testTag("task_diff_summary"),
        shape = MaterialTheme.shapes.medium,
        color = tokens.surface,
        tonalElevation = RafiqDimens.ElevationCard,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .rafiqTopSheen(tokens.sheen)
                .padding(horizontal = RafiqDimens.CardPadding, vertical = RafiqDimens.CardPaddingCompact),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = fileCountLabel,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = tokens.text,
                )
                LtrBlock {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        LtrMonoText(
                            text = "+$totalAdditions",
                            style = tokens.codeTextStyle.copy(
                                color = tokens.primary,
                                fontWeight = FontWeight.SemiBold,
                            ),
                            modifier = Modifier.testTag("task_diff_total_additions"),
                        )
                        LtrMonoText(
                            text = "-$totalDeletions",
                            style = tokens.codeTextStyle.copy(
                                color = tokens.danger,
                                fontWeight = FontWeight.SemiBold,
                            ),
                            modifier = Modifier.testTag("task_diff_total_deletions"),
                        )
                    }
                }
            }
            DiffChangeMinimap(
                additions = totalAdditions,
                deletions = totalDeletions,
            )
        }
    }
}

@Composable
private fun DiffChangeMinimap(
    additions: Int,
    deletions: Int,
) {
    val tokens = RafiqTheme.tokens
    val total = (additions + deletions).coerceAtLeast(0)
    if (total == 0) return
    val addWeight = additions.toFloat().coerceAtLeast(0.001f)
    val delWeight = deletions.toFloat().coerceAtLeast(0.001f)
    LtrBlock {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(RafiqDimens.DiffMinimapHeight)
                .clip(CircleShape)
                .background(tokens.surfaceElevated),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (additions > 0) {
                Box(
                    modifier = Modifier
                        .weight(addWeight)
                        .fillMaxHeight()
                        .background(tokens.diffAddedBar),
                )
            }
            if (deletions > 0) {
                Box(
                    modifier = Modifier
                        .weight(delWeight)
                        .fillMaxHeight()
                        .background(tokens.diffRemovedBar),
                )
            }
        }
    }
}

@Composable
internal fun DiffTruncatedWarning() {
    val tokens = RafiqTheme.tokens
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 10.dp)
            .testTag("task_diff_truncated_warning"),
        shape = MaterialTheme.shapes.small,
        color = tokens.warningContainer,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.WarningAmber,
                contentDescription = null,
                tint = tokens.onWarningContainer,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = stringResource(R.string.task_diff_truncated),
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                color = tokens.onWarningContainer,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
internal fun DiffFileHeaderRow(
    entry: ParsedDiffFile,
    isExpanded: Boolean,
    onToggle: () -> Unit,
    onPreviewFile: (() -> Unit)? = null,
) {
    val tokens = RafiqTheme.tokens
    val file = entry.file
    val (statusLabelRes, statusColor) = when (file.status.lowercase()) {
        "added" -> R.string.task_diff_status_added to tokens.primary
        "deleted" -> R.string.task_diff_status_deleted to tokens.danger
        "renamed" -> R.string.task_diff_status_renamed to tokens.warning
        else -> R.string.task_diff_status_modified to tokens.mutedText
    }
    val bottomPadding = if (isExpanded) 0.dp else 10.dp

    LtrBlock {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = bottomPadding)
                .clip(MaterialTheme.shapes.small)
                .defaultMinSize(minHeight = 48.dp)
                .clickable(onClick = onToggle)
                .testTag("diff_file_header_${entry.fileIndex}"),
            shape = MaterialTheme.shapes.small,
            color = tokens.surface,
            tonalElevation = 1.dp,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .rafiqTopSheen(tokens.sheen)
                    .padding(horizontal = RafiqDimens.CardPaddingCompact, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RotatingChevron(
                    expanded = isExpanded,
                    contentDescription = if (isExpanded) {
                        stringResource(R.string.task_diff_hide)
                    } else {
                        stringResource(R.string.task_diff_show)
                    },
                    tint = tokens.mutedText,
                    modifier = Modifier.size(RafiqDimens.IconMedium),
                )

                Surface(
                    shape = MaterialTheme.shapes.extraSmall,
                    color = statusColor.copy(alpha = if (tokens.isDark) 0.16f else 0.11f),
                ) {
                    Text(
                        text = stringResource(statusLabelRes),
                        style = MaterialTheme.typography.labelSmall,
                        color = statusColor,
                        modifier = Modifier
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                            .testTag("diff_file_status_${entry.fileIndex}"),
                    )
                }

                MiddleEllipsisMonoPath(
                    path = file.path,
                    style = tokens.codeTextStyle.copy(
                        color = tokens.text,
                        textDirection = TextDirection.Ltr,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("diff_file_path_${entry.fileIndex}"),
                )

                LtrMonoText(
                    text = "+${file.additions}",
                    style = tokens.codeTextStyle.copy(color = tokens.primary),
                )
                LtrMonoText(
                    text = "-${file.deletions}",
                    style = tokens.codeTextStyle.copy(color = tokens.danger),
                )

                if (onPreviewFile != null) {
                    IconButton(
                        onClick = onPreviewFile,
                        modifier = Modifier.testTag("diff_file_preview_${entry.fileIndex}"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Visibility,
                            contentDescription = stringResource(R.string.task_diff_preview_cd, file.path),
                            tint = tokens.primary,
                            modifier = Modifier.size(RafiqDimens.IconMedium),
                        )
                    }
                }

                if (!isExpanded) {
                    Surface(
                        shape = MaterialTheme.shapes.extraSmall,
                        color = tokens.primaryContainer,
                    ) {
                        Text(
                            text = stringResource(R.string.task_diff_show),
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = tokens.onPrimaryContainer,
                            modifier = Modifier
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                                .testTag("diff_file_show_${entry.fileIndex}"),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MiddleEllipsisMonoPath(
    path: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
) {
    val textMeasurer = rememberTextMeasurer()
    BoxWithConstraints(
        modifier = modifier.semantics { contentDescription = path },
    ) {
        val maxWidthPx = constraints.maxWidth
        val displayText = remember(path, style, maxWidthPx) {
            if (maxWidthPx <= 0 || !constraints.hasBoundedWidth) {
                path
            } else {
                fitMiddleEllipsis(path, style, maxWidthPx, textMeasurer)
            }
        }
        Text(
            text = displayText,
            style = style.copy(textDirection = TextDirection.Ltr),
            maxLines = 1,
            softWrap = false,
        )
    }
}

private fun fitMiddleEllipsis(
    text: String,
    style: TextStyle,
    maxWidthPx: Int,
    textMeasurer: TextMeasurer,
): String {
    val fullWidth = textMeasurer.measure(
        text = AnnotatedString(text),
        style = style,
        softWrap = false,
        maxLines = 1,
    ).size.width
    if (fullWidth <= maxWidthPx) return text
    if (text.length <= 4) return text

    var low = 1
    var high = text.length - 1
    var best = "…${text.takeLast(1)}"
    while (low <= high) {
        val keep = (low + high) / 2
        val prefixLen = ((keep * 2) / 5).coerceAtLeast(1).coerceAtMost(keep)
        val suffixLen = (keep - prefixLen).coerceAtLeast(0)
        val candidate = buildString {
            append(text.substring(0, prefixLen))
            append('…')
            if (suffixLen > 0) {
                append(text.substring(text.length - suffixLen))
            }
        }
        val width = textMeasurer.measure(
            text = AnnotatedString(candidate),
            style = style,
            softWrap = false,
            maxLines = 1,
        ).size.width
        if (width <= maxWidthPx) {
            best = candidate
            low = keep + 1
        } else {
            high = keep - 1
        }
    }
    return best
}

@Composable
internal fun DiffRenameRow(from: String, to: String) {
    val tokens = RafiqTheme.tokens
    LtrBlock {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = tokens.warningContainer,
        ) {
            LtrMonoText(
                text = "$from -> $to",
                style = tokens.codeTextStyle.copy(color = tokens.onWarningContainer),
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
internal fun DiffEmptyOrBinaryRow(
    isBinary: Boolean,
    detail: String?,
) {
    val tokens = RafiqTheme.tokens
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(if (isBinary) "diff_binary_notice" else "diff_empty_notice"),
        color = tokens.surfaceElevated,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = if (isBinary) {
                    stringResource(R.string.task_diff_binary_file)
                } else {
                    stringResource(R.string.task_diff_empty_file)
                },
                style = MaterialTheme.typography.bodySmall,
                color = tokens.mutedText,
            )
            if (!detail.isNullOrBlank()) {
                LtrMonoText(
                    text = detail,
                    style = tokens.codeTextStyle.copy(color = tokens.mutedText),
                )
            }
        }
    }
}

@Composable
internal fun DiffHunkHeaderRow(
    header: String,
    scrollState: ScrollState,
    minCodeWidthDp: Dp,
) {
    val tokens = RafiqTheme.tokens
    LtrBlock {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(tokens.diffHunkBg),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(scrollState)
                    .padding(horizontal = 10.dp, vertical = 5.dp),
            ) {
                Text(
                    text = header,
                    style = tokens.codeTextStyle.copy(
                        color = tokens.mutedText,
                        textDirection = TextDirection.Ltr,
                    ),
                    softWrap = false,
                    maxLines = 1,
                    modifier = Modifier.widthIn(min = minCodeWidthDp),
                )
            }
        }
    }
}

@Composable
internal fun DiffCodeLineRow(
    row: DiffListRow.CodeLine,
    scrollState: ScrollState,
    minCodeWidthDp: Dp,
    codeStyle: TextStyle,
) {
    val tokens = RafiqTheme.tokens
    val line = row.line

    val rowBackground: Color = when (line.kind) {
        DiffLineKind.ADDITION -> tokens.diffAddedBg
        DiffLineKind.DELETION -> tokens.diffRemovedBg
        DiffLineKind.NO_NEWLINE -> tokens.surfaceElevated
        DiffLineKind.CONTEXT -> tokens.background
    }
    val textColor: Color = when (line.kind) {
        DiffLineKind.ADDITION -> tokens.text
        DiffLineKind.DELETION -> tokens.text
        DiffLineKind.NO_NEWLINE -> tokens.mutedText
        DiffLineKind.CONTEXT -> tokens.text
    }
    val gutterColor: Color = when (line.kind) {
        DiffLineKind.ADDITION -> tokens.primary
        DiffLineKind.DELETION -> tokens.danger
        else -> tokens.mutedText
    }
    val gutterColWidth = remember(row.lineNumberDigits) {
        (row.lineNumberDigits * 9 + 10).dp.coerceAtLeast(30.dp)
    }

    val lineCd = when (line.kind) {
        DiffLineKind.ADDITION -> stringResource(
            R.string.task_diff_line_added_cd,
            line.newLineNumber ?: 0,
            line.content,
        )
        DiffLineKind.DELETION -> stringResource(
            R.string.task_diff_line_removed_cd,
            line.oldLineNumber ?: 0,
            line.content,
        )
        else -> null
    }

    val gutterBarColor: Color = when (line.kind) {
        DiffLineKind.ADDITION -> tokens.diffAddedBar
        DiffLineKind.DELETION -> tokens.diffRemovedBar
        else -> Color.Transparent
    }
    val highlighted = remember(line.displayText, line.kind, row.filePath, tokens) {
        if (line.kind == DiffLineKind.NO_NEWLINE) {
            AnnotatedString(line.displayText)
        } else {
            DiffSyntaxHighlighter.highlight(line.displayText, row.filePath, tokens)
        }
    }

    LtrBlock {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(rowBackground)
                .then(
                    if (lineCd != null) {
                        Modifier.semantics(mergeDescendants = true) { contentDescription = lineCd }
                    } else {
                        Modifier
                    },
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .width(RafiqDimens.DiffGutterBarWidth)
                    .defaultMinSize(minHeight = 20.dp)
                    .background(gutterBarColor),
            )
            Text(
                text = line.oldLineNumber?.toString() ?: "",
                style = codeStyle.copy(
                    color = gutterColor,
                    textAlign = TextAlign.End,
                ),
                maxLines = 1,
                softWrap = false,
                modifier = Modifier
                    .width(gutterColWidth)
                    .padding(horizontal = 4.dp, vertical = 2.dp),
            )
            Text(
                text = line.newLineNumber?.toString() ?: "",
                style = codeStyle.copy(
                    color = gutterColor,
                    textAlign = TextAlign.End,
                ),
                maxLines = 1,
                softWrap = false,
                modifier = Modifier
                    .width(gutterColWidth)
                    .padding(horizontal = 4.dp, vertical = 2.dp),
            )
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .defaultMinSize(minHeight = 20.dp)
                    .background(tokens.border.copy(alpha = 0.5f)),
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(scrollState),
            ) {
                Text(
                    text = highlighted,
                    style = codeStyle.copy(color = textColor),
                    softWrap = false,
                    maxLines = 1,
                    modifier = Modifier
                        .widthIn(min = minCodeWidthDp)
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
        }
    }
}

@Composable
internal fun TaskDiffBottomBar(
    canReply: Boolean,
    canMarkDone: Boolean,
    isMarkingDone: Boolean,
    actionError: UiError?,
    onReply: () -> Unit,
    onMarkDone: () -> Unit,
) {
    if (!canReply && !canMarkDone && actionError == null) return
    val tokens = RafiqTheme.tokens
    val view = LocalView.current
    Surface(
        color = tokens.surface,
        tonalElevation = 2.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 820.dp)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (actionError != null) {
                    Text(
                        text = actionError.text(),
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.danger,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (canReply) {
                        OutlinedButton(
                            onClick = onReply,
                            enabled = !isMarkingDone,
                            border = BorderStroke(1.dp, tokens.borderStrong),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = tokens.primary),
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("task_diff_reply_button"),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.Reply,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.task_detail_action_reply),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    if (canMarkDone) {
                        Button(
                            onClick = {
                                view.performConfirmHaptic()
                                onMarkDone()
                            },
                            enabled = !isMarkingDone,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = tokens.primary,
                                contentColor = tokens.onPrimary,
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("task_diff_mark_done_button"),
                        ) {
                            if (isMarkingDone) {
                                CircularProgressIndicator(
                                    color = tokens.onPrimary,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(16.dp),
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Outlined.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.task_detail_action_mark_done),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}
