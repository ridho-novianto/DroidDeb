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
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.HealthAndSafety
import androidx.compose.material.icons.outlined.Hub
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
import androidx.compose.ui.text.style.TextOverflow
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
import com.droiddeb.app.ui.screens.NetworkHardwareScreen
import com.droiddeb.app.ui.screens.OverviewScreen
import com.droiddeb.app.ui.screens.QuickShellScreen
import com.droiddeb.app.ui.screens.WebControlScreen
import com.droiddeb.app.ui.theme.DroidDebColors
import com.droiddeb.app.ui.theme.DroidDebShapes
import kotlinx.coroutines.launch

@Composable
fun DroidDebShell(
    state: DroidDebUiState,
    viewModel: DroidDebViewModel,
    onPickLocalTarball: () -> Unit,
    onRequestBluetoothPermission: () -> Unit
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
                    showBottomBar = false,
                    onMenuClick = {},
                    onPickLocalTarball = onPickLocalTarball,
                    onRequestBluetoothPermission = onRequestBluetoothPermission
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
                        modifier = Modifier.width(268.dp)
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
                    showBottomBar = true,
                    onMenuClick = { scope.launch { drawerState.open() } },
                    onPickLocalTarball = onPickLocalTarball,
                    onRequestBluetoothPermission = onRequestBluetoothPermission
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
                Text(text = "DroidDeb", style = MaterialTheme.typography.titleMedium)
                Text(text = "Debian Console v1.1", style = MaterialTheme.typography.bodySmall)
            }
        }

        Spacer(Modifier.height(14.dp))
        HorizontalDivider(color = DroidDebColors.BorderSubtle)
        Spacer(Modifier.height(10.dp))

        Column(
            verticalArrangement = Arrangement.spacedBy(5.dp),
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
        ) {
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
                        color = textColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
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
    showBottomBar: Boolean,
    onMenuClick: () -> Unit,
    onPickLocalTarball: () -> Unit,
    onRequestBluetoothPermission: () -> Unit
) {
    Column(modifier = Modifier.fillMaxSize()) {
        // Sleek Top Console Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(DroidDebColors.BgSidebar)
                .border(1.dp, DroidDebColors.BorderSubtle)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                if (showMenuButton) {
                    IconButton(onClick = onMenuClick) {
                        Icon(
                            imageVector = Icons.Outlined.Menu,
                            contentDescription = "Menu",
                            tint = DroidDebColors.TextPrimary
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = state.activeSection.title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${state.resolvedBackend.cliValue.uppercase()} • Debian ${if (state.settings.debianSuite == "trixie") "13" else "12"}",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }

            Spacer(Modifier.width(8.dp))
            StatusBadge(
                label = if (state.sshdRunning) "SSH :${state.settings.effectiveSshPort(state.resolvedBackend)}" else "STANDBY",
                color = if (state.sshdRunning) DroidDebColors.StatusHealthy else DroidDebColors.DebianCrimsonBright,
                fillColor = if (state.sshdRunning) DroidDebColors.StatusHealthyFill else DroidDebColors.DebianSoftFill
            )
        }

        // Scrollable Screen Content
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 14.dp)
        ) {
            when (state.activeSection) {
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
                NavSection.MOBILE_SERVER -> MobileServerScreen(
                    state = state,
                    onStartServer = { viewModel.startMobileServer() },
                    onStopServer = { viewModel.stopMobileServer() },
                    onUpdateSshPort = { viewModel.updateSshPort(it) },
                    onToggleWakeLock = { viewModel.toggleWakeLock(it) },
                    onUpdateSshPassword = { viewModel.updateSshPassword(it) },
                    onToggleRootLogin = { viewModel.toggleRootSshLogin(it) },
                    onToggleAutoStart = { viewModel.toggleAutoStartOnBoot(it) },
                    onRepairSsh = { viewModel.repairSshServer() }
                )
                NavSection.NETWORK_HARDWARE -> NetworkHardwareScreen(
                    state = state,
                    setupCommands = viewModel.getSetupCommands(),
                    onRefresh = { viewModel.refreshAll(runDoctor = true) },
                    onOpenTailscale = { viewModel.openTailscaleApp() },
                    onRequestUsbPermission = { viewModel.requestUsbPermission(it) },
                    onRequestBluetoothPermission = onRequestBluetoothPermission,
                    onOpenAndroidSettings = { viewModel.openAndroidSettings(it) }
                )
                NavSection.DESKTOP_CODING -> DesktopCodingScreen(
                    state = state,
                    setupCommands = viewModel.getSetupCommands(),
                    onSelectDesktop = { viewModel.setDesktopEnvironment(it) },
                    onUpdateX11 = { d, p -> viewModel.updateX11Config(d, p) },
                    onStartDesktop = { viewModel.startDesktopGui() },
                    onStopDesktop = { viewModel.stopDesktopGui() },
                    onInstallDesktop = { viewModel.installDesktopEnvironment() },
                    onInstallCodingStack = { viewModel.installCodingStack() },
                    onInstallVsCode = { viewModel.installVsCode() },
                    onLaunchVsCode = { viewModel.launchVsCodeLocalAndroid() },
                    onOpenTermuxX11 = { viewModel.openTermuxX11App() },
                    onOpenBuiltInWebDesktop = { viewModel.openPortablePhoneDesktop() }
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
                    onResetDefaultPassword = { viewModel.resetWebPasswordToDefault() }
                )
                NavSection.DOCTOR_COPYRIGHT -> DoctorCopyrightScreen(
                    state = state,
                    onRunDoctor = { viewModel.refreshAll(runDoctor = true) },
                    onClearLogs = { viewModel.clearLogs() }
                )
            }
            Spacer(Modifier.height(16.dp))
        }

        // Compact Bottom Navigation Bar on Phones
        if (showBottomBar) {
            val primaryTabs = listOf(
                NavSection.OVERVIEW,
                NavSection.CONTAINERS,
                NavSection.MOBILE_SERVER,
                NavSection.NETWORK_HARDWARE,
                NavSection.QUICK_SHELL
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(DroidDebColors.BgSidebar)
                    .border(1.dp, DroidDebColors.BorderSubtle)
                    .navigationBarsPadding()
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceAround
            ) {
                primaryTabs.forEach { tab ->
                    val selected = tab == state.activeSection
                    val tint = if (selected) DroidDebColors.DebianCrimsonBright else DroidDebColors.TextMuted
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(DroidDebShapes.Control)
                            .background(if (selected) DroidDebColors.DebianSoftFill else DroidDebColors.BgSidebar)
                            .clickable { viewModel.selectSection(tab) }
                            .padding(vertical = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = iconForSection(tab),
                            contentDescription = tab.shortLabel,
                            tint = tint,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.height(2.dp))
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

private fun iconForSection(section: NavSection): ImageVector = when (section) {
    NavSection.OVERVIEW -> Icons.Outlined.Dashboard
    NavSection.CONTAINERS -> Icons.Outlined.Layers
    NavSection.MOBILE_SERVER -> Icons.Outlined.Dns
    NavSection.NETWORK_HARDWARE -> Icons.Outlined.Hub
    NavSection.DESKTOP_CODING -> Icons.Outlined.DesktopWindows
    NavSection.QUICK_SHELL -> Icons.Outlined.Terminal
    NavSection.WEB_CONTROL -> Icons.Outlined.Public
    NavSection.DOCTOR_COPYRIGHT -> Icons.Outlined.HealthAndSafety
}
