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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.DesktopWindows
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import com.droiddeb.app.ui.screens.ContainersRootfsScreen
import com.droiddeb.app.ui.screens.DesktopCodingScreen
import com.droiddeb.app.ui.screens.OverviewScreen
import com.droiddeb.app.ui.screens.QuickShellScreen
import com.droiddeb.app.ui.screens.SystemHubScreen
import com.droiddeb.app.ui.theme.DroidDebColors
import com.droiddeb.app.ui.theme.DroidDebShapes

private val EXECUTIVE_TABS = listOf(
    NavSection.OVERVIEW,
    NavSection.CONTAINERS,
    NavSection.DESKTOP_CODING,
    NavSection.QUICK_SHELL,
    NavSection.SYSTEM
)

@Composable
fun DroidDebShell(
    state: DroidDebUiState,
    viewModel: DroidDebViewModel,
    onPickLocalTarball: () -> Unit,
    onRequestBluetoothPermission: () -> Unit
) {
    val activeTab = when (state.activeSection) {
        NavSection.MOBILE_SERVER,
        NavSection.NETWORK_HARDWARE,
        NavSection.WEB_CONTROL,
        NavSection.DOCTOR_COPYRIGHT -> NavSection.SYSTEM
        else -> state.activeSection
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(DroidDebColors.BgMain)
            .statusBarsPadding()
    ) {
        val isWideLayout = maxWidth >= 680.dp

        if (isWideLayout) {
            Row(modifier = Modifier.fillMaxSize()) {
                ExecutiveSidebar(
                    activeTab = activeTab,
                    onSelect = { viewModel.selectSection(it) },
                    modifier = Modifier
                        .width(216.dp)
                        .fillMaxHeight()
                )
                ExecutiveBody(
                    activeTab = activeTab,
                    state = state,
                    viewModel = viewModel,
                    showBottomBar = false,
                    onPickLocalTarball = onPickLocalTarball,
                    onRequestBluetoothPermission = onRequestBluetoothPermission
                )
            }
        } else {
            ExecutiveBody(
                activeTab = activeTab,
                state = state,
                viewModel = viewModel,
                showBottomBar = true,
                onPickLocalTarball = onPickLocalTarball,
                onRequestBluetoothPermission = onRequestBluetoothPermission
            )
        }
    }
}

@Composable
private fun ExecutiveSidebar(
    activeTab: NavSection,
    onSelect: (NavSection) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .background(DroidDebColors.BgSidebar)
            .border(1.dp, DroidDebColors.BorderSubtle)
            .padding(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(DroidDebShapes.Control)
                    .background(DroidDebColors.DebianCrimson),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "D",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = DroidDebColors.TextPrimary
                )
            }
            Spacer(Modifier.width(10.dp))
            Column {
                Text(text = "DroidDeb", style = MaterialTheme.typography.titleMedium)
                Text(text = "Executive Console", style = MaterialTheme.typography.bodySmall, color = DroidDebColors.TextMuted)
            }
        }

        Spacer(Modifier.height(16.dp))
        HorizontalDivider(color = DroidDebColors.BorderSubtle)
        Spacer(Modifier.height(12.dp))

        Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.weight(1f)) {
            EXECUTIVE_TABS.forEach { tab ->
                val selected = tab == activeTab
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(DroidDebShapes.Control)
                        .background(if (selected) DroidDebColors.SurfaceElevated else DroidDebColors.BgSidebar)
                        .clickable { onSelect(tab) }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = iconForTab(tab),
                        contentDescription = tab.title,
                        tint = if (selected) DroidDebColors.DebianCrimsonBright else DroidDebColors.TextMuted,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = tab.title,
                        style = MaterialTheme.typography.titleSmall,
                        color = if (selected) DroidDebColors.TextPrimary else DroidDebColors.TextSecondary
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
private fun ExecutiveBody(
    activeTab: NavSection,
    state: DroidDebUiState,
    viewModel: DroidDebViewModel,
    showBottomBar: Boolean,
    onPickLocalTarball: () -> Unit,
    onRequestBluetoothPermission: () -> Unit
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 16.dp)
        ) {
            when (activeTab) {
                NavSection.OVERVIEW -> OverviewScreen(
                    state = state,
                    onRefresh = { viewModel.refreshAll(runDoctor = true) },
                    onNavigate = { viewModel.selectSection(it) },
                    onToggleSuperuser = { viewModel.toggleSuperuserMode(it) },
                    onToggleAutoStart = { viewModel.toggleAutoStartOnBoot(it) },
                    onStartServer = { viewModel.startMobileServer() },
                    onStopServer = { viewModel.stopMobileServer() },
                    onToggleWebControl = {
                        if (state.webControlRunning) viewModel.stopWebControl() else viewModel.startWebControl()
                    },
                    onToggleDesktop = {
                        if (state.desktopGuiRunning) viewModel.stopDesktopGui() else viewModel.startDesktopGui()
                    },
                    onOpenTailscale = { viewModel.openTailscaleApp() }
                )
                NavSection.CONTAINERS -> ContainersRootfsScreen(
                    state = state,
                    setupCommands = viewModel.getSetupCommands(),
                    onSelectMode = { viewModel.setExecutionMode(it) },
                    onSelectSuite = { viewModel.setDebianSuite(it) },
                    onDownloadInstallDebian = { viewModel.downloadAndInstallDebian(it) },
                    onImportLocalTarball = onPickLocalTarball,
                    onApplyCompat = { viewModel.applyAndroidCompatLayer() }
                )
                NavSection.DESKTOP_CODING -> DesktopCodingScreen(
                    state = state,
                    onSelectDesktop = { viewModel.setDesktopEnvironment(it) },
                    onSelectUseTermuxX11 = { viewModel.setDesktopUseTermuxX11(it) },
                    onStartDesktop = { viewModel.startDesktopGui() },
                    onStopDesktop = { viewModel.stopDesktopGui() },
                    onInstallDesktop = { viewModel.installDesktopEnvironment() },
                    onInstallCodingStack = { viewModel.installCodingStack() },
                    onInstallVsCode = { viewModel.installVsCode() },
                    onLaunchVsCode = { viewModel.launchVsCodeLocalAndroid() },
                    onOpenPhoneScreen = { viewModel.openPortablePhoneDesktop() },
                    onOpenTermuxX11 = { viewModel.openTermuxX11App() }
                )
                NavSection.QUICK_SHELL -> QuickShellScreen(
                    state = state,
                    onSelectTarget = { viewModel.selectShellTarget(it) },
                    onRunCommand = { viewModel.executeQuickShell(it) },
                    onClearHistory = { viewModel.clearShellHistory() }
                )
                else -> SystemHubScreen(
                    state = state,
                    viewModel = viewModel,
                    onRequestBluetoothPermission = onRequestBluetoothPermission
                )
            }
            Spacer(Modifier.height(16.dp))
        }

        if (showBottomBar) {
            HorizontalDivider(color = DroidDebColors.BorderSubtle)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(DroidDebColors.BgSidebar)
                    .navigationBarsPadding()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceAround
            ) {
                EXECUTIVE_TABS.forEach { tab ->
                    val selected = tab == activeTab
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(DroidDebShapes.Control)
                            .clickable { viewModel.selectSection(tab) }
                            .padding(vertical = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = iconForTab(tab),
                            contentDescription = tab.shortLabel,
                            tint = if (selected) DroidDebColors.DebianCrimsonBright else DroidDebColors.TextMuted,
                            modifier = Modifier.size(19.dp)
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = tab.shortLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (selected) DroidDebColors.TextPrimary else DroidDebColors.TextMuted,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

private fun iconForTab(tab: NavSection): ImageVector = when (tab) {
    NavSection.OVERVIEW -> Icons.Outlined.Dashboard
    NavSection.CONTAINERS -> Icons.Outlined.Layers
    NavSection.DESKTOP_CODING -> Icons.Outlined.DesktopWindows
    NavSection.QUICK_SHELL -> Icons.Outlined.Terminal
    else -> Icons.Outlined.Settings
}
