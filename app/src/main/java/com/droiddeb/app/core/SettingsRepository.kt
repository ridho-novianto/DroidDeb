/*
 * Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
 * Proprietary & Source-Available License — see LICENSE and COPYRIGHT_NOTICE.md.
 */

package com.droiddeb.app.core

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.security.SecureRandom

class SettingsRepository(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val defaultNonRootPath = File(context.filesDir, "nonroot/rootfs").absolutePath

    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private fun load(): AppSettings {
        var token = prefs.getString(KEY_WEB_TOKEN, null)
        val migratedSimplePass = prefs.getBoolean(KEY_SIMPLE_WEB_PASS_V13, false)
        val autoTokenPattern = Regex("^[A-Z2-9]{4}-[A-Z2-9]{4}-[A-Z2-9]{4}$")
        if (token.isNullOrBlank() || (!migratedSimplePass && autoTokenPattern.matches(token))) {
            token = DEFAULT_WEB_PASSWORD
            prefs.edit()
                .putString(KEY_WEB_TOKEN, token)
                .putBoolean(KEY_SIMPLE_WEB_PASS_V13, true)
                .apply()
        } else if (!migratedSimplePass) {
            prefs.edit().putBoolean(KEY_SIMPLE_WEB_PASS_V13, true).apply()
        }
        return AppSettings(
            executionMode = ExecutionMode.fromCli(prefs.getString(KEY_EXECUTION_MODE, ExecutionMode.AUTO.cliValue)),
            debianSuite = prefs.getString(KEY_SUITE, "bookworm") ?: "bookworm",
            rootRootfsPath = prefs.getString(KEY_ROOT_ROOTFS, DEFAULT_ROOT_ROOTFS) ?: DEFAULT_ROOT_ROOTFS,
            nonRootRootfsPath = prefs.getString(KEY_NONROOT_ROOTFS, defaultNonRootPath) ?: defaultNonRootPath,
            rootSshPort = prefs.getInt(KEY_ROOT_SSH_PORT, 22).coerceIn(1, 65535),
            nonRootSshPort = prefs.getInt(KEY_NONROOT_SSH_PORT, 2222).coerceIn(1024, 65535),
            webControlPort = prefs.getInt(KEY_WEB_PORT, 8800).coerceIn(1024, 65535),
            webControlToken = token,
            wakeLockEnabled = prefs.getBoolean(KEY_WAKELOCK, true),
            desktopEnvironment = DesktopEnvironment.fromCli(
                prefs.getString(KEY_DESKTOP_ENV, DesktopEnvironment.XFCE4.cliValue)
            ),
            desktopUseTermuxX11 = prefs.getBoolean(KEY_DESKTOP_USE_TERMUX_X11, false),
            x11Display = prefs.getString(KEY_X11_DISPLAY, ":0") ?: ":0",
            pulseServer = prefs.getString(KEY_PULSE_SERVER, "127.0.0.1:4713") ?: "127.0.0.1:4713",
            containerUser = prefs.getString(KEY_CONTAINER_USER, "droiddeb") ?: "droiddeb",
            sshPassword = prefs.getString(KEY_SSH_PASSWORD, "droiddeb") ?: "droiddeb",
            rootSshLogin = prefs.getBoolean(KEY_ROOT_LOGIN, true),
            autoStartOnBoot = prefs.getBoolean(KEY_AUTO_START_BOOT, true)
        )
    }

    fun update(transform: (AppSettings) -> AppSettings): AppSettings {
        val next = transform(_settings.value)
        prefs.edit()
            .putString(KEY_EXECUTION_MODE, next.executionMode.cliValue)
            .putString(KEY_SUITE, next.debianSuite)
            .putString(KEY_ROOT_ROOTFS, next.rootRootfsPath)
            .putString(KEY_NONROOT_ROOTFS, next.nonRootRootfsPath)
            .putInt(KEY_ROOT_SSH_PORT, next.rootSshPort.coerceIn(1, 65535))
            .putInt(KEY_NONROOT_SSH_PORT, next.nonRootSshPort.coerceIn(1024, 65535))
            .putInt(KEY_WEB_PORT, next.webControlPort.coerceIn(1024, 65535))
            .putString(KEY_WEB_TOKEN, next.webControlToken)
            .putBoolean(KEY_WAKELOCK, next.wakeLockEnabled)
            .putString(KEY_DESKTOP_ENV, next.desktopEnvironment.cliValue)
            .putBoolean(KEY_DESKTOP_USE_TERMUX_X11, next.desktopUseTermuxX11)
            .putString(KEY_X11_DISPLAY, next.x11Display)
            .putString(KEY_PULSE_SERVER, next.pulseServer)
            .putString(KEY_CONTAINER_USER, next.containerUser)
            .putString(KEY_SSH_PASSWORD, next.sshPassword)
            .putBoolean(KEY_ROOT_LOGIN, next.rootSshLogin)
            .putBoolean(KEY_AUTO_START_BOOT, next.autoStartOnBoot)
            .apply()
        _settings.value = next
        return next
    }

    fun regenerateToken(): String {
        val fresh = generateSecureToken()
        update { it.copy(webControlToken = fresh) }
        return fresh
    }

    companion object {
        private const val PREFS_NAME = "droiddeb_settings"
        private const val KEY_EXECUTION_MODE = "execution_mode"
        private const val KEY_SUITE = "debian_suite"
        private const val KEY_ROOT_ROOTFS = "root_rootfs"
        private const val KEY_NONROOT_ROOTFS = "nonroot_rootfs"
        private const val KEY_ROOT_SSH_PORT = "root_ssh_port"
        private const val KEY_NONROOT_SSH_PORT = "nonroot_ssh_port"
        private const val KEY_WEB_PORT = "web_control_port"
        private const val KEY_WEB_TOKEN = "web_control_token"
        private const val KEY_WAKELOCK = "wakelock_enabled"
        private const val KEY_DESKTOP_ENV = "desktop_env"
        private const val KEY_DESKTOP_USE_TERMUX_X11 = "desktop_use_termux_x11"
        private const val KEY_X11_DISPLAY = "x11_display"
        private const val KEY_PULSE_SERVER = "pulse_server"
        private const val KEY_CONTAINER_USER = "container_user"
        private const val KEY_SSH_PASSWORD = "ssh_password"
        private const val KEY_ROOT_LOGIN = "root_ssh_login"
        private const val KEY_AUTO_START_BOOT = "auto_start_on_boot"
        private const val KEY_SIMPLE_WEB_PASS_V13 = "simple_web_pass_v13"
        const val DEFAULT_ROOT_ROOTFS = "/data/local/droiddeb/rootfs"
        const val DEFAULT_SSH_PASSWORD = "droiddeb"
        const val DEFAULT_WEB_PASSWORD = "droiddeb"

        private val TOKEN_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789".toCharArray()

        fun generateSecureToken(length: Int = 12): String {
            val random = SecureRandom()
            return buildString(length + 2) {
                for (i in 0 until length) {
                    if (i > 0 && i % 4 == 0) append('-')
                    append(TOKEN_ALPHABET[random.nextInt(TOKEN_ALPHABET.size)])
                }
            }
        }

        /** Read boot settings without constructing the full repository (used by BootReceiver). */
        fun isAutoStartOnBootEnabled(context: Context): Boolean =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_AUTO_START_BOOT, true)
    }
}
