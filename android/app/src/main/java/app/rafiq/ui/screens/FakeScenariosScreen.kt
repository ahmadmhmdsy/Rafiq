package app.rafiq.ui.screens

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rafiq.R
import app.rafiq.data.fake.FakeScenario
import app.rafiq.ui.components.LtrMonoText
import app.rafiq.ui.theme.RafiqTheme

private data class ScenarioItem(
    val scenario: FakeScenario,
    @param:StringRes val titleRes: Int,
    @param:StringRes val descRes: Int,
    val testTag: String,
    val isDanger: Boolean = false,
)

private val ScenarioItems = listOf(
    ScenarioItem(
        scenario = FakeScenario.MULTI_AGENT_ARTIFACTS,
        titleRes = R.string.scenario_multi_agent,
        descRes = R.string.scenario_multi_agent_desc,
        testTag = "scenario_multi_agent",
    ),
    ScenarioItem(
        scenario = FakeScenario.BUSY_DAY,
        titleRes = R.string.scenario_busy_day,
        descRes = R.string.scenario_busy_day_desc,
        testTag = "scenario_busy_day",
    ),
    ScenarioItem(
        scenario = FakeScenario.ARABIC_AND_ENGLISH,
        titleRes = R.string.scenario_arabic_english,
        descRes = R.string.scenario_arabic_english_desc,
        testTag = "scenario_arabic_english",
    ),
    ScenarioItem(
        scenario = FakeScenario.BIG_DIFF,
        titleRes = R.string.scenario_big_diff,
        descRes = R.string.scenario_big_diff_desc,
        testTag = "scenario_big_diff",
    ),
    ScenarioItem(
        scenario = FakeScenario.APPROVAL_STORM,
        titleRes = R.string.scenario_approval_storm,
        descRes = R.string.scenario_approval_storm_desc,
        testTag = "scenario_approval_storm",
    ),
    ScenarioItem(
        scenario = FakeScenario.DISCONNECTS,
        titleRes = R.string.scenario_disconnects,
        descRes = R.string.scenario_disconnects_desc,
        testTag = "scenario_disconnects",
    ),
    ScenarioItem(
        scenario = FakeScenario.SERVER_REVOKED_ME,
        titleRes = R.string.scenario_server_revoked,
        descRes = R.string.scenario_server_revoked_desc,
        testTag = "scenario_server_revoked",
        isDanger = true,
    ),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FakeScenariosScreen(
    viewModel: FakeScenariosViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = onBack)
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val tokens = RafiqTheme.tokens

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .testTag("fake_scenarios_screen"),
        containerColor = tokens.background,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.scenarios_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = tokens.text,
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("fake_scenarios_back_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = stringResource(R.string.about_back_cd),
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
                .padding(horizontal = 16.dp, vertical = 12.dp),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = tokens.surface,
                    tonalElevation = 1.dp,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 56.dp)
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.scenarios_use_fake_toggle),
                            style = MaterialTheme.typography.titleSmall,
                            color = tokens.text,
                            modifier = Modifier.weight(1f),
                        )
                        Switch(
                            checked = uiState.useFakeServer,
                            onCheckedChange = viewModel::setUseFakeServer,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = tokens.onPrimary,
                                checkedTrackColor = tokens.primary,
                                uncheckedThumbColor = tokens.mutedText,
                                uncheckedTrackColor = tokens.surfaceElevated,
                            ),
                            modifier = Modifier.testTag("scenarios_use_fake_switch"),
                        )
                    }
                }

                if (!uiState.useFakeServer) {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = tokens.warningContainer,
                    ) {
                        Text(
                            text = stringResource(R.string.scenarios_disabled_notice),
                            style = MaterialTheme.typography.bodyMedium,
                            color = tokens.onWarningContainer,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                        )
                    }
                }

                val runner = uiState.runnerState
                if (runner.runningScenario != null ||
                    runner.lastCompletedScenario != null ||
                    runner.lastError != null
                ) {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = tokens.surfaceElevated,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (runner.runningScenario != null) {
                                Text(
                                    text = stringResource(
                                        R.string.scenarios_running_label,
                                        stringResource(scenarioTitleRes(runner.runningScenario)),
                                    ),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = tokens.primary,
                                )
                                LinearProgressIndicator(
                                    modifier = Modifier.fillMaxWidth(),
                                    color = tokens.primary,
                                    trackColor = tokens.surface,
                                )
                            } else if (runner.lastCompletedScenario != null) {
                                Text(
                                    text = stringResource(
                                        R.string.scenarios_completed_label,
                                        stringResource(scenarioTitleRes(runner.lastCompletedScenario)),
                                    ),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = tokens.primary,
                                )
                            }
                            if (runner.lastError != null) {
                                Text(
                                    text = stringResource(
                                        R.string.scenarios_error_label,
                                        runner.lastError,
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = tokens.danger,
                                )
                            }
                            Text(
                                text = stringResource(
                                    R.string.scenarios_counts_format,
                                    uiState.taskCount,
                                    uiState.approvalCount,
                                    uiState.eventCount,
                                ),
                                style = MaterialTheme.typography.labelMedium,
                                color = tokens.mutedText,
                            )
                        }
                    }
                }

                ScenarioItems.forEach { item ->
                    val enabled = uiState.useFakeServer
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .alpha(if (enabled) 1f else 0.5f),
                        shape = MaterialTheme.shapes.medium,
                        color = tokens.surface,
                        tonalElevation = 1.dp,
                        border = if (item.isDanger && enabled) {
                            BorderStroke(1.dp, tokens.danger.copy(alpha = 0.6f))
                        } else {
                            null
                        },
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 64.dp)
                                .clip(MaterialTheme.shapes.medium)
                                .clickable(enabled = enabled) {
                                    viewModel.runScenario(item.scenario)
                                }
                                .padding(horizontal = 16.dp, vertical = 14.dp)
                                .testTag(item.testTag),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(item.titleRes),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = if (item.isDanger) tokens.danger else tokens.text,
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = stringResource(item.descRes),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = tokens.mutedText,
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Icon(
                                imageVector = Icons.Outlined.PlayArrow,
                                contentDescription = stringResource(item.titleRes),
                                tint = if (item.isDanger) tokens.danger else tokens.primary,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@StringRes
private fun scenarioTitleRes(scenario: FakeScenario): Int = when (scenario) {
    FakeScenario.MULTI_AGENT_ARTIFACTS -> R.string.scenario_multi_agent
    FakeScenario.BUSY_DAY -> R.string.scenario_busy_day
    FakeScenario.ARABIC_AND_ENGLISH -> R.string.scenario_arabic_english
    FakeScenario.BIG_DIFF -> R.string.scenario_big_diff
    FakeScenario.APPROVAL_STORM -> R.string.scenario_approval_storm
    FakeScenario.DISCONNECTS -> R.string.scenario_disconnects
    FakeScenario.SERVER_REVOKED_ME -> R.string.scenario_server_revoked
}
