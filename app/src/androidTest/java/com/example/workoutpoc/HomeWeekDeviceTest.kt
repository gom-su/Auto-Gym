package com.example.workoutpoc

import android.content.Intent
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.example.workoutpoc.domain.WorkoutEvent
import com.example.workoutpoc.domain.command
import com.example.workoutpoc.domain.plannedCardioComplete
import com.example.workoutpoc.planning.*
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Hoy settles what was not trained in the app: a day not performed, a closed week and cardio without the timer. */
@RunWith(AndroidJUnit4::class)
class HomeWeekDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as WorkoutApplication
    private val device = UiDevice.getInstance(instrumentation)
    private val programId = "home-week-device-program"

    private fun strength(id: String, name: String) = SessionPlan(id, name, listOf(ExercisePrescription("$id-press", "press-ficticio", "Press ficticio",
        listOf(SetPrescription("$id-press-1", 10, 2, PrescribedLoad(20.0, LoadUnit.KG, LoadBasis.TOTAL))))))
    private val program = TrainingProgram(programId, "Programa ficticio de cierre", listOf(TrainingBlock("home-week-block", "Bloque ficticio", listOf(
        WeekPlan("home-week-1", "Semana 1", 1, listOf(strength("hw-a", "Día A"), strength("hw-b", "Día B"),
            SessionPlan("hw-d", "Día D", emptyList(), CardioPrescription("Bicicleta", 2700)))),
        WeekPlan("home-week-2", "Semana 2", 1, listOf(strength("hw-e", "Día E")))))))

    private fun archived() = app.repository.archived.value.sessions.filter { it.source?.programId == programId }
    private fun marked() = app.weekAnnotations.annotations.value.notPerformed.filter { it.programId == programId }.map { it.dayId }.toSet()
    private fun await(what: String, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 6_000
        while (!condition()) { if (SystemClock.elapsedRealtime() > end) fail(what); SystemClock.sleep(50) }
    }
    private suspend fun clear() {
        app.repository.dispatch(app.repository.state.value.command(WorkoutEvent.ResetDemo))
        app.repository.deleteProgramRecords(programId); app.weekAnnotations.removeProgram(programId)
    }

    @Before fun prepare() {
        device.wakeUp(); device.executeShellCommand("wm dismiss-keyguard"); device.pressHome()
        runBlocking {
            app.programs.restore(); app.programs.importProgram(program)
            app.weekAnnotations.restore(); app.outlines.restore(); app.repository.restore()
            clear()
            // Day A is trained and archived last, so Hoy is about this program and Day B comes next.
            val repo = app.repository
            repo.loadDay(program.findDay("home-week-1", "hw-a")!!)
            for (event in listOf(WorkoutEvent.StartWorkout, WorkoutEvent.CompleteSet, WorkoutEvent.ResetDemo)) repo.dispatch(repo.state.value.command(event))
        }
        assumeTrue("Another plan is active on this device; Hoy follows it", app.outlines.outlines.value.active.isEmpty())
        app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        device.awaitHome()
    }

    @After fun reset() { runBlocking { clear() }; device.pressHome() }

    @Test fun a_day_and_then_the_whole_week_are_marked_and_undone() {
        assertNotNull(device.scrollToText("Siguiente: Día B"))
        device.clickText("Marcar Día B como no realizado")
        await("Day B was not marked") { marked() == setOf("hw-b") }
        device.clickText("Deshacer")
        await("The mark was not undone") { marked().isEmpty() }

        device.clickText("Cerrar semana")
        assertTrue(device.wait(Until.hasObject(By.text("Día B y Día D quedarán como no realizados.")), 5_000))
        // The dialog is the active window, so its button is the first match.
        device.clickText("Cerrar semana")
        await("The week was not closed") { marked() == setOf("hw-b", "hw-d") }
        assertNotNull(device.scrollToText("Siguiente: Día E"))
        assertEquals("Closing a week never adds sessions", 1, archived().size)
        device.clickText("Deshacer")
        await("The week was not reopened") { marked().isEmpty() }
        assertNotNull(device.scrollToText("Siguiente: Día B"))
    }

    @Test fun cardio_is_recorded_without_the_timer_and_undone() {
        device.clickText("Día D")
        device.clickText("Registrar cardio sin cronómetro")
        assertTrue(device.wait(Until.hasObject(By.text("45")), 5_000))
        device.clickText("Guardar")
        await("No cardio session was saved") { archived().size == 2 }
        val session = archived().single { it.source?.dayId == "hw-d" }
        assertTrue(session.plannedCardioComplete)
        assertEquals(2700, session.cardio.single().durationSeconds)
        assertNull(session.endedAtMillis); assertNull(session.timing)
        assertTrue(device.wait(Until.hasObject(By.text("Cardio de Día D guardado.")), 5_000))
        device.clickText("Deshacer")
        await("The session was not removed") { archived().none { it.source?.dayId == "hw-d" } }
    }
}
