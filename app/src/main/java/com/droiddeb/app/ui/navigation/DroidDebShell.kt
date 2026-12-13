/*
 * Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
 * Proprietary & Source-Available License — see LICENSE and COPYRIGHT_NOTICE.md.
 */

package com.droiddeb.app.ui.navigation

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.DesktopWindows
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.HealthAndSafety
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.droiddeb.app.core.CopyrightInfo
import com.droiddeb.app.core.DroidDebUiState
import com.droiddeb.app.core.NavSection
import com.droiddeb.app.ui.DroidDebViewModel
import com.droiddeb.app.ui.components.StatusBadge
import com.droiddeb.app.ui.screens.ContainersRootfsScreen
import com.droiddeb.app.ui.screens.DesktopCodingScreen
import com.droiddeb.app.ui.screens.DoctorCopyrightScreen
import com.droiddeb.app.ui.screens.MobileServerScreen
import com.droiddeb.app.ui.screens.OverviewScreen
import com.droiddeb.app.ui.screens.QuickShellScreen
import com.droiddeb.app.ui.screens.WebControlScreen
import com.droiddeb.app.ui.theme.DroidDebColors
import com.droiddeb.app.ui.theme.DroidDebShapes
import kotlinx.coroutines.launch

@Composable
fun DroidDebShell(
    state: DroidDebUiState,
    viewModel: DroidDebViewModel
) {
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(DroidDebColors.BgMain)
            .statusBarsPadding()
    ) {
        val isWideLayout = maxWidth >= 680.dp

        if (isWideLayout) {
            Row(modifier = Modifier.fillMaxSize()) {
                SidebarContent(
                    activeSection = state.activeSection,
                    onSelect = { viewModel.selectSection(it) },
                    modifier = Modifier
                        .width(236.dp)
                        .fillMaxHeight()
                )
                MainContentPane(
                    state = state,
                    viewModel = viewModel,
                    showMenuButton = false,
                    onMenuClick = {}
                )
            }
        } else {
            val drawerState = rememberDrawerState(DrawerValue.Closed)
            val scope = rememberCoroutineScope()

            ModalNavigationDrawer(
                drawerState = drawerState,
                drawerContent = {
                    ModalDrawerSheet(
                        drawerContainerColor = DroidDebColors.BgSidebar,
                        modifier = Modifier.width(264.dp)
                    ) {
                        SidebarContent(
                            activeSection = state.activeSection,
                            onSelect = { section ->
                                viewModel.selectSection(section)
                                scope.launch { drawerState.close() }
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            ) {
                MainContentPane(
                    state = state,
                    viewModel = viewModel,
                    showMenuButton = true,
                    onMenuClick = { scope.launch { drawerState.open() } }
                )
            }
        }
    }
}

@Composable
private fun SidebarContent(
    activeSection: NavSection,
    onSelect: (NavSection) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .background(DroidDebColors.BgSidebar)
            .border(1.dp, DroidDebColors.BorderSubtle)
            .padding(14.dp)
    ) {
        // Brand Header
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(DroidDebShapes.Control)
                    .background(DroidDebColors.DebianSoftFill)
                    .border(1.dp, DroidDebColors.DebianCrimson, DroidDebShapes.Control),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "DD",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.ExtraBold,
                    color = DroidDebColors.DebianCrimsonBright
                )
            }
            Spacer(Modifier.width(10.dp))
            Column {
                Text(
                    text = "DroidDeb",
                    style = MaterialTheme.typography.titleMedium,
                    color = DroidDebColors.TextPrimary
                )
                Text(
                    text = "Debian arm64 Console",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }

        Spacer(Modifier.height(16.dp))
        HorizontalDivider(color = DroidDebColors.BorderSubtle)
        Spacer(Modifier.height(12.dp))

        // Navigation Items
        Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
            NavSection.entries.forEach { section ->
                val selected = section == activeSection
                val bg = if (selected) DroidDebColors.DebianSoftFill else DroidDebColors.BgSidebar
                val border = if (selected) DroidDebColors.DebianCrimson else DroidDebColors.BgSidebar
                val iconTint = if (selected) DroidDebColors.DebianCrimsonBright else DroidDebColors.TextMuted
                val textColor = if (selected) DroidDebColors.TextPrimary else DroidDebColors.TextSecondary

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(DroidDebShapes.Control)
                        .background(bg)
                        .border(1.dp, border, DroidDebShapes.Control)
                        .clickable { onSelect(section) }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = iconForSection(section),
                        contentDescription = section.title,
                        tint = iconTint,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = section.title,
                        style = MaterialTheme.typography.titleSmall,
                        color = textColor
                    )
                }
            }
        }

        HorizontalDivider(color = DroidDebColors.BorderSubtle)
        Spacer(Modifier.height(10.dp))
        Text(
            text = "© ${CopyrightInfo.YEAR} ${CopyrightInfo.OWNER_NAME}",
            style = MaterialTheme.typography.bodySmall,
            color = DroidDebColors.TextMuted
        )
    }
}

@Composable
private fun MainContentPane(
    state: DroidDebUiState,
    viewModel: DroidDebViewModel,
    showMenuButton: Boolean,
    onMenuClick: () -> Unit
) {
    Column(modifier = Modifier.fillMaxSize()) {
        // Top Console Bar: Section Title, Mode & Live Status Badge
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(DroidDebColors.BgSidebar)
                .border(1.dp, DroidDebColors.BorderSubtle)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (showMenuButton) {
                    IconButton(onClick = onMenuClick) {
                        Icon(
                            imageVector = Icons.Outlined.Menu,
                            contentDescription = "Open navigation menu",
                            tint = DroidDebColors.TextPrimary
                        )
                    }
                }
                Column {
                    Text(
                        text = state.activeSection.title,
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = "Mode: ${state.settings.executionMode.label} → ${state.resolvedBackend.cliValue}",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }

            StatusBadge(
                label = if (state.sshdRunning) "SSH :${state.settings.effectiveSshPort(state.resolvedBackend)}" else "STANDBY",
                color = if (state.sshdRunning) DroidDebColors.StatusHealthy else DroidDebColors.DebianCrimsonBright,
                fillColor = if (state.sshdRunning) DroidDebColors.StatusHealthyFill else DroidDebColors.DebianSoftFill
            )
        }

        // Scrollable Screen Body
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp)
        ) {
            when (state.activeSection) {
                NavSection.OVERVIEW -> OverviewScreen(
                    state = state,
                    onRefresh = { viewModel.refreshAll(runDoctor = true) },
                    onStartServer = { viewModel.startMobileServer() },
                    onStopServer = { viewModel.stopMobileServer() },
                    onToggleWebControl = {
                        if (state.webControlRunning) viewModel.stopWebControl() else viewModel.startWebControl()
                    }
                )
                NavSection.CONTAINERS -> ContainersRootfsScreen(
                    state = state,
                    setupCommands = viewModel.getSetupCommands(),
                    onSelectMode = { viewModel.setExecutionMode(it) },
                    onSelectSuite = { viewModel.setDebianSuite(it) },
                    onApplyCompat = { viewModel.applyAndroidCompatLayer() }
                )
                NavSection.MOBILE_SERVER -> MobileServerScreen(
                    state = state,
                    onStartServer = { viewModel.startMobileServer() },
                    onStopServer = { viewModel.stopMobileServer() },
                    onUpdateSshPort = { viewModel.updateSshPort(it) },
                    onToggleWakeLock = { viewModel.toggleWakeLock(it) }
                )
                NavSection.DESKTOP_CODING -> DesktopCodingScreen(
                    state = state,
                    setupCommands = viewModel.getSetupCommands(),
                    onSelectDesktop = { viewModel.setDesktopEnvironment(it) },
                    onUpdateX11 = { d, p -> viewModel.updateX11Config(d, p) },
                    onStartDesktop = { viewModel.startDesktopGui() },
                    onStopDesktop = { viewModel.stopDesktopGui() },
                    onLaunchVsCode = { viewModel.launchVsCodeLocalAndroid() }
                )
                NavSection.QUICK_SHELL -> QuickShellScreen(
                    state = state,
                    onSelectTarget = { viewModel.selectShellTarget(it) },
                    onRunCommand = { viewModel.executeQuickShell(it) },
                    onClearHistory = { viewModel.clearShellHistory() }
                )
                NavSection.WEB_CONTROL -> WebControlScreen(
                    state = state,
                    onStartWeb = { viewModel.startWebControl() },
                    onStopWeb = { viewModel.stopWebControl() },
                    onUpdatePort = { viewModel.updateWebControlPort(it) },
                    onUpdateToken = { viewModel.updateWebControlToken(it) },
                    onRegenerateToken = { viewModel.regenerateWebToken() }
                )
                NavSection.DOCTOR_COPYRIGHT -> DoctorCopyrightScreen(
                    state = state,
                    onRunDoctor = { viewModel.refreshAll(runDoctor = true) },
                    onClearLogs = { viewModel.clearLogs() }
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

private fun iconForSection(section: NavSection): ImageVector = when (section) {
    NavSection.OVERVIEW -> Icons.Outlined.Dashboard
    NavSection.CONTAINERS -> Icons.Outlined.Layers
    NavSection.MOBILE_SERVER -> Icons.Outlined.Dns
    NavSection.DESKTOP_CODING -> Icons.Outlined.DesktopWindows
    NavSection.QUICK_SHELL -> Icons.Outlined.Terminal
    NavSection.WEB_CONTROL -> Icons.Outlined.Public
    NavSection.DOCTOR_COPYRIGHT -> Icons.Outlined.HealthAndSafety
}
