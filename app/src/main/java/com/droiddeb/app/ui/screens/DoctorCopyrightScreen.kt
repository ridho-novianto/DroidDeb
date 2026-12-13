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
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.droiddeb.app.core.CopyrightInfo
import com.droiddeb.app.core.DiagnosticSeverity
import com.droiddeb.app.core.DroidDebUiState
import com.droiddeb.app.core.LogLevel
import com.droiddeb.app.ui.components.CrimsonCard
import com.droiddeb.app.ui.components.CrimsonPrimaryButton
import com.droiddeb.app.ui.components.CrimsonSecondaryButton
import com.droiddeb.app.ui.components.KeyValueRow
import com.droiddeb.app.ui.components.StatusBadge
import com.droiddeb.app.ui.theme.DroidDebColors
import com.droiddeb.app.ui.theme.DroidDebShapes

@Composable
fun DoctorCopyrightScreen(
    state: DroidDebUiState,
    onRunDoctor: () -> Unit,
    onClearLogs: () -> Unit
) {
    val integrity = state.integrityReport

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // Environment Doctor Card
        CrimsonCard(
            title = "DroidDeb System Doctor",
            subtitle = "Verifies Multi-ABI CPU, su/root, proot, native launcher, rootfs compat & listening ports",
            trailing = {
                CrimsonPrimaryButton(
                    text = "Run Doctor",
                    onClick = onRunDoctor,
                    enabled = !state.isBusy,
                    icon = Icons.Outlined.Refresh
                )
            }
        ) {
            state.diagnostics.forEachIndexed { idx, check ->
                val (label, color) = when (check.severity) {
                    DiagnosticSeverity.PASS -> "PASS" to DroidDebColors.StatusHealthy
                    DiagnosticSeverity.WARN -> "WARN" to DroidDebColors.StatusWarning
                    DiagnosticSeverity.FAIL -> "FAIL" to DroidDebColors.StatusError
                    DiagnosticSeverity.INFO -> "INFO" to DroidDebColors.DebianCrimsonBright
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(DroidDebShapes.Control)
                        .background(DroidDebColors.SurfaceElevated)
                        .border(1.dp, DroidDebColors.BorderSubtle, DroidDebShapes.Control)
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = check.title, style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = check.value,
                            style = MaterialTheme.typography.labelSmall,
                            color = DroidDebColors.DebianCrimsonBright
                        )
                        Text(text = check.detail, style = MaterialTheme.typography.bodySmall)
                    }
                    Spacer(Modifier.width(8.dp))
                    StatusBadge(label = label, color = color)
                }
                if (idx < state.diagnostics.lastIndex) {
                    Spacer(Modifier.height(8.dp))
                }
            }
        }

        // APK Signature & SHA-256 Integrity Report
        CrimsonCard(
            title = "APK Signature & SHA-256 Verification",
            subtitle = "Build authenticity & tamper-evident diagnostics (IntegrityChecker)"
        ) {
            if (integrity != null) {
                KeyValueRow(key = "Package", value = "${integrity.packageName} (v${integrity.versionName})")
                KeyValueRow(key = "Build Type", value = if (integrity.isDebugBuild) "Debug" else "Release")
                KeyValueRow(key = "Signing Cert SHA-256", value = shortenHash(integrity.signingCertSha256), copyable = true)
                KeyValueRow(key = "Expected Release SHA-256", value = shortenHash(integrity.expectedCertSha256), copyable = true)
                KeyValueRow(key = "APK File SHA-256", value = shortenHash(integrity.apkFileSha256), copyable = true)
                KeyValueRow(key = "Bundled Scripts SHA-256", value = shortenHash(integrity.scriptBundleSha256), copyable = true)
                Spacer(Modifier.height(8.dp))
                Text(
                    text = integrity.statusSummary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (integrity.signatureVerified) DroidDebColors.StatusHealthy else DroidDebColors.StatusWarning
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = CopyrightInfo.ANTI_TAMPER_DISCLOSURE,
                    style = MaterialTheme.typography.bodySmall
                )
            } else {
                Text(text = "Tap 'Run Doctor' to inspect APK signature and SHA-256 hashes.", style = MaterialTheme.typography.bodyMedium)
            }
        }

        // Live Log Viewer
        CrimsonCard(
            title = "Runtime Log Viewer",
            subtitle = "Recent container, ForegroundService & Laptop Web Control events",
            trailing = {
                CrimsonSecondaryButton(
                    text = "Clear",
                    onClick = onClearLogs,
                    icon = Icons.Outlined.DeleteOutline
                )
            }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(DroidDebShapes.Control)
                    .background(DroidDebColors.BgSidebar)
                    .border(1.dp, DroidDebColors.BorderSubtle, DroidDebShapes.Control)
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                val recent = state.logs.takeLast(35)
                if (recent.isEmpty()) {
                    Text(text = "(no log entries yet)", style = MaterialTheme.typography.labelSmall)
                } else {
                    recent.forEach { entry ->
                        val color = when (entry.level) {
                            LogLevel.INFO -> DroidDebColors.TextSecondary
                            LogLevel.WARN -> DroidDebColors.StatusWarning
                            LogLevel.ERROR -> DroidDebColors.StatusError
                        }
                        Text(
                            text = "[${entry.timestamp}] [${entry.tag}] ${entry.message}",
                            style = MaterialTheme.typography.labelSmall,
                            color = color
                        )
                    }
                }
            }
        }

        // Official Copyright & License Card
        CrimsonCard(
            title = "Copyright & Usage License",
            subtitle = CopyrightInfo.LICENSE_NAME
        ) {
            Text(
                text = CopyrightInfo.NOTICE_LINE,
                style = MaterialTheme.typography.titleSmall,
                color = DroidDebColors.DebianCrimsonBright
            )
            Spacer(Modifier.height(8.dp))
            HorizontalDivider(color = DroidDebColors.BorderSubtle)
            Spacer(Modifier.height(8.dp))
            CopyrightInfo.POLICY_BULLETS.forEach { bullet ->
                Text(
                    text = "• $bullet",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(bottom = 5.dp)
                )
            }
        }
    }
}

private fun shortenHash(hash: String): String =
    if (hash.length > 24) "${hash.take(12)}…${hash.takeLast(8)}" else hash
