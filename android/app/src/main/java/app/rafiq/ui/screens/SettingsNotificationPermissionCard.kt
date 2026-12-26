package app.rafiq.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.rafiq.R
import app.rafiq.ui.components.NotificationPermissionController
import app.rafiq.ui.components.NotificationPermissionUiState
import app.rafiq.ui.theme.RafiqDimens
import app.rafiq.ui.theme.RafiqTheme

/**
 * Settings card explaining whether RafiqSham can post local notifications. When the OS gate is
 * closed it offers the one action that can reopen it: the permission dialog while Android still
 * allows asking, or the system notification settings once only settings can re-enable it.
 */
@Composable
fun NotificationPermissionCard(
    controller: NotificationPermissionController,
    modifier: Modifier = Modifier,
) {
    val tokens = RafiqTheme.tokens
    val state = controller.state
    val granted = state == NotificationPermissionUiState.GRANTED
    val title = stringResource(
        if (granted) R.string.notification_permission_card_title_on else R.string.notification_permission_card_title_off,
    )
    val body = stringResource(
        if (granted) R.string.notification_permission_card_body_on else R.string.notification_permission_card_body_off,
    )
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = tokens.surface,
        tonalElevation = RafiqDimens.ElevationCard,
        border = if (granted) null else BorderStroke(1.dp, tokens.warning.copy(alpha = 0.5f)),
        modifier = modifier
            .fillMaxWidth()
            .testTag("settings_notification_permission_card"),
    ) {
        Column(
            modifier = Modifier.padding(RafiqDimens.CardPaddingWide),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            androidx.compose.foundation.layout.Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = if (granted) Icons.Outlined.NotificationsActive else Icons.Outlined.NotificationsOff,
                    contentDescription = null,
                    tint = if (granted) tokens.primary else tokens.warning,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = tokens.text,
                    modifier = Modifier.testTag(
                        if (granted) {
                            "settings_notification_permission_granted"
                        } else {
                            "settings_notification_permission_off"
                        },
                    ),
                )
            }
            Text(
                text = body,
                style = MaterialTheme.typography.bodySmall,
                color = tokens.mutedText,
            )
            if (!granted) {
                val needsSettings = state == NotificationPermissionUiState.NEEDS_SETTINGS
                Spacer(modifier = Modifier.height(2.dp))
                OutlinedButton(
                    onClick = controller::request,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag(
                            if (needsSettings) {
                                "settings_notification_permission_open_settings"
                            } else {
                                "settings_notification_permission_allow"
                            },
                        ),
                    border = BorderStroke(1.dp, tokens.borderStrong),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = tokens.primary),
                ) {
                    Text(
                        text = stringResource(
                            if (needsSettings) {
                                R.string.notification_permission_open_settings
                            } else {
                                R.string.notification_permission_allow
                            },
                        ),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}
