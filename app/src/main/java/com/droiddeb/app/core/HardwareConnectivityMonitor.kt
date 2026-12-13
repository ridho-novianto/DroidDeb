/*
 * Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
 * Proprietary & Source-Available License — see LICENSE and COPYRIGHT_NOTICE.md.
 */

package com.droiddeb.app.core

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import androidx.core.content.ContextCompat
import java.net.Inet4Address
import java.net.NetworkInterface

data class UsbOtgDeviceInfo(
    val deviceName: String,
    val displayName: String,
    val vendorId: Int,
    val productId: Int,
    val hasPermission: Boolean,
    val interfaceCount: Int
)

data class BluetoothDeviceSummary(
    val name: String,
    val address: String
)

data class HardwareConnectivityState(
    val wifiConnected: Boolean = false,
    val wifiIp: String? = null,
    val tailscaleInstalled: Boolean = false,
    val tailscaleConnected: Boolean = false,
    val tailscaleIp: String? = null,
    val usbHostSupported: Boolean = false,
    val usbTetheringIp: String? = null,
    val usbDevices: List<UsbOtgDeviceInfo> = emptyList(),
    val bluetoothSupported: Boolean = false,
    val bluetoothEnabled: Boolean = false,
    val bluetoothPermissionGranted: Boolean = false,
    val bluetoothPanIp: String? = null,
    val pairedBluetoothDevices: List<BluetoothDeviceSummary> = emptyList()
)

class HardwareConnectivityMonitor(private val context: Context) {

    fun collect(): HardwareConnectivityState {
        val interfaces = inspectNetworkInterfaces()
        val wifiConnected = isWifiTransportActive() || interfaces.wifiIp != null
        val tailscaleInstalled = isPackageInstalled("com.tailscale.ipn")
        val usbHostSupported = context.packageManager.hasSystemFeature(PackageManager.FEATURE_USB_HOST)
        val usbDevices = inspectUsbDevices()
        val btState = inspectBluetooth()

        return HardwareConnectivityState(
            wifiConnected = wifiConnected,
            wifiIp = interfaces.wifiIp,
            tailscaleInstalled = tailscaleInstalled,
            tailscaleConnected = interfaces.tailscaleIp != null,
            tailscaleIp = interfaces.tailscaleIp,
            usbHostSupported = usbHostSupported,
            usbTetheringIp = interfaces.usbTetherIp,
            usbDevices = usbDevices,
            bluetoothSupported = btState.supported,
            bluetoothEnabled = btState.enabled,
            bluetoothPermissionGranted = btState.permissionGranted,
            bluetoothPanIp = interfaces.btPanIp,
            pairedBluetoothDevices = btState.paired
        )
    }

    fun requestUsbPermission(deviceName: String): Boolean {
        val usbManager = context.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return false
        val device: UsbDevice = usbManager.deviceList.values.firstOrNull { it.deviceName == deviceName } ?: return false
        if (usbManager.hasPermission(device)) return true

        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val pi = PendingIntent.getBroadcast(
            context,
            device.deviceId,
            Intent(ACTION_USB_PERMISSION).setPackage(context.packageName),
            flags
        )
        usbManager.requestPermission(device, pi)
        return true
    }

    fun launchAppPackage(packageName: String): Boolean {
        return try {
            val intent = context.packageManager.getLaunchIntentForPackage(packageName) ?: return false
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun isPackageInstalled(pkg: String): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(pkg, 0)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun isWifiTransportActive(): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
            val active = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(active) ?: return false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        } catch (_: Exception) {
            false
        }
    }

    private fun inspectUsbDevices(): List<UsbOtgDeviceInfo> {
        return try {
            val usbManager = context.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return emptyList()
            usbManager.deviceList.values.map { dev ->
                val product = runCatching { dev.productName }.getOrNull()?.takeIf { it.isNotBlank() }
                val mfg = runCatching { dev.manufacturerName }.getOrNull()?.takeIf { it.isNotBlank() }
                val title = listOfNotNull(mfg, product).joinToString(" ").ifBlank {
                    "USB Device (${String.format("%04X:%04X", dev.vendorId, dev.productId)})"
                }
                UsbOtgDeviceInfo(
                    deviceName = dev.deviceName,
                    displayName = title,
                    vendorId = dev.vendorId,
                    productId = dev.productId,
                    hasPermission = usbManager.hasPermission(dev),
                    interfaceCount = dev.interfaceCount
                )
            }.sortedBy { it.displayName }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private data class BtSnapshot(
        val supported: Boolean,
        val enabled: Boolean,
        val permissionGranted: Boolean,
        val paired: List<BluetoothDeviceSummary>
    )

    @SuppressLint("MissingPermission")
    private fun inspectBluetooth(): BtSnapshot {
        val supported = context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH)
        if (!supported) return BtSnapshot(false, false, false, emptyList())

        val hasConnectPerm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

        val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter: BluetoothAdapter? = btManager?.adapter
        if (adapter == null) return BtSnapshot(true, false, hasConnectPerm, emptyList())

        val enabled = runCatching { adapter.isEnabled }.getOrDefault(false)
        val paired = if (enabled && hasConnectPerm) {
            runCatching {
                adapter.bondedDevices.orEmpty().map { dev ->
                    BluetoothDeviceSummary(
                        name = dev.name?.ifBlank { "Unnamed BT Device" } ?: "Unnamed BT Device",
                        address = dev.address ?: "-"
                    )
                }.sortedBy { it.name }
            }.getOrDefault(emptyList())
        } else {
            emptyList()
        }

        return BtSnapshot(true, enabled, hasConnectPerm, paired)
    }

    private data class InterfaceSnapshot(
        val wifiIp: String?,
        val tailscaleIp: String?,
        val usbTetherIp: String?,
        val btPanIp: String?
    )

    private fun inspectNetworkInterfaces(): InterfaceSnapshot {
        var wifiIp: String? = null
        var tailscaleIp: String? = null
        var usbTetherIp: String? = null
        var btPanIp: String? = null

        try {
            val ifaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            for (iface in ifaces) {
                if (!iface.isUp || iface.isLoopback) continue
                val name = iface.name.lowercase()
                for (addr in iface.inetAddresses.toList()) {
                    if (addr !is Inet4Address || addr.isLoopbackAddress) continue
                    val ip = addr.hostAddress ?: continue
                    when {
                        isTailscaleCgnatIp(ip) || name.startsWith("tailscale") -> {
                            if (tailscaleIp == null) tailscaleIp = ip
                        }
                        name.startsWith("rndis") || name.startsWith("usb") || name.startsWith("ncm") -> {
                            if (usbTetherIp == null) usbTetherIp = ip
                        }
                        name.startsWith("bt-pan") || name.startsWith("bnep") -> {
                            if (btPanIp == null) btPanIp = ip
                        }
                        name.startsWith("wlan") || name.startsWith("eth") || name.startsWith("ap") -> {
                            if (wifiIp == null) wifiIp = ip
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }

        return InterfaceSnapshot(
            wifiIp = wifiIp,
            tailscaleIp = tailscaleIp,
            usbTetherIp = usbTetherIp,
            btPanIp = btPanIp
        )
    }

    companion object {
        const val ACTION_USB_PERMISSION = "com.droiddeb.app.USB_PERMISSION"

        /**
         * Tailscale uses RFC 6598 CGNAT range 100.64.0.0/10 (100.64.0.0 – 100.127.255.255).
         */
        fun isTailscaleCgnatIp(ip: String): Boolean {
            val parts = ip.split(".")
            if (parts.size != 4) return false
            val first = parts[0].toIntOrNull() ?: return false
            val second = parts[1].toIntOrNull() ?: return false
            return first == 100 && second in 64..127
        }
    }
}
