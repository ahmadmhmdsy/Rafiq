package app.rafiq.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material.icons.outlined.ZoomOutMap
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rafiq.R
import app.rafiq.domain.TaskFileUtils
import app.rafiq.ui.components.LtrBlock
import app.rafiq.ui.components.LtrMonoText
import app.rafiq.ui.components.MarkdownText
import app.rafiq.ui.components.rafiqShimmer
import app.rafiq.ui.components.text
import app.rafiq.ui.diff.DiffSyntaxHighlighter
import app.rafiq.ui.theme.LocalReducedMotion
import app.rafiq.ui.theme.RafiqDimens
import app.rafiq.ui.theme.RafiqMotionTokens
import app.rafiq.ui.theme.RafiqTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TaskFileViewerScreen(
    viewModel: TaskFileViewerViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val tokens = RafiqTheme.tokens
    val context = LocalContext.current
    val reducedMotion = LocalReducedMotion.current

    var copied by remember { mutableStateOf(false) }
    var imageScale by remember(uiState.safePath) { mutableFloatStateOf(RafiqDimens.FilePreviewImageMinScale) }
    var imageOffset by remember(uiState.safePath) { mutableStateOf(Offset.Zero) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(RafiqMotionTokens.RECONNECT_TOAST_MS)
            copied = false
        }
    }

    val copyableText = when (val c = uiState.content) {
        is FileViewerContentState.Markdown -> c.content
        is FileViewerContentState.Code -> c.content
        else -> null
    }
    val sizeBytes = when (val c = uiState.content) {
        is FileViewerContentState.Markdown -> c.sizeBytes
        is FileViewerContentState.Code -> c.sizeBytes
        is FileViewerContentState.Image -> c.sizeBytes
        is FileViewerContentState.Fallback -> c.sizeBytes
        else -> 0L
    }
    val isImageZoomed = uiState.content is FileViewerContentState.Image && imageScale > 1.01f

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .testTag("file_viewer_screen"),
        containerColor = tokens.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = {
                    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        LtrMonoText(
                            text = uiState.fileName,
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontFamily = tokens.codeTextStyle.fontFamily,
                                fontWeight = FontWeight.SemiBold,
                                color = tokens.text,
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("file_viewer_title"),
                        )
                        if (uiState.safePath != null) {
                            val subtitle = if (sizeBytes > 0L) {
                                "${uiState.safePath} · ${TaskFileUtils.formatByteSize(sizeBytes)}"
                            } else {
                                uiState.safePath.orEmpty()
                            }
                            LtrMonoText(
                                text = subtitle,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    color = tokens.mutedText,
                                    textDirection = TextDirection.Ltr,
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("file_viewer_back_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.task_detail_back_cd),
                            tint = tokens.text,
                        )
                    }
                },
                actions = {
                    if (isImageZoomed) {
                        IconButton(
                            onClick = {
                                imageScale = RafiqDimens.FilePreviewImageMinScale
                                imageOffset = Offset.Zero
                            },
                            modifier = Modifier.testTag("file_viewer_reset_zoom"),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.ZoomOutMap,
                                contentDescription = stringResource(R.string.file_viewer_reset_zoom_cd),
                                tint = tokens.primary,
                            )
                        }
                    }
                    if (copyableText != null) {
                        IconButton(
                            onClick = {
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                clipboard?.setPrimaryClip(ClipData.newPlainText(uiState.fileName, copyableText))
                                copied = true
                            },
                            modifier = Modifier.testTag("file_viewer_copy_button"),
                        ) {
                            Icon(
                                imageVector = if (copied) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
                                contentDescription = stringResource(
                                    if (copied) R.string.file_viewer_copied else R.string.file_viewer_copy_cd,
                                ),
                                tint = if (copied) tokens.primary else tokens.mutedText,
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
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter,
        ) {
            val fadeMs = if (reducedMotion) 0 else RafiqMotionTokens.STANDARD_FADE_MS
            AnimatedContent(
                targetState = uiState.content,
                transitionSpec = { fadeIn(tween(fadeMs)) togetherWith fadeOut(tween(fadeMs)) },
                contentKey = { state ->
                    when (state) {
                        is FileViewerContentState.Loading -> "loading"
                        is FileViewerContentState.Error -> "error"
                        is FileViewerContentState.Markdown -> "md"
                        is FileViewerContentState.Code -> "code"
                        is FileViewerContentState.Image -> "img"
                        is FileViewerContentState.Fallback -> "fallback_${state.reason}"
                    }
                },
                label = "file_viewer_content",
            ) { state ->
                when (state) {
                    is FileViewerContentState.Loading -> FileViewerLoadingSkeleton()

                    is FileViewerContentState.Error -> FileViewerErrorView(
                        message = if (state.invalidPath) {
                            stringResource(R.string.file_viewer_invalid_path)
                        } else {
                            state.message?.text() ?: stringResource(R.string.file_viewer_error)
                        },
                        canRetry = !state.invalidPath,
                        onRetry = viewModel::retry,
                    )

                    is FileViewerContentState.Markdown -> MarkdownViewerContent(
                        state = state,
                        onSelectRaw = viewModel::setShowRaw,
                    )

                    is FileViewerContentState.Code -> CodeViewerContent(
                        filePath = uiState.safePath ?: uiState.fileName,
                        state = state,
                    )

                    is FileViewerContentState.Image -> ImageViewerContent(
                        fileName = uiState.fileName,
                        state = state,
                        scale = imageScale,
                        offset = imageOffset,
                        onTransformChange = { newScale, newOffset ->
                            imageScale = newScale
                            imageOffset = newOffset
                        },
                    )

                    is FileViewerContentState.Fallback -> FileViewerFallbackCard(
                        filePath = uiState.safePath ?: uiState.fileName,
                        state = state,
                    )
                }
            }
        }
    }
}

@Composable
private fun FileViewerLoadingSkeleton() {
    val tokens = RafiqTheme.tokens
    Column(
        modifier = Modifier
            .fillMaxSize()
            .widthIn(max = RafiqDimens.MaxDiffWidth)
            .padding(horizontal = RafiqDimens.ScreenPaddingH, vertical = RafiqDimens.ScreenPaddingV)
            .testTag("file_viewer_loading"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        listOf(0.55f, 0.92f, 0.78f, 0.86f, 0.64f, 0.9f).forEach { fraction ->
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction)
                    .height(16.dp)
                    .clip(MaterialTheme.shapes.extraSmall)
                    .rafiqShimmer(),
            )
        }
    }
}

@Composable
private fun FileViewerErrorView(
    message: String,
    canRetry: Boolean,
    onRetry: () -> Unit,
) {
    val tokens = RafiqTheme.tokens
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp)
            .testTag("file_viewer_error"),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = Icons.Outlined.ErrorOutline,
            contentDescription = null,
            tint = tokens.danger,
            modifier = Modifier.size(32.dp),
        )
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = tokens.danger,
            textAlign = TextAlign.Center,
        )
        if (canRetry) {
            OutlinedButton(
                onClick = onRetry,
                modifier = Modifier
                    .defaultMinSize(minHeight = RafiqDimens.MinTouchTarget)
                    .testTag("file_viewer_retry_button"),
            ) {
                Text(text = stringResource(R.string.task_files_retry))
            }
        }
    }
}

@Composable
private fun TruncatedFileBanner() {
    val tokens = RafiqTheme.tokens
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("file_viewer_truncated_warning"),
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
                modifier = Modifier.size(RafiqDimens.IconStandard),
            )
            Text(
                text = stringResource(R.string.file_viewer_truncated),
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                color = tokens.onWarningContainer,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun MarkdownViewerContent(
    state: FileViewerContentState.Markdown,
    onSelectRaw: (Boolean) -> Unit,
) {
    val tokens = RafiqTheme.tokens
    Column(
        modifier = Modifier
            .fillMaxSize()
            .widthIn(max = RafiqDimens.MaxDiffWidth),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = RafiqDimens.ScreenPaddingH, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MarkdownModeToggleButton(
                label = stringResource(R.string.file_viewer_mode_rendered),
                isSelected = !state.showRaw,
                onClick = { onSelectRaw(false) },
                modifier = Modifier
                    .weight(1f)
                    .testTag("file_viewer_mode_rendered"),
            )
            MarkdownModeToggleButton(
                label = stringResource(R.string.file_viewer_mode_raw),
                isSelected = state.showRaw,
                onClick = { onSelectRaw(true) },
                modifier = Modifier
                    .weight(1f)
                    .testTag("file_viewer_mode_raw"),
            )
        }

        if (state.truncated) {
            Box(modifier = Modifier.padding(horizontal = RafiqDimens.ScreenPaddingH, vertical = 4.dp)) {
                TruncatedFileBanner()
            }
        }

        if (state.showRaw) {
            val hScroll = rememberScrollState()
            val vScroll = rememberScrollState()
            LtrBlock {
                Surface(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = RafiqDimens.ScreenPaddingH, vertical = 8.dp)
                        .testTag("file_viewer_markdown_raw"),
                    shape = MaterialTheme.shapes.medium,
                    color = tokens.surfaceElevated,
                    border = BorderStroke(1.dp, tokens.border),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(vScroll)
                            .horizontalScroll(hScroll)
                            .padding(RafiqDimens.CardPadding),
                    ) {
                        Text(
                            text = state.content,
                            style = tokens.codeTextStyle.copy(
                                color = tokens.text,
                                textDirection = TextDirection.Ltr,
                            ),
                            softWrap = false,
                        )
                    }
                }
            }
        } else {
            val vScroll = rememberScrollState()
            Surface(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = RafiqDimens.ScreenPaddingH, vertical = 8.dp)
                    .testTag("file_viewer_markdown_rendered"),
                shape = MaterialTheme.shapes.medium,
                color = tokens.surface,
                tonalElevation = RafiqDimens.ElevationCard,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(vScroll)
                        .padding(RafiqDimens.CardPaddingWide),
                ) {
                    MarkdownText(
                        markdown = state.content,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

@Composable
private fun MarkdownModeToggleButton(
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = RafiqTheme.tokens
    Surface(
        shape = MaterialTheme.shapes.small,
        color = if (isSelected) tokens.primaryContainer else tokens.surface,
        border = BorderStroke(1.dp, if (isSelected) tokens.primary else tokens.border),
        modifier = modifier
            .defaultMinSize(minHeight = RafiqDimens.MinTouchTarget)
            .clip(MaterialTheme.shapes.small)
            .clickable(onClick = onClick)
            .semantics { selected = isSelected },
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge.copy(
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = if (isSelected) tokens.onPrimaryContainer else tokens.mutedText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun CodeViewerContent(
    filePath: String,
    state: FileViewerContentState.Code,
) {
    val tokens = RafiqTheme.tokens
    val hScroll = rememberScrollState()
    val lineDigits = remember(state.lines.size) {
        state.lines.size.coerceAtLeast(1).toString().length.coerceAtLeast(2)
    }
    val gutterWidth = remember(lineDigits) { (lineDigits * 9 + 14).dp.coerceAtLeast(36.dp) }
    val codeStyle = tokens.codeTextStyle.copy(textDirection = TextDirection.Ltr)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .widthIn(max = RafiqDimens.MaxDiffWidth),
    ) {
        if (state.truncated) {
            Box(modifier = Modifier.padding(horizontal = RafiqDimens.ScreenPaddingH, vertical = 8.dp)) {
                TruncatedFileBanner()
            }
        }
        LtrBlock {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .background(tokens.background)
                    .testTag("file_viewer_code_list"),
                contentPadding = PaddingValues(vertical = 8.dp),
            ) {
                itemsIndexed(
                    items = state.lines,
                    key = { index, _ -> index },
                ) { index, line ->
                    val highlighted = remember(line, filePath, tokens) {
                        DiffSyntaxHighlighter.highlight(line, filePath, tokens)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = (index + 1).toString(),
                            style = codeStyle.copy(
                                color = tokens.mutedText,
                                textAlign = TextAlign.End,
                            ),
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier
                                .width(gutterWidth)
                                .padding(horizontal = 6.dp, vertical = 1.dp),
                        )
                        Box(
                            modifier = Modifier
                                .width(1.dp)
                                .height(20.dp)
                                .background(tokens.border.copy(alpha = 0.5f)),
                        )
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .horizontalScroll(hScroll),
                        ) {
                            Text(
                                text = highlighted,
                                style = codeStyle.copy(color = tokens.text),
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 1.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ImageViewerContent(
    fileName: String,
    state: FileViewerContentState.Image,
    scale: Float,
    offset: Offset,
    onTransformChange: (Float, Offset) -> Unit,
) {
    val tokens = RafiqTheme.tokens
    var containerSize by remember { mutableStateOf(IntSize.Zero) }

    val decodedBitmap by produceState<ImageBitmap?>(initialValue = null, state.bytes) {
        value = withContext(Dispatchers.Default) {
            decodeSampledBitmap(state.bytes, maxDimPx = 2048)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(tokens.surfaceElevated)
            .clipToBounds()
            .onSizeChanged { containerSize = it }
            .pointerInput(state.bytes) {
                detectTapGestures(
                    onDoubleTap = {
                        if (scale > 1.01f) {
                            onTransformChange(RafiqDimens.FilePreviewImageMinScale, Offset.Zero)
                        } else {
                            onTransformChange(RafiqDimens.FilePreviewImageDoubleTapScale, Offset.Zero)
                        }
                    },
                )
            }
            .pointerInput(containerSize, scale, offset) {
                detectTransformGestures { _, pan, zoom, _ ->
                    val nextScale = (scale * zoom).coerceIn(
                        RafiqDimens.FilePreviewImageMinScale,
                        RafiqDimens.FilePreviewImageMaxScale,
                    )
                    val nextOffset = if (nextScale <= 1.01f) {
                        Offset.Zero
                    } else {
                        val maxX = ((nextScale - 1f) * containerSize.width) / 2f
                        val maxY = ((nextScale - 1f) * containerSize.height) / 2f
                        Offset(
                            x = (offset.x + pan.x).coerceIn(-maxX, maxX),
                            y = (offset.y + pan.y).coerceIn(-maxY, maxY),
                        )
                    }
                    onTransformChange(nextScale, nextOffset)
                }
            }
            .testTag("file_viewer_image"),
        contentAlignment = Alignment.Center,
    ) {
        val bitmap = decodedBitmap
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = stringResource(R.string.file_viewer_image_cd, fileName),
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    },
            )
        } else {
            Icon(
                imageVector = Icons.Outlined.BrokenImage,
                contentDescription = stringResource(R.string.file_viewer_binary_title),
                tint = tokens.mutedText,
                modifier = Modifier.size(40.dp),
            )
        }

        val infoLabel = if (state.widthPx > 0 && state.heightPx > 0) {
            val dims = stringResource(R.string.file_viewer_image_dimensions, state.widthPx, state.heightPx)
            "$dims · ${TaskFileUtils.formatByteSize(state.sizeBytes)}"
        } else {
            TaskFileUtils.formatByteSize(state.sizeBytes)
        }
        Surface(
            shape = MaterialTheme.shapes.small,
            color = tokens.surface.copy(alpha = 0.88f),
            border = BorderStroke(1.dp, tokens.border),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 16.dp)
                .testTag("file_viewer_image_meta"),
        ) {
            LtrMonoText(
                text = infoLabel,
                style = MaterialTheme.typography.labelSmall.copy(color = tokens.text),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
    }
}

private fun decodeSampledBitmap(bytes: ByteArray, maxDimPx: Int): ImageBitmap? = try {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    var sampleSize = 1
    while (bounds.outWidth / sampleSize > maxDimPx || bounds.outHeight / sampleSize > maxDimPx) {
        sampleSize *= 2
    }
    val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)?.asImageBitmap()
} catch (_: Throwable) {
    null
}

@Composable
private fun FileViewerFallbackCard(
    filePath: String,
    state: FileViewerContentState.Fallback,
) {
    val tokens = RafiqTheme.tokens
    val (icon, titleRes, subtitleRes) = when (state.reason) {
        FileFallbackReason.SVG -> Triple(
            Icons.Outlined.Description,
            R.string.file_viewer_svg_fallback,
            R.string.file_viewer_binary_subtitle,
        )
        FileFallbackReason.OVERSIZED -> Triple(
            Icons.Outlined.WarningAmber,
            R.string.file_viewer_oversized_title,
            R.string.file_viewer_oversized_subtitle,
        )
        FileFallbackReason.BINARY -> Triple(
            Icons.Outlined.FolderZip,
            R.string.file_viewer_binary_title,
            R.string.file_viewer_binary_subtitle,
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp)
            .testTag("file_viewer_fallback"),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 420.dp),
            shape = MaterialTheme.shapes.medium,
            color = tokens.surface,
            border = BorderStroke(1.dp, tokens.border),
            tonalElevation = RafiqDimens.ElevationCard,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(RafiqDimens.CardPaddingWide),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = tokens.surfaceElevated,
                    modifier = Modifier.size(48.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = if (state.reason == FileFallbackReason.OVERSIZED) {
                                tokens.warning
                            } else {
                                tokens.mutedText
                            },
                            modifier = Modifier.size(RafiqDimens.IconLarge),
                        )
                    }
                }
                Text(
                    text = stringResource(titleRes),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = tokens.text,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = stringResource(subtitleRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.mutedText,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(2.dp))
                LtrMonoText(
                    text = if (state.sizeBytes > 0L) {
                        "$filePath · ${TaskFileUtils.formatByteSize(state.sizeBytes)}"
                    } else {
                        filePath
                    },
                    style = tokens.codeTextStyle.copy(color = tokens.mutedText),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
