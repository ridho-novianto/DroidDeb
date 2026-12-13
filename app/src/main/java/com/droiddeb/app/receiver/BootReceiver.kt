/*
 * Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
 * Proprietary & Source-Available License — see LICENSE and COPYRIGHT_NOTICE.md.
 */

package com.droiddeb.app.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.droiddeb.app.core.SettingsRepository
import com.droiddeb.app.service.DroidDebForegroundService

/**
 * Starts the DroidDeb Mobile Server (ForegroundService + sshd) automatically after
 * the device boots (or after an app update) when the user enabled the
 * "Auto-start on boot" toggle. Root access is requested through the normal su
 * backend exactly like a manual "Start Mobile Server" tap.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        when (action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            "android.intent.action.QUICKBOOT_POWERON",
            "com.htc.intent.action.QUICKBOOT_POWERON" -> Unit
            else -> return
        }

        if (!SettingsRepository.isAutoStartOnBootEnabled(context)) return

        runCatching { DroidDebForegroundService.startServer(context) }
    }
}
