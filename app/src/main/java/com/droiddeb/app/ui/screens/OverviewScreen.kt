/*
 * Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
 * Proprietary & Source-Available License — see LICENSE and COPYRIGHT_NOTICE.md.
 */

package com.droiddeb.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import com.droiddeb.app.ui.components.TelemetryMetricCard
import com.droiddeb.app.ui.theme.DroidDebColors
import com.droiddeb.app.ui.theme.DroidDebShapes
import java.util.Locale

@Composable
fun OverviewScreen(
    state: DroidDebUiState,
    onRefresh: () -> Unit,
    onStartServer: () -> Unit,
    onStopServer: () -> Unit,
    onToggleWebControl: () -> Unit
) {
    val tel = state.telemetry
    val net = state.network
    val sshPort = state.settings.effectiveSshPort(state.resolvedBackend)

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // Device header & active mode card
        CrimsonCard(
            title = tel.deviceModel.ifBlank { "Android Multi-ABI Host" },
            subtitle = "${tel.androidVersion} • ABI: ${tel.primaryAbi} (${tel.debianArch}) • Debian ${state.settings.debianSuite}",
            trailing = {
                CrimsonSecondaryButton(
                    text = "Refresh",
                    onClick = onRefresh,
                    icon = Icons.Outlined.Refresh
                )
            }
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                StatusBadge(
                    label = "Mode: ${state.settings.executionMode.label}",
                    color = DroidDebColors.DebianCrimsonBright,
                    fillColor = DroidDebColors.DebianSoftFill
                )
                StatusBadge(
                    label = state.resolvedBackend.displayName,
                    color = if (state.resolvedBackend.cliValue == "root") DroidDebColors.StatusHealthy else DroidDebColors.StatusWarning
                )
            }
        }

        // System Status Banner
        StatusBanner(
            message = state.statusBannerMessage,
            health = state.statusBannerHealth
        )

        // 2x2 Telemetry Grid: CPU Load, Temperature, Memory in use, Storage in use
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            val cpuPct = tel.cpuLoadPercent
            TelemetryMetricCard(
                label = "CPU Load",
                value = String.format(Locale.US, "%.1f%%", cpuPct),
                sublabel = "${Runtime.getRuntime().availableProcessors()} cores (${tel.primaryAbi})",
                progress = (cpuPct / 100f).coerceIn(0f, 1f),
                accentColor = if (cpuPct > 85f) DroidDebColors.StatusError else DroidDebColors.DebianCrimsonBright,
                modifier = Modifier.weight(1f)
            )
            val temp = tel.temperatureCelsius
            TelemetryMetricCard(
                label = "Temperature",
                value = if (temp != null) String.format(Locale.US, "%.1f °C", temp) else "N/A",
                sublabel = if (temp != null && temp > 45f) "Thermal elevated" else "Thermal nominal",
                progress = ((temp ?: 30f) / 80f).coerceIn(0f, 1f),
                accentColor = when {
                    temp == null -> DroidDebColors.TextMuted
                    temp > 50f -> DroidDebColors.StatusError
                    temp > 42f -> DroidDebColors.StatusWarning
                    else -> DroidDebColors.StatusHealthy
                },
                modifier = Modifier.weight(1f)
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            TelemetryMetricCard(
                label = "Memory in use",
                value = "${tel.memoryUsedMb} MB",
                sublabel = "of ${tel.memoryTotalMb} MB RAM",
                progress = tel.memoryRatio,
                accentColor = if (tel.memoryRatio > 0.85f) DroidDebColors.StatusWarning else DroidDebColors.DebianCrimson,
                modifier = Modifier.weight(1f)
            )
            TelemetryMetricCard(
                label = "Storage in use",
                value = String.format(Locale.US, "%.1f GB", tel.storageUsedGb),
                sublabel = String.format(Locale.US, "of %.1f GB data", tel.storageTotalGb),
                progress = tel.storageRatio,
                accentColor = if (tel.storageRatio > 0.90f) DroidDebColors.StatusError else DroidDebColors.DebianCrimsonBright,
                modifier = Modifier.weight(1f)
            )
        }

        // Reach this device Panel
        CrimsonCard(
            title = "Reach this device",
            subtitle = "Connect via SSH client or open Laptop Web Control over local Wi-Fi/LAN",
            trailing = {
                StatusBadge(
                    label = if (net.isLanReachable) "LAN Online" else "Local Only",
                    color = if (net.isLanReachable) DroidDebColors.StatusHealthy else DroidDebColors.StatusWarning
                )
            }
        ) {
            KeyValueRow(key = "Local IP Address", value = net.localIp, copyable = true)
            KeyValueRow(key = "Container Hostname", value = net.hostname, copyable = true)
            KeyValueRow(key = "SSH Port (${state.resolvedBackend.cliValue})", value = sshPort.toString(), copyable = true)
            KeyValueRow(key = "Web Control Port (Laptop)", value = net.webControlPort.toString(), copyable = true)
            Spacer(Modifier.height(10.dp))
            CopyableCommandBox(
                label = "Quick SSH Command",
                command = "ssh -p $sshPort ${state.settings.containerUser}@${net.localIp}"
            )
            Spacer(Modifier.height(8.dp))
            CopyableCommandBox(
                label = "Laptop Web Control URL",
                command = "http://${net.localIp}:${net.webControlPort}"
            )
        }

        // Services List Card
        CrimsonCard(
            title = "Services",
            subtitle = "Managed container daemons, ForegroundService & local Android X11",
            trailing = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (state.foregroundServiceRunning) {
                        CrimsonSecondaryButton(
                            text = "Stop SSH",
                            onClick = onStopServer,
                            icon = Icons.Outlined.Stop
                        )
                    } else {
                        CrimsonPrimaryButton(
                            text = "Start SSH",
                            onClick = onStartServer,
                            icon = Icons.Outlined.PlayArrow
                        )
                    }
                }
            }
        ) {
            state.services.forEachIndexed { index, svc ->
                val (badgeLabel, badgeColor) = when (svc.health) {
                    ServiceHealth.RUNNING -> "RUNNING" to DroidDebColors.StatusHealthy
                    ServiceHealth.WARNING -> "STANDBY" to DroidDebColors.StatusWarning
                    ServiceHealth.ERROR -> "ERROR" to DroidDebColors.StatusError
                    ServiceHealth.STOPPED -> "STOPPED" to DroidDebColors.StatusError
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(DroidDebShapes.Control)
                        .background(DroidDebColors.SurfaceElevated)
                        .border(1.dp, DroidDebColors.BorderSubtle, DroidDebShapes.Control)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = svc.name, style = MaterialTheme.typography.titleSmall)
                        Text(text = svc.description, style = MaterialTheme.typography.bodySmall)
                        if (svc.detail.isNotBlank()) {
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = svc.detail,
                                style = MaterialTheme.typography.labelSmall,
                                color = DroidDebColors.DebianCrimsonBright
                            )
                        }
                    }
                    Spacer(Modifier.width(10.dp))
                    StatusBadge(label = badgeLabel, color = badgeColor)
                }

                if (index < state.services.lastIndex) {
                    Spacer(Modifier.height(8.dp))
                }
            }

            Spacer(Modifier.height(12.dp))
            HorizontalDivider(color = DroidDebColors.BorderSubtle)
            Spacer(Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Laptop Web Control HTTP Server",
                    style = MaterialTheme.typography.bodyMedium
                )
                CrimsonSecondaryButton(
                    text = if (state.webControlRunning) "Stop Web :${net.webControlPort}" else "Start Web :${net.webControlPort}",
                    onClick = onToggleWebControl
                )
            }
        }
    }
}
