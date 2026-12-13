package com.tpms.app.data.usb

import com.tpms.app.data.diagnostics.CrashReportFormatter
import com.tpms.app.data.settings.SettingsStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class UsbDebugLog @Inject constructor(
    private val settingsStore: SettingsStore
) {

    enum class Level { INFO, WARN, ERROR, USB, RAW }

    data class Entry(
        val timestamp: Long,
        val level: Level,
        val tag: String,
        val message: String
    )

    private val _entries = MutableStateFlow<List<Entry>>(emptyList())

    /**
     * Events (sessions, faults, wakes) and frames, merged by time. Frames (RAW, and per-frame lines
     * logged with [frame]) arrive several times a second on an AA55 receiver and have their own
     * ring, so they cannot push the events out of the report within minutes.
     */
    val entries: StateFlow<List<Entry>> = _entries.asStateFlow()

    private val lock = Any()
    private val events = ArrayDeque<Entry>()
    private val frames = ArrayDeque<Entry>()

    fun info(tag: String, message: String) = append(Level.INFO, tag, message)
    fun warn(tag: String, message: String) = append(Level.WARN, tag, message)
    fun error(tag: String, message: String) = append(Level.ERROR, tag, message)
    fun usb(tag: String, message: String) = append(Level.USB, tag, message)
    fun raw(tag: String, message: String) = append(Level.RAW, tag, message)

    /** An INFO line logged for every decoded frame: kept in the frame ring, like RAW. */
    fun frame(tag: String, message: String) = append(Level.INFO, tag, message, frame = true)

    fun exception(tag: String, throwable: Throwable, context: String? = null) {
        if (!context.isNullOrBlank()) {
            error(tag, context)
        }
        CrashReportFormatter.format(throwable).forEach { line ->
            append(Level.ERROR, tag, line)
        }
    }

    /** Thread-safe: the reader, IO and main threads all log. */
    fun append(level: Level, tag: String, message: String, frame: Boolean = level == Level.RAW) {
        if (!shouldRecord(level)) return
        val entry = Entry(System.currentTimeMillis(), level, tag, message)
        synchronized(lock) {
            val ring = if (frame) frames else events
            ring.addLast(entry)
            while (ring.size > if (frame) MAX_FRAMES else MAX_ENTRIES) ring.removeFirst()
            _entries.value = mergedLocked()
        }
    }

    private fun mergedLocked(): List<Entry> {
        val merged = ArrayList<Entry>(events.size + frames.size)
        merged.addAll(events)
        merged.addAll(frames)
        merged.sortBy { it.timestamp } // stable: same-millisecond entries keep their order
        return merged
    }

    private fun shouldRecord(level: Level): Boolean {
        val logOn = settingsStore.diagnosticLogEnabled.value
        val debugOn = settingsStore.debugToolsEnabled.value
        return when (level) {
            Level.RAW -> debugOn && logOn
            Level.USB -> debugOn || logOn
            Level.INFO, Level.WARN, Level.ERROR -> logOn
        }
    }

    fun clear() {
        synchronized(lock) {
            events.clear()
            frames.clear()
            _entries.value = emptyList()
        }
    }

    fun eventsText(): String = buildString {
        for (entry in _entries.value) {
            appendLine("${timeFmt.format(Instant.ofEpochMilli(entry.timestamp))} [${entry.level}] ${entry.tag}: ${entry.message}")
        }
    }

    companion object {
        private const val MAX_ENTRIES = 500
        private const val MAX_FRAMES = 300

        /** Thread-safe, unlike SimpleDateFormat. */
        private val timeFmt: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss.SSS").withZone(ZoneId.systemDefault())
    }
}
