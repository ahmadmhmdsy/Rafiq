package app.rafiq.ui.screens

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rafiq.BuildConfig
import app.rafiq.R
import app.rafiq.ui.components.performConfirmHaptic
import app.rafiq.ui.components.rafiqAccentStripe
import app.rafiq.ui.components.rafiqTopSheen
import app.rafiq.ui.theme.RafiqDimens
import app.rafiq.ui.theme.RafiqMotionTokens
import app.rafiq.ui.theme.RafiqTheme
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PairingScreen(
    viewModel: PairingViewModel,
    canNavigateBack: Boolean,
    onBack: () -> Unit,
    onPaired: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val tokens = RafiqTheme.tokens
    val clipboard = LocalClipboardManager.current
    val view = LocalView.current

    if (canNavigateBack) {
        BackHandler(onBack = onBack)
    }

    var commandCopied by remember { mutableStateOf(false) }

    LaunchedEffect(commandCopied) {
        if (commandCopied) {
            delay(RafiqMotionTokens.COPY_FEEDBACK_MS)
            commandCopied = false
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.pairedEvents.collect {
            onPaired()
        }
    }

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .testTag("pairing_screen"),
        containerColor = tokens.background,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.pairing_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = tokens.text,
                    )
                },
                navigationIcon = {
                    if (canNavigateBack) {
                        IconButton(
                            onClick = onBack,
                            modifier = Modifier.testTag("pairing_back_button"),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.pairing_back_cd),
                                tint = tokens.text,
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
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 540.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // Compact brand hero with subtle radial glow atmosphere
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val glowColor = tokens.primary.copy(alpha = if (tokens.isDark) 0.22f else 0.14f)
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .drawBehind {
                                drawCircle(
                                    brush = Brush.radialGradient(
                                        colors = listOf(glowColor, Color.Transparent),
                                    ),
                                    radius = size.minDimension * 0.56f,
                                )
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(tokens.primaryContainer),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Terminal,
                                contentDescription = null,
                                tint = tokens.primary,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = stringResource(R.string.app_name),
                            style = MaterialTheme.typography.titleLarge,
                            color = tokens.text,
                        )
                        Text(
                            text = stringResource(R.string.about_tagline),
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.mutedText,
                        )
                    }
                }

                // Compact 3-step progress rail
                val activeStep = when {
                    uiState.isPairing -> 2
                    uiState.linkInput.isNotBlank() -> 1
                    else -> 0
                }
                PairingStepProgressStrip(activeStep = activeStep)

                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = tokens.surface,
                    tonalElevation = RafiqDimens.ElevationCard,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .rafiqTopSheen(tokens.sheen)
                            .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Link,
                            contentDescription = null,
                            tint = tokens.primary,
                            modifier = Modifier.size(RafiqDimens.IconStandard),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.pairing_instruction_line),
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.text,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("pairing_command_hint"),
                        )
                        val copyCd = stringResource(
                            if (commandCopied) R.string.pairing_command_copied else R.string.pairing_copy_command,
                        )
                        IconButton(
                            onClick = {
                                clipboard.setText(AnnotatedString(PAIRING_CLI_COMMAND))
                                commandCopied = true
                            },
                            modifier = Modifier
                                .semantics { contentDescription = copyCd }
                                .testTag("pairing_copy_command_button"),
                        ) {
                            Icon(
                                imageVector = if (commandCopied) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
                                contentDescription = null,
                                tint = if (commandCopied) tokens.primary else tokens.mutedText,
                                modifier = Modifier.size(RafiqDimens.IconMedium),
                            )
                        }
                    }
                }

                if (uiState.scannerAvailable) {
                    OutlinedButton(
                        onClick = viewModel::scanQrCode,
                        enabled = !uiState.isPairing && !uiState.isScanning,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("pairing_scan_qr_button"),
                        border = BorderStroke(1.dp, tokens.borderStrong),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = tokens.primary,
                        ),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.QrCodeScanner,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(
                                if (uiState.isScanning) R.string.pairing_scanning else R.string.pairing_scan_qr,
                            ),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }

                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    OutlinedTextField(
                        value = uiState.linkInput,
                        onValueChange = viewModel::onLinkChange,
                        enabled = !uiState.isPairing,
                        singleLine = false,
                        minLines = 1,
                        maxLines = 4,
                        label = {
                            Text(
                                text = stringResource(R.string.pairing_link_label),
                                style = MaterialTheme.typography.labelLarge,
                            )
                        },
                        trailingIcon = {
                            IconButton(
                                onClick = {
                                    val pasted = clipboard.getText()?.text?.trim()
                                    if (!pasted.isNullOrEmpty()) {
                                        viewModel.onLinkChange(pasted)
                                    }
                                },
                                enabled = !uiState.isPairing,
                                modifier = Modifier.testTag("pairing_paste_link_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.ContentPaste,
                                    contentDescription = stringResource(R.string.pairing_paste_link),
                                    tint = tokens.primary,
                                )
                            }
                        },
                        textStyle = tokens.codeTextStyle.copy(color = tokens.text),
                        placeholder = {
                            Text(
                                text = stringResource(R.string.pairing_link_placeholder),
                                style = tokens.codeTextStyle.copy(color = tokens.mutedText),
                            )
                        },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Uri,
                            imeAction = ImeAction.Done,
                        ),
                        keyboardActions = KeyboardActions(
                            onDone = { viewModel.pair() },
                        ),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = tokens.primary,
                            unfocusedBorderColor = tokens.borderStrong,
                            focusedContainerColor = tokens.surface,
                            unfocusedContainerColor = tokens.surface,
                            cursorColor = tokens.primary,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("pairing_link_input"),
                    )
                }

                if (BuildConfig.DEBUG && uiState.canFillTestLink) {
                    OutlinedButton(
                        onClick = viewModel::fillTestLink,
                        enabled = !uiState.isPairing,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("pairing_fill_test_link_button"),
                        border = BorderStroke(1.dp, tokens.borderStrong),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = tokens.primary,
                        ),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Science,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.pairing_fill_test_link),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }

                AnimatedVisibility(
                    visible = uiState.error != null,
                    enter = fadeIn(),
                    exit = fadeOut(),
                ) {
                    uiState.error?.let { error ->
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = tokens.dangerContainer,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("pairing_error_banner"),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .rafiqAccentStripe(tokens.danger)
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.ErrorOutline,
                                    contentDescription = null,
                                    tint = tokens.danger,
                                    modifier = Modifier.size(RafiqDimens.IconStandard),
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = stringResource(error.messageRes()),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = tokens.danger,
                                )
                            }
                        }
                    }
                }

                Button(
                    onClick = {
                        view.performConfirmHaptic()
                        viewModel.pair()
                    },
                    enabled = !uiState.isPairing && uiState.linkInput.isNotBlank(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("pairing_pair_button"),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = tokens.primary,
                        contentColor = tokens.onPrimary,
                    ),
                ) {
                    if (uiState.isPairing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = tokens.onPrimary,
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = stringResource(R.string.pairing_button_working),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    } else {
                        Text(
                            text = stringResource(R.string.pairing_button),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PairingStepProgressStrip(activeStep: Int) {
    val tokens = RafiqTheme.tokens
    val steps = listOf(
        R.string.pairing_step_run,
        R.string.pairing_step_connect,
        R.string.pairing_step_done,
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("pairing_steps_strip"),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        steps.forEachIndexed { index, stepRes ->
            val isCompletedOrCurrent = index <= activeStep
            val cd = stringResource(stepRes)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(if (isCompletedOrCurrent) tokens.primary else tokens.border)
                    .semantics { contentDescription = cd },
            )
        }
    }
}

private const val PAIRING_CLI_COMMAND = "rafiqsham pair"

@StringRes
private fun PairingError.messageRes(): Int = when (this) {
    PairingError.INVALID_LINK -> R.string.pairing_error_invalid_link
    PairingError.UNREACHABLE -> R.string.pairing_error_unreachable
    PairingError.WRONG_SERVER -> R.string.pairing_error_wrong_server
    PairingError.CODE_USED_OR_EXPIRED -> R.string.pairing_error_code_invalid
    PairingError.TOO_MANY_TRIES -> R.string.pairing_error_rate_limited
}
