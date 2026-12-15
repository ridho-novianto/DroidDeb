/*
 * Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
 * Proprietary & Source-Available License — see LICENSE and COPYRIGHT_NOTICE.md.
 */

package com.droiddeb.app.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droiddeb.app.core.DroidDebUiState
import com.droiddeb.app.ui.DroidDebViewModel
import com.droiddeb.app.ui.components.SelectableChip
import com.droiddeb.app.ui.theme.DroidDebColors

private enum class SystemTab(val label: String) {
    LOCAL_AI("Local AI"),
    SERVER("Server"),
    NETWORK("Network"),
    WEB("Web"),
    DOCTOR("Doctor")
}

@Composable
fun SystemHubScreen(
    state: DroidDebUiState,
    viewModel: DroidDebViewModel,
    onRequestBluetoothPermission: () -> Unit
) {
    var activeTab by rememberSaveable { mutableStateOf(SystemTab.SERVER) }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Column {
            Text(
                text = "System",
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.5).sp,
                color = DroidDebColors.TextPrimary
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = "Local AI, SSH server, Tailscale, USB OTG, Bluetooth, PC Web Console & diagnostics",
                style = MaterialTheme.typography.bodySmall,
                color = DroidDebColors.TextMuted
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            SystemTab.entries.forEach { tab ->
                SelectableChip(
                    label = tab.label,
                    selected = activeTab == tab,
                    onClick = { activeTab = tab }
                )
            }
        }

        when (activeTab) {
            SystemTab.LOCAL_AI -> LocalAiScreen(
                state = state,
                onStartModel = { viewModel.startLocalAi(it) },
                onStopAi = { viewModel.stopLocalAi() },
                onSendPrompt = { viewModel.sendLocalAiPrompt(it) },
                onClearChat = { viewModel.clearAiChat() },
                onCleanStorage = { viewModel.cleanContainerStorage() }
            )
            SystemTab.SERVER -> MobileServerScreen(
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
            SystemTab.NETWORK -> NetworkHardwareScreen(
                state = state,
                setupCommands = viewModel.getSetupCommands(),
                onRefresh = { viewModel.refreshAll(runDoctor = true) },
                onOpenTailscale = { viewModel.openTailscaleApp() },
                onRequestUsbPermission = { viewModel.requestUsbPermission(it) },
                onRequestBluetoothPermission = onRequestBluetoothPermission,
                onOpenAndroidSettings = { viewModel.openAndroidSettings(it) }
            )
            SystemTab.WEB -> WebControlScreen(
                state = state,
                onStartWeb = { viewModel.startWebControl() },
                onStopWeb = { viewModel.stopWebControl() },
                onUpdatePort = { viewModel.updateWebControlPort(it) },
                onUpdateToken = { viewModel.updateWebControlToken(it) },
                onResetDefaultPassword = { viewModel.resetWebPasswordToDefault() }
            )
            SystemTab.DOCTOR -> DoctorCopyrightScreen(
                state = state,
                onRunDoctor = { viewModel.refreshAll(runDoctor = true) },
                onClearLogs = { viewModel.clearLogs() }
            )
        }
    }
}
