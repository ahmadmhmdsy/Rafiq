package app.rafiq.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rafiq.R
import app.rafiq.core.contracts.PushState
import app.rafiq.ui.components.LtrBlock
import app.rafiq.ui.components.LtrMonoText
import app.rafiq.ui.theme.RafiqTheme
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiagnosticsScreen(
    viewModel: DiagnosticsViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = onBack)
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val tokens = RafiqTheme.tokens
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val copiedMessage = stringResource(R.string.diagnostics_copied_msg)

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .testTag("diagnostics_screen"),
        containerColor = tokens.background,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.diagnostics_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = tokens.text,
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("diagnostics_back_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = stringResource(R.string.about_back_cd),
                            tint = tokens.text,
                        )
                    }
                },
                actions = {
                    Button(
                        onClick = {
                            val report = viewModel.formatReport(state)
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE)
                                as? ClipboardManager
                            clipboard?.setPrimaryClip(
                                ClipData.newPlainText("RafiqSham Diagnostics", report),
                            )
                            scope.launch {
                                snackbarHostState.showSnackbar(copiedMessage)
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = tokens.primaryContainer,
                            contentColor = tokens.primary,
                        ),
                        modifier = Modifier
                            .padding(end = 8.dp)
                            .testTag("diagnostics_copy_report_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.diagnostics_copy_report),
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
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
                .padding(horizontal = 16.dp, vertical = 12.dp),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 640.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                DiagSectionLabel(stringResource(R.string.diagnostics_section_connection))
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = tokens.surface,
                    tonalElevation = 1.dp,
                ) {
                    Column {
                        DiagRow(
                            label = stringResource(R.string.diagnostics_server_mode),
                            value = stringResource(
                                if (state.useFakeServer) {
                                    R.string.diagnostics_mode_fake
                                } else {
                                    R.string.diagnostics_mode_real
                                },
                            ),
                        )
                        HorizontalDivider(color = tokens.border)
                        DiagRow(
                            label = stringResource(R.string.diagnostics_base_url),
                            value = state.baseUrl ?: stringResource(R.string.diagnostics_not_paired),
                        )
                        HorizontalDivider(color = tokens.border)
                        DiagRow(
                            label = stringResource(R.string.diagnostics_server_id),
                            value = state.serverId ?: stringResource(R.string.diagnostics_not_paired),
                        )
                        HorizontalDivider(color = tokens.border)
                        DiagRow(
                            label = stringResource(R.string.diagnostics_server_name),
                            value = state.serverName ?: stringResource(R.string.diagnostics_not_paired),
                        )
                        HorizontalDivider(color = tokens.border)
                        DiagRow(
                            label = stringResource(R.string.diagnostics_device_id),
                            value = state.deviceId ?: stringResource(R.string.diagnostics_not_paired),
                        )
                    }
                }

                DiagSectionLabel(stringResource(R.string.diagnostics_section_sync))
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = tokens.surface,
                    tonalElevation = 1.dp,
                ) {
                    Column {
                        DiagRow(
                            label = stringResource(R.string.diagnostics_event_stream),
                            value = state.eventStreamState.name,
                        )
                        HorizontalDivider(color = tokens.border)
                        DiagRow(
                            label = stringResource(R.string.diagnostics_last_seq),
                            value = state.lastSeq.toString(),
                        )
                        HorizontalDivider(color = tokens.border)
                        DiagRow(
                            label = stringResource(R.string.diagnostics_last_event_at),
                            value = state.lastEventAt ?: stringResource(R.string.diagnostics_last_event_none),
                        )
                        HorizontalDivider(color = tokens.border)
                        DiagRow(
                            label = stringResource(R.string.settings_stay_connected_title),
                            value = stringResource(
                                when {
                                    !state.stayConnected -> R.string.diagnostics_push_off
                                    state.serviceRunning -> R.string.diagnostics_stay_connected_running
                                    else -> R.string.diagnostics_stay_connected_not_running
                                },
                            ),
                        )
                        HorizontalDivider(color = tokens.border)
                        DiagRow(
                            label = stringResource(R.string.diagnostics_cached_tasks),
                            value = state.cachedTasks.toString(),
                        )
                        HorizontalDivider(color = tokens.border)
                        DiagRow(
                            label = stringResource(R.string.diagnostics_cached_approvals),
                            value = state.cachedApprovals.toString(),
                        )
                        HorizontalDivider(color = tokens.border)
                        DiagRow(
                            label = stringResource(R.string.diagnostics_cached_events),
                            value = state.cachedEvents.toString(),
                        )
                    }
                }

                DiagSectionLabel(stringResource(R.string.diagnostics_section_push))
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = tokens.surface,
                    tonalElevation = 1.dp,
                ) {
                    Column {
                        DiagRow(
                            label = stringResource(R.string.diagnostics_push_mode),
                            value = state.pushMode.name.lowercase(),
                        )
                        HorizontalDivider(color = tokens.border)
                        DiagRow(
                            label = stringResource(R.string.diagnostics_push_state),
                            value = formatPushStateLabel(state.pushState),
                        )
                        HorizontalDivider(color = tokens.border)
                        DiagRow(
                            label = stringResource(R.string.diagnostics_push_service),
                            value = state.pushService?.let { pushServiceName(it) }
                                ?: stringResource(R.string.settings_push_none),
                        )
                        HorizontalDivider(color = tokens.border)
                        DiagRow(
                            label = stringResource(R.string.diagnostics_app_version),
                            value = state.appVersion,
                        )
                        HorizontalDivider(color = tokens.border)
                        DiagRow(
                            label = stringResource(R.string.diagnostics_android_version),
                            value = state.androidVersion,
                        )
                    }
                }

                DiagSectionLabel(stringResource(R.string.diagnostics_section_logs))
                Surface(
                    modifier = Modifier.testTag("diagnostics_logs_card"),
                    shape = MaterialTheme.shapes.medium,
                    color = tokens.surface,
                    tonalElevation = 1.dp,
                ) {
                    if (state.logLines.isEmpty()) {
                        Text(
                            text = stringResource(R.string.diagnostics_logs_empty),
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.mutedText,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                        )
                    } else {
                        LtrBlock {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                LtrMonoText(
                                    text = state.logLines.joinToString("\n"),
                                    style = tokens.codeTextStyle.copy(color = tokens.mutedText),
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
            }
        }
    }
}

@Composable
private fun DiagSectionLabel(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelLarge,
        color = RafiqTheme.tokens.mutedText,
        modifier = Modifier
            .padding(horizontal = 4.dp)
            .semantics { heading() },
    )
}

@Composable
private fun DiagRow(
    label: String,
    value: String,
) {
    val tokens = RafiqTheme.tokens
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = tokens.mutedText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(modifier = Modifier.width(12.dp))
        LtrMonoText(
            text = value,
            style = tokens.codeTextStyle.copy(color = tokens.text),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
    }
}

@Composable
private fun formatPushStateLabel(state: PushState): String = when (state) {
    PushState.Off -> stringResource(R.string.diagnostics_push_off)
    PushState.Registering -> stringResource(R.string.diagnostics_push_registering)
    is PushState.Active -> stringResource(R.string.diagnostics_push_active, state.mode.name.lowercase())
    is PushState.Failed -> stringResource(R.string.diagnostics_push_failed, state.reason)
}
