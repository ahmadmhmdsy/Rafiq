package app.rafiq.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.rafiq.R
import app.rafiq.ui.components.LtrMonoText
import app.rafiq.ui.components.performConfirmHaptic
import app.rafiq.ui.components.text
import app.rafiq.ui.theme.RafiqTheme

@Composable
internal fun NewTaskSheetContent(
    state: NewTaskSheetState,
    onTitleChange: (String) -> Unit,
    onTitleTouched: () -> Unit,
    onPromptChange: (String) -> Unit,
    onPromptTouched: () -> Unit,
    onSelectAgent: (String) -> Unit,
    onSelectRepo: (String) -> Unit,
    onRetryOptions: () -> Unit,
    onSubmit: () -> Unit,
    onDismiss: () -> Unit,
) {
    val tokens = RafiqTheme.tokens
    val view = LocalView.current
    var titleHadFocus by remember { mutableStateOf(false) }
    var promptHadFocus by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(R.string.new_task_sheet_title),
                style = MaterialTheme.typography.titleLarge,
                color = tokens.text,
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("new_task_close_button"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = stringResource(R.string.new_task_close_cd),
                    tint = tokens.mutedText,
                )
            }
        }

        OutlinedTextField(
            value = state.title,
            onValueChange = onTitleChange,
            label = { Text(stringResource(R.string.new_task_title_label)) },
            placeholder = { Text(stringResource(R.string.new_task_title_placeholder)) },
            isError = state.titleError,
            supportingText = if (state.titleError) {
                {
                    Text(
                        text = stringResource(R.string.new_task_title_required),
                        color = tokens.danger,
                        modifier = Modifier.testTag("new_task_title_error"),
                    )
                }
            } else {
                null
            },
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = tokens.text,
                unfocusedTextColor = tokens.text,
                focusedBorderColor = tokens.primary,
                unfocusedBorderColor = tokens.borderStrong,
                focusedLabelColor = tokens.primary,
                unfocusedLabelColor = tokens.mutedText,
                cursorColor = tokens.primary,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { focusState ->
                    if (titleHadFocus && !focusState.isFocused) onTitleTouched()
                    titleHadFocus = focusState.isFocused
                }
                .testTag("new_task_title_input"),
        )

        OutlinedTextField(
            value = state.prompt,
            onValueChange = onPromptChange,
            label = { Text(stringResource(R.string.new_task_prompt_label)) },
            placeholder = { Text(stringResource(R.string.new_task_prompt_placeholder)) },
            isError = state.promptError,
            supportingText = if (state.promptError) {
                {
                    Text(
                        text = stringResource(R.string.new_task_prompt_required),
                        color = tokens.danger,
                        modifier = Modifier.testTag("new_task_prompt_error"),
                    )
                }
            } else {
                null
            },
            minLines = 3,
            maxLines = 6,
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = tokens.text,
                unfocusedTextColor = tokens.text,
                focusedBorderColor = tokens.primary,
                unfocusedBorderColor = tokens.borderStrong,
                focusedLabelColor = tokens.primary,
                unfocusedLabelColor = tokens.mutedText,
                cursorColor = tokens.primary,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { focusState ->
                    if (promptHadFocus && !focusState.isFocused) onPromptTouched()
                    promptHadFocus = focusState.isFocused
                }
                .testTag("new_task_prompt_input"),
        )

        if (state.isLoadingOptions) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = tokens.primary,
                )
                Text(
                    text = stringResource(R.string.new_task_loading_options),
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.mutedText,
                )
            }
        } else if (state.optionsError != null) {
            Surface(
                shape = MaterialTheme.shapes.small,
                color = tokens.danger.copy(alpha = 0.12f),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.new_task_load_error),
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.danger,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = onRetryOptions,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.new_task_retry),
                            color = tokens.primary,
                        )
                    }
                }
            }
        } else {
            Text(
                text = stringResource(R.string.new_task_agent_label),
                style = MaterialTheme.typography.labelLarge,
                color = tokens.mutedText,
            )
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = tokens.background,
            ) {
                Column(modifier = Modifier.selectableGroup()) {
                    state.agents.forEachIndexed { index, agent ->
                        if (index > 0) HorizontalDivider(color = tokens.border)
                        val selected = state.selectedAgentId == agent.id
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .selectable(
                                    selected = selected,
                                    enabled = agent.available,
                                    role = Role.RadioButton,
                                    onClick = { onSelectAgent(agent.id) },
                                )
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                                .testTag("new_task_agent_${agent.id}"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = selected,
                                onClick = null,
                                enabled = agent.available,
                                colors = RadioButtonDefaults.colors(
                                    selectedColor = tokens.primary,
                                    unselectedColor = tokens.mutedText,
                                    disabledSelectedColor = tokens.mutedText.copy(alpha = 0.4f),
                                    disabledUnselectedColor = tokens.mutedText.copy(alpha = 0.4f),
                                ),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = agent.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (agent.available) tokens.text else tokens.mutedText,
                                )
                                if (!agent.available) {
                                    Text(
                                        text = stringResource(R.string.new_task_agent_not_installed),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = tokens.danger,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Text(
                text = stringResource(R.string.new_task_repo_label),
                style = MaterialTheme.typography.labelLarge,
                color = tokens.mutedText,
            )
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = tokens.background,
            ) {
                Column(modifier = Modifier.selectableGroup()) {
                    state.repos.forEachIndexed { index, repo ->
                        if (index > 0) HorizontalDivider(color = tokens.border)
                        val selected = state.selectedRepoId == repo.id
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .selectable(
                                    selected = selected,
                                    role = Role.RadioButton,
                                    onClick = { onSelectRepo(repo.id) },
                                )
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                                .testTag("new_task_repo_${repo.id}"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = selected,
                                onClick = null,
                                colors = RadioButtonDefaults.colors(
                                    selectedColor = tokens.primary,
                                    unselectedColor = tokens.mutedText,
                                ),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            LtrMonoText(
                                text = repo.path,
                                style = tokens.codeTextStyle.copy(color = tokens.text),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }

        if (state.submitError != null) {
            Text(
                text = state.submitError.text(),
                style = MaterialTheme.typography.bodySmall,
                color = tokens.danger,
                modifier = Modifier.testTag("new_task_submit_error"),
            )
        }

        if (state.showStartHint) {
            Text(
                text = stringResource(R.string.new_task_start_hint),
                style = MaterialTheme.typography.bodySmall,
                color = tokens.mutedText,
                modifier = Modifier.testTag("new_task_start_hint"),
            )
        }

        Button(
            onClick = {
                view.performConfirmHaptic()
                onSubmit()
            },
            enabled = state.canSubmit,
            colors = ButtonDefaults.buttonColors(
                containerColor = tokens.primary,
                contentColor = tokens.onPrimary,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .testTag("new_task_submit_button"),
        ) {
            Text(
                text = stringResource(
                    if (state.isSubmitting) R.string.new_task_starting_button else R.string.new_task_start_button,
                ),
                style = MaterialTheme.typography.labelLarge,
            )
        }

        Spacer(modifier = Modifier.height(16.dp))
    }
}
