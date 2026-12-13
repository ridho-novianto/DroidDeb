/*
 * Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
 * Proprietary & Source-Available License — see LICENSE and COPYRIGHT_NOTICE.md.
 */

package com.droiddeb.app.ui.screens

import android.provider.Settings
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
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Usb
import androidx.compose.material.icons.outlined.VpnLock
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.droiddeb.app.core.DroidDebUiState
import com.droiddeb.app.ui.components.CopyableCommandBox
import com.droiddeb.app.ui.components.CrimsonCard
import com.droiddeb.app.ui.components.CrimsonPrimaryButton
import com.droiddeb.app.ui.components.CrimsonSecondaryButton
import com.droiddeb.app.ui.components.KeyValueRow
import com.droiddeb.app.ui.components.StatusBadge
import com.droiddeb.app.ui.theme.DroidDebColors
import com.droiddeb.app.ui.theme.DroidDebShapes

@Composable
fun NetworkHardwareScreen(
    state: DroidDebUiState,
    setupCommands: Map<String, String>,
    onRefresh: () -> Unit,
    onOpenTailscale: () -> Unit,
    onRequestUsbPermission: (String) -> Unit,
    onRequestBluetoothPermission: () -> Unit,
    onOpenAndroidSettings: (String) -> Unit
) {
    val hw = state.hardware
    val sshPort = state.settings.effectiveSshPort(state.resolvedBackend)

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // 1. Tailscale Mesh VPN Card
        CrimsonCard(
            title = "Tailscale Mesh VPN",
            subtitle = "Access SSH & Laptop Web Control securely from anywhere over Tailscale 100.x.y.z",
            trailing = {
                StatusBadge(
                    label = if (hw.tailscaleConnected) "CONNECTED" else if (hw.tailscaleInstalled) "READY" else "OFF",
                    color = if (hw.tailscaleConnected) DroidDebColors.StatusHealthy else DroidDebColors.StatusWarning
                )
            }
        ) {
            KeyValueRow(
                key = "Tailscale Android App",
                value = if (hw.tailscaleInstalled) "Installed (com.tailscale.ipn)" else "Not Installed"
            )
            KeyValueRow(
                key = "Tailscale Mesh IP",
                value = hw.tailscaleIp ?: "Disconnected",
                copyable = hw.tailscaleIp != null
            )

            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CrimsonPrimaryButton(
                    text = if (hw.tailscaleInstalled) "Open Tailscale App" else "Get Tailscale",
                    onClick = onOpenTailscale,
                    icon = Icons.Outlined.VpnLock,
                    modifier = Modifier.weight(1f)
                )
                CrimsonSecondaryButton(
                    text = "Scan",
                    onClick = onRefresh,
                    icon = Icons.Outlined.Refresh
                )
            }

            if (hw.tailscaleIp != null) {
                Spacer(Modifier.height(10.dp))
                CopyableCommandBox(
                    label = "SSH over Tailscale",
                    command = "ssh -p $sshPort ${state.settings.containerUser}@${hw.tailscaleIp}"
                )
                Spacer(Modifier.height(8.dp))
                CopyableCommandBox(
                    label = "Laptop Web Control over Tailscale",
                    command = "http://${hw.tailscaleIp}:${state.settings.webControlPort}"
                )
            }

            Spacer(Modifier.height(10.dp))
            CopyableCommandBox(
                label = "Optional: Tailscale Userspace Inside Container",
                command = setupCommands["tailscaleInstall"].orEmpty()
            )
        }

        // 2. USB & USB OTG Hardware Card
        CrimsonCard(
            title = "USB & USB OTG Peripherals",
            subtitle = "Detects USB OTG serial/storage/ethernet/HID devices & USB Tethering (Root binds /dev/bus/usb)",
            trailing = {
                StatusBadge(
                    label = if (hw.usbHostSupported) "OTG OK" else "NO OTG",
                    color = if (hw.usbHostSupported) DroidDebColors.StatusHealthy else DroidDebColors.StatusWarning
                )
            }
        ) {
            KeyValueRow(
                key = "USB Host / OTG Support",
                value = if (hw.usbHostSupported) "Supported" else "Not reported"
            )
            KeyValueRow(
                key = "USB Tethering IP (rndis0/usb0)",
                value = hw.usbTetheringIp ?: "Inactive",
                copyable = hw.usbTetheringIp != null
            )

            Spacer(Modifier.height(8.dp))
            if (hw.usbDevices.isEmpty()) {
                Text(
                    text = "No USB OTG devices attached right now. Plug in a USB OTG adapter (serial TTL, flash drive, Ethernet, keyboard/mouse) and tap Refresh.",
                    style = MaterialTheme.typography.bodySmall
                )
            } else {
                hw.usbDevices.forEach { dev ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(DroidDebShapes.Control)
                            .background(DroidDebColors.SurfaceElevated)
                            .border(1.dp, DroidDebColors.BorderSubtle, DroidDebShapes.Control)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(text = dev.displayName, style = MaterialTheme.typography.titleSmall)
                            Text(
                                text = String.format("VID:PID %04X:%04X • %d iface(s)", dev.vendorId, dev.productId, dev.interfaceCount),
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        if (dev.hasPermission) {
                            StatusBadge(label = "GRANTED", color = DroidDebColors.StatusHealthy)
                        } else {
                            CrimsonPrimaryButton(
                                text = "Grant",
                                onClick = { onRequestUsbPermission(dev.deviceName) },
                                icon = Icons.Outlined.Usb
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                }
            }

            Spacer(Modifier.height(8.dp))
            CopyableCommandBox(
                label = "USB Cable Mode (Laptop ADB Port Forward — No Wi-Fi Needed)",
                command = setupCommands["adbUsbForward"].orEmpty()
            )
        }

        // 3. Wi-Fi Card
        CrimsonCard(
            title = "Wi-Fi & Local Network",
            subtitle = "Manage Wi-Fi connection and local LAN address",
            trailing = {
                StatusBadge(
                    label = if (hw.wifiConnected) "CONNECTED" else "OFF",
                    color = if (hw.wifiConnected) DroidDebColors.StatusHealthy else DroidDebColors.StatusError
                )
            }
        ) {
            KeyValueRow(key = "Wi-Fi IPv4", value = hw.wifiIp ?: "Not connected", copyable = hw.wifiIp != null)
            Spacer(Modifier.height(8.dp))
            CrimsonSecondaryButton(
                text = "Open Android Wi-Fi Settings",
                onClick = { onOpenAndroidSettings(Settings.ACTION_WIFI_SETTINGS) },
                icon = Icons.Outlined.Wifi,
                modifier = Modifier.fillMaxWidth()
            )
        }

        // 4. Bluetooth Card (Android 8–15 compatible)
        CrimsonCard(
            title = "Bluetooth Peripherals & PAN",
            subtitle = "Use Bluetooth keyboards, mice, audio (PulseAudio), or Bluetooth tethering",
            trailing = {
                StatusBadge(
                    label = if (hw.bluetoothEnabled) "ON" else "OFF",
                    color = if (hw.bluetoothEnabled) DroidDebColors.StatusHealthy else DroidDebColors.StatusWarning
                )
            }
        ) {
            KeyValueRow(key = "Bluetooth Adapter", value = if (hw.bluetoothSupported) (if (hw.bluetoothEnabled) "Enabled" else "Disabled") else "Unavailable")
            KeyValueRow(key = "Bluetooth PAN IP", value = hw.bluetoothPanIp ?: "Inactive", copyable = hw.bluetoothPanIp != null)

            if (!hw.bluetoothPermissionGranted) {
                Spacer(Modifier.height(8.dp))
                CrimsonPrimaryButton(
                    text = "Grant Bluetooth Permission (Android 12+)",
                    onClick = onRequestBluetoothPermission,
                    icon = Icons.Outlined.Bluetooth,
                    modifier = Modifier.fillMaxWidth()
                )
            } else if (hw.pairedBluetoothDevices.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(text = "Paired Devices (${hw.pairedBluetoothDevices.size})", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(4.dp))
                hw.pairedBluetoothDevices.take(6).forEach { bt ->
                    KeyValueRow(key = bt.name, value = bt.address)
                }
            }

            Spacer(Modifier.height(8.dp))
            CrimsonSecondaryButton(
                text = "Open Android Bluetooth Settings",
                onClick = { onOpenAndroidSettings(Settings.ACTION_BLUETOOTH_SETTINGS) },
                icon = Icons.Outlined.Settings,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
