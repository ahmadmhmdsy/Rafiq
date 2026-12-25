package app.rafiq.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rafiq.BuildConfig
import app.rafiq.R
import app.rafiq.data.local.ScheduledTaskEntity
import app.rafiq.data.local.ScheduledTaskStatus
import app.rafiq.domain.ai.AiProviderPreset
import app.rafiq.domain.ai.ChatMode
import app.rafiq.ui.components.LtrMonoText
import app.rafiq.ui.components.UiError
import app.rafiq.ui.components.rafiqTopSheen
import app.rafiq.ui.components.text
import app.rafiq.ui.theme.RafiqDimens
import app.rafiq.ui.theme.RafiqTheme
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AiProviderSettingsScreen(
    viewModel: AiProviderSettingsViewModel,
    onBack: () -> Unit,
    onOpenTask: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val tokens = RafiqTheme.tokens
    var showApiKey by remember { mutableStateOf(false) }
    var showRemoveDialog by rememberSaveable { mutableStateOf(false) }
    var showModelPicker by remember { mutableStateOf(false) }

    val availablePresets = remember {
        AiProviderPreset.entries.filter { BuildConfig.DEBUG || !it.isDebugLocalOnly }
    }

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .testTag("ai_provider_screen"),
        containerColor = tokens.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.ai_provider_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = tokens.text,
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("ai_provider_back_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.task_detail_back_cd),
                            tint = tokens.text,
                        )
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
                .verticalScroll(rememberScrollState())
                .padding(horizontal = RafiqDimens.ScreenPaddingH, vertical = RafiqDimens.ScreenPaddingV),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = RafiqDimens.MaxContentWidth),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = tokens.surface,
                    tonalElevation = RafiqDimens.ElevationCard,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .rafiqTopSheen(tokens.sheen)
                            .padding(RafiqDimens.CardPaddingWide),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.ai_provider_preset_label),
                            style = MaterialTheme.typography.labelLarge,
                            color = tokens.text,
                        )

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            availablePresets.forEach { preset ->
                                val selected = preset == uiState.preset
                                FilterChip(
                                    selected = selected,
                                    onClick = { viewModel.selectPreset(preset) },
                                    label = {
                                        Text(
                                            text = stringResource(preset.labelRes()),
                                            style = MaterialTheme.typography.labelMedium,
                                        )
                                    },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = tokens.primaryContainer,
                                        selectedLabelColor = tokens.onPrimaryContainer,
                                        containerColor = tokens.surfaceElevated,
                                        labelColor = tokens.mutedText,
                                    ),
                                    border = FilterChipDefaults.filterChipBorder(
                                        enabled = true,
                                        selected = selected,
                                        borderColor = tokens.border,
                                        selectedBorderColor = tokens.primary.copy(alpha = 0.6f),
                                    ),
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = RafiqDimens.MinTouchTarget)
                                        .testTag("ai_preset_${preset.id}"),
                                )
                            }
                        }

                        val fieldColors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = tokens.primary,
                            unfocusedBorderColor = tokens.borderStrong,
                            focusedTextColor = tokens.text,
                            unfocusedTextColor = tokens.text,
                            cursorColor = tokens.primary,
                        )

                        OutlinedTextField(
                            value = uiState.baseUrl,
                            onValueChange = viewModel::onBaseUrlChange,
                            label = { Text(stringResource(R.string.ai_provider_base_url_label)) },
                            placeholder = { Text("https://api.openai.com/v1") },
                            singleLine = true,
                            textStyle = tokens.codeTextStyle.copy(
                                color = tokens.text,
                                textDirection = TextDirection.Ltr,
                            ),
                            colors = fieldColors,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("ai_provider_base_url_input"),
                        )

                        OutlinedTextField(
                            value = uiState.model,
                            onValueChange = viewModel::onModelChange,
                            label = { Text(stringResource(R.string.ai_provider_model_label)) },
                            placeholder = { Text(stringResource(R.string.ai_provider_model_placeholder)) },
                            singleLine = true,
                            textStyle = tokens.codeTextStyle.copy(
                                color = tokens.text,
                                textDirection = TextDirection.Ltr,
                            ),
                            colors = fieldColors,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("ai_provider_model_input"),
                        )

                        if (uiState.isModelUnknown) {
                            Text(
                                text = stringResource(R.string.ai_error_unknown_model),
                                style = MaterialTheme.typography.bodySmall,
                                color = tokens.danger,
                                modifier = Modifier.testTag("ai_provider_model_unknown"),
                            )
                        }

                        OutlinedButton(
                            onClick = {
                                viewModel.loadModels()
                                showModelPicker = true
                            },
                            enabled = uiState.canLoadModels,
                            modifier = Modifier
                                .defaultMinSize(minHeight = RafiqDimens.MinTouchTarget)
                                .testTag("ai_provider_choose_model_button"),
                        ) {
                            Text(stringResource(R.string.ai_provider_choose_model_button))
                        }

                        OutlinedTextField(
                            value = uiState.apiKey,
                            onValueChange = viewModel::onApiKeyChange,
                            label = {
                                Text(
                                    stringResource(
                                        if (uiState.preset.requiresApiKey) {
                                            R.string.ai_provider_api_key_label
                                        } else {
                                            R.string.ai_provider_api_key_optional_label
                                        },
                                    ),
                                )
                            },
                            singleLine = true,
                            visualTransformation = if (showApiKey) {
                                VisualTransformation.None
                            } else {
                                PasswordVisualTransformation()
                            },
                            trailingIcon = {
                                IconButton(
                                    onClick = { showApiKey = !showApiKey },
                                    modifier = Modifier.testTag("ai_provider_toggle_key_visibility"),
                                ) {
                                    Icon(
                                        imageVector = if (showApiKey) {
                                            Icons.Outlined.VisibilityOff
                                        } else {
                                            Icons.Outlined.Visibility
                                        },
                                        contentDescription = stringResource(R.string.ai_provider_toggle_key_cd),
                                        tint = tokens.mutedText,
                                    )
                                }
                            },
                            textStyle = tokens.codeTextStyle.copy(
                                color = tokens.text,
                                textDirection = TextDirection.Ltr,
                            ),
                            colors = fieldColors,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("ai_provider_api_key_input"),
                        )

                        Text(
                            text = stringResource(R.string.ai_provider_key_privacy_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.mutedText,
                        )

                        HorizontalDivider(color = tokens.border)

                        Text(
                            text = stringResource(R.string.ai_provider_default_mode_label),
                            style = MaterialTheme.typography.labelLarge,
                            color = tokens.text,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            listOf(
                                ChatMode.COORDINATOR to R.string.chat_mode_coordinator,
                                ChatMode.ASSISTANT to R.string.chat_mode_assistant,
                            ).forEach { (mode, labelRes) ->
                                val selected = uiState.defaultChatMode == mode
                                Surface(
                                    shape = CircleShape,
                                    color = if (selected) tokens.primaryContainer else tokens.surfaceElevated,
                                    border = BorderStroke(
                                        1.dp,
                                        if (selected) tokens.primary else tokens.border,
                                    ),
                                    modifier = Modifier
                                        .weight(1f)
                                        .defaultMinSize(minHeight = RafiqDimens.MinTouchTarget)
                                        .clip(CircleShape)
                                        .clickable { viewModel.selectDefaultChatMode(mode) }
                                        .testTag("ai_default_mode_${mode.name.lowercase()}"),
                                ) {
                                    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(10.dp)) {
                                        Text(
                                            text = stringResource(labelRes),
                                            style = MaterialTheme.typography.labelLarge,
                                            color = if (selected) tokens.onPrimaryContainer else tokens.mutedText,
                                        )
                                    }
                                }
                            }
                        }

                        if (uiState.testStatus !is ProviderTestStatus.Idle) {
                            TestStatusBanner(status = uiState.testStatus)
                        }

                        if (uiState.savedNotice) {
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = tokens.primaryContainer,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.CheckCircle,
                                        contentDescription = null,
                                        tint = tokens.primary,
                                        modifier = Modifier.size(RafiqDimens.IconMedium),
                                    )
                                    Text(
                                        text = stringResource(R.string.ai_provider_saved_msg),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = tokens.onPrimaryContainer,
                                    )
                                }
                            }
                        }

                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            OutlinedButton(
                                onClick = viewModel::testConnection,
                                enabled = uiState.testStatus !is ProviderTestStatus.Testing &&
                                    uiState.baseUrl.isNotBlank() &&
                                    uiState.model.isNotBlank(),
                                modifier = Modifier
                                    .defaultMinSize(minHeight = RafiqDimens.MinTouchTarget)
                                    .testTag("ai_provider_test_button"),
                            ) {
                                if (uiState.testStatus is ProviderTestStatus.Testing) {
                                    CircularProgressIndicator(
                                        strokeWidth = 2.dp,
                                        color = tokens.primary,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                }
                                Text(stringResource(R.string.ai_provider_test_button))
                            }

                            Button(
                                onClick = viewModel::save,
                                enabled = uiState.canSave,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = tokens.primary,
                                    contentColor = tokens.onPrimary,
                                ),
                                modifier = Modifier
                                    .defaultMinSize(minHeight = RafiqDimens.MinTouchTarget)
                                    .testTag("ai_provider_save_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Key,
                                    contentDescription = null,
                                    modifier = Modifier.size(RafiqDimens.IconMedium),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.ai_provider_save_button))
                            }

                            if (uiState.hasSavedConfig || uiState.apiKey.isNotBlank()) {
                                OutlinedButton(
                                    onClick = { showRemoveDialog = true },
                                    border = BorderStroke(1.dp, tokens.danger.copy(alpha = 0.5f)),
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = tokens.danger),
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = RafiqDimens.MinTouchTarget)
                                        .testTag("ai_provider_remove_button"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.DeleteOutline,
                                        contentDescription = null,
                                        modifier = Modifier.size(RafiqDimens.IconMedium),
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(stringResource(R.string.ai_provider_remove_button))
                                }
                            }
                        }
                    }
                }

                // Local Scheduled Tasks section
                ScheduledTasksSection(
                    scheduled = uiState.scheduledTasks,
                    onCancel = viewModel::cancelScheduledTask,
                    onOpenTask = onOpenTask,
                )

                Spacer(modifier = Modifier.height(12.dp))
            }
        }
    }

    if (showModelPicker) {
        ModelPickerDialog(
            status = uiState.modelList,
            onPick = { id ->
                viewModel.onModelChange(id)
                showModelPicker = false
            },
            onDismiss = { showModelPicker = false },
        )
    }

    if (showRemoveDialog) {
        AlertDialog(
            onDismissRequest = { showRemoveDialog = false },
            containerColor = tokens.surface,
            title = { Text(stringResource(R.string.ai_provider_remove_dialog_title), color = tokens.text) },
            text = { Text(stringResource(R.string.ai_provider_remove_dialog_body), color = tokens.mutedText) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRemoveDialog = false
                        viewModel.removeKey()
                    },
                    modifier = Modifier.testTag("ai_provider_remove_confirm"),
                ) {
                    Text(stringResource(R.string.ai_provider_remove_button), color = tokens.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { showRemoveDialog = false }) {
                    Text(stringResource(R.string.settings_forget_dismiss), color = tokens.mutedText)
                }
            },
        )
    }
}

@Composable
internal fun providerErrorText(code: String, message: String?): String = when (code) {
    "unauthorized" -> stringResource(R.string.ai_error_unauthorized)
    "forbidden" -> stringResource(R.string.ai_error_forbidden)
    "rate_limited" -> stringResource(R.string.ai_error_rate_limited)
    "cleartext_blocked" -> stringResource(R.string.ai_error_cleartext)
    "invalid_url" -> stringResource(R.string.ai_error_invalid_url)
    "network_error" -> stringResource(R.string.ai_error_unreachable)
    "unknown_model" -> stringResource(R.string.ai_error_unknown_model)
    "invalid_model" -> stringResource(R.string.ai_error_invalid_model)
    "invalid_response" -> stringResource(R.string.ai_error_invalid_response)
    "not_configured" -> stringResource(R.string.assistant_error_not_configured)
    "max_turns" -> stringResource(R.string.assistant_error_max_steps)
    "unknown" -> UiError(R.string.assistant_error_unknown, message?.takeIf(String::isNotBlank)).text()
    // The provider's own words, or a general sentence when it sent none.
    else -> message?.takeIf(String::isNotBlank) ?: stringResource(R.string.assistant_error_unknown)
}

@Composable
private fun ModelPickerDialog(
    status: ModelListStatus,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val tokens = RafiqTheme.tokens
    var query by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = tokens.surface,
        modifier = Modifier.testTag("ai_model_picker"),
        title = { Text(stringResource(R.string.ai_provider_choose_model_title), color = tokens.text) },
        text = {
            when (status) {
                ModelListStatus.Idle, ModelListStatus.Loading -> CircularProgressIndicator(
                    strokeWidth = 2.dp,
                    color = tokens.primary,
                    modifier = Modifier.size(24.dp),
                )

                is ModelListStatus.Failure -> Text(
                    text = stringResource(
                        R.string.ai_provider_models_failed,
                        providerErrorText(status.code, status.message),
                    ),
                    color = tokens.mutedText,
                    modifier = Modifier.testTag("ai_model_picker_error"),
                )

                is ModelListStatus.Loaded -> {
                    val matches = remember(status, query) {
                        status.models.filter {
                            it.id.contains(query.trim(), ignoreCase = true) ||
                                it.name.contains(query.trim(), ignoreCase = true)
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = query,
                            onValueChange = { query = it },
                            label = { Text(stringResource(R.string.ai_provider_models_search)) },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("ai_model_picker_search"),
                        )
                        if (matches.isEmpty()) {
                            Text(
                                text = stringResource(R.string.ai_provider_models_empty),
                                color = tokens.mutedText,
                            )
                        }
                        LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                            items(items = matches, key = { it.id }) { model ->
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = RafiqDimens.MinTouchTarget)
                                        .clickable { onPick(model.id) }
                                        .padding(vertical = 8.dp)
                                        .testTag("ai_model_${model.id}"),
                                ) {
                                    LtrMonoText(
                                        text = model.id,
                                        style = MaterialTheme.typography.bodyMedium.copy(color = tokens.text),
                                    )
                                    if (model.name != model.id) {
                                        Text(
                                            text = model.name,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = tokens.mutedText,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.new_task_close_cd), color = tokens.mutedText)
            }
        },
    )
}

@Composable
private fun TestStatusBanner(status: ProviderTestStatus) {
    val tokens = RafiqTheme.tokens
    when (status) {
        ProviderTestStatus.Idle, ProviderTestStatus.Testing -> Unit
        is ProviderTestStatus.Success -> Surface(
            shape = MaterialTheme.shapes.small,
            color = tokens.primaryContainer,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("ai_provider_test_success"),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.CheckCircle,
                    contentDescription = null,
                    tint = tokens.primary,
                    modifier = Modifier.size(RafiqDimens.IconMedium),
                )
                Text(
                    text = stringResource(R.string.ai_provider_test_ok, status.reply),
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.onPrimaryContainer,
                )
            }
        }

        is ProviderTestStatus.Failure -> {
            val friendly = providerErrorText(status.code, status.message)
            Surface(
                shape = MaterialTheme.shapes.small,
                color = tokens.dangerContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("ai_provider_test_error"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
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
                        text = friendly,
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.onDangerContainer,
                    )
                }
            }
        }
    }
}

@Composable
private fun ScheduledTasksSection(
    scheduled: List<ScheduledTaskEntity>,
    onCancel: (String) -> Unit,
    onOpenTask: (String) -> Unit,
) {
    val tokens = RafiqTheme.tokens
    val formatter = remember {
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
            .withZone(ZoneId.systemDefault())
    }
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = tokens.surface,
        tonalElevation = RafiqDimens.ElevationCard,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("scheduled_tasks_section"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(RafiqDimens.CardPaddingWide),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Schedule,
                    contentDescription = null,
                    tint = tokens.primary,
                    modifier = Modifier.size(RafiqDimens.IconStandard),
                )
                Text(
                    text = stringResource(R.string.scheduled_tasks_title),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = tokens.text,
                    modifier = Modifier.weight(1f),
                )
                Surface(
                    shape = CircleShape,
                    color = tokens.surfaceElevated,
                ) {
                    Text(
                        text = stringResource(R.string.scheduled_runs_on_phone),
                        style = MaterialTheme.typography.labelSmall,
                        color = tokens.mutedText,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }

            if (scheduled.isEmpty()) {
                Text(
                    text = stringResource(R.string.scheduled_tasks_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.mutedText,
                )
            } else {
                scheduled.forEach { item ->
                    HorizontalDivider(color = tokens.border)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = RafiqDimens.MinTouchTarget)
                            .then(
                                if (item.createdTaskId != null) {
                                    Modifier.clickable { onOpenTask(item.createdTaskId) }
                                } else {
                                    Modifier
                                },
                            )
                            .padding(vertical = 6.dp)
                            .testTag("scheduled_task_row_${item.id}"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = item.title,
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                color = tokens.text,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val timeText = formatter.format(Instant.ofEpochMilli(item.runAtEpochMs))
                            LtrMonoText(
                                text = "$timeText · ${item.agent} · ${item.status}",
                                style = MaterialTheme.typography.labelSmall.copy(color = tokens.mutedText),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (!item.errorMessage.isNullOrBlank()) {
                                Text(
                                    text = item.errorMessage,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = tokens.danger,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (item.status == ScheduledTaskStatus.SCHEDULED) {
                            TextButton(
                                onClick = { onCancel(item.id) },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = RafiqDimens.MinTouchTarget)
                                    .testTag("scheduled_task_cancel_${item.id}"),
                            ) {
                                Text(
                                    text = stringResource(R.string.task_detail_action_cancel),
                                    color = tokens.danger,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun AiProviderPreset.labelRes(): Int = when (this) {
    AiProviderPreset.OPENAI -> R.string.ai_preset_openai
    AiProviderPreset.OPENCODE_GO -> R.string.ai_preset_opencode_go
    AiProviderPreset.OPENROUTER -> R.string.ai_preset_openrouter
    AiProviderPreset.ANTHROPIC -> R.string.ai_preset_anthropic
    AiProviderPreset.OLLAMA -> R.string.ai_preset_ollama
    AiProviderPreset.CUSTOM -> R.string.ai_preset_custom
}
