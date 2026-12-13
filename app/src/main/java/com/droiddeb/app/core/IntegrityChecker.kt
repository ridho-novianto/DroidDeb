/*
 * Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
 * Proprietary & Source-Available License — see LICENSE and COPYRIGHT_NOTICE.md.
 */

package com.droiddeb.app.core

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import com.droiddeb.app.BuildConfig
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

class IntegrityChecker(private val context: Context) {

    fun inspect(scriptsDir: File): IntegrityReport {
        val pm = context.packageManager
        val pkgName = context.packageName
        val appInfo = context.applicationInfo
        val isDebug = (appInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

        val certSha = readSigningCertSha256(pm, pkgName)
        val expectedSha = BuildConfig.EXPECTED_RELEASE_CERT_SHA256.trim().uppercase()
        val apkSha = sha256File(File(appInfo.sourceDir))
        val scriptSha = computeScriptsDigest(scriptsDir)

        val verified = when {
            expectedSha.isBlank() -> !isDebug && certSha != UNAVAILABLE
            else -> constantTimeEquals(certSha.uppercase(), expectedSha)
        }

        val summary = when {
            isDebug -> "Debug build active (release keystore fingerprint check bypassed in debug)."
            expectedSha.isBlank() -> "Release signed, but EXPECTED_RELEASE_CERT_SHA256 was not pinned at build time."
            verified -> "APK signing certificate matches expected release SHA-256."
            else -> "WARNING: APK signing certificate differs from expected release SHA-256!"
        }

        return IntegrityReport(
            packageName = pkgName,
            versionName = BuildConfig.VERSION_NAME,
            isDebugBuild = isDebug,
            signingCertSha256 = certSha,
            expectedCertSha256 = expectedSha.ifBlank { "Not pinned (configure keystore.properties)" },
            signatureVerified = verified,
            apkFileSha256 = apkSha,
            scriptBundleSha256 = scriptSha,
            statusSummary = summary
        )
    }

    @Suppress("DEPRECATION")
    private fun readSigningCertSha256(pm: PackageManager, pkgName: String): String {
        return try {
            val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val info = pm.getPackageInfo(pkgName, PackageManager.GET_SIGNING_CERTIFICATES)
                val signingInfo = info.signingInfo
                if (signingInfo == null) {
                    emptyArray()
                } else if (signingInfo.hasMultipleSigners()) {
                    signingInfo.apkContentsSigners
                } else {
                    signingInfo.signingCertificateHistory
                }
            } else {
                val info = pm.getPackageInfo(pkgName, PackageManager.GET_SIGNATURES)
                info.signatures ?: emptyArray()
            }
            val first = signatures.firstOrNull() ?: return UNAVAILABLE
            sha256Bytes(first.toByteArray())
        } catch (_: Exception) {
            UNAVAILABLE
        }
    }

    private fun computeScriptsDigest(scriptsDir: File): String {
        if (!scriptsDir.isDirectory) return UNAVAILABLE
        val files = scriptsDir.listFiles()?.filter { it.isFile }?.sortedBy { it.name }.orEmpty()
        if (files.isEmpty()) return UNAVAILABLE
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            for (file in files) {
                digest.update(file.name.toByteArray(Charsets.UTF_8))
                FileInputStream(file).use { input ->
                    val buf = ByteArray(8192)
                    var read: Int
                    while (input.read(buf).also { read = it } != -1) {
                        digest.update(buf, 0, read)
                    }
                }
            }
            toHex(digest.digest())
        } catch (_: Exception) {
            UNAVAILABLE
        }
    }

    companion object {
        private const val UNAVAILABLE = "UNAVAILABLE"

        fun sha256File(file: File): String {
            if (!file.isFile || !file.canRead()) return UNAVAILABLE
            return try {
                val digest = MessageDigest.getInstance("SHA-256")
                FileInputStream(file).use { input ->
                    val buf = ByteArray(16384)
                    var read: Int
                    while (input.read(buf).also { read = it } != -1) {
                        digest.update(buf, 0, read)
                    }
                }
                toHex(digest.digest())
            } catch (_: Exception) {
                UNAVAILABLE
            }
        }

        fun sha256Bytes(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            return toHex(digest)
        }

        fun constantTimeEquals(a: String, b: String): Boolean {
            val ab = a.toByteArray(Charsets.UTF_8)
            val bb = b.toByteArray(Charsets.UTF_8)
            return MessageDigest.isEqual(ab, bb)
        }

        private fun toHex(bytes: ByteArray): String =
            bytes.joinToString("") { "%02X".format(it) }
    }
}
