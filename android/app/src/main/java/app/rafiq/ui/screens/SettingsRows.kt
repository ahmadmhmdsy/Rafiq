package app.rafiq.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.rafiq.R
import app.rafiq.ui.components.LtrMonoText
import app.rafiq.ui.components.performRejectHaptic
import app.rafiq.ui.theme.RafiqTheme

/**
 * Confirmation for forgetting the server. The primary action revokes this phone on the
 * server first; if that cannot be reached it turns into Retry and reveals the explicit
 * local-only fallback with its warning.
 */
@Composable
fun ForgetServerDialog(
    isForgetting: Boolean,
    remoteError: Boolean,
    onConfirm: () -> Unit,
    onForgetLocally: () -> Unit,
    onDismiss: () -> Unit,
) {
    val tokens = RafiqTheme.tokens
    val view = LocalView.current
    val confirmLabel = when {
        remoteError -> R.string.settings_forget_retry
        isForgetting -> R.string.settings_forget_forgetting
        else -> R.string.settings_forget_confirm
    }
    AlertDialog(
        onDismissRequest = { if (!isForgetting) onDismiss() },
        containerColor = tokens.surface,
        titleContentColor = tokens.text,
        textContentColor = tokens.mutedText,
        title = {
            Text(text = stringResource(R.string.settings_forget_dialog_title))
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(text = stringResource(R.string.settings_forget_dialog_body))
                if (remoteError) {
                    Text(
                        text = stringResource(R.string.settings_forget_remote_error),
                        style = MaterialTheme.typography.bodyMedium,
                        color = tokens.danger,
                        modifier = Modifier.testTag("settings_forget_server_error"),
                    )
                    Text(
                        text = stringResource(R.string.settings_forget_local_only_warning),
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.warning,
                        modifier = Modifier.testTag("settings_forget_local_only_warning"),
                    )
                }
                if (isForgetting) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.testTag("settings_forget_server_busy"),
                    ) {
                        CircularProgressIndicator(
                            color = tokens.danger,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = stringResource(R.string.settings_forget_forgetting),
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.mutedText,
                        )
                    }
                }
            }
        },
        confirmButton = {
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                TextButton(
                    onClick = {
                        view.performRejectHaptic()
                        onConfirm()
                    },
                    enabled = !isForgetting,
                    colors = ButtonDefaults.textButtonColors(contentColor = tokens.danger),
                    modifier = Modifier.testTag("settings_forget_server_confirm"),
                ) {
                    if (isForgetting) {
                        CircularProgressIndicator(
                            color = tokens.danger,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                    Text(text = stringResource(confirmLabel))
                }
                if (remoteError) {
                    TextButton(
                        onClick = {
                            view.performRejectHaptic()
                            onForgetLocally()
                        },
                        enabled = !isForgetting,
                        colors = ButtonDefaults.textButtonColors(contentColor = tokens.warning),
                        modifier = Modifier.testTag("settings_forget_server_local_only"),
                    ) {
                        Text(text = stringResource(R.string.settings_forget_local_only))
                    }
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isForgetting,
                colors = ButtonDefaults.textButtonColors(contentColor = tokens.primary),
                modifier = Modifier.testTag("settings_forget_server_dismiss"),
            ) {
                Text(text = stringResource(R.string.settings_forget_dismiss))
            }
        },
    )
}

@Composable
internal fun ServerInfoRow(
    label: String,
    value: String,
    monospace: Boolean,
    testTag: String,
) {
    val tokens = RafiqTheme.tokens
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = tokens.mutedText,
        )
        if (monospace) {
            LtrMonoText(
                text = value,
                style = tokens.codeTextStyle.copy(color = tokens.text),
            )
        } else {
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                color = tokens.text,
            )
        }
    }
}

@Composable
internal fun SectionHeader(title: String) {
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
internal fun ThemePresetRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
    testTag: String,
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
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = tokens.text,
            )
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
internal fun LanguageOptionRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    testTag: String,
) {
    val tokens = RafiqTheme.tokens
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 52.dp)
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
            imageVector = Icons.Outlined.Translate,
            contentDescription = null,
            tint = if (selected) tokens.primary else tokens.mutedText,
            modifier = Modifier.size(20.dp),
        )
        Spacer(modifier = Modifier.width(14.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall,
            color = tokens.text,
            modifier = Modifier.weight(1f),
        )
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
internal fun DeveloperNavRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    testTag: String,
) {
    val tokens = RafiqTheme.tokens
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tokens.primary,
            modifier = Modifier.size(22.dp),
        )
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = tokens.text,
            )
            Text(
                text = subtitle,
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
