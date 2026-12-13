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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.droiddeb.app.core.DroidDebUiState
import com.droiddeb.app.core.ResolvedBackend
import com.droiddeb.app.ui.components.CopyableCommandBox
import com.droiddeb.app.ui.components.CrimsonCard
import com.droiddeb.app.ui.components.CrimsonPrimaryButton
import com.droiddeb.app.ui.components.CrimsonSecondaryButton
import com.droiddeb.app.ui.components.KeyValueRow
import com.droiddeb.app.ui.components.StatusBadge
import com.droiddeb.app.ui.theme.DroidDebColors
import com.droiddeb.app.ui.theme.DroidDebShapes

@Composable
fun MobileServerScreen(
    state: DroidDebUiState,
    onStartServer: () -> Unit,
    onStopServer: () -> Unit,
    onUpdateSshPort: (String) -> Unit,
    onToggleWakeLock: (Boolean) -> Unit,
    onUpdateSshPassword: (String) -> Unit,
    onToggleRootLogin: (Boolean) -> Unit,
    onToggleAutoStart: (Boolean) -> Unit,
    onRepairSsh: () -> Unit
) {
    val activePort = state.settings.effectiveSshPort(state.resolvedBackend)
    var portDraft by remember(activePort) { mutableStateOf(activePort.toString()) }
    var passwordDraft by remember(state.settings.sshPassword) { mutableStateOf(state.settings.sshPassword) }
    var showSshPassword by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // ForegroundService & sshd Controller
        CrimsonCard(
            title = "DroidDeb ForegroundService & SSH Daemon",
            subtitle = "Persistent Android notification, PID file tracking & automatic double-start prevention",
            trailing = {
                StatusBadge(
                    label = if (state.foregroundServiceRunning) "ACTIVE" else "STOPPED",
                    color = if (state.foregroundServiceRunning) DroidDebColors.StatusHealthy else DroidDebColors.StatusError
                )
            }
        ) {
            KeyValueRow(key = "Active Backend", value = state.resolvedBackend.displayName)
            KeyValueRow(
                key = "Tracked sshd PID",
                value = state.sshdPid?.toString() ?: "Not running"
            )
            KeyValueRow(
                key = "Double-Start Guard",
                value = if (state.foregroundServiceRunning) "Armed (PID lock active)" else "Ready"
            )

            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                CrimsonPrimaryButton(
                    text = "Start Mobile Server",
                    onClick = onStartServer,
                    enabled = !state.foregroundServiceRunning,
                    icon = Icons.Outlined.PlayArrow,
                    modifier = Modifier.weight(1f)
                )
                CrimsonSecondaryButton(
                    text = "Stop Server",
                    onClick = onStopServer,
                    enabled = state.foregroundServiceRunning,
                    icon = Icons.Outlined.Stop,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // SSH Port Configuration (Non-Root 2222 / Root 22 or custom)
        CrimsonCard(
            title = "SSH Listener Configuration",
            subtitle = if (state.resolvedBackend == ResolvedBackend.ROOT) {
                "Root mode defaults to port 22 (privileged ports 1–65535 allowed)"
            } else {
                "Non-Root mode defaults to port 2222 (unprivileged ports 1024–65535)"
            }
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = portDraft,
                    onValueChange = { portDraft = it.filter { ch -> ch.isDigit() }.take(5) },
                    label = { Text("SSH Port") },
                    singleLine = true,
                    shape = DroidDebShapes.Control,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = DroidDebColors.DebianCrimsonBright,
                        unfocusedBorderColor = DroidDebColors.BorderSubtle,
                        focusedContainerColor = DroidDebColors.SurfaceElevated,
                        unfocusedContainerColor = DroidDebColors.SurfaceElevated,
                        focusedTextColor = DroidDebColors.TextPrimary,
                        unfocusedTextColor = DroidDebColors.TextPrimary
                    ),
                    modifier = Modifier.weight(1f)
                )
                CrimsonSecondaryButton(
                    text = "Save Port",
                    onClick = { onUpdateSshPort(portDraft) }
                )
            }

            Spacer(Modifier.height(12.dp))
            CopyableCommandBox(
                label = "Connect from Laptop Terminal",
                command = "ssh -p $activePort ${state.settings.containerUser}@${state.network.localIp}"
            )
        }

        // SSH Credentials, Root Login & Boot Policy
        CrimsonCard(
            title = "SSH Login, Root Access & Boot Policy",
            subtitle = "Password is applied to root and '${state.settings.containerUser}' before sshd starts"
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = passwordDraft,
                    onValueChange = { passwordDraft = it.replace("\n", "") },
                    label = { Text("SSH Password (root & ${state.settings.containerUser})") },
                    singleLine = true,
                    visualTransformation = if (showSshPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showSshPassword = !showSshPassword }) {
                            Icon(
                                imageVector = if (showSshPassword) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                contentDescription = "Show/Hide SSH password",
                                tint = DroidDebColors.DebianCrimsonBright
                            )
                        }
                    },
                    shape = DroidDebShapes.Control,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = DroidDebColors.DebianCrimsonBright,
                        unfocusedBorderColor = DroidDebColors.BorderSubtle,
                        focusedContainerColor = DroidDebColors.SurfaceElevated,
                        unfocusedContainerColor = DroidDebColors.SurfaceElevated,
                        focusedTextColor = DroidDebColors.TextPrimary,
                        unfocusedTextColor = DroidDebColors.TextPrimary
                    ),
                    modifier = Modifier.weight(1f)
                )
                CrimsonSecondaryButton(
                    text = "Save Password",
                    onClick = { onUpdateSshPassword(passwordDraft) }
                )
            }

            Spacer(Modifier.height(6.dp))
            Text(
                text = "Default password: droiddeb (user root & ${state.settings.containerUser}). " +
                    "Saving it restarts the Mobile Server automatically to apply the new password. " +
                    "You can also run 'passwd' inside the container.",
                style = MaterialTheme.typography.bodySmall
            )

            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(text = "Allow root SSH login (PermitRootLogin yes)", style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = "Enabled by default so 'ssh root@...' works immediately after boot",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Switch(
                    checked = state.settings.rootSshLogin,
                    onCheckedChange = onToggleRootLogin,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = DroidDebColors.TextPrimary,
                        checkedTrackColor = DroidDebColors.DebianCrimson,
                        uncheckedThumbColor = DroidDebColors.TextMuted,
                        uncheckedTrackColor = DroidDebColors.SurfaceElevated
                    )
                )
            }

            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(text = "Auto-start Mobile Server on boot", style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = "Starts sshd + this ForegroundService right after Android finishes booting",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Switch(
                    checked = state.settings.autoStartOnBoot,
                    onCheckedChange = onToggleAutoStart,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = DroidDebColors.TextPrimary,
                        checkedTrackColor = DroidDebColors.DebianCrimson,
                        uncheckedThumbColor = DroidDebColors.TextMuted,
                        uncheckedTrackColor = DroidDebColors.SurfaceElevated
                    )
                )
            }

            Spacer(Modifier.height(12.dp))
            CopyableCommandBox(
                label = "Root Login from Laptop",
                command = "ssh -p $activePort root@${state.network.localIp}"
            )

            Spacer(Modifier.height(8.dp))
            CrimsonSecondaryButton(
                text = "Repair SSH + rootfs permissions",
                onClick = onRepairSsh,
                enabled = !state.isBusy,
                modifier = Modifier.fillMaxWidth()
            )
        }

        // WakeLock & Battery Policy
        CrimsonCard(
            title = "WakeLock & Power Management",
            subtitle = "Keep CPU awake during active SSH / API sessions while avoiding indefinite battery drain"
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Acquire PARTIAL_WAKE_LOCK",
                        style = MaterialTheme.typography.titleSmall
                    )
                    Text(
                        text = if (state.wakeLockHeld) {
                            "Currently HELD (4-hour safety ceiling active)"
                        } else {
                            "Released when idle; disable for maximum battery life"
                        },
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Switch(
                    checked = state.settings.wakeLockEnabled,
                    onCheckedChange = onToggleWakeLock,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = DroidDebColors.TextPrimary,
                        checkedTrackColor = DroidDebColors.DebianCrimson,
                        uncheckedThumbColor = DroidDebColors.TextMuted,
                        uncheckedTrackColor = DroidDebColors.SurfaceElevated
                    )
                )
            }
        }
    }
}
