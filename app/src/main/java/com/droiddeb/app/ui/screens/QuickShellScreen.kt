/*
 * Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
 * Proprietary & Source-Available License — see LICENSE and COPYRIGHT_NOTICE.md.
 */

package com.droiddeb.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ClearAll
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droiddeb.app.core.DroidDebUiState
import com.droiddeb.app.core.ShellTarget
import com.droiddeb.app.ui.components.CrimsonCard
import com.droiddeb.app.ui.components.CrimsonPrimaryButton
import com.droiddeb.app.ui.components.CrimsonSecondaryButton
import com.droiddeb.app.ui.components.SelectableChip
import com.droiddeb.app.ui.components.StatusBadge
import com.droiddeb.app.ui.theme.DroidDebColors
import com.droiddeb.app.ui.theme.DroidDebShapes

@Composable
fun QuickShellScreen(
    state: DroidDebUiState,
    onSelectTarget: (ShellTarget) -> Unit,
    onRunCommand: (String) -> Unit,
    onClearHistory: () -> Unit
) {
    val clipboard = LocalClipboardManager.current
    var commandInput by remember { mutableStateOf("") }
    val outputScroll = rememberScrollState()

    LaunchedEffect(state.shellHistory.size) {
        outputScroll.animateScrollTo(outputScroll.maxValue)
    }

    val presets = when (state.shellTarget) {
        ShellTarget.ANDROID_HOST -> listOf(
            "uname -a" to "uname -a",
            "id" to "id",
            "ABI" to "getprop ro.product.cpu.abi",
            "Doctor CLI" to "sh \$HOME/../files/scripts/droiddeb-ctl.sh doctor || id"
        )
        else -> listOf(
            "OS Info" to "uname -a && cat /etc/os-release | head -n 4",
            "ID & Groups" to "id",
            "IP Addr" to "ip a || hostname -I",
            "Disk/RAM" to "free -m && df -h /",
            "OpenCode" to "command -v opencode && opencode --version || echo 'OpenCode not installed yet (install in Desktop & Coding)'",
            "SSH Check" to "pgrep -a sshd || echo 'sshd stopped'"
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = "Shell",
                fontSize = 24.sp,
                fontWeight = FontWeight.SemiBold,
                color = DroidDebColors.TextPrimary
            )
            Text(
                text = "${state.shellTarget.label} · ${state.resolvedBackend.displayName}",
                style = MaterialTheme.typography.bodySmall,
                color = DroidDebColors.TextMuted
            )
        }

        // Target & Quick Presets
        CrimsonCard(
            title = "Session Target",
            trailing = {
                StatusBadge(
                    label = if (state.shellRunning) "Running" else state.resolvedBackend.cliValue.uppercase(),
                    color = if (state.shellRunning) DroidDebColors.StatusWarning else DroidDebColors.StatusHealthy
                )
            }
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ShellTarget.entries.forEach { target ->
                    SelectableChip(
                        label = target.label,
                        selected = state.shellTarget == target,
                        onClick = { onSelectTarget(target) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            Spacer(Modifier.height(10.dp))
            Text(text = "Quick Presets", style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                presets.forEach { (label, cmd) ->
                    SelectableChip(
                        label = label,
                        selected = false,
                        onClick = {
                            if (!state.shellRunning) onRunCommand(cmd)
                        }
                    )
                }
            }
        }

        // Console Output Terminal Card
        CrimsonCard(
            title = "Terminal Output",
            subtitle = "Target: ${state.shellTarget.label} • Type 'clear' to reset screen",
            trailing = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CrimsonSecondaryButton(
                        text = "Copy",
                        onClick = {
                            val dump = state.shellHistory.joinToString("\n") { it.text }
                            clipboard.setText(AnnotatedString(dump))
                        },
                        icon = Icons.Outlined.ContentCopy
                    )
                    CrimsonSecondaryButton(
                        text = "Clear",
                        onClick = onClearHistory,
                        icon = Icons.Outlined.ClearAll
                    )
                }
            }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 240.dp, max = 380.dp)
                    .clip(DroidDebShapes.Control)
                    .background(DroidDebColors.BgMain)
                    .border(1.dp, DroidDebColors.BorderSubtle, DroidDebShapes.Control)
                    .verticalScroll(outputScroll)
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (state.shellHistory.isEmpty()) {
                    Text(
                        text = "DroidDeb Quick Shell ready (${state.resolvedBackend.displayName}).\n" +
                            "Tip: Tap a quick preset above or type a command below.",
                        style = MaterialTheme.typography.labelSmall,
                        color = DroidDebColors.TextMuted
                    )
                } else {
                    state.shellHistory.forEach { line ->
                        val color = when {
                            line.isCommand -> DroidDebColors.DebianCrimsonBright
                            line.isError -> DroidDebColors.StatusError
                            else -> DroidDebColors.TextPrimary
                        }
                        Text(
                            text = line.text,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = if (line.isCommand) FontWeight.Bold else FontWeight.Normal,
                            color = color
                        )
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = commandInput,
                    onValueChange = { commandInput = it },
                    placeholder = { Text("Enter shell command (e.g. ls -la, git status)") },
                    singleLine = true,
                    shape = DroidDebShapes.Control,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.None,
                        autoCorrectEnabled = false,
                        keyboardType = KeyboardType.Ascii,
                        imeAction = ImeAction.Send
                    ),
                    keyboardActions = KeyboardActions(
                        onSend = {
                            if (commandInput.isNotBlank() && !state.shellRunning) {
                                val toRun = commandInput
                                commandInput = ""
                                onRunCommand(toRun)
                            }
                        }
                    ),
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
                CrimsonPrimaryButton(
                    text = "Run",
                    onClick = {
                        val toRun = commandInput
                        commandInput = ""
                        onRunCommand(toRun)
                    },
                    enabled = commandInput.isNotBlank() && !state.shellRunning,
                    icon = Icons.Outlined.PlayArrow
                )
            }
        }
    }
}
