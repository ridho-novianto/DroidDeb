/*
 * Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
 * Proprietary & Source-Available License — see LICENSE and COPYRIGHT_NOTICE.md.
 */

package com.droiddeb.app

import com.droiddeb.app.core.AiFitTier
import com.droiddeb.app.core.AppSettings
import com.droiddeb.app.core.CommandRunner
import com.droiddeb.app.core.CopyrightInfo
import com.droiddeb.app.core.ExecutionMode
import com.droiddeb.app.core.HardwareConnectivityMonitor
import com.droiddeb.app.core.IntegrityChecker
import com.droiddeb.app.core.LocalAiCatalog
import com.droiddeb.app.core.NavSection
import com.droiddeb.app.core.ResolvedBackend
import com.droiddeb.app.core.RootfsInstaller
import com.droiddeb.app.core.SettingsRepository
import com.droiddeb.app.core.ShellTarget
import com.droiddeb.app.core.SystemMetricsCollector
import com.droiddeb.app.core.SystemTelemetry
import com.droiddeb.app.core.TelemetryHistory
import com.droiddeb.app.web.EmbeddedWebControlServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DroidDebCoreTest {

    @Test
    fun copyrightMetadataMatchesOwnerAndYear() {
        assertEquals("Muhammad Slamet Ridho Novianto", CopyrightInfo.OWNER_NAME)
        assertEquals("2026", CopyrightInfo.YEAR)
        assertTrue(CopyrightInfo.NOTICE_LINE.contains("2026"))
        assertTrue(CopyrightInfo.NOTICE_LINE.contains("Muhammad Slamet Ridho Novianto"))
    }

    @Test
    fun settingsSeparateRootNonRootAndDebianSuites() {
        val settings = AppSettings(
            debianSuite = "bookworm",
            rootRootfsPath = "/data/local/droiddeb/rootfs",
            nonRootRootfsPath = "/data/user/0/com.droiddeb.app/files/nonroot/rootfs",
            rootSshPort = 22,
            nonRootSshPort = 2222
        )
        assertEquals("/data/local/droiddeb/rootfs-bookworm", settings.effectiveRootfsPath(ResolvedBackend.ROOT, "bookworm"))
        assertEquals("/data/local/droiddeb/rootfs-trixie", settings.effectiveRootfsPath(ResolvedBackend.ROOT, "trixie"))
        assertEquals("/data/user/0/com.droiddeb.app/files/nonroot/rootfs-bookworm", settings.effectiveRootfsPath(ResolvedBackend.NON_ROOT, "bookworm"))
        assertEquals(22, settings.effectiveSshPort(ResolvedBackend.ROOT))
        assertEquals(2222, settings.effectiveSshPort(ResolvedBackend.NON_ROOT))
    }

    @Test
    fun constantTimeTokenComparisonWorks() {
        assertTrue(IntegrityChecker.constantTimeEquals("ABCD-1234-EFGH", "ABCD-1234-EFGH"))
        assertFalse(IntegrityChecker.constantTimeEquals("ABCD-1234-EFGH", "ABCD-1234-EFGX"))
        assertFalse(IntegrityChecker.constantTimeEquals("short", "much-longer-token"))
    }

    @Test
    fun generatedTokensHaveExpectedFormatAndEntropy() {
        val t1 = SettingsRepository.generateSecureToken()
        val t2 = SettingsRepository.generateSecureToken()
        assertEquals(14, t1.length) // XXXX-XXXX-XXXX
        assertNotEquals(t1, t2)
    }

    @Test
    fun shellEscapeHandlesQuotesAndSpacesSafely() {
        assertEquals("simple-arg_1.0", CommandRunner.shellEscape("simple-arg_1.0"))
        assertEquals("'hello world'", CommandRunner.shellEscape("hello world"))
        assertEquals("'it'\"'\"'s safe'", CommandRunner.shellEscape("it's safe"))
    }

    @Test
    fun webControlJsonHelpersEscapeAndExtractFields() {
        val escaped = EmbeddedWebControlServer.jsonEscape("line1\n\"quoted\"\\end")
        assertEquals("line1\\n\\\"quoted\\\"\\\\end", escaped)

        val action = EmbeddedWebControlServer.extractJsonField("""{"action": "server_start"}""", "action")
        assertEquals("server_start", action)
    }

    @Test
    fun executionModeCliParsingDefaultsToAuto() {
        assertEquals(ExecutionMode.ROOT, ExecutionMode.fromCli("root"))
        assertEquals(ExecutionMode.NON_ROOT, ExecutionMode.fromCli("nonroot"))
        assertEquals(ExecutionMode.AUTO, ExecutionMode.fromCli("auto"))
        assertEquals(ExecutionMode.AUTO, ExecutionMode.fromCli("unknown"))
    }

    @Test
    fun navigationIncludesQuickShellAndNetworkHardware() {
        assertTrue(NavSection.entries.contains(NavSection.QUICK_SHELL))
        assertTrue(NavSection.entries.contains(NavSection.NETWORK_HARDWARE))
        assertTrue(NavSection.entries.contains(NavSection.SYSTEM))
        assertEquals(3, ShellTarget.entries.size)
    }

    @Test
    fun desktopDefaultsToBuiltInPhoneDisplay() {
        val defaults = AppSettings()
        assertFalse(defaults.desktopUseTermuxX11)
        assertEquals("droiddeb", defaults.sshPassword)
        assertEquals("droiddeb", SettingsRepository.DEFAULT_WEB_PASSWORD)
    }

    @Test
    fun telemetryHistoryRetainsBoundedSamples() {
        var hist = TelemetryHistory()
        for (i in 1..30) {
            hist = hist.append(SystemTelemetry(cpuLoadPercent = i.toFloat(), batteryPercent = 80), maxPoints = 24)
        }
        assertEquals(24, hist.cpu.size)
        assertEquals(30f, hist.cpu.last(), 0.01f)
    }

    @Test
    fun localAiRecommenderAdaptsToLowRamAnd8GbStorageDevices() {
        val lowEnd = LocalAiCatalog.evaluateForDevice(memoryTotalMb = 2048L, freeStorageGb = 1.2f, primaryAbi = "arm64-v8a")
        val smol = lowEnd.first { it.model.id == "smollm2-360m" }
        val big = lowEnd.first { it.model.id == "llama-3.2-3b" }
        assertEquals(AiFitTier.RECOMMENDED, smol.tier)
        assertEquals(AiFitTier.TOO_HEAVY, big.tier)

        val highEnd = LocalAiCatalog.evaluateForDevice(memoryTotalMb = 8192L, freeStorageGb = 25f, primaryAbi = "arm64-v8a")
        assertEquals(AiFitTier.RECOMMENDED, highEnd.first { it.model.id == "qwen2.5-coder-3b" }.tier)
    }

    @Test
    fun multiAbiMappingCoversAllAndroidProcessors() {
        assertEquals("arm64", SystemMetricsCollector.mapAndroidAbiToDebianArch("arm64-v8a"))
        assertEquals("armhf", SystemMetricsCollector.mapAndroidAbiToDebianArch("armeabi-v7a"))
        assertEquals("amd64", SystemMetricsCollector.mapAndroidAbiToDebianArch("x86_64"))
        assertEquals("i386", SystemMetricsCollector.mapAndroidAbiToDebianArch("x86"))
    }

    @Test
    fun tailscaleCgnatIpDetectionIsAccurate() {
        assertTrue(HardwareConnectivityMonitor.isTailscaleCgnatIp("100.64.0.1"))
        assertTrue(HardwareConnectivityMonitor.isTailscaleCgnatIp("100.101.42.9"))
        assertTrue(HardwareConnectivityMonitor.isTailscaleCgnatIp("100.127.255.254"))
        assertFalse(HardwareConnectivityMonitor.isTailscaleCgnatIp("100.63.1.1"))
        assertFalse(HardwareConnectivityMonitor.isTailscaleCgnatIp("192.168.1.10"))
    }

    @Test
    fun lxcIndexParserFindsDebian12And13Images() {
        val sample = """
            debian;bookworm;arm64;default;20261213_05:24;/images/debian/bookworm/arm64/default/20261213_05:24/
            debian;trixie;armhf;default;20261213_05:24;/images/debian/trixie/armhf/default/20261213_05:24/
        """.trimIndent()
        assertEquals(
            "/images/debian/bookworm/arm64/default/20261213_05:24/",
            RootfsInstaller.parseLxcImagePath(sample, "bookworm", "arm64")
        )
        assertEquals(
            "/images/debian/trixie/armhf/default/20261213_05:24/",
            RootfsInstaller.parseLxcImagePath(sample, "trixie", "armhf")
        )
    }

    @Test
    fun upsertGroupLineAddsAndroidNetworkGidsCleanly() {
        val lines = mutableListOf("root:x:0:")
        RootfsInstaller.upsertGroupLine(lines, "aid_inet", 3003, listOf("root", "_apt", "droiddeb"))
        RootfsInstaller.upsertGroupLine(lines, "aid_net_raw", 3004, listOf("root", "droiddeb"))
        assertTrue(lines.any { it == "aid_inet:x:3003:root,_apt,droiddeb" })
        assertTrue(lines.any { it == "aid_net_raw:x:3004:root,droiddeb" })
    }

    @Test
    fun defaultPasswordsAndAutoStartPolicyAreUserFriendly() {
        val defaults = AppSettings()
        assertEquals("droiddeb", defaults.sshPassword)
        assertEquals("droiddeb", SettingsRepository.DEFAULT_SSH_PASSWORD)
        assertEquals("droiddeb", SettingsRepository.DEFAULT_WEB_PASSWORD)
        assertTrue(defaults.rootSshLogin)
        assertTrue(defaults.autoStartOnBoot)
    }
}
