package com.example.workoutpoc

import android.app.NotificationManager.INTERRUPTION_FILTER_ALARMS
import android.app.NotificationManager.INTERRUPTION_FILTER_ALL
import android.app.NotificationManager.INTERRUPTION_FILTER_NONE
import android.app.NotificationManager.INTERRUPTION_FILTER_PRIORITY
import android.app.NotificationManager.INTERRUPTION_FILTER_UNKNOWN
import com.example.workoutpoc.data.DemoWorkout
import com.example.workoutpoc.domain.*
import com.example.workoutpoc.timer.RestAlertBlock
import com.example.workoutpoc.timer.RestAlertBlock.*
import com.example.workoutpoc.timer.RestAlertNotice
import com.example.workoutpoc.timer.restAlertBlock
import com.example.workoutpoc.timer.restToAnnounce
import org.junit.Assert.*
import org.junit.Test

/** When the end of a rest is announced, what stops the phone from vibrating, and saying so only once. */
class RestAlertTest {
    private val source = SessionSource("program", "Programa", "block", "week", "Semana", 1, "day", "Día")
    private val plan = DemoWorkout.sets.take(3).map { it.copy(restSeconds = 75) }
    private val reducer = WorkoutReducer(DemoWorkout.sets)
    private fun at(seconds: Long) = ClockSnapshot(seconds * 1000, 1_000_000 + seconds * 1000, 1)
    private fun WorkoutState.on(event: WorkoutEvent, seconds: Long) = reducer.reduceRirReady(this, event, at(seconds))
    private fun resting(): WorkoutState = reducer.load(WorkoutState(), plan, source, "loaded")
        .on(WorkoutEvent.StartWorkout, 0).on(WorkoutEvent.CompleteSet, 0)

    @Test fun `a rest is announced from zero until the person continues`() {
        val rest = resting()
        assertNull(rest.restToAnnounce(at(74)))
        val announced = rest.restToAnnounce(at(75))
        assertEquals(rest.sessionId to rest.openRestSegment!!.id, announced)
        // The same rest: the vibration is not started again on every tick.
        assertEquals(announced, rest.restToAnnounce(at(200)))

        val next = rest.on(WorkoutEvent.ConfirmRest, 80)
        assertEquals(Phase.ActiveSet, next.phase)
        assertNull(next.restToAnnounce(at(80)))
        assertNotEquals(announced, next.on(WorkoutEvent.CompleteSet, 90).restToAnnounce(at(165)))
    }

    @Test fun `pausing, waiting for a machine and ending stop it at once`() {
        val rest = resting()
        assertNotNull(rest.restToAnnounce(at(80)))

        val paused = rest.on(WorkoutEvent.PauseSession, 80)
        assertNull(paused.restToAnnounce(at(80)))
        assertNotNull(paused.on(WorkoutEvent.ResumeSession, 90).restToAnnounce(at(90)))

        val waiting = rest.on(WorkoutEvent.StartMachineWait, 80)
        assertNull(waiting.restToAnnounce(at(80)))
        assertNotNull(waiting.on(WorkoutEvent.EndMachineWait, 90).restToAnnounce(at(90)))

        assertNull(rest.on(WorkoutEvent.FinishWorkout, 80).restToAnnounce(at(80)))
    }

    private fun block(vibrator: Boolean = true, on: Boolean? = true, filter: Int = INTERRUPTION_FILTER_ALL, alarms: Boolean? = true) =
        restAlertBlock(vibrator, on, filter, alarms)

    @Test fun `only what drops an alarm vibration is a block`() {
        assertNull(block())
        assertEquals(NO_VIBRATOR, block(vibrator = false))
        assertEquals(VIBRATION_OFF, block(on = false))
        assertEquals(DO_NOT_DISTURB, block(filter = INTERRUPTION_FILTER_NONE))
        assertNull(block(filter = INTERRUPTION_FILTER_ALARMS))
        assertNull(block(filter = INTERRUPTION_FILTER_PRIORITY))
        assertEquals(DO_NOT_DISTURB, block(filter = INTERRUPTION_FILTER_PRIORITY, alarms = false))
        // The rules of Do Not Disturb do not matter while it is off.
        assertNull(block(alarms = false))
    }

    @Test fun `what the phone does not tell is not reported as a block`() {
        assertNull(block(on = null, alarms = null))
        assertNull(block(filter = INTERRUPTION_FILTER_PRIORITY, alarms = null))
        assertNull(block(filter = INTERRUPTION_FILTER_UNKNOWN))
        // Total silence is known on every version, whatever else is not.
        assertEquals(DO_NOT_DISTURB, block(on = null, filter = INTERRUPTION_FILTER_NONE, alarms = null))
    }

    @Test fun `the setting that has to change first is the one named`() {
        assertEquals(NO_VIBRATOR, block(vibrator = false, on = false, filter = INTERRUPTION_FILTER_NONE))
        assertEquals(VIBRATION_OFF, block(on = false, filter = INTERRUPTION_FILTER_NONE))
    }

    private var stored: String? = null
    private fun notice() = RestAlertNotice({ stored }, { stored = it })

    @Test fun `the notice stays until it is read and then is not repeated`() {
        assertEquals(VIBRATION_OFF, notice().toShow(VIBRATION_OFF))
        assertEquals(VIBRATION_OFF, notice().toShow(VIBRATION_OFF))
        notice().markRead(VIBRATION_OFF)
        // Another rest, another session, or the app opened again.
        repeat(3) { assertNull(notice().toShow(VIBRATION_OFF)) }
    }

    @Test fun `it is said again after the phone could vibrate or for another reason`() {
        notice().markRead(VIBRATION_OFF)
        assertNull(notice().toShow(null))
        assertEquals(VIBRATION_OFF, notice().toShow(VIBRATION_OFF))

        notice().markRead(VIBRATION_OFF)
        assertEquals(DO_NOT_DISTURB, notice().toShow(DO_NOT_DISTURB))
    }

    @Test fun `a stored reason this version does not know does not hide the notice`() {
        stored = "SOMETHING_ELSE"
        assertEquals(DO_NOT_DISTURB, notice().toShow(DO_NOT_DISTURB))
        assertNull(stored)
    }

    @Test fun `every message fits a brief notice`() {
        RestAlertBlock.entries.forEach { assertTrue(it.message, it.message.length <= 90) }
    }
}
