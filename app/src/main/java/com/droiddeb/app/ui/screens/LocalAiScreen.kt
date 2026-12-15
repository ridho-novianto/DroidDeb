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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.ClearAll
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Send
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.droiddeb.app.core.AiFitTier
import com.droiddeb.app.core.DroidDebUiState
import com.droiddeb.app.core.LocalAiCatalog
import com.droiddeb.app.ui.components.CrimsonCard
import com.droiddeb.app.ui.components.CrimsonPrimaryButton
import com.droiddeb.app.ui.components.CrimsonSecondaryButton
import com.droiddeb.app.ui.components.KeyValueRow
import com.droiddeb.app.ui.components.StatusBadge
import com.droiddeb.app.ui.theme.DroidDebColors
import com.droiddeb.app.ui.theme.DroidDebShapes

@Composable
fun LocalAiScreen(
    state: DroidDebUiState,
    onStartModel: (String) -> Unit,
    onStopAi: () -> Unit,
    onSendPrompt: (String) -> Unit,
    onClearChat: () -> Unit,
    onCleanStorage: () -> Unit
) {
    val tel = state.telemetry
    val freeStorageGb = (tel.storageTotalGb - tel.storageUsedGb).coerceAtLeast(0f)
    val cores = Runtime.getRuntime().availableProcessors()
    val evaluated = remember(tel.memoryTotalMb, freeStorageGb, tel.primaryAbi) {
        LocalAiCatalog.evaluateForDevice(tel.memoryTotalMb, freeStorageGb, tel.primaryAbi)
    }
    val hwLine = LocalAiCatalog.hardwareSummary(tel.memoryTotalMb, freeStorageGb, tel.primaryAbi, cores)
    val activeModelName = LocalAiCatalog.findById(state.localAiModelId)?.name ?: state.localAiModelId
    var promptInput by remember { mutableStateOf("") }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // 1. Hardware Capability & Local AI Server Status
        CrimsonCard(
            title = "Local Offline AI (llama.cpp)",
            subtitle = hwLine,
            trailing = {
                StatusBadge(
                    label = if (state.localAiRunning) "RUNNING" else "STOPPED",
                    color = if (state.localAiRunning) DroidDebColors.StatusHealthy else DroidDebColors.TextMuted
                )
            }
        ) {
            KeyValueRow(
                key = "Active Model",
                value = if (state.localAiRunning) "$activeModelName (PID ${state.localAiPid ?: "-"})" else "None"
            )
            KeyValueRow(
                key = "OpenAI API / Web UI",
                value = "http://${state.network.localIp}:${LocalAiCatalog.AI_SERVER_PORT}/v1",
                copyable = true
            )

            if (!state.localAiBusyText.isNullOrBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = state.localAiBusyText,
                    style = MaterialTheme.typography.bodySmall,
                    color = DroidDebColors.StatusWarning
                )
            }
            if (!state.localAiError.isNullOrBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = state.localAiError,
                    style = MaterialTheme.typography.bodySmall,
                    color = DroidDebColors.StatusError
                )
            }

            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CrimsonSecondaryButton(
                    text = "Stop AI",
                    onClick = onStopAi,
                    enabled = state.localAiRunning && !state.isBusy,
                    icon = Icons.Outlined.Stop,
                    modifier = Modifier.weight(1f)
                )
                CrimsonSecondaryButton(
                    text = "Clean Cache (8GB)",
                    onClick = onCleanStorage,
                    enabled = !state.isBusy,
                    icon = Icons.Outlined.CleaningServices,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // 2. Offline Local Chat Box
        CrimsonCard(
            title = "Local AI Chat",
            subtitle = "Berjalan 100% offline di CPU HP (Unisoc, MediaTek, Snapdragon, Exynos)",
            trailing = {
                if (state.aiChatMessages.isNotEmpty()) {
                    CrimsonSecondaryButton(
                        text = "Clear",
                        onClick = onClearChat,
                        icon = Icons.Outlined.ClearAll
                    )
                }
            }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 120.dp, max = 260.dp)
                    .clip(DroidDebShapes.Control)
                    .background(DroidDebColors.BgMain)
                    .border(1.dp, DroidDebColors.BorderSubtle, DroidDebShapes.Control)
                    .verticalScroll(rememberScrollState())
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (state.aiChatMessages.isEmpty()) {
                    Text(
                        text = if (state.localAiRunning) {
                            "Local AI aktif ($activeModelName). Tulis pertanyaan di bawah."
                        } else {
                            "Pilih model yang berstatus Recommended / Fits di bawah lalu tekan Run untuk mulai chat offline."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = DroidDebColors.TextMuted
                    )
                } else {
                    state.aiChatMessages.forEach { msg ->
                        Column {
                            Text(
                                text = if (msg.isUser) "You" else activeModelName,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = if (msg.isUser) DroidDebColors.DebianCrimsonBright else DroidDebColors.StatusHealthy
                            )
                            Text(
                                text = msg.text,
                                style = MaterialTheme.typography.bodySmall,
                                color = DroidDebColors.TextPrimary
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = promptInput,
                    onValueChange = { promptInput = it },
                    placeholder = { Text("Tanya Local AI...") },
                    singleLine = true,
                    shape = DroidDebShapes.Control,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(
                        onSend = {
                            if (promptInput.isNotBlank() && state.localAiRunning && !state.aiChatLoading) {
                                val p = promptInput
                                promptInput = ""
                                onSendPrompt(p)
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
                    text = if (state.aiChatLoading) "..." else "Send",
                    onClick = {
                        val p = promptInput
                        promptInput = ""
                        onSendPrompt(p)
                    },
                    enabled = promptInput.isNotBlank() && state.localAiRunning && !state.aiChatLoading,
                    icon = Icons.Outlined.Send
                )
            }
        }

        // 3. Hardware-Matched Model Recommendations
        CrimsonCard(
            title = "Model GGUF Sesuai Spesifikasi HP Ini",
            subtitle = "Otomatis dievaluasi berdasarkan RAM, sisa storage & arsitektur CPU"
        ) {
            evaluated.forEachIndexed { idx, item ->
                val badgeColor = when (item.tier) {
                    AiFitTier.RECOMMENDED -> DroidDebColors.StatusHealthy
                    AiFitTier.SUPPORTED -> DroidDebColors.StatusWarning
                    AiFitTier.TOO_HEAVY -> DroidDebColors.StatusError
                }
                val isCurrentRunning = state.localAiRunning && state.localAiModelId == item.model.id

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = item.model.name,
                                style = MaterialTheme.typography.titleSmall,
                                color = DroidDebColors.TextPrimary
                            )
                            StatusBadge(label = item.tier.label, color = badgeColor)
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "${item.model.params} · ~${item.model.sizeMb} MB · ${item.model.category}",
                            style = MaterialTheme.typography.bodySmall,
                            color = DroidDebColors.TextSecondary
                        )
                        Text(
                            text = "${item.reason} — ${item.model.summary}",
                            style = MaterialTheme.typography.bodySmall,
                            color = DroidDebColors.TextMuted
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    if (isCurrentRunning) {
                        CrimsonSecondaryButton(
                            text = "Stop",
                            onClick = onStopAi,
                            icon = Icons.Outlined.Stop
                        )
                    } else {
                        CrimsonPrimaryButton(
                            text = "Run",
                            onClick = { onStartModel(item.model.id) },
                            enabled = !state.isBusy,
                            icon = if (item.tier == AiFitTier.RECOMMENDED) Icons.Outlined.AutoAwesome else Icons.Outlined.PlayArrow
                        )
                    }
                }
                if (idx < evaluated.lastIndex) {
                    HorizontalDivider(color = DroidDebColors.BorderSubtle)
                }
            }
        }
    }
}
