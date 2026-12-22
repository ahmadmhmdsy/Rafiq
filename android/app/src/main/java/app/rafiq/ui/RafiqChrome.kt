package app.rafiq.ui

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material.icons.outlined.WifiOff
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import app.rafiq.R
import app.rafiq.core.contracts.ConnState
import app.rafiq.ui.components.BreathingStatusDot
import app.rafiq.ui.navigation.RafiqRoute
import app.rafiq.ui.theme.LocalReducedMotion
import app.rafiq.ui.theme.RafiqDimens
import app.rafiq.ui.theme.RafiqMotionTokens
import app.rafiq.ui.theme.RafiqTheme

internal data class TopLevelTab(
    val route: RafiqRoute,
    @param:StringRes val labelRes: Int,
    @param:StringRes val headerRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String,
)

internal val TopLevelTabs = listOf(
    TopLevelTab(
        route = RafiqRoute.Tasks,
        labelRes = R.string.nav_tasks,
        headerRes = R.string.tasks_title,
        selectedIcon = Icons.Filled.Terminal,
        unselectedIcon = Icons.Outlined.Terminal,
        testTag = "nav_tab_tasks",
    ),
    TopLevelTab(
        route = RafiqRoute.Approvals,
        labelRes = R.string.nav_approvals,
        headerRes = R.string.approvals_title,
        selectedIcon = Icons.Filled.CheckCircle,
        unselectedIcon = Icons.Outlined.CheckCircle,
        testTag = "nav_tab_approvals",
    ),
    TopLevelTab(
        route = RafiqRoute.Chat,
        labelRes = R.string.nav_chat,
        headerRes = R.string.chat_title,
        selectedIcon = Icons.AutoMirrored.Filled.Chat,
        unselectedIcon = Icons.AutoMirrored.Outlined.Chat,
        testTag = "nav_tab_chat",
    ),
    TopLevelTab(
        route = RafiqRoute.Settings,
        labelRes = R.string.nav_settings,
        headerRes = R.string.settings_title,
        selectedIcon = Icons.Filled.Settings,
        unselectedIcon = Icons.Outlined.Settings,
        testTag = "nav_tab_settings",
    ),
)

private data class ConnectionPillStyle(
    @param:StringRes val labelRes: Int,
    val dotColor: Color,
    val containerColor: Color,
    val contentColor: Color,
    val pulse: Boolean,
)

@Composable
internal fun ConnectionStatusPill(
    connState: ConnState,
    modifier: Modifier = Modifier,
    isOnline: Boolean = true,
) {
    val tokens = RafiqTheme.tokens
    val reduced = LocalReducedMotion.current
    val showOffline = connState != ConnState.CONNECTED || !isOnline
    AnimatedVisibility(
        visible = showOffline,
        enter = fadeIn(tween(if (reduced) 0 else RafiqMotionTokens.STANDARD_FADE_MS)),
        exit = fadeOut(tween(if (reduced) 0 else RafiqMotionTokens.EXIT_FADE_MS)),
        modifier = modifier,
    ) {
        // A revoked device stays visible as revoked even while the radio is off; otherwise
        // losing the network wins over connecting/server state.
        val style = when {
            connState == ConnState.UNAUTHORIZED -> ConnectionPillStyle(
                labelRes = R.string.conn_status_unauthorized,
                dotColor = tokens.danger,
                containerColor = tokens.dangerContainer,
                contentColor = tokens.danger,
                pulse = false,
            )
            !isOnline -> ConnectionPillStyle(
                labelRes = R.string.conn_status_offline,
                dotColor = tokens.mutedText,
                containerColor = tokens.surfaceElevated,
                contentColor = tokens.mutedText,
                pulse = false,
            )
            connState == ConnState.CONNECTING -> ConnectionPillStyle(
                labelRes = R.string.conn_status_connecting,
                dotColor = tokens.warning,
                containerColor = tokens.warningContainer,
                contentColor = tokens.onWarningContainer,
                pulse = true,
            )
            else -> ConnectionPillStyle(
                labelRes = R.string.conn_status_offline,
                dotColor = tokens.mutedText,
                containerColor = tokens.surfaceElevated,
                contentColor = tokens.mutedText,
                pulse = false,
            )
        }

        Surface(
            shape = CircleShape,
            color = style.containerColor,
            modifier = Modifier
                .padding(end = 12.dp)
                .testTag("connection_status_pill"),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                BreathingStatusDot(
                    color = style.dotColor,
                    size = RafiqDimens.StatusDotSmall,
                    active = style.pulse,
                )
                Text(
                    text = stringResource(style.labelRes),
                    style = MaterialTheme.typography.labelSmall,
                    color = style.contentColor,
                    maxLines = 1,
                )
            }
        }
    }
}

/** Persistent strip under the top bar while the phone has no usable network. */
@Composable
fun OfflineBanner(
    modifier: Modifier = Modifier,
) {
    val tokens = RafiqTheme.tokens
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .testTag("offline_banner"),
        shape = MaterialTheme.shapes.medium,
        color = tokens.warning.copy(alpha = 0.14f),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.WifiOff,
                contentDescription = null,
                tint = tokens.warning,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = stringResource(R.string.offline_banner_message),
                style = MaterialTheme.typography.bodySmall,
                color = tokens.text,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
internal fun BackOnlineToast(
    visible: Boolean,
    modifier: Modifier = Modifier,
) {
    val tokens = RafiqTheme.tokens
    val reduced = LocalReducedMotion.current
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(if (reduced) 0 else RafiqMotionTokens.STANDARD_FADE_MS)) +
            slideInVertically(initialOffsetY = { if (reduced) 0 else -it / 2 }),
        exit = fadeOut(tween(if (reduced) 0 else RafiqMotionTokens.EXIT_FADE_MS)) +
            slideOutVertically(targetOffsetY = { if (reduced) 0 else -it / 2 }),
        modifier = modifier,
    ) {
        Surface(
            shape = CircleShape,
            color = tokens.primaryContainer,
            border = BorderStroke(1.dp, tokens.primary.copy(alpha = 0.35f)),
            tonalElevation = RafiqDimens.ElevationBar,
            modifier = Modifier.testTag("back_online_toast"),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Check,
                    contentDescription = null,
                    tint = tokens.onPrimaryContainer,
                    modifier = Modifier.size(RafiqDimens.IconSmall),
                )
                Text(
                    text = stringResource(R.string.conn_status_back_online),
                    style = MaterialTheme.typography.labelMedium,
                    color = tokens.onPrimaryContainer,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
internal fun RafiqBottomBar(
    currentDestination: NavDestination?,
    pendingApprovalsCount: Int,
    onSelectTab: (TopLevelTab) -> Unit,
) {
    val tokens = RafiqTheme.tokens
    NavigationBar(
        containerColor = tokens.surface,
        contentColor = tokens.text,
        tonalElevation = 2.dp,
        modifier = Modifier.testTag("bottom_navigation_bar"),
    ) {
        TopLevelTabs.forEach { tab ->
            val selected = currentDestination?.hasRoute(tab.route::class) == true
            val label = stringResource(tab.labelRes)
            NavigationBarItem(
                selected = selected,
                onClick = { onSelectTab(tab) },
                icon = {
                    TabIconWithBadge(
                        tab = tab,
                        selected = selected,
                        label = label,
                        pendingApprovalsCount = pendingApprovalsCount,
                    )
                },
                label = {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = tokens.onPrimary,
                    selectedTextColor = tokens.primary,
                    indicatorColor = tokens.primary,
                    unselectedIconColor = tokens.mutedText,
                    unselectedTextColor = tokens.mutedText,
                ),
                modifier = Modifier.testTag(tab.testTag),
            )
        }
    }
}

@Composable
internal fun RafiqNavigationRail(
    currentDestination: NavDestination?,
    pendingApprovalsCount: Int,
    onSelectTab: (TopLevelTab) -> Unit,
) {
    val tokens = RafiqTheme.tokens
    NavigationRail(
        containerColor = tokens.surface,
        contentColor = tokens.text,
        modifier = Modifier
            .fillMaxHeight()
            .testTag("navigation_rail"),
    ) {
        Spacer(modifier = Modifier.weight(0.25f))
        TopLevelTabs.forEach { tab ->
            val selected = currentDestination?.hasRoute(tab.route::class) == true
            val label = stringResource(tab.labelRes)
            NavigationRailItem(
                selected = selected,
                onClick = { onSelectTab(tab) },
                icon = {
                    TabIconWithBadge(
                        tab = tab,
                        selected = selected,
                        label = label,
                        pendingApprovalsCount = pendingApprovalsCount,
                    )
                },
                label = {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                colors = NavigationRailItemDefaults.colors(
                    selectedIconColor = tokens.onPrimary,
                    selectedTextColor = tokens.primary,
                    indicatorColor = tokens.primary,
                    unselectedIconColor = tokens.mutedText,
                    unselectedTextColor = tokens.mutedText,
                ),
                modifier = Modifier.testTag(tab.testTag),
            )
        }
        Spacer(modifier = Modifier.weight(1f))
    }
}

@Composable
private fun TabIconWithBadge(
    tab: TopLevelTab,
    selected: Boolean,
    label: String,
    pendingApprovalsCount: Int,
) {
    val tokens = RafiqTheme.tokens
    val iconVector = if (selected) tab.selectedIcon else tab.unselectedIcon
    if (tab.route == RafiqRoute.Approvals && pendingApprovalsCount > 0) {
        val badgeLabel = if (pendingApprovalsCount > 99) {
            stringResource(R.string.approvals_badge_overflow)
        } else {
            pendingApprovalsCount.toString()
        }
        val reduced = LocalReducedMotion.current
        BadgedBox(
            badge = {
                Badge(
                    containerColor = tokens.danger,
                    contentColor = tokens.onDanger,
                    modifier = Modifier.testTag("nav_tab_approvals_badge"),
                ) {
                    AnimatedContent(
                        targetState = badgeLabel,
                        transitionSpec = {
                            if (reduced) {
                                fadeIn(tween(0)) togetherWith fadeOut(tween(0))
                            } else {
                                (slideInVertically { -it } + fadeIn(tween(150))) togetherWith
                                    (slideOutVertically { it } + fadeOut(tween(120)))
                            }
                        },
                        label = "approval_badge_count",
                    ) { countText ->
                        Text(text = countText)
                    }
                }
            },
        ) {
            Icon(
                imageVector = iconVector,
                contentDescription = label,
            )
        }
    } else {
        Icon(
            imageVector = iconVector,
            contentDescription = label,
        )
    }
}

@Composable
fun UnauthorizedBanner(
    onPairAgain: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = RafiqTheme.tokens
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .testTag("unauthorized_banner"),
        shape = MaterialTheme.shapes.medium,
        color = tokens.danger.copy(alpha = 0.12f),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.WarningAmber,
                contentDescription = null,
                tint = tokens.danger,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = stringResource(R.string.unauthorized_banner_message),
                style = MaterialTheme.typography.bodySmall,
                color = tokens.text,
                modifier = Modifier.weight(1f),
            )
            Spacer(modifier = Modifier.width(4.dp))
            TextButton(
                onClick = onPairAgain,
                colors = ButtonDefaults.textButtonColors(
                    contentColor = tokens.primary,
                ),
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("unauthorized_pair_again_button"),
            ) {
                Text(
                    text = stringResource(R.string.unauthorized_pair_again),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}
