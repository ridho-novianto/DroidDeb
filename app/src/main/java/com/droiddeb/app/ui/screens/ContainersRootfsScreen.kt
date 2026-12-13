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
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.droiddeb.app.core.DroidDebUiState
import com.droiddeb.app.core.ExecutionMode
import com.droiddeb.app.ui.components.CopyableCommandBox
import com.droiddeb.app.ui.components.CrimsonCard
import com.droiddeb.app.ui.components.CrimsonPrimaryButton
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
    onApplyCompat: () -> Unit
) {
    val compat = state.rootfsStatus

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // Dual-Backend Mode Selector
        CrimsonCard(
            title = "Dual-Backend Execution Mode",
            subtitle = "Auto detects su/root; manual override forces Linux namespaces (Root) or PRoot (Non-Root)",
            trailing = {
                StatusBadge(
                    label = if (state.suAvailable) "su detected" else "no su",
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
            Spacer(Modifier.height(12.dp))
            KeyValueRow(key = "Resolved Backend", value = state.resolvedBackend.displayName)
            KeyValueRow(key = "Root Mode Path", value = state.settings.rootRootfsPath, copyable = true)
            KeyValueRow(key = "Non-Root Mode Path", value = state.settings.nonRootRootfsPath, copyable = true)
        }

        // Debian Multi-ABI Suite & Android Compatibility Layer
        CrimsonCard(
            title = "Debian ${state.telemetry.debianArch} Rootfs (minbase) & Android Compat",
            subtitle = "Separate rootfs storage per backend with Android network GIDs and APT sandbox fix",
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
                listOf("bookworm" to "Debian 12 (bookworm)", "trixie" to "Debian 13 (trixie)").forEach { (id, label) ->
                    SelectableChip(
                        label = label,
                        selected = state.settings.debianSuite == id,
                        onClick = { onSelectSuite(id) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            Spacer(Modifier.height(12.dp))
            CompatRow("aid_inet (GID 3003 — Android Internet)", compat.hasAidInet)
            CompatRow("aid_net_raw (GID 3004 — Raw Sockets/Ping)", compat.hasAidNetRaw)
            CompatRow("APT::Sandbox::User \"root\"; (99droiddeb-sandbox)", compat.hasAptSandboxFix)
            CompatRow("/etc/resolv.conf (1.1.1.1 / 8.8.8.8)", compat.hasResolvConf)
            CompatRow("Non-root user '${state.settings.containerUser}' (UID 1000)", compat.hasDefaultUser)

            Spacer(Modifier.height(12.dp))
            CrimsonPrimaryButton(
                text = "Apply Android Compat Layer",
                onClick = onApplyCompat,
                enabled = !state.isBusy,
                icon = Icons.Outlined.Build,
                modifier = Modifier.fillMaxWidth()
            )
        }

        // Rootfs Installation & Bootstrap Commands
        CrimsonCard(
            title = "Rootfs Bootstrap & Installation Guide",
            subtitle = "Deploy a lightweight debootstrap --variant=minbase arm64 rootfs"
        ) {
            Text(
                text = "1. Build or import a Debian arm64 minbase tarball (on Linux host or rooted device) using bootstrap-rootfs.sh, then extract into the active backend directory:",
                style = MaterialTheme.typography.bodyMedium
            )
            Spacer(Modifier.height(10.dp))
            CopyableCommandBox(
                label = "Extract Rootfs Tarball (Recommended on Android)",
                command = setupCommands["extract"].orEmpty()
            )
            Spacer(Modifier.height(10.dp))
            CopyableCommandBox(
                label = "Direct debootstrap --variant=minbase (Root / Linux Host)",
                command = setupCommands["bootstrap"].orEmpty()
            )
        }
    }
}

@Composable
private fun CompatRow(label: String, present: Boolean) {
    KeyValueRow(
        key = label,
        value = if (present) "OK" else "MISSING"
    )
}
