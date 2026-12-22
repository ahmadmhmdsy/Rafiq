package app.rafiq.ui.screens

import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material.icons.outlined.SlowMotionVideo
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rafiq.BuildConfig
import app.rafiq.R
import app.rafiq.core.contracts.PushMode
import app.rafiq.data.RafiqLog
import app.rafiq.data.push.NotificationPermission
import app.rafiq.domain.AppLanguage
import app.rafiq.ui.components.rafiqTopSheen
import app.rafiq.ui.components.rememberNotificationPermissionController
import app.rafiq.ui.theme.RafiqDimens
import app.rafiq.ui.theme.RafiqTheme

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onPairAgain: () -> Unit,
    onServerForgotten: () -> Unit,
    onOpenAbout: () -> Unit,
    onOpenFakeScenarios: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenAiProvider: () -> Unit = {},
    log: RafiqLog = RafiqLog(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val settings = uiState.appSettings
    val session = uiState.session
    val tokens = RafiqTheme.tokens
    val activeLocaleTag = AppCompatDelegate.getApplicationLocales()[0]?.toLanguageTag()
    val activeLanguage = AppLanguage.fromTag(activeLocaleTag)
    var showForgetDialog by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val notificationPermissionController = rememberNotificationPermissionController(log)
    val lifecycleOwner = LocalLifecycleOwner.current

    // Refresh costs each time Settings returns to the foreground (e.g. re-entering the
    // screen) so totals reflect new usage without restarting the app.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshCosts()
                viewModel.refreshPushDelivery()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val onSelectPushMode: (PushMode) -> Unit = { mode ->
        viewModel.selectPushMode(mode)
        if (mode == PushMode.NTFY && !NotificationPermission.isPermissionGranted(context)) {
            // Registering the endpoint does not require the permission; the prompt is still
            // requested on selection as before, and a denial is handled by the card below.
            notificationPermissionController.request()
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 600.dp)
                .testTag("settings_screen"),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            SectionHeader(title = stringResource(R.string.settings_section_server))

            Surface(
                shape = MaterialTheme.shapes.medium,
                color = tokens.surface,
                tonalElevation = 1.dp,
                modifier = Modifier.testTag("settings_server_card"),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (session != null) {
                        ServerInfoRow(
                            label = stringResource(R.string.settings_server_name_label),
                            value = session.serverName,
                            monospace = false,
                            testTag = "settings_server_name",
                        )
                        HorizontalDivider(color = tokens.border)
                        ServerInfoRow(
                            label = stringResource(R.string.settings_server_base_url_label),
                            value = session.baseUrl,
                            monospace = true,
                            testTag = "settings_server_base_url",
                        )
                        HorizontalDivider(color = tokens.border)
                        ServerInfoRow(
                            label = stringResource(R.string.settings_server_device_id_label),
                            value = session.deviceId,
                            monospace = true,
                            testTag = "settings_server_device_id",
                        )
                    } else {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Dns,
                                contentDescription = null,
                                tint = tokens.mutedText,
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = stringResource(R.string.settings_server_not_paired),
                                style = MaterialTheme.typography.bodyMedium,
                                color = tokens.mutedText,
                            )
                        }
                    }

                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OutlinedButton(
                            onClick = onPairAgain,
                            enabled = !uiState.isForgetting,
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("settings_pair_again_button"),
                            border = BorderStroke(1.dp, tokens.borderStrong),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = tokens.primary,
                            ),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.settings_pair_again),
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        if (session != null) {
                            OutlinedButton(
                                onClick = {
                                    viewModel.clearForgetError()
                                    showForgetDialog = true
                                },
                                enabled = !uiState.isForgetting,
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("settings_forget_server_button"),
                                border = BorderStroke(1.dp, tokens.danger),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    contentColor = tokens.danger,
                                ),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.DeleteOutline,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.settings_forget_server),
                                    style = MaterialTheme.typography.labelLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }

            if (session != null) {
                DevicesCard(
                    devices = uiState.devices,
                    currentDeviceId = session.deviceId,
                    isLoading = uiState.isLoadingDevices,
                    error = uiState.devicesError,
                    onRefresh = viewModel::refreshDevices,
                    onRequestRevoke = viewModel::requestRevokeDevice,
                )
            }

            SectionHeader(title = stringResource(R.string.settings_section_notifications))

            NotificationsCard(
                selectedMode = settings.pushMode,
                pushState = uiState.pushState,
                pushError = uiState.pushError,
                onSelectMode = onSelectPushMode,
                delivery = uiState.pushDelivery,
                onSelectService = viewModel::selectPushService,
            )

            NotificationPermissionCard(controller = notificationPermissionController)

            if (session != null) {
                val stayConnected by viewModel.stayConnected.collectAsStateWithLifecycle()
                StayConnectedCard(
                    enabled = settings.keepConnectedInBackground,
                    onEnabledChange = viewModel::setKeepConnectedInBackground,
                    recommended = settings.pushMode == PushMode.NONE,
                    startFailed = stayConnected.startFailed,
                    showBatteryHint = !settings.batteryHintShown,
                    onBatteryHintDone = viewModel::dismissBatteryHint,
                )

                SectionHeader(title = stringResource(R.string.settings_section_costs))

                CostsCard(
                    costs = uiState.costs,
                    totalUsd = uiState.totalCostUsd,
                    isLoading = uiState.isLoadingCosts,
                    error = uiState.costsError,
                    onRefresh = viewModel::refreshCosts,
                )
            }

            SectionHeader(title = stringResource(R.string.settings_section_appearance))

            Surface(
                shape = MaterialTheme.shapes.medium,
                color = tokens.surface,
                tonalElevation = RafiqDimens.ElevationCard,
            ) {
                Column(modifier = Modifier.rafiqTopSheen(tokens.sheen)) {
                    ThemePresetSwatchRow(
                        selectedPreset = settings.themePreset,
                        onSelectPreset = viewModel::selectThemePreset,
                    )
                    HorizontalDivider(color = tokens.border)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 56.dp)
                            .padding(horizontal = RafiqDimens.CardPaddingWide, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.SlowMotionVideo,
                            contentDescription = null,
                            tint = tokens.primary,
                            modifier = Modifier.size(RafiqDimens.IconLarge),
                        )
                        Spacer(modifier = Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.settings_reduced_motion_title),
                                style = MaterialTheme.typography.titleSmall,
                                color = tokens.text,
                            )
                            Text(
                                text = stringResource(R.string.settings_reduced_motion_subtitle),
                                style = MaterialTheme.typography.bodySmall,
                                color = tokens.mutedText,
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Switch(
                            checked = settings.reducedMotion,
                            onCheckedChange = viewModel::setReducedMotion,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = tokens.onPrimary,
                                checkedTrackColor = tokens.primary,
                                uncheckedThumbColor = tokens.mutedText,
                                uncheckedTrackColor = tokens.surfaceElevated,
                            ),
                            modifier = Modifier.testTag("settings_reduced_motion_switch"),
                        )
                    }
                }
            }

            SectionHeader(title = stringResource(R.string.settings_section_language))

            Surface(
                shape = MaterialTheme.shapes.medium,
                color = tokens.surface,
                tonalElevation = 1.dp,
            ) {
                Column(modifier = Modifier.selectableGroup()) {
                    LanguageOptionRow(
                        label = stringResource(R.string.language_system),
                        selected = activeLanguage == AppLanguage.SYSTEM,
                        onClick = {
                            viewModel.onLanguageSelected(AppLanguage.SYSTEM)
                            AppCompatDelegate.setApplicationLocales(
                                LocaleListCompat.getEmptyLocaleList(),
                            )
                        },
                        testTag = "language_option_system",
                    )
                    HorizontalDivider(color = tokens.border)
                    LanguageOptionRow(
                        label = stringResource(R.string.language_english),
                        selected = activeLanguage == AppLanguage.ENGLISH,
                        onClick = {
                            viewModel.onLanguageSelected(AppLanguage.ENGLISH)
                            AppCompatDelegate.setApplicationLocales(
                                LocaleListCompat.forLanguageTags("en"),
                            )
                        },
                        testTag = "language_option_english",
                    )
                    HorizontalDivider(color = tokens.border)
                    LanguageOptionRow(
                        label = stringResource(R.string.language_arabic),
                        selected = activeLanguage == AppLanguage.ARABIC,
                        onClick = {
                            viewModel.onLanguageSelected(AppLanguage.ARABIC)
                            AppCompatDelegate.setApplicationLocales(
                                LocaleListCompat.forLanguageTags("ar"),
                            )
                        },
                        testTag = "language_option_arabic",
                    )
                }
            }

            SectionHeader(title = stringResource(R.string.settings_section_security))

            Surface(
                shape = MaterialTheme.shapes.medium,
                color = tokens.surface,
                tonalElevation = 1.dp,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 56.dp)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Lock,
                        contentDescription = null,
                        tint = tokens.primary,
                        modifier = Modifier.size(22.dp),
                    )
                    Spacer(modifier = Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.settings_confirm_before_approve_title),
                            style = MaterialTheme.typography.titleSmall,
                            color = tokens.text,
                        )
                        Text(
                            text = stringResource(R.string.settings_confirm_before_approve_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.mutedText,
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Switch(
                        checked = settings.confirmBeforeApprove,
                        onCheckedChange = viewModel::setConfirmBeforeApprove,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = tokens.onPrimary,
                            checkedTrackColor = tokens.primary,
                            uncheckedThumbColor = tokens.mutedText,
                            uncheckedTrackColor = tokens.surfaceElevated,
                        ),
                        modifier = Modifier.testTag("settings_confirm_before_approve_switch"),
                    )
                }
            }

            Surface(
                shape = MaterialTheme.shapes.medium,
                color = tokens.surface,
                tonalElevation = 1.dp,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 56.dp)
                        .clip(MaterialTheme.shapes.medium)
                        .clickable(onClick = onOpenAiProvider)
                        .padding(horizontal = 16.dp, vertical = 14.dp)
                        .testTag("settings_ai_provider_row"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.AutoAwesome,
                        contentDescription = null,
                        tint = tokens.primary,
                        modifier = Modifier.size(22.dp),
                    )
                    Spacer(modifier = Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.settings_ai_provider_title),
                            style = MaterialTheme.typography.titleSmall,
                            color = tokens.text,
                        )
                        Text(
                            text = stringResource(R.string.settings_ai_provider_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.mutedText,
                        )
                    }
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                        contentDescription = null,
                        tint = tokens.mutedText,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }

            SectionHeader(title = stringResource(R.string.settings_section_info))

            Surface(
                shape = MaterialTheme.shapes.medium,
                color = tokens.surface,
                tonalElevation = 1.dp,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 56.dp)
                        .clip(MaterialTheme.shapes.medium)
                        .clickable(onClick = onOpenAbout)
                        .padding(horizontal = 16.dp, vertical = 14.dp)
                        .testTag("settings_about_row"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Info,
                        contentDescription = null,
                        tint = tokens.primary,
                        modifier = Modifier.size(22.dp),
                    )
                    Spacer(modifier = Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.settings_about_title),
                            style = MaterialTheme.typography.titleSmall,
                            color = tokens.text,
                        )
                        Text(
                            text = stringResource(R.string.settings_about_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.mutedText,
                        )
                    }
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                        contentDescription = null,
                        tint = tokens.mutedText,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }

            if (BuildConfig.DEBUG) {
                SectionHeader(title = stringResource(R.string.settings_section_developer))

                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = tokens.surface,
                    tonalElevation = 1.dp,
                ) {
                    Column {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 56.dp)
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Dns,
                                contentDescription = null,
                                tint = tokens.primary,
                                modifier = Modifier.size(22.dp),
                            )
                            Spacer(modifier = Modifier.width(14.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.scenarios_use_fake_toggle),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = tokens.text,
                                )
                                Text(
                                    text = stringResource(R.string.settings_dev_use_fake_subtitle),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = tokens.mutedText,
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Switch(
                                checked = settings.useFakeServer,
                                onCheckedChange = viewModel::setUseFakeServer,
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = tokens.onPrimary,
                                    checkedTrackColor = tokens.primary,
                                    uncheckedThumbColor = tokens.mutedText,
                                    uncheckedTrackColor = tokens.surfaceElevated,
                                ),
                                modifier = Modifier.testTag("settings_developer_use_fake_switch"),
                            )
                        }
                        HorizontalDivider(color = tokens.border)
                        DeveloperNavRow(
                            icon = Icons.Outlined.Science,
                            title = stringResource(R.string.settings_dev_scenarios_title),
                            subtitle = stringResource(R.string.settings_dev_scenarios_subtitle),
                            onClick = onOpenFakeScenarios,
                            testTag = "settings_developer_scenarios_row",
                        )
                        HorizontalDivider(color = tokens.border)
                        DeveloperNavRow(
                            icon = Icons.Outlined.BugReport,
                            title = stringResource(R.string.settings_dev_diagnostics_title),
                            subtitle = stringResource(R.string.settings_dev_diagnostics_subtitle),
                            onClick = onOpenDiagnostics,
                            testTag = "settings_developer_diagnostics_row",
                        )
                    }
                }
            }

            if (settings.useFakeServer) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = tokens.surfaceElevated,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.settings_mode_fake_badge),
                            style = MaterialTheme.typography.labelMedium,
                            color = tokens.primary,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = stringResource(R.string.settings_mode_fake_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.mutedText,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
        }
    }

    if (showForgetDialog) {
        ForgetServerDialog(
            isForgetting = uiState.isForgetting,
            remoteError = uiState.forgetRemoteError != null,
            onConfirm = {
                viewModel.forgetServer {
                    showForgetDialog = false
                    onServerForgotten()
                }
            },
            onForgetLocally = {
                viewModel.forgetServerLocally {
                    showForgetDialog = false
                    onServerForgotten()
                }
            },
            onDismiss = {
                showForgetDialog = false
                viewModel.clearForgetError()
            },
        )
    }

    val pendingRevoke = uiState.devicePendingRevoke
    if (pendingRevoke != null) {
        RevokeDeviceDialog(
            device = pendingRevoke,
            isRevoking = uiState.isRevokingDevice,
            onConfirm = viewModel::confirmRevokeDevice,
            onDismiss = viewModel::dismissRevokeDevice,
        )
    }
}
