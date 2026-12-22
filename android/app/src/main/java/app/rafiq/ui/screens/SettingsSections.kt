package app.rafiq.ui.screens

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.rafiq.R
import app.rafiq.core.contracts.CostDay
import app.rafiq.core.contracts.Device
import app.rafiq.core.contracts.PushMode
import app.rafiq.core.contracts.PushState
import app.rafiq.data.push.PushDelivery
import app.rafiq.data.push.PushService
import app.rafiq.data.push.UnifiedPushPushController
import app.rafiq.domain.ThemePreset
import app.rafiq.ui.components.BidiDirectionBlock
import app.rafiq.ui.components.LtrMonoText
import app.rafiq.ui.components.performRejectHaptic
import app.rafiq.ui.components.rafiqTopSheen
import app.rafiq.ui.theme.DayDeskTokens
import app.rafiq.ui.theme.LocalReducedMotion
import app.rafiq.ui.theme.NightDeskTokens
import app.rafiq.ui.theme.RafiqDimens
import app.rafiq.ui.theme.RafiqMotionTokens
import app.rafiq.ui.theme.RafiqTheme
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

@Composable
fun DevicesCard(
    devices: List<Device>,
    currentDeviceId: String?,
    isLoading: Boolean,
    error: String?,
    onRefresh: () -> Unit,
    onRequestRevoke: (Device) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = RafiqTheme.tokens
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = tokens.surface,
        tonalElevation = 1.dp,
        modifier = modifier.testTag("settings_devices_card"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.settings_devices_heading),
                    style = MaterialTheme.typography.titleSmall,
                    color = tokens.text,
                    modifier = Modifier
                        .weight(1f)
                        .semantics { heading() },
                )
                IconButton(
                    onClick = onRefresh,
                    enabled = !isLoading,
                    modifier = Modifier.testTag("settings_devices_refresh_button"),
                ) {
                    if (isLoading) {
                        CircularProgressIndicator(
                            color = tokens.primary,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(18.dp),
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = stringResource(R.string.new_task_retry),
                            tint = tokens.mutedText,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }

            if (error != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.settings_devices_error),
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.danger,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = onRefresh,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.new_task_retry),
                            color = tokens.primary,
                        )
                    }
                }
            }

            if (!isLoading && error == null && devices.isEmpty()) {
                Text(
                    text = stringResource(R.string.settings_devices_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.mutedText,
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    devices.forEachIndexed { index, device ->
                        if (index > 0) {
                            HorizontalDivider(color = tokens.border)
                        }
                        DeviceRow(
                            device = device,
                            isThisPhone = currentDeviceId != null && device.id == currentDeviceId,
                            onRevoke = { onRequestRevoke(device) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DeviceRow(
    device: Device,
    isThisPhone: Boolean,
    onRevoke: () -> Unit,
) {
    val tokens = RafiqTheme.tokens
    val lastSeenLabel = device.lastSeenAt?.let(::formatShortTimestamp)
    val subtitle = if (lastSeenLabel != null) {
        stringResource(R.string.settings_devices_last_seen, device.platform, lastSeenLabel)
    } else {
        stringResource(R.string.settings_devices_never_seen, device.platform)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 52.dp)
            .padding(vertical = 4.dp)
            .testTag("settings_device_row_${device.id}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = Icons.Outlined.PhoneAndroid,
            contentDescription = null,
            tint = if (isThisPhone) tokens.primary else tokens.mutedText,
            modifier = Modifier.size(20.dp),
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            BidiDirectionBlock(device.name) {
                Text(
                    text = device.name,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = tokens.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = tokens.mutedText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            LtrMonoText(
                text = device.id,
                style = tokens.codeTextStyle.copy(color = tokens.mutedText),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (isThisPhone) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = tokens.primaryContainer,
                border = BorderStroke(1.dp, tokens.primary.copy(alpha = 0.5f)),
                modifier = Modifier.testTag("settings_device_this_phone_${device.id}"),
            ) {
                Text(
                    text = stringResource(R.string.settings_devices_this_phone),
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        } else {
            OutlinedButton(
                onClick = onRevoke,
                border = BorderStroke(1.dp, tokens.danger),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = tokens.danger),
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("settings_device_revoke_${device.id}"),
            ) {
                Text(
                    text = stringResource(R.string.settings_devices_revoke),
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
fun RevokeDeviceDialog(
    device: Device,
    isRevoking: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val tokens = RafiqTheme.tokens
    val view = LocalView.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = tokens.surface,
        titleContentColor = tokens.text,
        textContentColor = tokens.mutedText,
        title = {
            Text(text = stringResource(R.string.settings_devices_revoke_dialog_title))
        },
        text = {
            Text(
                text = stringResource(R.string.settings_devices_revoke_dialog_body, device.name),
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    view.performRejectHaptic()
                    onConfirm()
                },
                enabled = !isRevoking,
                colors = ButtonDefaults.textButtonColors(contentColor = tokens.danger),
                modifier = Modifier.testTag("settings_device_revoke_confirm"),
            ) {
                Text(text = stringResource(R.string.settings_devices_revoke_confirm))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isRevoking,
                colors = ButtonDefaults.textButtonColors(contentColor = tokens.primary),
                modifier = Modifier.testTag("settings_device_revoke_dismiss"),
            ) {
                Text(text = stringResource(R.string.settings_devices_revoke_dismiss))
            }
        },
    )
}

@Composable
fun NotificationsCard(
    selectedMode: PushMode,
    pushState: PushState,
    pushError: String?,
    onSelectMode: (PushMode) -> Unit,
    modifier: Modifier = Modifier,
    delivery: PushDelivery = PushDelivery(),
    onSelectService: (String) -> Unit = {},
) {
    val tokens = RafiqTheme.tokens
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = tokens.surface,
        tonalElevation = 1.dp,
        modifier = modifier.testTag("settings_notifications_card"),
    ) {
        Column(modifier = Modifier.selectableGroup()) {
            PushOptionRow(
                icon = Icons.Outlined.NotificationsActive,
                title = stringResource(R.string.settings_push_ntfy),
                subtitle = stringResource(R.string.settings_push_ntfy_desc),
                statusBadge = when (pushState) {
                    PushState.Off -> stringResource(R.string.settings_push_state_off)
                    PushState.Registering -> stringResource(R.string.settings_push_state_registering)
                    is PushState.Active -> stringResource(R.string.settings_push_state_active)
                    is PushState.Failed -> stringResource(
                        R.string.settings_push_state_failed,
                        pushFailureText(pushState.reason),
                    )
                },
                statusIsWarning = pushState is PushState.Off || pushState is PushState.Failed,
                selected = selectedMode == PushMode.NTFY,
                onClick = { onSelectMode(PushMode.NTFY) },
                testTag = "settings_push_option_ntfy",
            )
            if (selectedMode == PushMode.NTFY) {
                PushServiceChoice(delivery = delivery, onSelectService = onSelectService)
            }
            HorizontalDivider(color = tokens.border)
            PushOptionRow(
                icon = Icons.Outlined.NotificationsNone,
                title = stringResource(R.string.settings_push_telegram),
                subtitle = stringResource(R.string.settings_push_telegram_desc),
                selected = selectedMode == PushMode.TELEGRAM,
                onClick = { onSelectMode(PushMode.TELEGRAM) },
                testTag = "settings_push_option_telegram",
            )
            HorizontalDivider(color = tokens.border)
            PushOptionRow(
                icon = Icons.Outlined.NotificationsOff,
                title = stringResource(R.string.settings_push_none),
                subtitle = stringResource(R.string.settings_push_none_desc),
                selected = selectedMode == PushMode.NONE,
                onClick = { onSelectMode(PushMode.NONE) },
                testTag = "settings_push_option_none",
            )
            if (pushError != null) {
                HorizontalDivider(color = tokens.border)
                Text(
                    text = stringResource(R.string.settings_push_register_error),
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.danger,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                        .testTag("settings_push_error"),
                )
            }
        }
    }
}

/** Names the service carrying push and offers the other installed ones. */
@Composable
private fun PushServiceChoice(delivery: PushDelivery, onSelectService: (String) -> Unit) {
    if (delivery.current == null && delivery.alternatives.isEmpty()) return
    Column(modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp)) {
        delivery.current?.let { service ->
            Text(
                text = stringResource(R.string.settings_push_service_current, pushServiceName(service)),
                style = MaterialTheme.typography.bodySmall,
                color = RafiqTheme.tokens.mutedText,
                modifier = Modifier.testTag("settings_push_service_current"),
            )
        }
        for (service in delivery.alternatives) {
            TextButton(
                onClick = { onSelectService(service.id) },
                modifier = Modifier.testTag("settings_push_service_use_" + service.id),
            ) {
                Text(stringResource(R.string.settings_push_service_use, pushServiceName(service)))
            }
        }
    }
}

@Composable
internal fun pushServiceName(service: PushService): String =
    if (service.isGoogle) stringResource(R.string.push_service_google) else service.label

/** Maps controller failure reasons (stable strings) to localized text. */
@Composable
private fun pushFailureText(reason: String): String = when (reason) {
    UnifiedPushPushController.REASON_NOT_PAIRED -> stringResource(R.string.push_failure_not_paired)
    UnifiedPushPushController.REASON_SERVER -> stringResource(R.string.push_failure_server)
    UnifiedPushPushController.REASON_SERVER_REGISTER -> stringResource(R.string.push_failure_server_register)
    UnifiedPushPushController.REASON_SESSION -> stringResource(R.string.push_failure_session)
    UnifiedPushPushController.REASON_NO_DISTRIBUTOR -> stringResource(R.string.push_failure_no_distributor)
    UnifiedPushPushController.REASON_NO_RESPONSE -> stringResource(R.string.push_failure_no_response)
    UnifiedPushPushController.REASON_UNKNOWN -> stringResource(R.string.push_failure_unknown)
    "no network" -> stringResource(R.string.push_failure_network)
    "distributor needs attention" -> stringResource(R.string.push_failure_action)
    "distributor registration failed" -> stringResource(R.string.push_failure_distributor)
    else -> reason
}

@Composable
private fun PushOptionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
    testTag: String,
    statusBadge: String? = null,
    statusIsWarning: Boolean = false,
) {
    val tokens = RafiqTheme.tokens
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .selectable(
                selected = selected,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (selected) tokens.primary else tokens.mutedText,
            modifier = Modifier.size(22.dp),
        )
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = tokens.text,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (statusBadge != null) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = tokens.surfaceElevated,
                        border = BorderStroke(
                            1.dp,
                            if (statusIsWarning) tokens.warning.copy(alpha = 0.5f) else tokens.primary.copy(alpha = 0.5f),
                        ),
                    ) {
                        Text(
                            text = statusBadge,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (statusIsWarning) tokens.warning else tokens.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                                .testTag("${testTag}_status"),
                        )
                    }
                }
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = tokens.mutedText,
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        RadioButton(
            selected = selected,
            onClick = null,
            colors = RadioButtonDefaults.colors(
                selectedColor = tokens.primary,
                unselectedColor = tokens.mutedText,
            ),
        )
    }
}

@Composable
fun CostsCard(
    costs: List<CostDay>,
    totalUsd: Double,
    isLoading: Boolean,
    error: String?,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = RafiqTheme.tokens
    val reducedMotion = LocalReducedMotion.current
    val maxDayUsd = costs.maxOfOrNull { it.totalUsd }?.takeIf { it > 0.0 } ?: 1.0
    val totalFormatted = formatUsd(totalUsd)
    var selectedDayIso by remember(costs) { mutableStateOf<String?>(null) }
    var animateBars by remember { mutableStateOf(false) }

    LaunchedEffect(costs.size) {
        if (costs.isNotEmpty()) {
            animateBars = true
        }
    }

    val selectedDay = costs.firstOrNull { it.day == selectedDayIso }

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = tokens.surface,
        tonalElevation = RafiqDimens.ElevationCard,
        modifier = modifier.testTag("settings_costs_card"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .rafiqTopSheen(tokens.sheen)
                .padding(RafiqDimens.CardPaddingWide),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.settings_costs_last_7_days),
                        style = MaterialTheme.typography.titleSmall,
                        color = tokens.text,
                    )
                    Text(
                        text = if (selectedDay != null) {
                            stringResource(
                                R.string.settings_costs_selected_day,
                                formatShortWeekday(selectedDay.day),
                                formatUsd(selectedDay.totalUsd),
                            )
                        } else {
                            stringResource(R.string.settings_costs_inspect_hint)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (selectedDay != null) tokens.primary else tokens.mutedText,
                    )
                }
                LtrMonoText(
                    text = totalFormatted,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontFamily = tokens.codeTextStyle.fontFamily,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.primary,
                    ),
                    modifier = Modifier.testTag("settings_costs_total"),
                )
                IconButton(
                    onClick = onRefresh,
                    enabled = !isLoading,
                    modifier = Modifier
                        .defaultMinSize(minWidth = RafiqDimens.MinTouchTarget, minHeight = RafiqDimens.MinTouchTarget)
                        .testTag("settings_costs_refresh_button"),
                ) {
                    if (isLoading) {
                        CircularProgressIndicator(
                            color = tokens.primary,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(18.dp),
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = stringResource(R.string.settings_costs_refresh),
                            tint = tokens.primary,
                            modifier = Modifier.size(RafiqDimens.IconStandard),
                        )
                    }
                }
            }

            if (isLoading && costs.isEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    CircularProgressIndicator(
                        color = tokens.primary,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(RafiqDimens.IconStandard),
                    )
                }
            } else if (error != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.settings_costs_error),
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.danger,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = onRefresh,
                        modifier = Modifier.defaultMinSize(minHeight = RafiqDimens.MinTouchTarget),
                    ) {
                        Text(
                            text = stringResource(R.string.new_task_retry),
                            color = tokens.primary,
                        )
                    }
                }
            } else if (costs.isEmpty()) {
                Text(
                    text = stringResource(R.string.settings_costs_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.mutedText,
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    costs.forEachIndexed { index, day ->
                        val targetRatio = (day.totalUsd / maxDayUsd).toFloat().coerceIn(0f, 1f)
                        val animatedRatio by animateFloatAsState(
                            targetValue = if (animateBars || reducedMotion) targetRatio else 0f,
                            animationSpec = if (reducedMotion) {
                                tween(durationMillis = 0)
                            } else {
                                tween(
                                    durationMillis = RafiqMotionTokens.CHART_BAR_DURATION_MS,
                                    delayMillis = index * RafiqMotionTokens.CHART_BAR_STAGGER_MS,
                                )
                            },
                            label = "cost_bar_$index",
                        )
                        val isSelected = selectedDayIso == day.day
                        val dayFormatted = formatUsd(day.totalUsd)
                        val shortDay = formatShortWeekday(day.day)
                        val barCd = stringResource(
                            R.string.settings_costs_bar_cd,
                            day.day,
                            dayFormatted,
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(MaterialTheme.shapes.extraSmall)
                                .background(
                                    if (isSelected) tokens.primaryContainer.copy(alpha = 0.55f) else Color.Transparent,
                                )
                                .clickable {
                                    selectedDayIso = if (isSelected) null else day.day
                                }
                                .padding(horizontal = 6.dp, vertical = 5.dp)
                                .semantics { contentDescription = barCd }
                                .testTag("settings_costs_row_${day.day}"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = shortDay,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    color = if (isSelected) tokens.text else tokens.mutedText,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.width(60.dp),
                            )
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(10.dp)
                                    .clip(RoundedCornerShape(5.dp))
                                    .background(tokens.surfaceElevated),
                            ) {
                                if (animatedRatio > 0f) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth(fraction = animatedRatio.coerceAtLeast(0.03f))
                                            .height(10.dp)
                                            .clip(RoundedCornerShape(5.dp))
                                            .background(if (isSelected) tokens.warning else tokens.primary),
                                    )
                                }
                            }
                            LtrMonoText(
                                text = dayFormatted,
                                style = tokens.codeTextStyle.copy(
                                    color = if (isSelected) tokens.primary else tokens.text,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                ),
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ThemePresetSwatchRow(
    selectedPreset: ThemePreset,
    onSelectPreset: (ThemePreset) -> Unit,
    modifier: Modifier = Modifier,
) {
    val swatches = listOf(
        Triple(ThemePreset.NIGHT_DESK, R.string.settings_theme_swatch_night, "theme_preset_night_desk"),
        Triple(ThemePreset.DAY_DESK, R.string.settings_theme_swatch_day, "theme_preset_day_desk"),
        Triple(ThemePreset.SYSTEM_DYNAMIC, R.string.settings_theme_swatch_dynamic, "theme_preset_system_dynamic"),
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .selectableGroup()
            .padding(RafiqDimens.CardPadding),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        swatches.forEach { (preset, labelRes, tag) ->
            val selected = preset == selectedPreset
            ThemeSwatchCard(
                preset = preset,
                label = stringResource(labelRes),
                selected = selected,
                onClick = { onSelectPreset(preset) },
                testTag = tag,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun ThemeSwatchCard(
    preset: ThemePreset,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    testTag: String,
    modifier: Modifier = Modifier,
) {
    val tokens = RafiqTheme.tokens
    val previewBg: Color
    val previewSurface: Color
    val previewAccent: Color
    val previewLine: Color
    when (preset) {
        ThemePreset.NIGHT_DESK -> {
            previewBg = NightDeskTokens.background
            previewSurface = NightDeskTokens.surface
            previewAccent = NightDeskTokens.primary
            previewLine = NightDeskTokens.mutedText.copy(alpha = 0.5f)
        }
        ThemePreset.DAY_DESK -> {
            previewBg = DayDeskTokens.background
            previewSurface = DayDeskTokens.surface
            previewAccent = DayDeskTokens.primary
            previewLine = DayDeskTokens.mutedText.copy(alpha = 0.45f)
        }
        ThemePreset.SYSTEM_DYNAMIC -> {
            previewBg = tokens.background
            previewSurface = tokens.surfaceElevated
            previewAccent = tokens.primary
            previewLine = tokens.warning.copy(alpha = 0.75f)
        }
    }

    Surface(
        modifier = modifier
            .clip(MaterialTheme.shapes.small)
            .selectable(
                selected = selected,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .testTag(testTag),
        shape = MaterialTheme.shapes.small,
        color = if (selected) tokens.primaryContainer.copy(alpha = 0.45f) else tokens.surfaceElevated,
        border = BorderStroke(
            width = if (selected) 2.dp else 1.dp,
            color = if (selected) tokens.primary else tokens.border,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(RafiqDimens.SwatchPhoneHeight)
                    .clip(RoundedCornerShape(8.dp))
                    .background(previewBg)
                    .padding(6.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.5f)
                            .height(5.dp)
                            .clip(CircleShape)
                            .background(previewAccent),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(14.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(previewSurface),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(12.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(previewSurface),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.75f)
                            .height(4.dp)
                            .clip(CircleShape)
                            .background(previewLine),
                    )
                }
                if (selected) {
                    Icon(
                        imageVector = Icons.Outlined.CheckCircle,
                        contentDescription = null,
                        tint = tokens.primary,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .size(RafiqDimens.IconSmall),
                    )
                }
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                ),
                color = if (selected) tokens.primary else tokens.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun formatUsd(amount: Double): String =
    String.format(Locale.US, "$%.2f", amount)

private fun formatShortWeekday(rawIsoDay: String): String =
    runCatching {
        val date = LocalDate.parse(rawIsoDay.take(10))
        DateTimeFormatter.ofPattern("EEE d", Locale.getDefault()).format(date)
    }.getOrElse { rawIsoDay.removePrefix("20").takeLast(5) }

private fun formatShortTimestamp(raw: String): String =
    runCatching {
        val date = Instant.parse(raw).atZone(ZoneId.systemDefault()).toLocalDate()
        DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).format(date)
    }.getOrElse {
        runCatching {
            val date = LocalDate.parse(raw.take(10))
            DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).format(date)
        }.getOrElse { raw.take(10) }
    }
