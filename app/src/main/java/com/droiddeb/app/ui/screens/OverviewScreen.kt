/*
 * Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
 * Proprietary & Source-Available License — see LICENSE and COPYRIGHT_NOTICE.md.
 */

package com.droiddeb.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Usb
import androidx.compose.material.icons.outlined.VpnLock
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.droiddeb.app.core.DroidDebUiState
import com.droiddeb.app.core.NavSection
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
    onNavigate: (NavSection) -> Unit,
    onToggleSuperuser: (Boolean) -> Unit,
    onToggleAutoStart: (Boolean) -> Unit,
    onStartServer: () -> Unit,
    onStopServer: () -> Unit,
    onToggleWebControl: () -> Unit,
    onToggleDesktop: () -> Unit,
    onOpenTailscale: () -> Unit
) {
    val tel = state.telemetry
    val net = state.network
    val hw = state.hardware
    val sshPort = state.settings.effectiveSshPort(state.resolvedBackend)
    val bestHostIp = hw.tailscaleIp ?: net.localIp

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // 1. Clean Hero Device Console Card (zero text clipping on narrow phones)
        CrimsonCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = tel.deviceModel.ifBlank { "Android Host" },
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "${tel.androidVersion} • ${tel.uptimeFormatted} • ${tel.primaryAbi}",
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = onRefresh) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = "Refresh dashboard",
                        tint = DroidDebColors.DebianCrimsonBright
                    )
                }
            }

            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                StatusBadge(
                    label = "Mode: ${state.settings.executionMode.label}",
                    color = DroidDebColors.DebianCrimsonBright,
                    fillColor = DroidDebColors.DebianSoftFill
                )
                StatusBadge(
                    label = state.resolvedBackend.cliValue.uppercase(),
                    color = if (state.resolvedBackend.cliValue == "root") DroidDebColors.StatusHealthy else DroidDebColors.StatusWarning
                )
                StatusBadge(
                    label = "Debian ${if (state.settings.debianSuite == "trixie") "13" else "12"}: ${if (state.rootfsStatus.rootfsExists) "READY" else "INSTALL"}",
                    color = if (state.rootfsStatus.rootfsExists) DroidDebColors.StatusHealthy else DroidDebColors.StatusWarning
                )
            }
        }

        // 1b. Superuser (Root) & Auto-Start Quick Toggles
        CrimsonCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Superuser (su Root Mode)",
                        style = MaterialTheme.typography.titleSmall
                    )
                    Text(
                        text = if (state.resolvedBackend.cliValue == "root") {
                            "ON — Native Linux namespaces (unshare + chroot)"
                        } else {
                            "OFF — User-space PRoot mode"
                        },
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Switch(
                    checked = state.resolvedBackend.cliValue == "root",
                    onCheckedChange = onToggleSuperuser,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = DroidDebColors.TextPrimary,
                        checkedTrackColor = DroidDebColors.DebianCrimson,
                        uncheckedThumbColor = DroidDebColors.TextMuted,
                        uncheckedTrackColor = DroidDebColors.SurfaceElevated
                    )
                )
            }

            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Auto-Start on App Launch & Boot",
                        style = MaterialTheme.typography.titleSmall
                    )
                    Text(
                        text = "Automatically turns ON SSH Server & Web Dashboard (:8800)",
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
        }

        // 2. Status Banner (clickable to jump to Debian Installer if rootfs missing)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = !state.rootfsStatus.rootfsExists) {
                    onNavigate(NavSection.CONTAINERS)
                }
        ) {
            StatusBanner(
                message = state.statusBannerMessage,
                health = state.statusBannerHealth
            )
        }

        // 3. Hardware & Connectivity Strip (Wi-Fi / Tailscale / USB OTG / Bluetooth)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ConnectivityPill(
                icon = Icons.Outlined.Wifi,
                label = "Wi-Fi",
                active = hw.wifiConnected,
                sub = if (hw.wifiConnected) "ON" else "OFF",
                onClick = { onNavigate(NavSection.NETWORK_HARDWARE) },
                modifier = Modifier.weight(1f)
            )
            ConnectivityPill(
                icon = Icons.Outlined.VpnLock,
                label = "Tailscale",
                active = hw.tailscaleConnected,
                sub = if (hw.tailscaleConnected) "MESH" else "OFF",
                onClick = { onNavigate(NavSection.NETWORK_HARDWARE) },
                modifier = Modifier.weight(1f)
            )
            ConnectivityPill(
                icon = Icons.Outlined.Usb,
                label = "USB/OTG",
                active = hw.usbDevices.isNotEmpty() || hw.usbTetheringIp != null,
                sub = "${hw.usbDevices.size} dev",
                onClick = { onNavigate(NavSection.NETWORK_HARDWARE) },
                modifier = Modifier.weight(1f)
            )
            ConnectivityPill(
                icon = Icons.Outlined.Bluetooth,
                label = "BT",
                active = hw.bluetoothEnabled,
                sub = if (hw.bluetoothEnabled) "${hw.pairedBluetoothDevices.size}" else "OFF",
                onClick = { onNavigate(NavSection.NETWORK_HARDWARE) },
                modifier = Modifier.weight(1f)
            )
        }

        // 4. 6-Card Telemetry Grid (CPU, Temp, Network, Battery, Memory, Storage)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            val cpuPct = tel.cpuLoadPercent
            TelemetryMetricCard(
                label = "CPU load",
                value = String.format(Locale.US, "%.0f%%", cpuPct),
                sublabel = "DroidDeb • ${Runtime.getRuntime().availableProcessors()} cores",
                progress = (cpuPct / 100f).coerceIn(0f, 1f),
                accentColor = if (cpuPct > 85f) DroidDebColors.StatusError else DroidDebColors.DebianCrimsonBright,
                modifier = Modifier.weight(1f)
            )
            val temp = tel.temperatureCelsius
            TelemetryMetricCard(
                label = "Temperature",
                value = if (temp != null) String.format(Locale.US, "%.1f°C", temp) else "N/A",
                sublabel = if (tel.batteryTempCelsius != null) {
                    String.format(Locale.US, "bat %.1f°C • %s", tel.batteryTempCelsius, if ((temp ?: 0f) > 45f) "warm" else "normal")
                } else {
                    if (temp != null && temp > 45f) "Warm" else "Normal"
                },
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
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            TelemetryMetricCard(
                label = "Network",
                value = String.format(Locale.US, "↓ %.0f KB/s", tel.netDownKbPerSec),
                sublabel = String.format(Locale.US, "↑ %.0f KB/s • whole phone", tel.netUpKbPerSec),
                progress = (tel.netDownKbPerSec / 512f).coerceIn(0.05f, 1f),
                accentColor = DroidDebColors.StatusHealthy,
                modifier = Modifier.weight(1f)
            )
            TelemetryMetricCard(
                label = "Battery",
                value = "${tel.batteryPercent}%",
                sublabel = tel.batteryStatus,
                progress = (tel.batteryPercent / 100f).coerceIn(0f, 1f),
                accentColor = when {
                    tel.batteryPercent < 20 -> DroidDebColors.StatusError
                    tel.batteryPercent < 40 -> DroidDebColors.StatusWarning
                    else -> DroidDebColors.StatusHealthy
                },
                modifier = Modifier.weight(1f)
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            val memUsedGb = tel.memoryUsedMb / 1024f
            val memTotalGb = tel.memoryTotalMb / 1024f
            TelemetryMetricCard(
                label = "Memory in use",
                value = String.format(Locale.US, "%.1f / %.1f GB", memUsedGb, memTotalGb),
                sublabel = String.format(Locale.US, "%.1f GB free", (memTotalGb - memUsedGb).coerceAtLeast(0f)),
                progress = tel.memoryRatio,
                accentColor = if (tel.memoryRatio > 0.85f) DroidDebColors.StatusWarning else DroidDebColors.StatusHealthy,
                modifier = Modifier.weight(1f)
            )
            TelemetryMetricCard(
                label = "Storage in use",
                value = String.format(Locale.US, "%.1f / %.1f GB", tel.storageUsedGb, tel.storageTotalGb),
                sublabel = String.format(Locale.US, "%.1f GB free", (tel.storageTotalGb - tel.storageUsedGb).coerceAtLeast(0f)),
                progress = tel.storageRatio,
                accentColor = if (tel.storageRatio > 0.90f) DroidDebColors.StatusError else DroidDebColors.StatusHealthy,
                modifier = Modifier.weight(1f)
            )
        }

        // 5. Reach this device Panel (Wi-Fi LAN + Tailscale + USB Tethering)
        CrimsonCard(
            title = "Reach this device",
            subtitle = "Connect over Wi-Fi LAN, Tailscale Mesh VPN, or USB Tethering",
            trailing = {
                StatusBadge(
                    label = if (hw.tailscaleConnected) "Tailscale" else if (net.isLanReachable) "LAN" else "Local",
                    color = if (hw.tailscaleConnected || net.isLanReachable) DroidDebColors.StatusHealthy else DroidDebColors.StatusWarning
                )
            }
        ) {
            KeyValueRow(key = "Wi-Fi / LAN IP", value = net.localIp, copyable = true)
            if (hw.tailscaleIp != null) {
                KeyValueRow(key = "Tailscale IP", value = hw.tailscaleIp, copyable = true)
            }
            if (hw.usbTetheringIp != null) {
                KeyValueRow(key = "USB Tether IP", value = hw.usbTetheringIp, copyable = true)
            }
            KeyValueRow(key = "SSH / Web Ports", value = ":$sshPort  /  :${net.webControlPort}")

            Spacer(Modifier.height(10.dp))
            CopyableCommandBox(
                label = "SSH Command (${if (hw.tailscaleIp != null) "Tailscale" else "LAN"})",
                command = "ssh -p $sshPort ${state.settings.containerUser}@$bestHostIp"
            )
            Spacer(Modifier.height(8.dp))
            CopyableCommandBox(
                label = "Laptop Web Control URL",
                command = "http://$bestHostIp:${net.webControlPort}"
            )
        }

        // 6. Services List with Direct Per-Service Controls
        CrimsonCard(
            title = "Services",
            subtitle = "Tap actions directly to start or stop container daemons"
        ) {
            state.services.forEachIndexed { index, svc ->
                val isRunning = svc.health == ServiceHealth.RUNNING
                val dotColor = when (svc.health) {
                    ServiceHealth.RUNNING -> DroidDebColors.StatusHealthy
                    ServiceHealth.WARNING -> DroidDebColors.StatusWarning
                    ServiceHealth.ERROR, ServiceHealth.STOPPED -> DroidDebColors.StatusError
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
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(dotColor)
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = svc.name,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = svc.detail.ifBlank { svc.description },
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Spacer(Modifier.width(8.dp))
                    when (svc.id) {
                        "sshd" -> {
                            if (state.foregroundServiceRunning) {
                                CrimsonSecondaryButton(text = "Stop", onClick = onStopServer)
                            } else {
                                CrimsonPrimaryButton(text = "Start", onClick = onStartServer)
                            }
                        }
                        "web" -> {
                            if (isRunning) {
                                CrimsonSecondaryButton(text = "Stop", onClick = onToggleWebControl)
                            } else {
                                CrimsonPrimaryButton(text = "Start", onClick = onToggleWebControl)
                            }
                        }
                        "gui" -> {
                            if (isRunning) {
                                CrimsonSecondaryButton(text = "Stop", onClick = onToggleDesktop)
                            } else {
                                CrimsonSecondaryButton(text = "Start", onClick = onToggleDesktop)
                            }
                        }
                        "tailscale" -> {
                            CrimsonSecondaryButton(
                                text = if (isRunning) "Open" else "Connect",
                                onClick = onOpenTailscale
                            )
                        }
                    }
                }

                if (index < state.services.lastIndex) {
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
    }
}

@Composable
private fun ConnectivityPill(
    icon: ImageVector,
    label: String,
    active: Boolean,
    sub: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val accent: Color = if (active) DroidDebColors.StatusHealthy else DroidDebColors.TextMuted
    val bg: Color = if (active) DroidDebColors.StatusHealthyFill else DroidDebColors.SurfaceCard
    val border: Color = if (active) DroidDebColors.StatusHealthy.copy(alpha = 0.45f) else DroidDebColors.BorderSubtle

    Column(
        modifier = modifier
            .clip(DroidDebShapes.Control)
            .background(bg)
            .border(1.dp, border, DroidDebShapes.Control)
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp, horizontal = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = accent,
            modifier = Modifier.size(16.dp)
        )
        Spacer(Modifier.height(3.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = DroidDebColors.TextPrimary,
            maxLines = 1
        )
        Text(
            text = sub,
            style = MaterialTheme.typography.labelSmall,
            color = accent,
            maxLines = 1
        )
    }
}
