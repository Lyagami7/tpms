package com.tpms.app.data.usb

import com.tpms.app.data.settings.SettingsStore
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class UsbDebugLogTest {

    private lateinit var settingsStore: SettingsStore
    private lateinit var log: UsbDebugLog
    private val logEnabled = MutableStateFlow(false)
    private val debugEnabled = MutableStateFlow(false)

    @Before
    fun setUp() {
        settingsStore = mockk(relaxed = true)
        every { settingsStore.diagnosticLogEnabled } returns logEnabled
        every { settingsStore.debugToolsEnabled } returns debugEnabled
        log = UsbDebugLog(settingsStore)
    }

    @Test
    fun recordsNothing_whenBothDisabled() {
        log.info("T", "hello")
        assertTrue(log.entries.value.isEmpty())
    }

    @Test
    fun recordsInfo_whenLogEnabled() {
        logEnabled.value = true
        log.info("T", "hello")
        assertEquals(1, log.entries.value.size)
    }

    @Test
    fun recordsRaw_onlyWhenLogAndDebugEnabled() {
        debugEnabled.value = true
        log.raw("T", "frame")
        assertTrue(log.entries.value.isEmpty())

        logEnabled.value = true
        log.raw("T", "frame")
        assertEquals(1, log.entries.value.size)
    }

    @Test
    fun recordsUsb_whenEitherLogOrDebugEnabled() {
        debugEnabled.value = true
        log.usb("T", "attached")
        assertEquals(1, log.entries.value.size)
    }

    @Test
    fun framesDoNotPushEventsOut() {
        logEnabled.value = true
        debugEnabled.value = true
        log.info("Repository", "Session opened")
        repeat(5_000) { log.frame("Repository", "FL 230 kPa") }
        repeat(5_000) { log.raw("TPMS_RAW", "55 AA") }

        val messages = log.entries.value.map { it.message }
        assertTrue("Session opened" in messages)
        assertTrue(log.entries.value.size <= 800)
    }

    @Test
    fun concurrentAppendsAreNotLost() {
        logEnabled.value = true
        val threads = List(4) { t -> Thread { repeat(100) { log.info("T$t", "line $it") } } }
        threads.forEach { it.start() }
        threads.forEach { it.join() }

        assertEquals(400, log.entries.value.size)
    }
}
