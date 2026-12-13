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
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.droiddeb.app.core.DroidDebUiState
import com.droiddeb.app.core.ServiceHealth
import com.droiddeb.app.ui.components.CopyableCommandBox
import com.droiddeb.app.ui.components.CrimsonCard
import com.droiddeb.app.ui.components.CrimsonPrimaryButton
import com.droiddeb.app.ui.components.CrimsonSecondaryButton
import com.droiddeb.app.ui.components.KeyValueRow
import com.droiddeb.app.ui.components.StatusBadge
import com.droiddeb.app.ui.components.StatusBanner
import com.droiddeb.app.ui.theme.DroidDebColors
import com.droiddeb.app.ui.theme.DroidDebShapes

@Composable
fun WebControlScreen(
    state: DroidDebUiState,
    onStartWeb: () -> Unit,
    onStopWeb: () -> Unit,
    onUpdatePort: (String) -> Unit,
    onUpdateToken: (String) -> Unit,
    onResetDefaultPassword: () -> Unit
) {
    val clipboard = LocalClipboardManager.current
    var portDraft by remember(state.settings.webControlPort) { mutableStateOf(state.settings.webControlPort.toString()) }
    var passwordDraft by remember(state.settings.webControlToken) { mutableStateOf(state.settings.webControlToken) }
    var showPassword by remember { mutableStateOf(false) }
    val hostIp = state.hardware.tailscaleIp ?: state.network.localIp
    val laptopUrl = "http://$hostIp:${state.settings.webControlPort}"

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        StatusBanner(
            message = "Laptop Web Dashboard: Login with your normal password (default: droiddeb). Use on trusted Wi-Fi LAN, Tailscale mesh VPN, or USB tethering.",
            health = ServiceHealth.RUNNING
        )

        // Embedded Server Lifecycle
        CrimsonCard(
            title = "Laptop Web Dashboard Server",
            subtitle = "Full browser console to monitor telemetry, manage services, install Debian & view logs",
            trailing = {
                StatusBadge(
                    label = if (state.webControlRunning) "LISTENING :${state.settings.webControlPort}" else "STOPPED",
                    color = if (state.webControlRunning) DroidDebColors.StatusHealthy else DroidDebColors.StatusError
                )
            }
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                CrimsonPrimaryButton(
                    text = "Start Web Dashboard",
                    onClick = onStartWeb,
                    enabled = !state.webControlRunning,
                    icon = Icons.Outlined.PlayArrow,
                    modifier = Modifier.weight(1f)
                )
                CrimsonSecondaryButton(
                    text = "Stop Server",
                    onClick = onStopWeb,
                    enabled = state.webControlRunning,
                    icon = Icons.Outlined.Stop,
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(Modifier.height(12.dp))
            CopyableCommandBox(
                label = "Open in Laptop Browser",
                command = laptopUrl
            )
        }

        // Normal Password & Port Config
        CrimsonCard(
            title = "Dashboard Login Password & Port",
            subtitle = "Default password: droiddeb (minimum 4 characters, protected by brute-force rate limit)"
        ) {
            OutlinedTextField(
                value = passwordDraft,
                onValueChange = { passwordDraft = it.replace("\n", "") },
                label = { Text("Dashboard Password (min 4 chars)") },
                singleLine = true,
                visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showPassword = !showPassword }) {
                        Icon(
                            imageVector = if (showPassword) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                            contentDescription = "Show/Hide password",
                            tint = DroidDebColors.DebianCrimsonBright
                        )
                    }
                },
                shape = DroidDebShapes.Control,
                colors = webFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CrimsonPrimaryButton(
                    text = "Save Password",
                    onClick = { onUpdateToken(passwordDraft) },
                    enabled = passwordDraft.trim().length >= 4,
                    icon = Icons.Outlined.Key,
                    modifier = Modifier.weight(1f)
                )
                CrimsonSecondaryButton(
                    text = "Copy",
                    onClick = { clipboard.setText(AnnotatedString(state.settings.webControlToken)) },
                    icon = Icons.Outlined.ContentCopy
                )
                CrimsonSecondaryButton(
                    text = "Default",
                    onClick = onResetDefaultPassword,
                    icon = Icons.Outlined.Refresh
                )
            }

            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = portDraft,
                    onValueChange = { portDraft = it.filter { c -> c.isDigit() }.take(5) },
                    label = { Text("HTTP Port (default 8800)") },
                    singleLine = true,
                    shape = DroidDebShapes.Control,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    colors = webFieldColors(),
                    modifier = Modifier.weight(1f)
                )
                CrimsonSecondaryButton(
                    text = "Apply Port",
                    onClick = { onUpdatePort(portDraft) }
                )
            }
        }

        CrimsonCard(
            title = "Authenticated Control Endpoints",
            subtitle = "All /api/* routes require Authorization: Bearer <password>"
        ) {
            KeyValueRow(key = "GET /api/status", value = "Full telemetry, services & rootfs JSON")
            KeyValueRow(key = "GET /api/logs", value = "Live container & server log stream")
            KeyValueRow(key = "GET /api/doctor", value = "Environment & integrity diagnostics")
            KeyValueRow(key = "POST /api/action", value = "Controlled server/desktop/install actions")
        }
    }
}

@Composable
private fun webFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = DroidDebColors.DebianCrimsonBright,
    unfocusedBorderColor = DroidDebColors.BorderSubtle,
    focusedContainerColor = DroidDebColors.SurfaceElevated,
    unfocusedContainerColor = DroidDebColors.SurfaceElevated,
    focusedTextColor = DroidDebColors.TextPrimary,
    unfocusedTextColor = DroidDebColors.TextPrimary
)
