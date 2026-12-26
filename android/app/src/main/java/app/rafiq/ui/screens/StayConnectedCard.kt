package app.rafiq.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.rafiq.R
import app.rafiq.ui.theme.RafiqDimens
import app.rafiq.ui.theme.RafiqTheme

/**
 * Turns on the background connection for phones without a push service. Shows a one-time battery
 * hint after it is turned on, and an error when Android refused to start the connection.
 */
@Composable
fun StayConnectedCard(
    enabled: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    recommended: Boolean,
    startFailed: Boolean,
    showBatteryHint: Boolean,
    onBatteryHintDone: () -> Unit,
    modifier: Modifier = Modifier,
    manufacturer: String = Build.MANUFACTURER,
    openBatterySettings: (Context) -> Unit = ::openBatteryOptimizationSettings,
) {
    val tokens = RafiqTheme.tokens
    val context = LocalContext.current
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = tokens.surface,
        tonalElevation = RafiqDimens.ElevationCard,
        modifier = modifier
            .fillMaxWidth()
            .testTag("settings_stay_connected_card"),
    ) {
        Column(
            modifier = Modifier.padding(RafiqDimens.CardPaddingWide),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .toggleable(value = enabled, role = Role.Switch, onValueChange = onEnabledChange)
                    .testTag("settings_stay_connected_switch"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Sync,
                    contentDescription = null,
                    tint = tokens.primary,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = stringResource(R.string.settings_stay_connected_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = tokens.text,
                    modifier = Modifier.weight(1f),
                )
                Spacer(modifier = Modifier.width(12.dp))
                Switch(
                    checked = enabled,
                    onCheckedChange = null,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = tokens.onPrimary,
                        checkedTrackColor = tokens.primary,
                        uncheckedThumbColor = tokens.mutedText,
                        uncheckedTrackColor = tokens.surfaceElevated,
                    ),
                )
            }
            BodyText(stringResource(R.string.settings_stay_connected_body))
            if (recommended && !enabled) {
                Text(
                    text = stringResource(R.string.settings_stay_connected_recommended),
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.primary,
                    modifier = Modifier.testTag("settings_stay_connected_recommended"),
                )
            }
            if (enabled && startFailed) {
                Text(
                    text = stringResource(R.string.settings_stay_connected_failed),
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.warning,
                    modifier = Modifier.testTag("settings_stay_connected_failed"),
                )
            }
            if (enabled && showBatteryHint) {
                BodyText(
                    stringResource(R.string.settings_stay_connected_battery_hint),
                    Modifier.testTag("settings_stay_connected_battery_hint"),
                )
                if (needsAutostart(manufacturer)) {
                    BodyText(
                        stringResource(R.string.settings_stay_connected_autostart_hint),
                        Modifier.testTag("settings_stay_connected_autostart_hint"),
                    )
                }
                OutlinedButton(
                    onClick = {
                        openBatterySettings(context)
                        onBatteryHintDone()
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("settings_stay_connected_open_battery"),
                    border = BorderStroke(1.dp, tokens.borderStrong),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = tokens.primary),
                ) {
                    Text(
                        text = stringResource(R.string.settings_stay_connected_open_battery),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
                TextButton(
                    onClick = onBatteryHintDone,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("settings_stay_connected_battery_later"),
                    colors = ButtonDefaults.textButtonColors(contentColor = tokens.mutedText),
                ) {
                    Text(
                        text = stringResource(R.string.settings_stay_connected_battery_later),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}

@Composable
private fun BodyText(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = RafiqTheme.tokens.mutedText,
        modifier = modifier,
    )
}

/** Xiaomi phones also stop background apps unless Autostart is allowed. */
internal fun needsAutostart(manufacturer: String): Boolean =
    manufacturer.lowercase() in setOf("xiaomi", "redmi", "poco")

/** Opens the system list; RafiqSham never requests the exemption itself. */
internal fun openBatteryOptimizationSettings(context: Context) {
    val list = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
    val details = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.fromParts("package", context.packageName, null),
    )
    runCatching { context.startActivity(list) }
        .recoverCatching { context.startActivity(details) }
}
