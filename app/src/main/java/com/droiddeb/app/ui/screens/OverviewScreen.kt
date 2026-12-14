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
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droiddeb.app.core.DroidDebUiState
import com.droiddeb.app.core.NavSection
import com.droiddeb.app.core.ServiceHealth
import com.droiddeb.app.ui.components.CrimsonCard
import com.droiddeb.app.ui.components.CrimsonPrimaryButton
import com.droiddeb.app.ui.components.CrimsonSecondaryButton
import com.droiddeb.app.ui.components.DroidDebBrandLogo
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
    val clipboard = LocalClipboardManager.current
    val sshPort = state.settings.effectiveSshPort(state.resolvedBackend)

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // 1. Minimal Executive Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically
            ) {
                DroidDebBrandLogo(size = 34.dp)
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Overview",
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.5).sp,
                        color = DroidDebColors.TextPrimary
                    )
                    Spacer(Modifier.height(1.dp))
                    Text(
                        text = "${tel.deviceModel.ifBlank { "Android" }} · ${tel.androidVersion} · ${tel.uptimeFormatted}",
                        style = MaterialTheme.typography.bodySmall,
                        color = DroidDebColors.TextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusBadge(
                    label = "${state.resolvedBackend.cliValue.uppercase()} · Deb ${if (state.settings.debianSuite == "trixie") "13" else "12"}",
                    color = if (state.rootfsStatus.rootfsExists) DroidDebColors.StatusHealthy else DroidDebColors.StatusWarning
                )
                IconButton(onClick = onRefresh) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = "Refresh",
                        tint = DroidDebColors.TextSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        // 2. Single-line Executive Health Banner
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = !state.rootfsStatus.rootfsExists) { onNavigate(NavSection.CONTAINERS) }
        ) {
            StatusBanner(
                message = state.statusBannerMessage,
                health = state.statusBannerHealth
            )
        }

        // 3. 6 Executive KPI Metric Cards with Live Auto-Scaled Line Charts (2x3)
        val hist = state.telemetryHistory
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            val cpuPct = tel.cpuLoadPercent
            TelemetryMetricCard(
                label = "CPU load",
                value = String.format(Locale.US, "%.0f%%", cpuPct),
                sublabel = "${Runtime.getRuntime().availableProcessors()} cores · ${tel.primaryAbi}",
                progress = (cpuPct / 100f).coerceIn(0f, 1f),
                accentColor = if (cpuPct > 85f) DroidDebColors.StatusError else DroidDebColors.DebianCrimson,
                history = hist.cpu,
                modifier = Modifier.weight(1f)
            )
            val temp = tel.temperatureCelsius
            TelemetryMetricCard(
                label = "Temperature",
                value = if (temp != null) String.format(Locale.US, "%.1f °C", temp) else "N/A",
                sublabel = if (tel.batteryTempCelsius != null) {
                    String.format(Locale.US, "Battery %.1f °C", tel.batteryTempCelsius)
                } else {
                    "Thermal nominal"
                },
                progress = ((temp ?: 30f) / 80f).coerceIn(0f, 1f),
                accentColor = when {
                    temp == null -> DroidDebColors.TextMuted
                    temp > 50f -> DroidDebColors.StatusError
                    temp > 42f -> DroidDebColors.StatusWarning
                    else -> DroidDebColors.StatusHealthy
                },
                history = hist.temp,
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
                sublabel = String.format(Locale.US, "↑ %.0f KB/s · whole phone", tel.netUpKbPerSec),
                progress = (tel.netDownKbPerSec / 512f).coerceIn(0.05f, 1f),
                accentColor = DroidDebColors.StatusHealthy,
                history = hist.net,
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
                history = hist.battery,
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
                label = "Memory",
                value = String.format(Locale.US, "%.1f / %.1f GB", memUsedGb, memTotalGb),
                sublabel = String.format(Locale.US, "%.1f GB free", (memTotalGb - memUsedGb).coerceAtLeast(0f)),
                progress = tel.memoryRatio,
                accentColor = if (tel.memoryRatio > 0.85f) DroidDebColors.StatusWarning else DroidDebColors.StatusHealthy,
                history = hist.memory,
                modifier = Modifier.weight(1f)
            )
            TelemetryMetricCard(
                label = "Storage",
                value = String.format(Locale.US, "%.1f / %.1f GB", tel.storageUsedGb, tel.storageTotalGb),
                sublabel = String.format(Locale.US, "%.1f GB free", (tel.storageTotalGb - tel.storageUsedGb).coerceAtLeast(0f)),
                progress = tel.storageRatio,
                accentColor = if (tel.storageRatio > 0.90f) DroidDebColors.StatusError else DroidDebColors.StatusHealthy,
                history = hist.storage,
                modifier = Modifier.weight(1f)
            )
        }

        // 4. Reach This Device — Sleek Horizontal Chip Strip
        CrimsonCard(title = "Reach this phone") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ReachChip(net.localIp) { clipboard.setText(AnnotatedString(net.localIp)) }
                ReachChip(net.hostname) { clipboard.setText(AnnotatedString(net.hostname)) }
                if (hw.tailscaleIp != null) {
                    ReachChip("${hw.tailscaleIp} · Tailscale") { clipboard.setText(AnnotatedString(hw.tailscaleIp)) }
                }
                if (hw.usbTetheringIp != null) {
                    ReachChip("${hw.usbTetheringIp} · USB") { clipboard.setText(AnnotatedString(hw.usbTetheringIp)) }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Web Dashboard :${net.webControlPort}  ·  SSH :$sshPort  ·  Wi-Fi ${if (hw.wifiConnected) "ON" else "OFF"}  ·  USB ${hw.usbDevices.size}  ·  BT ${if (hw.bluetoothEnabled) "ON" else "OFF"}",
                style = MaterialTheme.typography.bodySmall,
                color = DroidDebColors.TextMuted
            )
        }

        // 5. Clean Services Table
        CrimsonCard(title = "Services") {
            state.services.forEachIndexed { index, svc ->
                val isRunning = svc.health == ServiceHealth.RUNNING
                val dotColor = when (svc.health) {
                    ServiceHealth.RUNNING -> DroidDebColors.StatusHealthy
                    ServiceHealth.WARNING -> DroidDebColors.StatusWarning
                    ServiceHealth.ERROR, ServiceHealth.STOPPED -> DroidDebColors.TextMuted
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(dotColor)
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = svc.name,
                                style = MaterialTheme.typography.titleSmall,
                                color = DroidDebColors.TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = svc.detail.ifBlank { svc.description },
                                style = MaterialTheme.typography.bodySmall,
                                color = DroidDebColors.TextMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Spacer(Modifier.width(10.dp))
                    when (svc.id) {
                        "sshd" -> if (state.foregroundServiceRunning) {
                            CrimsonSecondaryButton(text = "Stop", onClick = onStopServer)
                        } else {
                            CrimsonPrimaryButton(text = "Start", onClick = onStartServer)
                        }
                        "web" -> if (isRunning) {
                            CrimsonSecondaryButton(text = "Stop", onClick = onToggleWebControl)
                        } else {
                            CrimsonPrimaryButton(text = "Start", onClick = onToggleWebControl)
                        }
                        "gui" -> if (isRunning) {
                            CrimsonSecondaryButton(text = "Stop", onClick = onToggleDesktop)
                        } else {
                            CrimsonSecondaryButton(text = "Launch", onClick = onToggleDesktop)
                        }
                        "tailscale" -> CrimsonSecondaryButton(
                            text = if (isRunning) "Open" else "Connect",
                            onClick = onOpenTailscale
                        )
                    }
                }

                if (index < state.services.lastIndex) {
                    HorizontalDivider(color = DroidDebColors.BorderSubtle)
                }
            }
        }

        // 6. Runtime Mode Switches (Superuser + Auto-Start)
        CrimsonCard(title = "Runtime Policy") {
            ExecutiveToggleRow(
                title = "Superuser (Root su)",
                subtitle = if (state.resolvedBackend.cliValue == "root") "Linux namespaces (unshare + chroot)" else "Standalone Non-Root PRoot",
                checked = state.resolvedBackend.cliValue == "root",
                onCheckedChange = onToggleSuperuser
            )
            HorizontalDivider(color = DroidDebColors.BorderSubtle, modifier = Modifier.padding(vertical = 8.dp))
            ExecutiveToggleRow(
                title = "Auto-Start on Launch & Boot",
                subtitle = "Starts SSH Server & Web Dashboard automatically",
                checked = state.settings.autoStartOnBoot,
                onCheckedChange = onToggleAutoStart
            )
        }
    }
}

@Composable
private fun ReachChip(text: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(DroidDebShapes.Control)
            .background(DroidDebColors.SurfaceElevated)
            .border(1.dp, DroidDebColors.BorderSubtle, DroidDebShapes.Control)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            color = DroidDebColors.TextPrimary
        )
    }
}

@Composable
private fun ExecutiveToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.titleSmall, color = DroidDebColors.TextPrimary)
            Text(text = subtitle, style = MaterialTheme.typography.bodySmall, color = DroidDebColors.TextMuted)
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = DroidDebColors.TextPrimary,
                checkedTrackColor = DroidDebColors.DebianCrimson,
                uncheckedThumbColor = DroidDebColors.TextMuted,
                uncheckedTrackColor = DroidDebColors.SurfaceElevated
            )
        )
    }
}
