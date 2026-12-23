package com.example.workoutpoc

import android.app.Notification
import android.app.NotificationManager
import com.example.workoutpoc.domain.*
import com.example.workoutpoc.notification.*
import com.example.workoutpoc.presentation.counterText
import com.example.workoutpoc.settings.AppSettings
import com.example.workoutpoc.settings.AppSettingsSerializer
import com.example.workoutpoc.settings.LoggingMode
import com.example.workoutpoc.wearprotocol.PanelTimer
import com.example.workoutpoc.wearprotocol.TimerKind
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

/** The collapsed notification is what a locked phone shows, so every phase must be workable from it alone. */
class LockScreenControlsTest {
    private val source = SessionSource("program", "Programa", "block", "week", "Semana", 1, "day", "Día")
    private val plan = listOf(PlannedSet("Remo", 1, 2, 400, 12, null, "a", "row", restSeconds = 75),
        PlannedSet("Jalón", 1, 1, 450, 10, null, "b", "pulldown", restSeconds = 75, setType = SetType.APPROACH))
    private val cardio = listOf(PlannedCardio("bike", "Bicicleta", 600))
    private val reducer = WorkoutReducer(plan)
    private fun at(seconds: Long) = ClockSnapshot(seconds * 1000, 100_000 + seconds * 1000, 1)
    private fun WorkoutState.on(event: WorkoutEvent, seconds: Long, rir: Int? = null) = reducer.reduce(this, command(event, rir), at(seconds), "s")
    private fun started() = reducer.load(WorkoutState(), plan, source, "s", cardioPlan = cardio).on(WorkoutEvent.StartWorkout, 0)

    @Test fun `a whole session can be paused and advanced from the collapsed row`() {
        var state = started()
        // The work set asks for its RIR first, and offers no button that would do nothing.
        var row = state.compactControls(at(1))
        assertTrue(row.chooseRir); assertNull(row.primary); assertTrue(row.pause)
        assertEquals("Selecciona el RIR", row.primaryText)
        state = state.on(WorkoutEvent.SelectRir, 1, rir = 0)
        row = state.compactControls(at(2))
        assertEquals(CompactControls("Remo", "1/2 · 40 kg × 12", WorkoutEvent.CompleteSet, "Completar\nRIR 0", pause = true), row)
        state = state.on(row.primary!!, 2)
        assertEquals(CompactControls("Descanso", null, WorkoutEvent.SkipRest, "Saltar", pause = true), state.compactControls(at(10)))
        assertEquals(CompactControls("Descanso", null, WorkoutEvent.ConfirmRest, "OK", pause = true), state.compactControls(at(77)))
        state = state.on(WorkoutEvent.ConfirmRest, 80)
        // An approach has no RIR to ask for; it is named instead.
        assertEquals(CompactControls("Jalón", "1/1 · 45 kg × 10", WorkoutEvent.CompleteSet, "Completar\naproximación", pause = true), state.compactControls(at(81)))
        state = state.on(WorkoutEvent.StartMachineWait, 82)
        row = state.compactControls(at(83))
        assertEquals(WorkoutEvent.EndMachineWait, row.primary); assertTrue(row.pause)
        state = state.on(row.primary!!, 84).on(WorkoutEvent.CompleteSet, 85).on(WorkoutEvent.SkipRest, 86)
        row = state.compactControls(at(87))
        assertEquals(CompactControls("Bicicleta", null, WorkoutEvent.FinishCardio, "Terminar cardio", pause = true), row)
        state = state.on(row.primary!!, 90)
        assertEquals(Phase.Completed, state.phase)
        assertEquals(2, state.records.size)
    }

    @Test fun `pause is offered in every running phase and then gives way to resume`() {
        val set = started()
        val rest = set.on(WorkoutEvent.SelectRir, 1, rir = 2).on(WorkoutEvent.CompleteSet, 2)
        val wait = rest.on(WorkoutEvent.StartMachineWait, 80)
        val bike = rest.on(WorkoutEvent.SkipRest, 3).on(WorkoutEvent.CompleteSet, 4).on(WorkoutEvent.SkipRest, 5)
        assertEquals(listOf(Phase.ActiveSet, Phase.Resting, Phase.Resting, Phase.ActiveCardio), listOf(set, rest, wait, bike).map { it.phase })
        assertNotNull(wait.runningWait)
        for (state in listOf(set, rest, wait, bike)) {
            assertTrue(state.compactControls(at(81)).pause)
            val paused = state.on(WorkoutEvent.PauseSession, 82)
            val row = paused.compactControls(at(200))
            assertEquals("Reanudar", row.primaryText); assertFalse(row.pause); assertFalse(row.chooseRir)
            assertNull(paused.on(row.primary!!, 201).paused)
        }
    }

    @Test fun `missing repetitions are named and the demo offers no pause`() {
        val row = started().let { it.copy(values = it.values.copy(reps = 0)) }.compactControls(at(1))
        assertNull(row.primary); assertFalse(row.chooseRir)
        assertEquals("Faltan las reps", row.primaryText); assertEquals("1/2 · 40 kg", row.detail)
        val demo = WorkoutReducer(plan).reduce(WorkoutState(), WorkoutState().command(WorkoutEvent.StartWorkout), at(0), "demo")
        assertFalse(demo.compactControls(at(1)).pause)
    }

    @Test fun `the second tap of a double tap never reaches the next step`() {
        val guard = DoubleTapGuard()
        assertTrue(guard.accepts(WorkoutEvent.CompleteSet, 1_000))
        // Nothing changed (an outdated button), so the next tap is still welcome.
        assertTrue(guard.accepts(WorkoutEvent.CompleteSet, 1_100))
        guard.applied(WorkoutEvent.CompleteSet, 1_100)
        assertFalse(guard.accepts(WorkoutEvent.SkipRest, 1_600))
        assertFalse(guard.accepts(WorkoutEvent.FinishCardio, 1_899))
        // Correcting values is repeated on purpose, at any speed.
        assertTrue(guard.accepts(WorkoutEvent.IncrementWeight, 1_200))
        guard.applied(WorkoutEvent.IncrementWeight, 1_200)
        assertTrue(guard.accepts(WorkoutEvent.SkipRest, 1_900))
    }

    @Test fun `an immediate double tap is stale and records one set`() {
        val ready = started().on(WorkoutEvent.SelectRir, 1, rir = 1)
        val tap = ready.command(WorkoutEvent.CompleteSet)
        val once = reducer.reduce(ready, tap, at(2), "s")
        assertEquals(once, reducer.reduce(once, tap, at(2), "s"))
        assertEquals(1, once.records.size)
    }

    /** Chronometer's own arithmetic, from android15-release and android16-release. */
    private fun chronometerText(base: Long, now: Long, countdown: Boolean, sdk: Int): String {
        val seconds = if (sdk >= 36) Math.round((if (countdown) base - now - 499 else now - base) / 1000f).toLong()
            else (if (countdown) base - now else now - base) / 1000
        return (if (seconds < 0) "−" else "") + "%02d:%02d".format(kotlin.math.abs(seconds) / 60, kotlin.math.abs(seconds) % 60)
    }

    @Test fun `the clock drawn by the system reads like the app on every Android version`() {
        for (sdk in listOf(26, 35, 36)) {
            for (left in listOf(75_000L, 74_999, 4_001, 4_000, 1, 0, -1, -999, -1_000, -1_001, -20_000, -61_500))
                assertEquals("$left on $sdk", counterText(left, countdown = true),
                    chronometerText(chronometerBase(PanelTimer(left, TimerKind.REST, true), 50_000, sdk), 50_000, true, sdk))
            for (waited in listOf(0L, 499, 500, 999, 1_000, 18_900, 61_500))
                assertEquals("$waited on $sdk", counterText(waited),
                    chronometerText(chronometerBase(PanelTimer(waited, TimerKind.WAIT, true), 50_000, sdk), 50_000, false, sdk))
            // One base serves the whole countdown, so it needs no new notification until the rest is over.
            val base = chronometerBase(PanelTimer(75_000, TimerKind.REST, true), 0, sdk)
            for (now in 0L..74_999 step 333) assertEquals(counterText(75_000 - now, countdown = true), chronometerText(base, now, true, sdk))
        }
    }

    @Test fun `only a setting the phone reports is described as hiding the controls`() {
        val normal = NotificationManager.IMPORTANCE_DEFAULT; val noOverride = -1000
        assertEquals(LockScreenNotices.ALLOWED, lockScreenNotices(normal, noOverride, true, false))
        assertEquals(LockScreenNotices.ALLOWED, lockScreenNotices(normal, noOverride, null, null))
        assertEquals(LockScreenNotices.PHONE_HIDDEN, lockScreenNotices(normal, noOverride, false, null))
        assertEquals(LockScreenNotices.CHANNEL_HIDDEN, lockScreenNotices(NotificationManager.IMPORTANCE_NONE, noOverride, true, true))
        assertEquals(LockScreenNotices.CHANNEL_HIDDEN, lockScreenNotices(normal, Notification.VISIBILITY_SECRET, true, true))
        assertEquals(LockScreenNotices.CHANNEL_HIDDEN, lockScreenNotices(NotificationManager.IMPORTANCE_LOW, noOverride, true, false))
        assertEquals(LockScreenNotices.ALLOWED, lockScreenNotices(NotificationManager.IMPORTANCE_LOW, noOverride, true, true))
    }

    @Test fun `settings saved before the switch existed still load and show the controls`() = runTest {
        val old = """{"schemaVersion":1,"loggingMode":"OVERLAY"}"""
        assertEquals(AppSettings(loggingMode = LoggingMode.OVERLAY, lockScreenControls = true), AppSettingsSerializer.readFrom(old.byteInputStream()))
        val hidden = AppSettings(lockScreenControls = false)
        val written = java.io.ByteArrayOutputStream().also { AppSettingsSerializer.writeTo(hidden, it) }.toByteArray()
        assertEquals(hidden, AppSettingsSerializer.readFrom(written.inputStream()))
    }
}
