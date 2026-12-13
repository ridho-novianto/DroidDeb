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
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.DesktopWindows
import androidx.compose.material.icons.outlined.Stop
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
    onLaunchVsCode: () -> Unit
) {
    var displayDraft by remember(state.settings.x11Display) { mutableStateOf(state.settings.x11Display) }
    var pulseDraft by remember(state.settings.pulseServer) { mutableStateOf(state.settings.pulseServer) }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // Explicit distinction: Local Android X11 Display (NOT Laptop Browser)
        StatusBanner(
            message = "Direct Android Display: XFCE4/LXQt & VS Code ARM64 render directly on this Android screen via local X11 Unix socket (/tmp/.X11-unix, e.g. Termux:X11) + PULSE_SERVER + /dev/shm (tmpfs) — NOT inside a laptop browser.",
            health = if (state.x11SocketDetected) ServiceHealth.RUNNING else ServiceHealth.WARNING
        )

        // On-Demand Lightweight Desktop Environment Control
        CrimsonCard(
            title = "Local Android Desktop GUI (On-Demand)",
            subtitle = "Runs as non-root user '${state.settings.containerUser}' to keep headless mode RAM-free when off",
            trailing = {
                StatusBadge(
                    label = if (state.desktopGuiRunning) "DISPLAY ${state.settings.x11Display}" else if (state.x11SocketDetected) "X11 READY" else "X11 IDLE",
                    color = when {
                        state.desktopGuiRunning -> DroidDebColors.StatusHealthy
                        state.x11SocketDetected -> DroidDebColors.DebianCrimsonBright
                        else -> DroidDebColors.StatusWarning
                    }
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
            KeyValueRow(key = "X11 Socket Mount", value = "/tmp/.X11-unix (Local Android)")
            KeyValueRow(key = "Shared Memory", value = "/dev/shm (tmpfs 256M in Root mode)")
            KeyValueRow(key = "Session PID", value = state.desktopGuiPid?.toString() ?: "Stopped")

            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CrimsonPrimaryButton(
                    text = "Launch ${state.settings.desktopEnvironment.cliValue.uppercase()}",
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
                    modifier = Modifier.weight(0.75f)
                )
            }

            Spacer(Modifier.height(8.dp))
            CrimsonSecondaryButton(
                text = "Launch VS Code ARM64 (--no-sandbox) on Android X11",
                onClick = {
                    onUpdateX11(displayDraft, pulseDraft)
                    onLaunchVsCode()
                },
                enabled = !state.isBusy,
                icon = Icons.Outlined.Code,
                modifier = Modifier.fillMaxWidth()
            )
        }

        // Coding Stack & OpenCode CLI Card
        CrimsonCard(
            title = "CLI Coding Stack, OpenCode CLI & VS Code Setup",
            subtitle = "Install Git, GCC/Make, Python 3, Node.js, OpenCode CLI & container-safe VS Code wrapper"
        ) {
            Text(
                text = "Headless CLI coding uses minimal RAM. Install the desktop environment and VS Code ARM64 only when needed:",
                style = MaterialTheme.typography.bodyMedium
            )
            Spacer(Modifier.height(10.dp))
            CopyableCommandBox(
                label = "Install Headless Coding Stack + OpenCode CLI",
                command = setupCommands["codingStack"].orEmpty()
            )
            Spacer(Modifier.height(10.dp))
            CopyableCommandBox(
                label = "Install ${state.settings.desktopEnvironment.cliValue.uppercase()} + VS Code ARM64 Wrapper (code-droiddeb)",
                command = setupCommands["desktopStack"].orEmpty()
            )
            Spacer(Modifier.height(10.dp))
            CopyableCommandBox(
                label = "Run OpenCode CLI inside Container",
                command = setupCommands["opencode"].orEmpty()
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
