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

/** Hoy settles what was not trained in the app (a day not performed, a closed week, cardio without the timer) and repeats a week. */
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
    /**
     * Waits for the message of the last change and for the screen to rest. The change is stored before it is drawn, and its
     * message pushes everything under it: a tap in between lands where the control was.
     */
    private fun shown(message: String) {
        assertNotNull("Missing: $message", device.awaitFresh(By.textStartsWith(message), 5_000)); device.waitForIdle()
    }
    /** Trains the only set of the loaded day (a work set needs its RIR) and archives the session. */
    private suspend fun trainLoaded() {
        val repo = app.repository
        repo.dispatch(repo.state.value.command(WorkoutEvent.StartWorkout))
        repo.dispatch(repo.state.value.command(WorkoutEvent.SelectRir, 2))
        for (event in listOf(WorkoutEvent.CompleteSet, WorkoutEvent.ResetDemo)) repo.dispatch(repo.state.value.command(event))
    }
    private suspend fun clear() {
        app.repository.dispatch(app.repository.state.value.command(WorkoutEvent.ResetDemo))
        app.repository.deleteProgramRecords(programId); app.weekAnnotations.removeProgram(programId)
    }

    @Before fun prepare() {
        device.wakeUp(); device.executeShellCommand("wm dismiss-keyguard"); device.pressHome()
        // Without it, training a day asks for the permission, and Back closes that dialog instead of the session.
        device.executeShellCommand("pm grant ${app.packageName} android.permission.POST_NOTIFICATIONS")
        runBlocking {
            app.programs.restore(); app.programs.importProgram(program)
            app.weekAnnotations.restore(); app.outlines.restore(); app.repository.restore()
            clear()
            // Day A is trained and archived last, so Hoy is about this program and Day B comes next.
            app.repository.loadDay(program.findDay("home-week-1", "hw-a")!!)
            trainLoaded()
        }
        assumeTrue("Another plan is active on this device; Hoy follows it", app.outlines.outlines.value.active.isEmpty())
        app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        device.awaitHome()
    }

    @After fun reset() { runBlocking { clear(); app.outlines.removeProgram(programId) }; device.pressHome() }

    @Test fun a_day_and_then_the_whole_week_are_marked_and_undone() {
        assertNotNull(device.scrollToText("Siguiente: Día B"))
        device.clickText("Marcar Día B como no realizado")
        await("Day B was not marked") { marked() == setOf("hw-b") }
        shown("Día B marcado como no realizado.")
        device.clickText("Deshacer")
        await("The mark was not undone") { marked().isEmpty() }
        shown("Cambio deshecho.")

        device.clickText("Opciones"); device.clickText("Cerrar semana")
        assertTrue(device.wait(Until.hasObject(By.text("Día B y Día D quedarán como no realizados.")), 5_000))
        // The dialog is the active window, so its button is the first match.
        device.clickText("Cerrar semana")
        await("The week was not closed") { marked() == setOf("hw-b", "hw-d") }
        shown("Semana 1 cerrada.")
        assertNotNull(device.scrollToText("Siguiente: Día E"))
        assertEquals("Closing a week never adds sessions", 1, archived().size)
        device.clickText("Deshacer")
        await("The week was not reopened") { marked().isEmpty() }
        assertNotNull(device.scrollToText("Siguiente: Día B"))
    }

    private fun attempts() = app.weekAnnotations.annotations.value.attempts(programId, "home-week-1")
    private fun repeatWeek() {
        device.clickText("Opciones"); device.clickText("Repetir semana")
        assertTrue(device.wait(Until.hasObject(By.text("Todos sus días vuelven a estar pendientes, también Día A.")), 5_000))
        device.clickText("Repetir semana")
        await("The week was not repeated") { attempts() == 2 }
        shown("Semana 1 empieza de nuevo: intento 2.")
    }

    @Test fun a_week_is_repeated_undone_and_trained_again() {
        assertNotNull(device.scrollToText("Siguiente: Día B"))
        repeatWeek()
        assertNotNull(device.scrollToText("Siguiente: Día A"))
        assertNotNull(device.scrollToText("SEMANA 1 · BLOQUE FICTICIO · INTENTO 2"))
        assertEquals("What was trained stays", 1, archived().size)
        device.clickText("Deshacer")
        await("The repeat was not undone") { attempts() == 1 }
        shown("Cambio deshecho.")
        assertNotNull(device.scrollToText("Siguiente: Día B"))

        repeatWeek()
        // Later, without the message: the menu still takes it back.
        device.clickText("Opciones"); device.clickText("Cancelar la repetición")
        await("The repeat was not cancelled") { attempts() == 1 }
        shown("Repetición cancelada.")

        repeatWeek()
        device.clickText("Entrenar Día A")
        await("Day A was not loaded in the second attempt") { app.repository.state.value.source?.let { it.dayId == "hw-a" && it.attempt == 2 } == true }
        runBlocking { trainLoaded() }
        assertEquals(listOf(1, 2), archived().map { it.source!!.attempt }.sorted())
        device.pressBack()
        assertNotNull(device.scrollToText("Siguiente: Día B"))
        device.clickText("Opciones")
        assertTrue(device.wait(Until.hasObject(By.text("Repetir semana")), 5_000))
        assertFalse("A repeat with records is kept", device.hasObject(By.text("Cancelar la repetición")))
        device.pressBack()
    }

    /** Nothing is sent: the screen is opened, not the request. */
    @Test fun a_week_planned_before_the_repeat_is_opened_to_generate_it_again() {
        val weeks = (1..2).map { OutlineWeek(it, "home-week-block", "Base", "Carga", false, emptyList()) }
        runBlocking {
            app.outlines.activate(PlanOutline("home-week-plan", 1, programId, program.name, "Plan ficticio", emptyList(), emptyList(),
                listOf(DayTemplate("a", "Día A", exercises = listOf(TemplateExercise("press-ficticio", "Press ficticio")))),
                listOf(OutlineBlock("home-week-block", "Bloque ficticio")), weeks), program)
            app.repetition.repeat(programId, "home-week-1")
            app.repository.loadDay(program.findDay("home-week-1", "hw-a", 2)!!)
            trainLoaded()
            app.weekAnnotations.setNotPerformed(listOf("hw-b", "hw-d").map { DayRef(programId, "home-week-1", it, 2) }, true)
        }
        app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        device.awaitHome()
        device.clickText("Regenerar Semana 2 con lo que repetiste")
        assertNotNull(device.scrollToText("Regeneración de la semana 2 (Semana 2). Referencia: semana 1 (Semana 1), repetida: 2 intentos."))
        assertNotNull(device.scrollToText("Regenerar la semana aprobada"))
        device.clickText("Cancelar regeneración")
        assertNotNull(device.scrollToText("La semana 2 ya está en el programa (Semana 2)."))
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
