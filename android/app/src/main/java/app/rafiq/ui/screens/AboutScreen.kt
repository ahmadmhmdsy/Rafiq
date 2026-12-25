package app.rafiq.ui.screens

import androidx.activity.compose.BackHandler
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
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Code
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.rafiq.BuildConfig
import app.rafiq.R
import app.rafiq.ui.components.LtrMonoText
import app.rafiq.ui.theme.RafiqTheme
import kotlinx.coroutines.launch

data class OpenSourceLibrary(
    val name: String,
    val license: String,
)

private val OpenSourceLibraries = listOf(
    OpenSourceLibrary(name = "Jetpack Compose & Material 3", license = "Apache-2.0"),
    OpenSourceLibrary(name = "AndroidX Activity, AppCompat & Core KTX", license = "Apache-2.0"),
    OpenSourceLibrary(name = "AndroidX Biometric", license = "Apache-2.0"),
    OpenSourceLibrary(name = "AndroidX DataStore Preferences", license = "Apache-2.0"),
    OpenSourceLibrary(name = "AndroidX Lifecycle & Navigation Compose", license = "Apache-2.0"),
    OpenSourceLibrary(name = "AndroidX Room", license = "Apache-2.0"),
    OpenSourceLibrary(name = "AndroidX WorkManager", license = "Apache-2.0"),
    OpenSourceLibrary(name = "CameraX", license = "Apache-2.0"),
    OpenSourceLibrary(name = "Kotlinx Coroutines", license = "Apache-2.0"),
    OpenSourceLibrary(name = "Kotlinx Serialization", license = "Apache-2.0"),
    OpenSourceLibrary(name = "OkHttp", license = "Apache-2.0"),
    OpenSourceLibrary(name = "UnifiedPush Android Connector", license = "Apache-2.0"),
    OpenSourceLibrary(name = "ZXing Core", license = "Apache-2.0"),
    OpenSourceLibrary(name = "IBM Plex Sans Arabic", license = "OFL-1.1"),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = onBack)
    val tokens = RafiqTheme.tokens
    val uriHandler = LocalUriHandler.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val githubUrl = stringResource(R.string.about_github_url)
    val openLinkError = stringResource(R.string.about_open_link_error)
    val resources = LocalContext.current.resources
    val fontLicense = remember(resources) {
        resources.openRawResource(R.raw.ibm_plex_sans_arabic_license).bufferedReader().use { it.readText().trim() }
    }

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .testTag("about_screen"),
        containerColor = tokens.background,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.about_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = tokens.text,
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("about_back_button"),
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
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = tokens.surface,
                    border = BorderStroke(1.dp, tokens.border),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.app_name),
                            style = MaterialTheme.typography.headlineMedium,
                            color = tokens.primary,
                        )
                        Text(
                            text = stringResource(R.string.about_tagline),
                            style = MaterialTheme.typography.bodyLarge,
                            color = tokens.text,
                        )
                        LtrMonoText(
                            text = stringResource(
                                R.string.about_version_label,
                                BuildConfig.VERSION_NAME,
                            ),
                            style = tokens.codeTextStyle.copy(color = tokens.mutedText),
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = stringResource(R.string.about_privacy_note),
                            style = MaterialTheme.typography.bodyMedium,
                            color = tokens.mutedText,
                        )
                    }
                }

                Text(
                    text = stringResource(R.string.about_github_heading),
                    style = MaterialTheme.typography.labelLarge,
                    color = tokens.mutedText,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )

                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = tokens.surface,
                    border = BorderStroke(1.dp, tokens.border),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 56.dp)
                            .clip(MaterialTheme.shapes.medium)
                            .clickable {
                                val opened = runCatching { uriHandler.openUri(githubUrl) }.isSuccess
                                if (!opened) {
                                    scope.launch { snackbarHostState.showSnackbar(openLinkError) }
                                }
                            }
                            .padding(horizontal = 16.dp, vertical = 14.dp)
                            .testTag("about_github_link"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Code,
                            contentDescription = null,
                            tint = tokens.primary,
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(modifier = Modifier.width(14.dp))
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.about_github_title),
                                style = MaterialTheme.typography.titleSmall,
                                color = tokens.text,
                            )
                            LtrMonoText(
                                text = githubUrl,
                                style = tokens.codeTextStyle.copy(color = tokens.mutedText),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                            contentDescription = null,
                            tint = tokens.mutedText,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                Text(
                    text = stringResource(R.string.about_license_heading),
                    style = MaterialTheme.typography.labelLarge,
                    color = tokens.mutedText,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )

                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = tokens.surface,
                    border = BorderStroke(1.dp, tokens.border),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.about_license_name),
                            style = MaterialTheme.typography.titleSmall,
                            color = tokens.text,
                        )
                        LtrMonoText(
                            text = stringResource(R.string.about_license_body),
                            style = tokens.codeTextStyle.copy(color = tokens.mutedText),
                        )
                    }
                }

                Text(
                    text = stringResource(R.string.about_libraries_heading),
                    style = MaterialTheme.typography.labelLarge,
                    color = tokens.mutedText,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )

                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = tokens.surface,
                    border = BorderStroke(1.dp, tokens.border),
                    modifier = Modifier.testTag("about_libraries_card"),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        OpenSourceLibraries.forEachIndexed { index, lib ->
                            if (index > 0) {
                                HorizontalDivider(color = tokens.border)
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                LtrMonoText(
                                    text = lib.name,
                                    style = MaterialTheme.typography.bodyMedium.copy(color = tokens.text),
                                    modifier = Modifier.weight(1f),
                                )
                                LtrMonoText(
                                    text = lib.license,
                                    style = tokens.codeTextStyle.copy(color = tokens.mutedText),
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }

                Text(
                    text = stringResource(R.string.about_font_license_heading),
                    style = MaterialTheme.typography.labelLarge,
                    color = tokens.mutedText,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )

                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = tokens.surface,
                    border = BorderStroke(1.dp, tokens.border),
                    modifier = Modifier.testTag("about_font_license_card"),
                ) {
                    LtrMonoText(
                        text = fontLicense,
                        style = tokens.codeTextStyle.copy(color = tokens.mutedText),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(18.dp),
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))
            }
        }
    }
}
