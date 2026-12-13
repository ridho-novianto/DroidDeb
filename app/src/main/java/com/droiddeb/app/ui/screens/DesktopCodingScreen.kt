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
import androidx.compose.material.icons.outlined.OpenInBrowser
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.droiddeb.app.core.DesktopEnvironment
import com.droiddeb.app.core.DroidDebUiState
import com.droiddeb.app.core.ServiceHealth
import com.droiddeb.app.ui.components.CopyableCommandBox
import com.droiddeb.app.ui.components.CrimsonCard
import com.droiddeb.app.ui.components.CrimsonPrimaryButton
import com.droiddeb.app.ui.components.CrimsonSecondaryButton
import com.droiddeb.app.ui.components.KeyValueRow
import com.droiddeb.app.ui.components.SelectableChip
import com.droiddeb.app.ui.components.StatusBadge
import com.droiddeb.app.ui.components.StatusBanner
import com.droiddeb.app.ui.theme.DroidDebColors
import com.droiddeb.app.ui.theme.DroidDebShapes

@Composable
fun DesktopCodingScreen(
    state: DroidDebUiState,
    setupCommands: Map<String, String>,
    onSelectDesktop: (DesktopEnvironment) -> Unit,
    onUpdateX11: (String, String) -> Unit,
    onStartDesktop: () -> Unit,
    onStopDesktop: () -> Unit,
    onInstallDesktop: () -> Unit,
    onInstallCodingStack: () -> Unit,
    onInstallVsCode: () -> Unit,
    onLaunchVsCode: () -> Unit,
    onOpenTermuxX11: () -> Unit,
    onOpenBuiltInWebDesktop: () -> Unit
) {
    var displayDraft by remember(state.settings.x11Display) { mutableStateOf(state.settings.x11Display) }
    var pulseDraft by remember(state.settings.pulseServer) { mutableStateOf(state.settings.pulseServer) }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        StatusBanner(
            message = if (state.x11SocketDetected) {
                "Termux:X11 Socket Active! XFCE4/LXQt & VS Code render directly onto your Android screen (${state.settings.x11Display})."
            } else {
                "Dual Display Ready: Uses Termux:X11 (:0) directly when open, OR automatically launches Built-in VNC (:5901) + Web Display (:6080) so Desktop GUI always works!"
            },
            health = if (state.desktopGuiRunning || state.x11SocketDetected) ServiceHealth.RUNNING else ServiceHealth.WARNING
        )

        // 1. Desktop Environment Controller (XFCE4 / LXQt)
        CrimsonCard(
            title = "Lightweight Desktop GUI (XFCE4 / LXQt)",
            subtitle = "Auto-installs on first launch • Runs as '${state.settings.containerUser}'",
            trailing = {
                StatusBadge(
                    label = if (state.desktopGuiRunning) "RUNNING" else if (state.x11SocketDetected) "X11 READY" else "VNC READY",
                    color = if (state.desktopGuiRunning) DroidDebColors.StatusHealthy else DroidDebColors.DebianCrimsonBright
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

            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = displayDraft,
                    onValueChange = { displayDraft = it },
                    label = { Text("DISPLAY") },
                    singleLine = true,
                    shape = DroidDebShapes.Control,
                    colors = fieldColors(),
                    modifier = Modifier.weight(0.4f)
                )
                OutlinedTextField(
                    value = pulseDraft,
                    onValueChange = { pulseDraft = it },
                    label = { Text("PULSE_SERVER") },
                    singleLine = true,
                    shape = DroidDebShapes.Control,
                    colors = fieldColors(),
                    modifier = Modifier.weight(0.6f)
                )
            }

            Spacer(Modifier.height(10.dp))
            KeyValueRow(
                key = "Display Output",
                value = if (state.x11SocketDetected) "Termux:X11 (${state.settings.x11Display})" else "Built-in VNC :5901 / Web :6080"
            )
            KeyValueRow(key = "Session PID", value = state.desktopGuiPid?.toString() ?: "Stopped")

            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CrimsonPrimaryButton(
                    text = if (state.isBusy) "Working..." else "Launch ${state.settings.desktopEnvironment.cliValue.uppercase()}",
                    onClick = {
                        onUpdateX11(displayDraft, pulseDraft)
                        onStartDesktop()
                    },
                    enabled = !state.isBusy,
                    icon = Icons.Outlined.DesktopWindows,
                    modifier = Modifier.weight(1f)
                )
                CrimsonSecondaryButton(
                    text = "Stop GUI",
                    onClick = onStopDesktop,
                    enabled = state.desktopGuiRunning && !state.isBusy,
                    icon = Icons.Outlined.Stop,
                    modifier = Modifier.weight(0.7f)
                )
            }

            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CrimsonSecondaryButton(
                    text = "Open Termux:X11",
                    onClick = onOpenTermuxX11,
                    icon = Icons.Outlined.DesktopWindows,
                    modifier = Modifier.weight(1f)
                )
                CrimsonSecondaryButton(
                    text = "Open Display (:6080)",
                    onClick = onOpenBuiltInWebDesktop,
                    icon = Icons.Outlined.OpenInBrowser,
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(Modifier.height(8.dp))
            CrimsonSecondaryButton(
                text = "1-Click Install / Repair ${state.settings.desktopEnvironment.cliValue.uppercase()} + X11/VNC",
                onClick = onInstallDesktop,
                enabled = !state.isBusy,
                icon = Icons.Outlined.CloudDownload,
                modifier = Modifier.fillMaxWidth()
            )
        }

        // 2. 1-Click Coding Stack, OpenCode CLI & VS Code Installer Card
        CrimsonCard(
            title = "1-Click Coding Stack, OpenCode CLI & VS Code",
            subtitle = "Install Git, GCC/Make, Python 3, Node.js/npm, OpenCode CLI & VS Code directly"
        ) {
            CrimsonPrimaryButton(
                text = if (state.isBusy) "Installing (watch Logs)..." else "1-Click Install Coding Stack + OpenCode CLI",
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
                    onClick = {
                        onUpdateX11(displayDraft, pulseDraft)
                        onLaunchVsCode()
                    },
                    enabled = !state.isBusy,
                    icon = Icons.Outlined.Code,
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(Modifier.height(12.dp))
            Text(
                text = "Tip: Installations use apt & npm inside Debian (first run takes 1–4 minutes; progress streams live in Doctor & Logs).",
                style = MaterialTheme.typography.bodySmall
            )
            Spacer(Modifier.height(8.dp))
            CopyableCommandBox(
                label = "Run OpenCode CLI in Quick Shell / SSH",
                command = "opencode --version"
            )
        }
    }
}

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = DroidDebColors.DebianCrimsonBright,
    unfocusedBorderColor = DroidDebColors.BorderSubtle,
    focusedContainerColor = DroidDebColors.SurfaceElevated,
    unfocusedContainerColor = DroidDebColors.SurfaceElevated,
    focusedTextColor = DroidDebColors.TextPrimary,
    unfocusedTextColor = DroidDebColors.TextPrimary
)
