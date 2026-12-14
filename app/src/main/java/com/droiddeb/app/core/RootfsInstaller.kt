/*
 * Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
 * Proprietary & Source-Available License — see LICENSE and COPYRIGHT_NOTICE.md.
 */

package com.droiddeb.app.core

import android.content.Context
import android.net.Uri
import android.system.Os
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

class RootfsInstaller(
    private val context: Context,
    private val commandRunner: CommandRunner,
    private val logStore: LogStore
) {
    suspend fun downloadAndInstall(
        suite: String,
        debianArch: String,
        targetRootfsPath: String,
        asRoot: Boolean,
        defaultUser: String,
        onProgress: (RootfsInstallProgress) -> Unit
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            onProgress(RootfsInstallProgress(true, "Resolving official Debian $suite ($debianArch) image...", 0.05f))
            logStore.info("RootfsInstaller", "Fetching LinuxContainers index for debian/$suite/$debianArch...")

            val indexText = downloadText(LXC_INDEX_URL)
            val resolvedArch = resolveAvailableArch(debianArch)
            val relativePath = parseLxcImagePath(indexText, suite, resolvedArch)
                ?: return@withContext Result.failure(
                    IllegalStateException("Debian $suite ($resolvedArch) image not found in LinuxContainers index.")
                )

            val tarballUrl = "$LXC_BASE_URL${relativePath.trimEnd('/')}/rootfs.tar.xz"
            logStore.info("RootfsInstaller", "Resolved official image: $tarballUrl")

            val cacheTarball = File(context.cacheDir, "debian-$suite-$resolvedArch-rootfs.tar.xz")
            downloadFileWithProgress(tarballUrl, cacheTarball) { dlProgress, mbDone, mbTotal ->
                val detail = if (mbTotal > 0f) {
                    String.format("%.1f / %.1f MB", mbDone, mbTotal)
                } else {
                    String.format("%.1f MB downloaded", mbDone)
                }
                onProgress(
                    RootfsInstallProgress(
                        inProgress = true,
                        stage = "Downloading Debian $suite ($resolvedArch)...",
                        progress = 0.08f + (dlProgress * 0.52f),
                        detail = detail
                    )
                )
            }

            val installResult = extractAndConfigure(
                archiveFile = cacheTarball,
                fileNameHint = cacheTarball.name,
                suite = suite,
                debianArch = resolvedArch,
                targetRootfsPath = targetRootfsPath,
                asRoot = asRoot,
                defaultUser = defaultUser,
                onProgress = onProgress
            )
            cacheTarball.delete()
            installResult
        } catch (e: Exception) {
            logStore.error("RootfsInstaller", "Install failed: ${e.message}")
            Result.failure(e)
        } finally {
            onProgress(RootfsInstallProgress(inProgress = false))
        }
    }

    suspend fun importLocalTarball(
        uri: Uri,
        suite: String,
        debianArch: String,
        targetRootfsPath: String,
        asRoot: Boolean,
        defaultUser: String,
        onProgress: (RootfsInstallProgress) -> Unit
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            onProgress(RootfsInstallProgress(true, "Reading selected tarball...", 0.1f))
            val nameHint = uri.lastPathSegment ?: "rootfs.tar.xz"
            val ext = if (nameHint.endsWith(".gz", ignoreCase = true) || nameHint.endsWith(".tgz", ignoreCase = true)) {
                ".tar.gz"
            } else {
                ".tar.xz"
            }
            val tempArchive = File(context.cacheDir, "import-$suite$ext")
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(tempArchive).use { output ->
                    input.copyTo(output, bufferSize = 32768)
                }
            } ?: return@withContext Result.failure(IllegalStateException("Cannot open selected file URI"))

            val result = extractAndConfigure(
                archiveFile = tempArchive,
                fileNameHint = nameHint,
                suite = suite,
                debianArch = debianArch,
                targetRootfsPath = targetRootfsPath,
                asRoot = asRoot,
                defaultUser = defaultUser,
                onProgress = onProgress
            )
            tempArchive.delete()
            result
        } catch (e: Exception) {
            logStore.error("RootfsInstaller", "Local tarball import failed: ${e.message}")
            Result.failure(e)
        } finally {
            onProgress(RootfsInstallProgress(inProgress = false))
        }
    }

    suspend fun applyAndroidCompatNative(
        rootfsPath: String,
        suite: String,
        debianArch: String,
        defaultUser: String,
        asRoot: Boolean
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            if (asRoot) {
                applyCompatAsRoot(rootfsPath, suite, debianArch, defaultUser)
            } else {
                applyCompatDirect(File(rootfsPath), suite, debianArch, defaultUser)
            }
            logStore.info("RootfsInstaller", "Android compatibility layer applied to $rootfsPath")
            Result.success("Android compatibility layer applied to $rootfsPath")
        } catch (e: Exception) {
            logStore.error("RootfsInstaller", "Failed applying Android compat layer: ${e.message}")
            Result.failure(e)
        }
    }

    private suspend fun extractAndConfigure(
        archiveFile: File,
        fileNameHint: String,
        suite: String,
        debianArch: String,
        targetRootfsPath: String,
        asRoot: Boolean,
        defaultUser: String,
        onProgress: (RootfsInstallProgress) -> Unit
    ): Result<String> {
        onProgress(
            RootfsInstallProgress(
                inProgress = true,
                stage = "Extracting Debian $suite rootfs...",
                progress = 0.65f,
                detail = "Unpacking filesystem & symlinks"
            )
        )

        if (asRoot) {
            // In Root mode extract cleanly to staging dir (writable by app), then move to /data/local/droiddeb/
            val stagingDir = File(context.cacheDir, "staging-rootfs-$suite")
            if (stagingDir.exists()) stagingDir.deleteRecursively()
            stagingDir.mkdirs()

            extractTarArchive(archiveFile, fileNameHint, stagingDir) { filesExtracted ->
                if (filesExtracted % 400 == 0) {
                    onProgress(
                        RootfsInstallProgress(
                            inProgress = true,
                            stage = "Extracting Debian $suite rootfs...",
                            progress = 0.72f,
                            detail = "$filesExtracted entries extracted"
                        )
                    )
                }
            }
            applyCompatDirect(stagingDir, suite, debianArch, defaultUser)

            onProgress(RootfsInstallProgress(true, "Deploying rootfs to $targetRootfsPath (Root)...", 0.90f))
            val escTarget = CommandRunner.shellEscape(targetRootfsPath)
            val escStage = CommandRunner.shellEscape(stagingDir.absolutePath)
            val moveRes = commandRunner.run(
                command = listOf(
                    "sh", "-c",
                    "rm -rf $escTarget && mkdir -p $escTarget && cp -a $escStage/. $escTarget/ && rm -rf $escStage"
                ),
                asRoot = true,
                timeoutSeconds = 180L
            )
            if (!moveRes.isSuccess) {
                return Result.failure(IllegalStateException("Root deploy failed: ${moveRes.stderr}"))
            }
            onProgress(RootfsInstallProgress(true, "Normalizing ownership & permissions...", 0.94f))
            normalizeRootfsAsRoot(targetRootfsPath, defaultUser)
        } else {
            val targetDir = File(targetRootfsPath)
            targetDir.mkdirs()
            extractTarArchive(archiveFile, fileNameHint, targetDir) { filesExtracted ->
                if (filesExtracted % 400 == 0) {
                    onProgress(
                        RootfsInstallProgress(
                            inProgress = true,
                            stage = "Extracting Debian $suite rootfs...",
                            progress = 0.75f,
                            detail = "$filesExtracted entries extracted"
                        )
                    )
                }
            }
            onProgress(RootfsInstallProgress(true, "Applying Android compatibility layer...", 0.92f))
            applyCompatDirect(targetDir, suite, debianArch, defaultUser)
            normalizeNonRootPermissions(targetDir, defaultUser)
        }

        onProgress(RootfsInstallProgress(true, "Debian $suite ready!", 1.0f))
        logStore.info("RootfsInstaller", "Debian $suite ($debianArch) installed at $targetRootfsPath")
        return Result.success("Debian $suite ($debianArch) installed successfully.")
    }

    private fun extractTarArchive(
        archiveFile: File,
        fileNameHint: String,
        destDir: File,
        onEntryCount: (Int) -> Unit
    ) {
        val canonicalDest = destDir.canonicalPath
        FileInputStream(archiveFile).use { fis ->
            BufferedInputStream(fis, 32768).use { bis ->
                val decompressed: InputStream = when {
                    fileNameHint.endsWith(".xz", ignoreCase = true) -> XZCompressorInputStream(bis)
                    fileNameHint.endsWith(".gz", ignoreCase = true) ||
                        fileNameHint.endsWith(".tgz", ignoreCase = true) -> GzipCompressorInputStream(bis)
                    else -> {
                        // Detect magic bytes: XZ = FD 37 7A 58 5A 00, GZ = 1F 8B
                        bis.mark(8)
                        val header = ByteArray(6)
                        val read = bis.read(header)
                        bis.reset()
                        when {
                            read >= 6 && header[0] == 0xFD.toByte() && header[1] == 0x37.toByte() -> XZCompressorInputStream(bis)
                            read >= 2 && header[0] == 0x1F.toByte() && header[1] == 0x8B.toByte() -> GzipCompressorInputStream(bis)
                            else -> bis
                        }
                    }
                }

                TarArchiveInputStream(decompressed).use { tarIn ->
                    var count = 0
                    val buf = ByteArray(32768)
                    while (true) {
                        val entry = tarIn.nextEntry ?: break
                        val cleanName = entry.name.trimStart('/').removePrefix("./")
                        if (cleanName.isBlank() || cleanName == ".") continue

                        val outFile = File(destDir, cleanName)
                        val outCanonical = outFile.canonicalPath
                        if (!outCanonical.startsWith(canonicalDest)) continue // Zip-Slip protection

                        when {
                            entry.isDirectory -> {
                                outFile.mkdirs()
                                runCatching { Os.chmod(outFile.absolutePath, 493) } // 0755
                            }
                            entry.isSymbolicLink -> {
                                outFile.parentFile?.let { p ->
                                    p.mkdirs()
                                    runCatching { Os.chmod(p.absolutePath, 493) }
                                }
                                runCatching { Os.remove(outFile.absolutePath) }
                                runCatching { Os.symlink(entry.linkName, outFile.absolutePath) }
                            }
                            entry.isLink -> {
                                outFile.parentFile?.let { p ->
                                    p.mkdirs()
                                    runCatching { Os.chmod(p.absolutePath, 493) }
                                }
                                val target = File(destDir, entry.linkName.trimStart('/').removePrefix("./"))
                                runCatching { Os.remove(outFile.absolutePath) }
                                val linked = runCatching { Os.link(target.absolutePath, outFile.absolutePath) }.isSuccess
                                if (!linked) {
                                    // Android Non-Root SELinux often denies hardlinks; fall back to copy or symlink
                                    if (target.isFile) {
                                        runCatching {
                                            target.copyTo(outFile, overwrite = true)
                                            if ((entry.mode and 0b001001001) != 0) {
                                                Os.chmod(outFile.absolutePath, 493)
                                            } else {
                                                Os.chmod(outFile.absolutePath, 420)
                                            }
                                        }
                                    } else {
                                        runCatching { Os.symlink("/" + entry.linkName.trimStart('/').removePrefix("./"), outFile.absolutePath) }
                                    }
                                }
                            }
                            entry.isFile -> {
                                outFile.parentFile?.let { p ->
                                    p.mkdirs()
                                    runCatching { Os.chmod(p.absolutePath, 493) }
                                }
                                runCatching { Os.remove(outFile.absolutePath) }
                                FileOutputStream(outFile).use { fos ->
                                    var n: Int
                                    while (tarIn.read(buf).also { n = it } != -1) {
                                        fos.write(buf, 0, n)
                                    }
                                }
                                if ((entry.mode and 0b001001001) != 0) {
                                    runCatching { Os.chmod(outFile.absolutePath, 493) } // 0755
                                } else {
                                    runCatching { Os.chmod(outFile.absolutePath, 420) } // 0644
                                }
                            }
                        }
                        count++
                        onEntryCount(count)
                    }
                }
            }
        }
    }

    private fun applyCompatDirect(rootfsDir: File, suite: String, debianArch: String, defaultUser: String) {
        val etc = File(rootfsDir, "etc").apply { mkdirs() }
        val aptConfDir = File(etc, "apt/apt.conf.d").apply { mkdirs() }
        val droiddebDir = File(etc, "droiddeb").apply { mkdirs() }
        val sudoersDir = File(etc, "sudoers.d").apply { mkdirs() }
        File(rootfsDir, "run/sshd").mkdirs()
        File(rootfsDir, "dev/shm").mkdirs()
        File(rootfsDir, "tmp/.X11-unix").mkdirs()
        File(rootfsDir, "home/$defaultUser").mkdirs()

        // Android's app umask creates 0700 dirs; the container user must be able to
        // traverse the chroot root (otherwise every non-root exec fails with EACCES).
        runCatching { Os.chmod(rootfsDir.absolutePath, 493) }            // 0755
        runCatching { Os.chmod(File(rootfsDir, "tmp").absolutePath, 1023) }        // 01777
        runCatching { Os.chmod(File(rootfsDir, "var/tmp").absolutePath, 1023) }    // 01777
        runCatching { Os.chmod(File(rootfsDir, "dev/shm").absolutePath, 1023) }    // 01777
        runCatching { Os.chmod(File(rootfsDir, "run").absolutePath, 493) }         // 0755
        runCatching { Os.chmod(File(rootfsDir, "home").absolutePath, 493) }        // 0755
        runCatching { Os.chmod(File(rootfsDir, "home/$defaultUser").absolutePath, 493) } // 0755

        // Helper: safely unlink dangling symlinks before writing regular files
        fun writeRegularFile(file: File, content: String) {
            file.parentFile?.mkdirs()
            runCatching { Os.remove(file.absolutePath) }
            if (file.exists()) file.delete()
            file.writeText(content)
        }

        // 1. APT Sandbox fix
        writeRegularFile(
            File(aptConfDir, "99droiddeb-sandbox"),
            """
            // Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
            APT::Sandbox::User "root";
            Acquire::Languages "none";
            """.trimIndent() + "\n"
        )

        // 2. Reliable DNS resolver (Debian LXC ships a dangling symlink etc/resolv.conf -> ../run/systemd/resolve/stub-resolv.conf)
        writeRegularFile(
            File(etc, "resolv.conf"),
            """
            # Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
            nameserver 1.1.1.1
            nameserver 8.8.8.8
            options edns0 trust-ad
            """.trimIndent() + "\n"
        )

        // 3. Hostname & hosts
        writeRegularFile(File(etc, "hostname"), "droiddeb\n")
        writeRegularFile(
            File(etc, "hosts"),
            """
            127.0.0.1   localhost droiddeb
            ::1         localhost ip6-localhost ip6-loopback
            """.trimIndent() + "\n"
        )

        // 4. Android network groups: aid_inet (3003) & aid_net_raw (3004)
        val groupFile = File(etc, "group")
        val existingGroups = if (groupFile.isFile) groupFile.readLines().toMutableList() else mutableListOf()
        upsertGroupLine(existingGroups, "aid_inet", 3003, listOf("root", "_apt", defaultUser))
        upsertGroupLine(existingGroups, "aid_net_raw", 3004, listOf("root", defaultUser))
        upsertGroupLine(existingGroups, defaultUser, 1000, listOf(defaultUser))
        writeRegularFile(groupFile, existingGroups.joinToString("\n") + "\n")

        // 5. Default non-root user (UID 1000)
        val passwdFile = File(etc, "passwd")
        val existingPasswd = if (passwdFile.isFile) passwdFile.readLines().toMutableList() else mutableListOf()
        if (existingPasswd.none { it.startsWith("$defaultUser:") }) {
            existingPasswd.add("$defaultUser:x:1000:1000:DroidDeb User:/home/$defaultUser:/bin/bash")
            writeRegularFile(passwdFile, existingPasswd.joinToString("\n") + "\n")
        }
        val shadowFile = File(etc, "shadow")
        if (shadowFile.isFile) {
            val shadowLines = shadowFile.readLines().toMutableList()
            if (shadowLines.none { it.startsWith("$defaultUser:") }) {
                shadowLines.add("$defaultUser:!:19700:0:99999:7:::")
                writeRegularFile(shadowFile, shadowLines.joinToString("\n") + "\n")
            }
        }
        File(rootfsDir, "home/$defaultUser").mkdirs()
        writeRegularFile(File(sudoersDir, "90-droiddeb"), "$defaultUser ALL=(ALL:ALL) NOPASSWD:ALL\n")
        runCatching { Os.chmod(File(sudoersDir, "90-droiddeb").absolutePath, 288) } // 0440

        // 6. DroidDeb metadata marker
        writeRegularFile(
            File(droiddebDir, "rootfs-release"),
            """
            PRODUCT="DroidDeb App"
            COPYRIGHT="Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved."
            SUITE="$suite"
            ARCH="$debianArch"
            DEFAULT_USER="$defaultUser"
            """.trimIndent() + "\n"
        )
    }

    private suspend fun applyCompatAsRoot(
        rootfsPath: String,
        suite: String,
        debianArch: String,
        defaultUser: String
    ) {
        val staging = File(context.cacheDir, "compat-patch-$suite").apply {
            if (exists()) deleteRecursively()
            mkdirs()
        }
        val stagingEtc = File(staging, "etc").apply { mkdirs() }
        val escRootfs = CommandRunner.shellEscape(rootfsPath)

        // Read existing group/passwd/shadow via stdout in a SINGLE su call so staging stays owned by app UID (never root-owned!)
        val readRes = commandRunner.run(
            command = listOf(
                "sh", "-c",
                "echo '===GROUP==='; [ -f $escRootfs/etc/group ] && cat $escRootfs/etc/group || true; " +
                    "echo '===PASSWD==='; [ -f $escRootfs/etc/passwd ] && cat $escRootfs/etc/passwd || true; " +
                    "echo '===SHADOW==='; [ -f $escRootfs/etc/shadow ] && cat $escRootfs/etc/shadow || true"
            ),
            asRoot = true,
            timeoutSeconds = 10L
        )
        if (readRes.isSuccess && readRes.stdout.isNotBlank()) {
            val groupPart = readRes.stdout.substringAfter("===GROUP===", "").substringBefore("===PASSWD===").trim()
            val passwdPart = readRes.stdout.substringAfter("===PASSWD===", "").substringBefore("===SHADOW===").trim()
            val shadowPart = readRes.stdout.substringAfter("===SHADOW===", "").trim()
            if (groupPart.isNotBlank()) File(stagingEtc, "group").writeText(groupPart + "\n")
            if (passwdPart.isNotBlank()) File(stagingEtc, "passwd").writeText(passwdPart + "\n")
            if (shadowPart.isNotBlank()) File(stagingEtc, "shadow").writeText(shadowPart + "\n")
        }

        applyCompatDirect(staging, suite, debianArch, defaultUser)

        // Remove any dangling resolv.conf symlink in target rootfs before copying compat files
        val escStage = CommandRunner.shellEscape(staging.absolutePath)
        val res = commandRunner.run(
            command = listOf(
                "sh", "-c",
                "mkdir -p $escRootfs/etc && rm -f $escRootfs/etc/resolv.conf && cp -r $escStage/. $escRootfs/ && rm -rf $escStage"
            ),
            asRoot = true,
            timeoutSeconds = 15L
        )
        if (!res.isSuccess) {
            throw IllegalStateException("Root compat apply failed: ${res.stderr}")
        }
        normalizeRootfsAsRoot(rootfsPath, defaultUser)
    }

    /**
     * Root mode: files extracted by the APK are owned by the Android app UID and
     * directories follow the app umask (0700). Without this pass, the chroot root
     * is not traversable by UID 1000 and `su`/XFCE/LXQt die with EACCES.
     */
    private suspend fun normalizeRootfsAsRoot(rootfsPath: String, defaultUser: String) {
        val escT = CommandRunner.shellEscape(rootfsPath)
        val escUser = CommandRunner.shellEscape(defaultUser)
        val script = """
            set -e
            T=$escT
            [ -d "${'$'}T" ] || exit 0
            chown -R 0:0 "${'$'}T"
            chmod 0755 "${'$'}T"
            find "${'$'}T" -type d -exec chmod 0755 {} +
            find "${'$'}T" -type f -exec chmod a+r {} +
            for d in bin sbin usr/bin usr/sbin usr/local/bin usr/local/sbin usr/libexec usr/lib/openssh usr/lib/dbus-1.0 usr/lib/xfce4; do
                [ -d "${'$'}T/${'$'}d" ] || continue
                find "${'$'}T/${'$'}d" -type f -exec chmod a+rx {} + 2>/dev/null || true
            done
            for d in lib lib64 usr/lib; do
                [ -d "${'$'}T/${'$'}d" ] || continue
                find "${'$'}T/${'$'}d" -type f \( -name 'ld-*.so*' -o -name '*.so*' -o -perm /111 \) -exec chmod a+rx {} + 2>/dev/null || true
            done
            chmod 1777 "${'$'}T/tmp" "${'$'}T/var/tmp" "${'$'}T/dev/shm" 2>/dev/null || true
            chmod 0700 "${'$'}T/root" 2>/dev/null || true
            chmod 0755 "${'$'}T/home" 2>/dev/null || true
            mkdir -p "${'$'}T/home/$escUser"
            chmod 0755 "${'$'}T/home/$escUser"
            chown -R 1000:1000 "${'$'}T/home/$escUser"
            for f in usr/bin/sudo usr/bin/passwd usr/bin/chsh usr/bin/chfn usr/bin/newgrp \
                     usr/bin/gpasswd usr/bin/chage usr/bin/mount usr/bin/umount usr/bin/pkexec \
                     bin/su usr/bin/su; do
                [ -e "${'$'}T/${'$'}f" ] && chmod 4755 "${'$'}T/${'$'}f" || true
            done
            if [ -e "${'$'}T/usr/lib/dbus-1.0/dbus-daemon-launch-helper" ]; then
                chown root:messagebus "${'$'}T/usr/lib/dbus-1.0/dbus-daemon-launch-helper" 2>/dev/null || true
                chmod 4754 "${'$'}T/usr/lib/dbus-1.0/dbus-daemon-launch-helper" 2>/dev/null || true
            fi
            chmod 0644 "${'$'}T/etc/passwd" "${'$'}T/etc/group" 2>/dev/null || true
            chmod 0640 "${'$'}T/etc/shadow" "${'$'}T/etc/gshadow" 2>/dev/null || true
            chmod 0440 "${'$'}T/etc/sudoers" 2>/dev/null || true
            for f in "${'$'}T"/etc/sudoers.d/*; do [ -e "${'$'}f" ] && chmod 0440 "${'$'}f" || true; done
            rm -f "${'$'}T/etc/nologin" 2>/dev/null || true
            chmod 0755 /data/local/droiddeb 2>/dev/null || true
        """.trimIndent()

        val res = commandRunner.run(
            command = listOf("sh", "-c", script),
            asRoot = true,
            timeoutSeconds = 600L
        )
        if (!res.isSuccess) {
            throw IllegalStateException("Rootfs permission normalization failed: ${res.stderr}")
        }
        logStore.info("RootfsInstaller", "Rootfs ownership/permissions normalized (root:root, /home/$defaultUser 1000:1000)")
    }

    /** Non-root PRoot mode: current app UID is faked as root, so keep key dirs world-traversable. */
    private fun normalizeNonRootPermissions(rootfsDir: File, defaultUser: String) {
        runCatching { Os.chmod(rootfsDir.absolutePath, 493) } // 0755
        for (rel in listOf("tmp", "var/tmp", "dev/shm")) {
            runCatching { Os.chmod(File(rootfsDir, rel).absolutePath, 1023) } // 01777
        }
        runCatching { Os.chmod(File(rootfsDir, "home").absolutePath, 493) } // 0755
        // PRoot cannot chown, so give the container user a writable home.
        runCatching { Os.chmod(File(rootfsDir, "home/$defaultUser").absolutePath, 511) } // 0777
    }

    private fun downloadText(urlStr: String): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 20_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "DroidDeb/1.1.0")
        }
        return conn.inputStream.bufferedReader().use { it.readText() }
    }

    private fun downloadFileWithProgress(
        urlStr: String,
        dest: File,
        onProgress: (Float, Float, Float) -> Unit
    ) {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 45_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "DroidDeb/1.1.0")
        }
        val totalBytes = conn.contentLengthLong
        val totalMb = if (totalBytes > 0) totalBytes / (1024f * 1024f) else 0f
        conn.inputStream.use { input ->
            FileOutputStream(dest).use { output ->
                val buf = ByteArray(32768)
                var downloaded = 0L
                var lastReport = 0L
                var n: Int
                while (input.read(buf).also { n = it } != -1) {
                    output.write(buf, 0, n)
                    downloaded += n
                    val now = System.currentTimeMillis()
                    if (now - lastReport >= 250L) {
                        val ratio = if (totalBytes > 0) (downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0.5f
                        onProgress(ratio, downloaded / (1024f * 1024f), totalMb)
                        lastReport = now
                    }
                }
                onProgress(1f, downloaded / (1024f * 1024f), totalMb)
            }
        }
    }

    companion object {
        const val LXC_BASE_URL = "https://images.linuxcontainers.org"
        const val LXC_INDEX_URL = "$LXC_BASE_URL/meta/1.0/index-system"

        fun resolveAvailableArch(debianArch: String): String = when (debianArch.lowercase()) {
            "arm64" -> "arm64"
            "armhf" -> "armhf"
            "amd64" -> "amd64"
            // LinuxContainers dropped i386 builds; fallback to amd64 or armhf only if needed
            "i386" -> "amd64"
            else -> "arm64"
        }

        fun parseLxcImagePath(indexText: String, suite: String, arch: String): String? {
            val prefix = "debian;$suite;$arch;default;"
            return indexText.lineSequence()
                .map { it.trim() }
                .filter { it.startsWith(prefix, ignoreCase = true) }
                .lastOrNull()
                ?.split(';')
                ?.getOrNull(5)
                ?.takeIf { it.isNotBlank() }
        }

        fun upsertGroupLine(lines: MutableList<String>, groupName: String, gid: Int, requiredMembers: List<String>) {
            val idx = lines.indexOfFirst { it.startsWith("$groupName:") }
            if (idx < 0) {
                lines.add("$groupName:x:$gid:${requiredMembers.distinct().joinToString(",")}")
            } else {
                val parts = lines[idx].split(":").toMutableList()
                while (parts.size < 4) parts.add("")
                val current = parts[3].split(",").filter { it.isNotBlank() }.toMutableSet()
                current.addAll(requiredMembers)
                parts[2] = gid.toString()
                parts[3] = current.joinToString(",")
                lines[idx] = parts.joinToString(":")
            }
        }
    }
}
