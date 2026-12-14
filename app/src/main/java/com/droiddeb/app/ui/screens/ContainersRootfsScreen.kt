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
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droiddeb.app.core.DroidDebUiState
import com.droiddeb.app.core.ExecutionMode
import com.droiddeb.app.ui.components.CrimsonCard
import com.droiddeb.app.ui.components.CrimsonPrimaryButton
import com.droiddeb.app.ui.components.CrimsonProgressBar
import com.droiddeb.app.ui.components.CrimsonSecondaryButton
import com.droiddeb.app.ui.components.KeyValueRow
import com.droiddeb.app.ui.components.SelectableChip
import com.droiddeb.app.ui.components.StatusBadge
import com.droiddeb.app.ui.theme.DroidDebColors

@Composable
fun ContainersRootfsScreen(
    state: DroidDebUiState,
    setupCommands: Map<String, String>,
    onSelectMode: (ExecutionMode) -> Unit,
    onSelectSuite: (String) -> Unit,
    onDownloadInstallDebian: (String) -> Unit,
    onImportLocalTarball: () -> Unit,
    onApplyCompat: () -> Unit
) {
    val compat = state.rootfsStatus
    val install = state.installProgress
    val activeSuiteName = if (state.settings.debianSuite == "trixie") "Debian 13 (Trixie)" else "Debian 12 (Bookworm)"

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = "Debian",
                fontSize = 24.sp,
                fontWeight = FontWeight.SemiBold,
                color = DroidDebColors.TextPrimary
            )
            Text(
                text = "${state.resolvedBackend.displayName} · ${state.telemetry.debianArch}",
                style = MaterialTheme.typography.bodySmall,
                color = DroidDebColors.TextMuted
            )
        }

        // 1. Execution Mode
        CrimsonCard(
            title = "Runtime Backend",
            subtitle = "Auto picks su when available; override manually anytime",
            trailing = {
                StatusBadge(
                    label = if (state.suAvailable) "su OK" else "Non-Root",
                    color = if (state.suAvailable) DroidDebColors.StatusHealthy else DroidDebColors.StatusWarning
                )
            }
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ExecutionMode.entries.forEach { mode ->
                    SelectableChip(
                        label = mode.label,
                        selected = state.settings.executionMode == mode,
                        onClick = { onSelectMode(mode) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            KeyValueRow(key = "Active Backend", value = state.resolvedBackend.displayName)
            KeyValueRow(
                key = "Active Rootfs Path",
                value = state.settings.effectiveRootfsPath(state.resolvedBackend, state.settings.debianSuite),
                copyable = true
            )
        }

        // 2. 1-Click Debian 12 (Bookworm) & Debian 13 (Trixie) Installer
        CrimsonCard(
            title = "Debian 12 & 13 Rootfs Installer (${state.telemetry.debianArch})",
            subtitle = "Download resmi langsung dari LinuxContainers atau import .tar.xz / .tar.gz lokal — otomatis terpasang di HP",
            trailing = {
                StatusBadge(
                    label = if (compat.rootfsExists) "INSTALLED" else "MISSING",
                    color = if (compat.rootfsExists) DroidDebColors.StatusHealthy else DroidDebColors.StatusWarning
                )
            }
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SelectableChip(
                    label = "Debian 12 ${if (state.bookwormInstalled) "✓" else ""}",
                    selected = state.settings.debianSuite == "bookworm",
                    onClick = { onSelectSuite("bookworm") },
                    modifier = Modifier.weight(1f)
                )
                SelectableChip(
                    label = "Debian 13 ${if (state.trixieInstalled) "✓" else ""}",
                    selected = state.settings.debianSuite == "trixie",
                    onClick = { onSelectSuite("trixie") },
                    modifier = Modifier.weight(1f)
                )
            }

            if (install.inProgress) {
                Spacer(Modifier.height(12.dp))
                Text(
                    text = install.stage,
                    style = MaterialTheme.typography.titleSmall,
                    color = DroidDebColors.DebianCrimsonBright
                )
                if (install.detail.isNotBlank()) {
                    Text(text = install.detail, style = MaterialTheme.typography.bodySmall)
                }
                Spacer(Modifier.height(6.dp))
                CrimsonProgressBar(progress = install.progress, color = DroidDebColors.DebianCrimsonBright)
            }

            Spacer(Modifier.height(12.dp))
            CrimsonPrimaryButton(
                text = if (install.inProgress) "Installing..." else "1-Click Download & Install $activeSuiteName",
                onClick = { onDownloadInstallDebian(state.settings.debianSuite) },
                enabled = !install.inProgress && !state.isBusy,
                icon = Icons.Outlined.CloudDownload,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            CrimsonSecondaryButton(
                text = "Import Local Tarball (.tar.xz / .tar.gz)",
                onClick = onImportLocalTarball,
                enabled = !install.inProgress && !state.isBusy,
                icon = Icons.Outlined.FolderOpen,
                modifier = Modifier.fillMaxWidth()
            )
        }

        // 3. Android Compatibility Layer (Native Kotlin — zero mksh/bash bugs)
        CrimsonCard(
            title = "Android Compatibility Layer",
            subtitle = "Auto-applied during install; tap below anytime to repair permissions, DNS, or APT sandbox"
        ) {
            CompatStatusRow("aid_inet (GID 3003 — Internet)", compat.hasAidInet)
            CompatStatusRow("aid_net_raw (GID 3004 — Raw Sockets)", compat.hasAidNetRaw)
            CompatStatusRow("APT::Sandbox::User \"root\";", compat.hasAptSandboxFix)
            CompatStatusRow("/etc/resolv.conf (1.1.1.1 / 8.8.8.8)", compat.hasResolvConf)
            CompatStatusRow("Non-root user '${state.settings.containerUser}' (UID 1000)", compat.hasDefaultUser)

            Spacer(Modifier.height(12.dp))
            CrimsonSecondaryButton(
                text = "Repair / Apply Android Compat Layer",
                onClick = onApplyCompat,
                enabled = !state.isBusy && !install.inProgress,
                icon = Icons.Outlined.Build,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun CompatStatusRow(label: String, ok: Boolean) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 7.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = DroidDebColors.TextPrimary,
            modifier = Modifier.weight(1f)
        )
        StatusBadge(
            label = if (ok) "OK" else "Missing",
            color = if (ok) DroidDebColors.StatusHealthy else DroidDebColors.StatusWarning
        )
    }
    HorizontalDivider(color = DroidDebColors.BorderSubtle)
}
