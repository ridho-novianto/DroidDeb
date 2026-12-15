/*
 * Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
 * Proprietary & Source-Available License — see LICENSE and COPYRIGHT_NOTICE.md.
 */

package com.droiddeb.app.core

import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

data class CommandResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String
) {
    val isSuccess: Boolean get() = exitCode == 0
}

class CommandRunner(private val logStore: LogStore) {

    suspend fun run(
        command: List<String>,
        env: Map<String, String> = emptyMap(),
        workingDir: File? = null,
        timeoutSeconds: Long = 30L,
        asRoot: Boolean = false,
        logTag: String? = null
    ): CommandResult = withContext(Dispatchers.IO) {
        val finalCmd = if (asRoot) {
            val envPrefix = if (env.isNotEmpty()) {
                env.entries.joinToString(" ") { (k, v) -> "$k=${shellEscape(v)}" } + " "
            } else {
                ""
            }
            val joined = envPrefix + command.joinToString(" ") { shellEscape(it) }
            listOf("su", "-c", joined)
        } else {
            command
        }

        try {
            val pb = ProcessBuilder(finalCmd)
            if (workingDir != null && workingDir.isDirectory) {
                pb.directory(workingDir)
            }
            if (!asRoot && env.isNotEmpty()) {
                pb.environment().putAll(env)
            }

            val process = pb.start()
            val stdoutBuilder = StringBuilder()
            val stderrBuilder = StringBuilder()

            val outThread = Thread {
                BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                    reader.forEachLine { line ->
                        stdoutBuilder.appendLine(line)
                        if (logTag != null) logStore.info(logTag, line)
                    }
                }
            }
            val errThread = Thread {
                BufferedReader(InputStreamReader(process.errorStream)).use { reader ->
                    reader.forEachLine { line ->
                        stderrBuilder.appendLine(line)
                        if (logTag != null) logStore.warn(logTag, line)
                    }
                }
            }

            outThread.start()
            errThread.start()

            val finished = waitForCompat(process, timeoutSeconds)
            if (!finished) {
                destroyForciblyCompat(process)
                outThread.join(500)
                errThread.join(500)
                return@withContext CommandResult(
                    exitCode = 124,
                    stdout = stdoutBuilder.toString().trim(),
                    stderr = (stderrBuilder.toString() + "\nCommand timed out after ${timeoutSeconds}s").trim()
                )
            }

            outThread.join(1000)
            errThread.join(1000)

            CommandResult(
                exitCode = process.exitValue(),
                stdout = stdoutBuilder.toString().trim(),
                stderr = stderrBuilder.toString().trim()
            )
        } catch (e: Exception) {
            val msg = e.message ?: e.javaClass.simpleName
            if (logTag != null) logStore.error(logTag, "Command execution failed: $msg")
            CommandResult(exitCode = 127, stdout = "", stderr = msg)
        }
    }

    companion object {
        fun isProcessAlive(process: Process): Boolean {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                process.isAlive
            } else {
                try {
                    process.exitValue()
                    false
                } catch (_: IllegalThreadStateException) {
                    true
                }
            }
        }

        fun destroyForciblyCompat(process: Process) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                process.destroyForcibly()
            } else {
                process.destroy()
            }
        }

        fun waitForCompat(process: Process, timeoutSeconds: Long): Boolean {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                return process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
            }
            val deadline = System.currentTimeMillis() + timeoutSeconds * 1000L
            while (System.currentTimeMillis() < deadline) {
                if (!isProcessAlive(process)) return true
                try {
                    Thread.sleep(60L)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return !isProcessAlive(process)
                }
            }
            return !isProcessAlive(process)
        }

        fun shellEscape(arg: String): String {
            if (arg.isEmpty()) return "''"
            if (arg.all { it.isLetterOrDigit() || it in "-_./:=@+," }) return arg
            return "'" + arg.replace("'", "'\"'\"'") + "'"
        }
    }
}
