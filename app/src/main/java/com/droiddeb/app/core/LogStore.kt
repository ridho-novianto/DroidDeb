/*
 * Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
 * Proprietary & Source-Available License — see LICENSE and COPYRIGHT_NOTICE.md.
 */

package com.droiddeb.app.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class LogStore(private val maxEntries: Int = 400) {
    private val lock = Any()
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val _logs = MutableStateFlow<List<LogEntry>>(emptyList())
    val logs: StateFlow<List<LogEntry>> = _logs.asStateFlow()

    fun info(tag: String, message: String) = append(tag, LogLevel.INFO, message)
    fun warn(tag: String, message: String) = append(tag, LogLevel.WARN, message)
    fun error(tag: String, message: String) = append(tag, LogLevel.ERROR, message)

    fun append(tag: String, level: LogLevel, message: String) {
        val entry = LogEntry(
            timestamp = synchronized(timeFormat) { timeFormat.format(Date()) },
            tag = tag,
            level = level,
            message = message.trimEnd()
        )
        synchronized(lock) {
            val current = _logs.value
            val updated = if (current.size >= maxEntries) {
                current.drop(current.size - maxEntries + 1) + entry
            } else {
                current + entry
            }
            _logs.value = updated
        }
    }

    fun clear() {
        synchronized(lock) {
            _logs.value = emptyList()
        }
        info("LogStore", "Log buffer cleared")
    }

    fun snapshot(limit: Int = 120): List<LogEntry> = _logs.value.takeLast(limit)
}
