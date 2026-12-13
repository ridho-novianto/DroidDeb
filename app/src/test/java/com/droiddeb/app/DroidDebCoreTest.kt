/*
 * Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
 * Proprietary & Source-Available License — see LICENSE and COPYRIGHT_NOTICE.md.
 */

package com.droiddeb.app

import com.droiddeb.app.core.AppSettings
import com.droiddeb.app.core.CommandRunner
import com.droiddeb.app.core.CopyrightInfo
import com.droiddeb.app.core.ExecutionMode
import com.droiddeb.app.core.IntegrityChecker
import com.droiddeb.app.core.NavSection
import com.droiddeb.app.core.ResolvedBackend
import com.droiddeb.app.core.SettingsRepository
import com.droiddeb.app.core.ShellTarget
import com.droiddeb.app.core.SystemMetricsCollector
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
    fun settingsSeparateRootAndNonRootPathsAndPorts() {
        val settings = AppSettings(
            rootRootfsPath = "/data/local/droiddeb/rootfs",
            nonRootRootfsPath = "/data/user/0/com.droiddeb.app/files/nonroot/rootfs",
            rootSshPort = 22,
            nonRootSshPort = 2222
        )
        assertEquals("/data/local/droiddeb/rootfs", settings.effectiveRootfsPath(ResolvedBackend.ROOT))
        assertEquals("/data/user/0/com.droiddeb.app/files/nonroot/rootfs", settings.effectiveRootfsPath(ResolvedBackend.NON_ROOT))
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
    fun quickShellNavigationAndTargetsAreConfigured() {
        assertTrue(NavSection.entries.contains(NavSection.QUICK_SHELL))
        assertEquals(3, ShellTarget.entries.size)
        assertTrue(ShellTarget.entries.contains(ShellTarget.CONTAINER_USER))
        assertTrue(ShellTarget.entries.contains(ShellTarget.CONTAINER_ROOT))
        assertTrue(ShellTarget.entries.contains(ShellTarget.ANDROID_HOST))
    }

    @Test
    fun multiAbiMappingCoversAllAndroidProcessors() {
        assertEquals("arm64", SystemMetricsCollector.mapAndroidAbiToDebianArch("arm64-v8a"))
        assertEquals("armhf", SystemMetricsCollector.mapAndroidAbiToDebianArch("armeabi-v7a"))
        assertEquals("amd64", SystemMetricsCollector.mapAndroidAbiToDebianArch("x86_64"))
        assertEquals("i386", SystemMetricsCollector.mapAndroidAbiToDebianArch("x86"))
    }
}
