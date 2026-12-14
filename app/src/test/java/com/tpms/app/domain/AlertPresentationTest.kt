package com.tpms.app.domain

import com.tpms.app.domain.AlertPresentation.Input
import com.tpms.app.domain.AlertPresentation.Sound
import com.tpms.app.domain.AlertPresentation.State
import com.tpms.app.domain.AlertPresentation.WheelAlert
import com.tpms.app.domain.model.AlertLevel
import com.tpms.app.domain.model.AlertType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class AlertPresentationTest {

    private val t0 = 1_000_000L
    private val reminder = 5 * 60_000L

    private fun fault(key: String, type: AlertType = AlertType.LOW_PRESSURE, kpa: Float? = 140f) =
        WheelAlert(key, type, AlertLevel.FAULT, kpa)

    private fun attention(key: String, type: AlertType = AlertType.LOW_PRESSURE, kpa: Float? = 175f) =
        WheelAlert(key, type, AlertLevel.ATTENTION, kpa)

    private fun input(
        vararg wheels: WheelAlert,
        now: Long,
        live: Boolean = true,
        blind: Boolean = false,
        screenOn: Boolean = true
    ) = Input(wheels.toList(), live, blind, screenOn, now, reminder)

    private val hold = AlertPresentation.ATTENTION_HOLD_MS

    /** Runs steps in order, threading the state; returns the plans. */
    private class Run(var state: State = State()) {
        fun step(input: Input): AlertPresentation.Plan {
            val (next, plan) = AlertPresentation.step(state, input)
            state = next
            return plan
        }
    }

    // --- Fault ---

    @Test
    fun `new fault shows the red window and rings`() {
        val plan = Run().step(input(fault("FL"), now = t0))
        assertNotNull(plan.window)
        assertTrue(plan.windowUnacknowledged)
        assertEquals(Sound.FAULT, plan.sound)
        assertEquals(listOf("FL"), plan.notifications.map { it.key })
        assertEquals(t0 + AlertPresentation.FAULT_REPEAT_MS, plan.nextCheckAtMs)
    }

    @Test
    fun `unacknowledged fault repeats every 30 s`() {
        val run = Run()
        run.step(input(fault("FL"), now = t0))
        assertNull(run.step(input(fault("FL"), now = t0 + 10_000)).sound)
        assertEquals(Sound.FAULT, run.step(input(fault("FL"), now = t0 + 30_000)).sound)
    }

    @Test
    fun `acknowledged fault is silent until the reminder`() {
        val run = Run()
        run.step(input(fault("FL"), now = t0))
        run.state = AlertPresentation.acknowledge(run.state, t0 + 5_000, reminder)
        val quiet = run.step(input(fault("FL"), now = t0 + 60_000))
        assertNull(quiet.window)
        assertNull(quiet.sound)
        assertEquals(t0 + 5_000 + reminder, quiet.nextCheckAtMs)
        val back = run.step(input(fault("FL"), now = t0 + 5_000 + reminder))
        assertNotNull(back.window)
        assertEquals(Sound.FAULT, back.sound)
    }

    @Test
    fun `worsening rings at once and drops the acknowledgement`() {
        val cases = listOf(
            // another faulty wheel
            listOf(fault("FL"), fault("RR")),
            // a new fault type on the wheel
            listOf(fault("FL", AlertType.SENSOR_LOST, null)),
            // a further fall of the escalation step
            listOf(fault("FL", kpa = 140f - AlertPresentation.ESCALATION_STEP_KPA))
        )
        for (after in cases) {
            val run = Run()
            run.step(input(fault("FL"), now = t0))
            run.state = AlertPresentation.acknowledge(run.state, t0 + 1_000, reminder)
            val plan = run.step(input(*after.toTypedArray(), now = t0 + 2_000))
            assertEquals("case $after", Sound.FAULT, plan.sound)
            assertNotNull(plan.window)
            assertFalse(run.state.acknowledged)
        }
    }

    @Test
    fun `a small further fall is not a worsening`() {
        val run = Run()
        run.step(input(fault("FL"), now = t0))
        run.state = AlertPresentation.acknowledge(run.state, t0 + 1_000, reminder)
        assertNull(run.step(input(fault("FL", kpa = 130f), now = t0 + 2_000)).sound)
    }

    @Test
    fun `attention turning into fault is a worsening`() {
        val run = Run()
        run.step(input(attention("FL"), now = t0))
        val plan = run.step(input(fault("FL"), now = t0 + 60_000))
        assertEquals(Sound.FAULT, plan.sound)
        assertNotNull(plan.window)
    }

    @Test
    fun `easing to attention is silent and the window stays until Got it`() {
        val run = Run()
        run.step(input(fault("FL"), now = t0))
        val plan = run.step(input(attention("FL"), now = t0 + 60_000))
        assertEquals(listOf("FL"), plan.window!!.map { it.key })
        assertFalse(plan.windowUnacknowledged)
        assertNull(plan.sound)
        assertNull(plan.banner)
        assertEquals(AlertLevel.ATTENTION, plan.notifications.single().level)
    }

    @Test
    fun `cleared fault keeps the window with a resolved row until Got it`() {
        val run = Run()
        run.step(input(fault("FL"), now = t0))
        val plan = run.step(input(now = t0 + 1_000))
        assertTrue(plan.window!!.isEmpty())
        assertEquals(listOf("FL"), plan.windowResolved)
        assertTrue(plan.notifications.isEmpty())
        assertNull(plan.nextCheckAtMs)
        run.state = AlertPresentation.acknowledge(run.state, t0 + 2_000, reminder)
        assertNull(run.step(input(now = t0 + 3_000)).window)
        assertFalse(run.state.acknowledged) // nothing left to remind of
    }

    @Test
    fun `screen off hides the open window and the screen brings it back`() {
        val run = Run()
        run.step(input(fault("FL"), now = t0))
        assertNull(run.step(input(fault("FL"), now = t0 + 1_000, screenOn = false)).window)
        assertNotNull(run.step(input(fault("FL"), now = t0 + 2_000)).window)
    }

    @Test
    fun `window rows put faults first`() {
        val run = Run()
        run.step(input(attention("FR"), now = t0))
        val plan = run.step(input(attention("FR"), fault("RL", AlertType.PRESSURE_DROP), now = t0 + hold))
        assertEquals(listOf("RL", "FR"), plan.window!!.map { it.key })
    }

    // --- «Не повторять» ---

    @Test
    fun `do not repeat stops the reminders for this trip`() {
        val run = Run()
        run.step(input(fault("FL"), now = t0))
        run.state = AlertPresentation.doNotRepeat(run.state, t0 + 1_000, reminder)
        assertFalse(run.step(input(fault("FL"), now = t0 + 2_000)).windowUnacknowledged)
        val later = run.step(input(fault("FL"), now = t0 + 1_000 + 3 * reminder))
        assertNull(later.window)
        assertNull(later.sound)
        assertNull(later.nextCheckAtMs)
    }

    @Test
    fun `do not repeat still lets a worsening ring`() {
        val run = Run()
        run.step(input(fault("FL"), now = t0))
        run.state = AlertPresentation.doNotRepeat(run.state, t0 + 1_000, reminder)
        val worse = run.step(input(fault("FL", kpa = 140f - AlertPresentation.ESCALATION_STEP_KPA), now = t0 + 2_000))
        assertEquals(Sound.FAULT, worse.sound)
        val other = Run(run.state.copy(acknowledged = true, windowOpen = false, nextReminderAtMs = null))
        assertEquals(Sound.FAULT, other.step(input(fault("FL", kpa = 115f), fault("RR"), now = t0 + 3_000)).sound)
    }

    @Test
    fun `a new trip forgets do not repeat`() {
        val run = Run()
        run.step(input(fault("FL"), now = t0))
        run.state = AlertPresentation.newTrip(AlertPresentation.doNotRepeat(run.state, t0 + 1_000, reminder))
        assertEquals(Sound.FAULT, run.step(input(fault("FL"), now = t0 + 3_600_000)).sound)
    }

    // --- Monitoring ---

    @Test
    fun `monitoring not working is attention announced at once`() {
        val run = Run()
        val plan = run.step(input(now = t0, blind = true))
        assertEquals(Sound.ATTENTION, plan.sound)
        assertNull(plan.window)
        assertEquals(AlertPresentation.MONITORING_KEY, plan.banner!!.single().key)
        assertNull(run.step(input(now = t0 + 60_000, blind = true)).sound)
        val back = run.step(input(now = t0 + 61_000))
        assertTrue(back.notifications.isEmpty())
        assertEquals(listOf(AlertPresentation.MONITORING_KEY), back.bannerResolved)
        // Broken again after the fix: announced again.
        assertEquals(Sound.ATTENTION, run.step(input(now = t0 + 200_000, blind = true)).sound)
    }

    @Test
    fun `without a live session wheel alerts are kept and nothing new rings`() {
        val run = Run()
        run.step(input(attention("FL"), now = t0))
        run.step(input(attention("FL"), now = t0 + hold))
        val plan = run.step(input(fault("RR"), now = t0 + hold + 1_000, live = false))
        assertNull(plan.sound)
        assertEquals(listOf("FL"), plan.notifications.map { it.key })
    }

    // --- Attention ---

    @Test
    fun `attention waits out the hold before it is announced`() {
        val run = Run()
        val first = run.step(input(attention("FL"), now = t0))
        assertNull(first.banner)
        assertNull(first.sound)
        assertTrue(first.notifications.isEmpty())
        assertEquals(t0 + hold, first.nextCheckAtMs)
        val held = run.step(input(attention("FL"), now = t0 + hold))
        assertEquals(listOf("FL"), held.banner!!.map { it.key })
        assertEquals(Sound.ATTENTION, held.sound)
        assertEquals(listOf("FL"), held.notifications.map { it.key })
    }

    @Test
    fun `an attention alert gone within the hold is never announced`() {
        val run = Run()
        run.step(input(attention("FL"), now = t0))
        run.step(input(now = t0 + 20_000))
        val again = run.step(input(attention("FL"), now = t0 + 40_000))
        assertNull(again.sound)
        assertNull(run.step(input(attention("FL"), now = t0 + 40_000 + hold - 1)).sound)
        assertEquals(Sound.ATTENTION, run.step(input(attention("FL"), now = t0 + 40_000 + hold)).sound)
    }

    @Test
    fun `attention banner rings once per type and stays until closed`() {
        val run = Run()
        run.step(input(attention("FL"), now = t0))
        val first = run.step(input(attention("FL"), now = t0 + hold))
        assertEquals(listOf("FL"), first.banner!!.map { it.key })
        assertEquals(Sound.ATTENTION, first.sound)
        assertNull(first.nextCheckAtMs)
        val later = run.step(input(attention("FL"), now = t0 + 2 * hold))
        assertEquals(listOf("FL"), later.banner!!.map { it.key })
        assertNull(later.sound)
        // A new type on the wheel, once held.
        run.step(input(attention("FL", AlertType.HIGH_TEMP), now = t0 + 3 * hold))
        assertEquals(Sound.ATTENTION, run.step(input(attention("FL", AlertType.HIGH_TEMP), now = t0 + 4 * hold)).sound)
        // Another wheel joins the open banner.
        run.step(input(attention("FL", AlertType.HIGH_TEMP), attention("RR"), now = t0 + 5 * hold))
        val two = run.step(input(attention("FL", AlertType.HIGH_TEMP), attention("RR"), now = t0 + 6 * hold))
        assertEquals(setOf("FL", "RR"), two.banner!!.map { it.key }.toSet())
        // A wheel back to normal stays as a resolved line.
        val resolved = run.step(input(attention("RR"), now = t0 + 7 * hold))
        assertEquals(listOf("FL"), resolved.bannerResolved)
        run.state = AlertPresentation.dismissBanner(run.state)
        assertNull(run.step(input(attention("RR"), now = t0 + 8 * hold)).banner)
    }

    @Test
    fun `the same alert back within the episode gap is shown but not announced`() {
        val run = Run()
        run.step(input(attention("FL"), now = t0))
        run.step(input(attention("FL"), now = t0 + hold))
        run.state = AlertPresentation.dismissBanner(run.state)
        run.step(input(now = t0 + 2 * hold))
        val back = run.step(input(attention("FL"), now = t0 + 3 * hold))
        assertNull(back.sound)
        assertNull(back.banner)
        assertEquals(listOf("FL"), back.notifications.map { it.key })
        // Normal for the whole gap: a new episode.
        run.step(input(now = t0 + 4 * hold))
        val after = t0 + 4 * hold + AlertPresentation.EPISODE_GAP_MS
        run.step(input(attention("FL"), now = after))
        assertEquals(Sound.ATTENTION, run.step(input(attention("FL"), now = after + hold)).sound)
    }

    @Test
    fun `several wheels within a minute give one signal`() {
        val run = Run()
        run.step(input(attention("FL"), now = t0))
        run.step(input(attention("FL"), attention("FR"), now = t0 + 10_000))
        assertEquals(Sound.ATTENTION, run.step(input(attention("FL"), attention("FR"), now = t0 + hold)).sound)
        val second = run.step(input(attention("FL"), attention("FR"), now = t0 + 10_000 + hold))
        assertNull(second.sound)
        assertEquals(setOf("FL", "FR"), second.banner!!.map { it.key }.toSet())
    }

    @Test
    fun `a quiet alert joins the banner without a signal`() {
        val run = Run()
        val spare = WheelAlert("SP", AlertType.LOW_PRESSURE, AlertLevel.ATTENTION, 150f, quiet = true)
        run.step(input(spare, now = t0))
        val plan = run.step(input(spare, now = t0 + hold))
        assertEquals(listOf("SP"), plan.banner!!.map { it.key })
        assertNull(plan.sound)
    }

    @Test
    fun `attention during the red window joins it without a banner`() {
        val run = Run()
        run.step(input(fault("RL"), now = t0))
        run.step(input(fault("RL"), attention("FR"), now = t0 + 1_000))
        val plan = run.step(input(fault("RL"), attention("FR"), now = t0 + 1_000 + hold))
        assertNull(plan.banner)
        assertTrue(plan.sound != Sound.ATTENTION)
        assertEquals(listOf("RL", "FR"), plan.window!!.map { it.key })
        // Shown as a row: no banner for it after "Понятно" either.
        run.state = AlertPresentation.acknowledge(run.state, t0 + 2 * hold, reminder)
        assertNull(run.step(input(fault("RL"), attention("FR"), now = t0 + 3 * hold)).banner)
    }

    @Test
    fun `mute silences attention but never a fault`() {
        val run = Run()
        run.state = AlertPresentation.muteAttention(run.state, t0)
        run.step(input(attention("FL"), now = t0 + 1_000))
        val attn = run.step(input(attention("FL"), now = t0 + 1_000 + hold))
        assertNull(attn.banner)
        assertNull(attn.sound)
        assertEquals(Sound.FAULT, run.step(input(attention("FL"), fault("RR"), now = t0 + 2_000 + hold)).sound)
    }

    @Test
    fun `dismissed banner goes away`() {
        val run = Run()
        run.step(input(attention("FL"), now = t0))
        run.step(input(attention("FL"), now = t0 + hold))
        run.state = AlertPresentation.dismissBanner(run.state)
        assertNull(run.step(input(attention("FL"), now = t0 + hold + 1_000)).banner)
    }

    // --- Screen off ---

    @Test
    fun `screen off pauses and the due signal comes with the screen`() {
        val run = Run()
        val off = run.step(input(fault("FL"), now = t0, screenOn = false))
        assertNull(off.window)
        assertNull(off.sound)
        val on = run.step(input(fault("FL"), now = t0 + 60_000))
        assertNotNull(on.window)
        assertEquals(Sound.FAULT, on.sound)
    }

    // --- Persistence ---

    @Test
    fun `encode and decode keep entries acknowledgement and mute`() {
        val run = Run()
        run.step(input(fault("FL", AlertType.PRESSURE_DROP, 150f), attention("RR"), now = t0))
        run.state = AlertPresentation.acknowledge(run.state, t0 + 1_000, reminder)
        run.state = AlertPresentation.muteAttention(run.state, t0 + 2_000)
        val restored = AlertPresentation.decode(AlertPresentation.encode(run.state))
        assertEquals(run.state.entries, restored.entries)
        assertTrue(restored.acknowledged)
        assertEquals(run.state.nextReminderAtMs, restored.nextReminderAtMs)
        assertEquals(run.state.attentionMutedUntilMs, restored.attentionMutedUntilMs)
        assertEquals(run.state.windowOpen, restored.windowOpen)
        assertEquals(run.state.bannerKeys, restored.bannerKeys)
        assertEquals(run.state.recent, restored.recent)
        assertEquals(run.state.noRepeat, restored.noRepeat)
        // The same alerts after a restart: no new ring, no window (acknowledged).
        val plan = AlertPresentation.step(restored, input(fault("FL", AlertType.PRESSURE_DROP, 150f), attention("RR"), now = t0 + 3_000)).second
        assertNull(plan.sound)
        assertNull(plan.window)
    }

    @Test
    fun `decode tolerates junk`() {
        assertEquals(State(), AlertPresentation.decode(null))
        assertEquals(State(), AlertPresentation.decode("not json"))
        val state = AlertPresentation.decode("""{"entries":[{"key":"A","level":"NOPE"},{"key":"B","type":"BOGUS","level":"FAULT"},{"key":"monitoring","level":"FAULT"}]}""")
        assertEquals(setOf(AlertPresentation.MONITORING_KEY), state.entries.keys)
    }

    @Test
    fun `a new trip rings everything again`() {
        val run = Run()
        run.step(input(fault("FL"), attention("RR"), now = t0))
        run.state = AlertPresentation.acknowledge(run.state, t0 + 1_000, reminder)
        run.state = AlertPresentation.newTrip(run.state)
        val plan = run.step(input(fault("FL"), attention("RR"), now = t0 + 3_600_000))
        assertEquals(Sound.FAULT, plan.sound)
        assertNotNull(plan.window)
    }

    @Test
    fun `encode and decode keep episodes and do not repeat`() {
        val run = Run()
        run.step(input(fault("FL"), attention("RR"), now = t0))
        run.step(input(fault("FL"), attention("RR"), now = t0 + hold))
        run.state = AlertPresentation.doNotRepeat(run.state, t0 + hold, reminder)
        run.step(input(fault("FL"), now = t0 + 2 * hold))
        val restored = AlertPresentation.decode(AlertPresentation.encode(run.state))
        assertEquals(setOf("RR"), restored.recent.keys)
        assertEquals(mapOf("FL" to setOf(AlertType.LOW_PRESSURE)), restored.noRepeat)
        assertEquals(run.state.entries, restored.entries)
    }

    @Test
    fun `a new trip keeps windows the user has not closed`() {
        val run = Run()
        run.step(input(attention("RR"), now = t0))
        run.step(input(attention("RR"), now = t0 + hold))
        run.step(input(now = t0 + hold + 1_000)) // cleared, banner still open
        run.state = AlertPresentation.newTrip(run.state)
        val plan = run.step(input(now = t0 + 3_600_000))
        assertEquals(listOf("RR"), plan.bannerResolved)
    }

    // --- Property: an unacknowledged fault is never hidden or silenced ---

    @Test
    fun `mute pressed during a ringing fault does not stop its repeats`() {
        val run = Run()
        run.step(input(fault("FL"), now = t0))
        run.state = AlertPresentation.muteAttention(run.state, t0 + 1_000)
        val plan = run.step(input(fault("FL"), now = t0 + AlertPresentation.FAULT_REPEAT_MS))
        assertNotNull(plan.window)
        assertEquals(Sound.FAULT, plan.sound)
    }

    @Test
    fun `an unacknowledged fault keeps the red window and rings at least every 30 s whatever else happens`() {
        repeat(200) { seed -> checkFaultKeepsRinging(seed) }
    }

    /**
     * A FAULT on FL that is never acknowledged; meanwhile its pressure and type change, attention
     * alerts come and go on the other wheels, mute and «×» are pressed. Each step runs at the plan's
     * next check time or earlier, as the coordinator's timer or a new input would.
     */
    private fun checkFaultKeepsRinging(seed: Int) {
        val random = Random(seed)
        val repeatMs = AlertPresentation.FAULT_REPEAT_MS
        val attentionTypes = listOf(AlertType.LOW_PRESSURE, AlertType.HIGH_TEMP, AlertType.AXLE_GAP)
        val run = Run()
        var now = t0
        var faultType = AlertType.LOW_PRESSURE
        var faultKpa = 140f
        val others = LinkedHashMap<String, AlertType>()

        var plan = run.step(input(fault("FL", faultType, faultKpa), now = now))
        assertEquals("seed $seed", Sound.FAULT, plan.sound)
        var lastFaultSound = now
        repeat(60) { i ->
            val where = "seed $seed, step $i"
            when (random.nextInt(5)) {
                0 -> faultKpa = random.nextInt(20, 150).toFloat()
                1 -> faultType = if (random.nextBoolean()) AlertType.LOW_PRESSURE else AlertType.PRESSURE_DROP
                2 -> {
                    val key = listOf("FR", "RL", "RR").random(random)
                    if (others.remove(key) == null) others[key] = attentionTypes.random(random)
                }
                3 -> run.state = AlertPresentation.muteAttention(run.state, now)
                4 -> run.state = AlertPresentation.dismissBanner(run.state)
            }
            val next = plan.nextCheckAtMs
            assertNotNull("$where: no next check while the fault rings", next)
            assertTrue("$where: next check $next before now $now", next!! >= now)
            assertTrue("$where: next check later than the due signal", next <= lastFaultSound + repeatMs)
            now = if (random.nextBoolean()) next else now + random.nextLong(0, next - now + 1)

            val wheels = listOf(fault("FL", faultType, faultKpa)) + others.map { (key, type) -> attention(key, type) }
            plan = run.step(input(*wheels.toTypedArray(), now = now))
            assertNotNull("$where: red window hidden", plan.window)
            assertTrue("$where: window shown as acknowledged", plan.windowUnacknowledged)
            if (plan.sound == Sound.FAULT) {
                assertTrue("$where: fault signal gap ${now - lastFaultSound} ms", now - lastFaultSound <= repeatMs)
                lastFaultSound = now
            } else {
                assertTrue("$where: fault silent for ${now - lastFaultSound} ms", now - lastFaultSound < repeatMs)
            }
        }
    }
}
