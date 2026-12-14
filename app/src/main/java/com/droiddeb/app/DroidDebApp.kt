/*
 * Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
 * Proprietary & Source-Available License — see LICENSE and COPYRIGHT_NOTICE.md.
 */

package com.droiddeb.app

import android.app.Application
import com.droiddeb.app.core.CommandRunner
import com.droiddeb.app.core.ContainerEngine
import com.droiddeb.app.core.CopyrightInfo
import com.droiddeb.app.core.HardwareConnectivityMonitor
import com.droiddeb.app.core.IntegrityChecker
import com.droiddeb.app.core.LogStore
import com.droiddeb.app.core.RootfsInstaller
import com.droiddeb.app.core.SettingsRepository
import com.droiddeb.app.core.SystemMetricsCollector
import com.droiddeb.app.service.DroidDebForegroundService

class AppContainer(app: Application) {
    val logStore = LogStore()
    val settingsRepository = SettingsRepository(app)
    val commandRunner = CommandRunner(logStore)
    val integrityChecker = IntegrityChecker(app)
    val hardwareMonitor = HardwareConnectivityMonitor(app)
    val metricsCollector = SystemMetricsCollector(app)
    val rootfsInstaller = RootfsInstaller(app, commandRunner, logStore)
    val containerEngine = ContainerEngine(
        context = app,
        settingsRepository = settingsRepository,
        commandRunner = commandRunner,
        logStore = logStore,
        integrityChecker = integrityChecker,
        rootfsInstaller = rootfsInstaller
    )

    init {
        DroidDebForegroundService.ensureNotificationChannel(app)
        containerEngine.ensureScriptsDeployed()
        logStore.info("DroidDeb", "${CopyrightInfo.PRODUCT_NAME} v1.5.2 initialized — ${CopyrightInfo.NOTICE_LINE}")
    }
}

class DroidDebApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
