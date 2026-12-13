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
    onRegenerateToken: () -> Unit
) {
    val clipboard = LocalClipboardManager.current
    var portDraft by remember(state.settings.webControlPort) { mutableStateOf(state.settings.webControlPort.toString()) }
    var tokenDraft by remember(state.settings.webControlToken) { mutableStateOf(state.settings.webControlToken) }
    val laptopUrl = "http://${state.network.localIp}:${state.settings.webControlPort}"

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // Security Warning Banner
        StatusBanner(
            message = "LAN Security Notice: Embedded Web Control uses HTTP + Token/PIN authentication for local Wi-Fi or USB/hotspot tethering. Do NOT expose port ${state.settings.webControlPort} to untrusted public Wi-Fi without an SSH tunnel.",
            health = ServiceHealth.WARNING
        )

        // Embedded Server Lifecycle
        CrimsonCard(
            title = "Laptop Web Control Server",
            subtitle = "Open from a laptop browser to inspect telemetry, stream logs & trigger controlled actions",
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
                    text = "Start Web Control",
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
            Spacer(Modifier.height(8.dp))
            CopyableCommandBox(
                label = "Safer SSH Port-Forward Alternative (Laptop)",
                command = "ssh -p ${state.settings.effectiveSshPort(state.resolvedBackend)} -L 8800:127.0.0.1:${state.settings.webControlPort} ${state.settings.containerUser}@${state.network.localIp}"
            )
        }

        // Token / PIN Authentication & Port Config
        CrimsonCard(
            title = "Authentication Token / PIN & Port",
            subtitle = "Constant-time token comparison with per-IP brute-force rate limiting (8 attempts/min)"
        ) {
            OutlinedTextField(
                value = tokenDraft,
                onValueChange = { tokenDraft = it },
                label = { Text("Access Token / PIN (min 6 chars)") },
                singleLine = true,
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
                    text = "Save Token",
                    onClick = { onUpdateToken(tokenDraft) },
                    enabled = tokenDraft.trim().length >= 6,
                    icon = Icons.Outlined.Key,
                    modifier = Modifier.weight(1f)
                )
                CrimsonSecondaryButton(
                    text = "Copy",
                    onClick = { clipboard.setText(AnnotatedString(state.settings.webControlToken)) },
                    icon = Icons.Outlined.ContentCopy
                )
                CrimsonSecondaryButton(
                    text = "Rotate",
                    onClick = onRegenerateToken,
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

        // API Endpoints Reference
        CrimsonCard(
            title = "Authenticated Control Endpoints",
            subtitle = "All /api/* routes require Authorization: Bearer <token> or X-DroidDeb-Token"
        ) {
            KeyValueRow(key = "GET /api/status", value = "Telemetry, mode & services JSON")
            KeyValueRow(key = "GET /api/logs", value = "Recent container & server log ring")
            KeyValueRow(key = "GET /api/doctor", value = "Environment & integrity diagnostics")
            KeyValueRow(key = "POST /api/action", value = "Allow-listed start/stop/doctor actions")
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Arbitrary shell execution is intentionally NOT exposed over HTTP to keep the attack surface minimal.",
                style = MaterialTheme.typography.bodySmall
            )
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
