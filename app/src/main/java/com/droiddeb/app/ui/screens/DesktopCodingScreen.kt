/*
 * Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
 * Proprietary & Source-Available License — see LICENSE and COPYRIGHT_NOTICE.md.
 */

package com.droiddeb.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.DesktopWindows
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droiddeb.app.core.DesktopEnvironment
import com.droiddeb.app.core.DroidDebUiState
import com.droiddeb.app.ui.components.CrimsonCard
import com.droiddeb.app.ui.components.CrimsonPrimaryButton
import com.droiddeb.app.ui.components.CrimsonSecondaryButton
import com.droiddeb.app.ui.components.KeyValueRow
import com.droiddeb.app.ui.components.SelectableChip
import com.droiddeb.app.ui.components.StatusBadge
import com.droiddeb.app.ui.theme.DroidDebColors

@Composable
fun DesktopCodingScreen(
    state: DroidDebUiState,
    onSelectDesktop: (DesktopEnvironment) -> Unit,
    onSelectUseTermuxX11: (Boolean) -> Unit,
    onStartDesktop: () -> Unit,
    onStopDesktop: () -> Unit,
    onInstallDesktop: () -> Unit,
    onInstallCodingStack: () -> Unit,
    onInstallVsCode: () -> Unit,
    onLaunchVsCode: () -> Unit,
    onOpenPhoneScreen: () -> Unit,
    onOpenTermuxX11: () -> Unit
) {
    val deLabel = state.settings.desktopEnvironment.cliValue.uppercase()
    val useX11 = state.settings.desktopUseTermuxX11

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Column {
            Text(
                text = "Portable Desktop",
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.5).sp,
                color = DroidDebColors.TextPrimary
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = "Fullscreen Linux desktop directly on your phone screen · Wireless keyboard & mouse ready",
                style = MaterialTheme.typography.bodySmall,
                color = DroidDebColors.TextMuted
            )
        }

        // 1. Desktop Session Card
        CrimsonCard(
            title = "Desktop Environment",
            subtitle = "Non-Root (PRoot) & Root ready · Active: ${state.resolvedBackend.displayName}",
            trailing = {
                StatusBadge(
                    label = if (state.desktopGuiRunning) "RUNNING" else "STOPPED",
                    color = if (state.desktopGuiRunning) DroidDebColors.StatusHealthy else DroidDebColors.TextMuted
                )
            }
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                DesktopEnvironment.entries.forEach { de ->
                    SelectableChip(
                        label = de.label,
                        selected = state.settings.desktopEnvironment == de,
                        onClick = { onSelectDesktop(de) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            Spacer(Modifier.height(10.dp))
            Text(text = "Display Engine", style = MaterialTheme.typography.bodySmall, color = DroidDebColors.TextMuted)
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SelectableChip(
                    label = "Built-in Phone Screen",
                    selected = !useX11,
                    onClick = { onSelectUseTermuxX11(false) },
                    modifier = Modifier.weight(1f)
                )
                SelectableChip(
                    label = "Termux:X11 (${if (state.x11SocketDetected) "Live" else "Off"})",
                    selected = useX11,
                    onClick = { onSelectUseTermuxX11(true) },
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(Modifier.height(12.dp))
            KeyValueRow(
                key = "Session",
                value = if (state.desktopGuiRunning) "Active · PID ${state.desktopGuiPid ?: "-"}" else "Idle"
            )
            KeyValueRow(
                key = "Input",
                value = "Laptop Touchscreen (Tap, 2x Tap, Long-Press R-Click, Pinch Zoom) + Wireless KB/Mouse"
            )
            if (!state.desktopProgressText.isNullOrBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = state.desktopProgressText,
                    style = MaterialTheme.typography.bodySmall,
                    color = DroidDebColors.StatusWarning
                )
            }
            if (!state.lastDesktopError.isNullOrBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = state.lastDesktopError,
                    style = MaterialTheme.typography.bodySmall,
                    color = DroidDebColors.StatusError
                )
            }

            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CrimsonPrimaryButton(
                    text = if (state.isBusy) "Starting..." else "Launch $deLabel",
                    onClick = onStartDesktop,
                    enabled = !state.isBusy,
                    icon = Icons.Outlined.DesktopWindows,
                    modifier = Modifier.weight(1f)
                )
                CrimsonSecondaryButton(
                    text = "Stop",
                    onClick = onStopDesktop,
                    enabled = state.desktopGuiRunning && !state.isBusy,
                    icon = Icons.Outlined.Stop
                )
            }

            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CrimsonSecondaryButton(
                    text = if (useX11) "Open Termux:X11" else "Open Phone Screen",
                    onClick = if (useX11) onOpenTermuxX11 else onOpenPhoneScreen,
                    modifier = Modifier.weight(1f)
                )
                CrimsonSecondaryButton(
                    text = "Install / Repair $deLabel",
                    onClick = onInstallDesktop,
                    enabled = !state.isBusy,
                    icon = Icons.Outlined.CloudDownload,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // 2. Developer Tools & VS Code Card
        CrimsonCard(
            title = "Coding Stack & VS Code",
            subtitle = "Git, GCC/Make, Python 3, Node.js, OpenCode CLI & VS Code"
        ) {
            CrimsonPrimaryButton(
                text = if (state.isBusy) "Installing (check System → Doctor)..." else "Install Coding Stack + OpenCode CLI",
                onClick = onInstallCodingStack,
                enabled = !state.isBusy,
                icon = Icons.Outlined.Terminal,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CrimsonSecondaryButton(
                    text = "Install VS Code",
                    onClick = onInstallVsCode,
                    enabled = !state.isBusy,
                    icon = Icons.Outlined.CloudDownload,
                    modifier = Modifier.weight(1f)
                )
                CrimsonSecondaryButton(
                    text = "Launch VS Code",
                    onClick = onLaunchVsCode,
                    enabled = !state.isBusy,
                    icon = Icons.Outlined.Code,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}
