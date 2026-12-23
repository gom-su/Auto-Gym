package com.example.workoutpoc

import android.content.Intent
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.example.workoutpoc.domain.*
import com.example.workoutpoc.planning.ProgramCodec
import com.example.workoutpoc.planning.findDay
import com.example.workoutpoc.planning.toPlannedSets
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Session history through the real screen: a synthetic session is listed with its sets and edit trail, corrected and deleted. */
@RunWith(AndroidJUnit4::class)
class HistoryDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as WorkoutApplication
    private val device = UiDevice.getInstance(instrumentation)

    @Before fun prepare() {
        // Earlier tests may leave the floating workout panel up; it intercepts taps over this screen.
        app.stopService(Intent(app, com.example.workoutpoc.overlay.WorkoutOverlayService::class.java))
        device.wakeUp()
        device.executeShellCommand("wm dismiss-keyguard")
        val program = ProgramCodec.decode(app.assets.open("examples/variable-program-v1.json").use { it.readBytes().decodeToString() }
            .replace("fictional-program", "history-device-program").replace("Programa ficticio variable", "Programa ficticio de historial"))
        runBlocking {
            app.programs.restore(); app.programs.importProgram(program)
            val repo = app.repository
            repo.restore()
            repo.dispatch(repo.state.value.command(WorkoutEvent.ResetDemo))
            // Sessions of earlier tests would also count for the same plan day.
            repo.deleteProgramRecords(program.id)
            val day = program.findDay("week-one", "day-one-a")!!
            repo.load(day.day.toPlannedSets(), day.source)
            repo.dispatch(repo.state.value.command(WorkoutEvent.StartWorkout))
            // A work set is only recorded once its RIR is chosen.
            repo.dispatch(repo.state.value.command(WorkoutEvent.SelectRir, 2))
            repo.dispatch(repo.state.value.command(WorkoutEvent.CompleteSet))
            // One edit, so the detail shows the replaced version (audit trail).
            repo.state.value.let { repo.edit(it.sessionId, it.revision, 0, SetStatus.COMPLETED, SetValues(210, 7, 2), "Nota de historial") }
            repo.dispatch(repo.state.value.command(WorkoutEvent.FinishWorkout))
            repo.dispatch(repo.state.value.command(WorkoutEvent.ResetDemo))
        }
        app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        device.awaitHome()
    }

    @Test fun archived_session_is_listed_with_its_sets_and_edits() {
        device.openTab("Progreso")
        device.clickText("Sesiones")
        // Newest first: the session just archived is at the top of the list.
        val title = device.wait(Until.findObject(By.textContains("Programa ficticio de historial · Semana 1 · Día A")), 10_000)
        assertNotNull(title)
        assertTrue(device.hasObject(By.textContains("Parcial (terminada antes) · 1 completadas · 0 omitidas · 1 sin registro")))
        title!!.visibleBounds.let { device.click(it.centerX(), it.centerY()) }
        assertNotNull(device.wait(Until.findObject(By.text("Editar sesión pasada")), 5_000))
        // The review comes first and can fill the screen; the sets are below it.
        assertNotNull(device.scrollToText("Series"))
        assertNotNull(device.scrollToText("Sentadilla ficticia · serie 1"))
        assertNotNull(device.scrollToText(" × 7 @ RIR 2 · editada", contains = true))
        assertNotNull(device.scrollToText("Nota: Nota de historial"))
        assertNotNull(device.scrollToText("Versiones anteriores (1)"))
        assertNotNull(device.scrollToText(" × 8 @ RIR ", contains = true))
        device.clickText("Ver todas las sesiones")
        assertNotNull(device.wait(Until.findObject(By.textContains("Programa ficticio de historial")), 5_000))
        device.pressHome()
    }

    @Test fun past_session_editor_corrects_the_rest_of_a_set() {
        device.openTab("Progreso")
        device.clickText("Sesiones")
        val title = device.wait(Until.findObject(By.textContains("Programa ficticio de historial · Semana 1 · Día A")), 10_000)
        assertNotNull(title)
        title!!.visibleBounds.let { device.click(it.centerX(), it.centerY()) }
        device.clickText("Editar sesión pasada")
        // The editor lists the session's times above the sets.
        assertNotNull(device.wait(Until.findObject(By.text("Tiempos")), 5_000))
        assertNotNull(device.scrollToText("Hora de inicio"))
        device.scrollToText("Serie 1").click()
        // The set's own times open with its values: duration, the rest after it and its objective. Field labels are not
        // exposed as text, so each field is found by its stepper buttons.
        assertNotNull(device.scrollToText("Tiempos"))
        for (field in listOf("duración de la serie", "descanso real", "objetivo de descanso")) {
            repeat(6) {
                if (device.hasObject(By.desc("Aumentar $field"))) return@repeat
                device.swipe(device.displayWidth / 2, (device.displayHeight * 0.7).toInt(), device.displayWidth / 2,
                    (device.displayHeight * 0.45).toInt(), 30)
                device.waitForIdle()
            }
            assertNotNull(field, device.wait(Until.findObject(By.desc("Aumentar $field")), 5_000))
        }
        device.findObject(By.desc("Aumentar objetivo de descanso")).click()
        assertNotNull(device.wait(Until.findObject(By.text("Sin guardar: 1 serie")), 5_000))
        device.clickText("Guardar cambios")
        assertNotNull(device.wait(Until.findObject(By.textContains("tiempos corregidos")), 10_000))
        device.pressHome()
    }

    /** Opens the newest session of the synthetic program from Progreso > Sesiones. */
    private fun openSession() {
        device.openTab("Progreso")
        device.clickText("Sesiones")
        val title = device.wait(Until.findObject(By.textContains("Programa ficticio de historial · Semana 1 · Día A")), 10_000)
        assertNotNull(title)
        title!!.visibleBounds.let { device.click(it.centerX(), it.centerY()) }
    }
    private fun askToDelete() {
        device.scrollToText("Borrar sesión")
        device.clickText("Borrar sesión")
        assertNotNull(device.wait(Until.findObject(By.text("¿Borrar esta sesión?")), 5_000))
    }
    /** Taps the dialog's own button: the one behind it has the same text and comes first in the tree. */
    private fun confirmDelete() {
        val dialog = device.findObject(By.text("Cancelar")).visibleBounds
        val button = device.findObjects(By.text("Borrar sesión")).map { it.visibleBounds }.single { it.centerY() in dialog.top..dialog.bottom }
        device.click(button.centerX(), button.centerY())
        assertNotNull(device.wait(Until.findObject(By.textStartsWith("Sesión borrada: Día A")), 10_000))
    }
    private fun stored(file: String) = java.io.File(app.filesDir, "datastore/$file").readText()

    @Test fun deleting_a_session_says_what_happens_and_removes_only_that_session() {
        val session = app.repository.archived.value.sessions.last()
        val comment = SessionComment("history-device-comment-${System.currentTimeMillis()}", "Comentario de historial", 1L,
            session.source!!.programId, "week-one", session.sessionId, dayId = "day-one-a")
        runBlocking { app.comments.restore(); app.comments.add(comment) }
        openSession()
        askToDelete()
        assertTrue(device.hasObject(By.text("Semana 1 · Día A")))
        assertTrue(device.hasObject(By.text("1 serie")))
        assertTrue(device.hasObject(By.textContains("Día A quedará como «Sin registro»")))
        assertTrue(device.hasObject(By.text("El comentario que escribiste en ella se conserva para el agente.")))
        device.clickText("Cancelar")
        assertTrue(device.wait(Until.gone(By.text("¿Borrar esta sesión?")), 5_000))
        assertTrue(stored("history-v1.json").contains(session.sessionId))

        askToDelete()
        confirmDelete()
        // Back on the list, without the session, on screen and on disk.
        assertTrue(device.wait(Until.gone(By.textContains("Programa ficticio de historial · Semana 1 · Día A")), 5_000))
        assertTrue(device.hasObject(By.text("Sesiones")))
        assertFalse(stored("history-v1.json").contains(session.sessionId))
        assertFalse(stored("session-comments-v1.json").contains(session.sessionId))
        assertEquals(comment.copy(sessionId = null), app.comments.log.value.comments.single { it.id == comment.id })
        runBlocking { app.comments.removeProgram(comment.programId) }
        device.pressHome()
    }

    @Test fun a_session_can_be_deleted_only_after_it_ends_even_before_it_is_archived() {
        val repo = app.repository
        val running = runBlocking {
            repo.deleteSession(repo.archived.value.sessions.last().sessionId)
            val day = app.programs.library.value.programs.single { it.id == "history-device-program" }.findDay("week-one", "day-one-a")!!
            repo.load(day.day.toPlannedSets(), day.source)
            repo.dispatch(repo.state.value.command(WorkoutEvent.StartWorkout))
            repo.dispatch(repo.state.value.command(WorkoutEvent.SelectRir, 2))
            repo.dispatch(repo.state.value.command(WorkoutEvent.CompleteSet))
            repo.state.value.sessionId
        }
        openSession()
        assertNotNull(device.scrollToText("Esta sesión está en curso. Para borrarla, termínala primero."))
        assertFalse(device.hasObject(By.text("Borrar sesión")))
        device.clickText("Ver todas las sesiones")

        runBlocking { repo.dispatch(repo.state.value.command(WorkoutEvent.FinishWorkout)) }
        assertTrue(repo.archived.value.sessions.none { it.sessionId == running })
        device.openTab("Hoy")
        openSession()
        askToDelete()
        confirmDelete()
        assertEquals(WorkoutState(), repo.state.value)
        assertFalse(stored("workout.json").contains(running))
        // Nothing is left that closing the session or loading another day could archive.
        runBlocking { repo.dispatch(repo.state.value.command(WorkoutEvent.ResetDemo)) }
        assertFalse(stored("history-v1.json").contains(running))
        device.pressHome()
    }

    /** The picker redraws while it loads its roots, so nodes can go stale between finding and tapping: retry. */
    private fun retry(block: () -> Unit) {
        repeat(5) { try { block(); return } catch (_: StaleObjectException) { SystemClock.sleep(300) } catch (_: NullPointerException) { SystemClock.sleep(300) } }
        block()
    }
    private fun pickerTap(selector: BySelector, required: Boolean = true): Boolean {
        repeat(5) {
            try {
                val node = device.wait(Until.findObject(selector), 3_000) ?: return@repeat
                node.click(); device.waitForIdle(); return true
            } catch (_: StaleObjectException) { SystemClock.sleep(300) }
        }
        if (required) fail("Missing in picker: $selector")
        return false
    }

    @Test fun csv_export_writes_the_recorded_sets_through_the_save_dialog() {
        device.openTab("Progreso")
        device.clickText("Sesiones")
        device.clickText("Exportar CSV")
        // The save picker may open on a location that cannot hold files (e.g. Recent): choose Downloads explicitly.
        pickerTap(By.desc("Show roots"), required = false)
        pickerTap(By.text("Downloads"), required = false)
        val outputName = "history-export-${System.currentTimeMillis()}.csv"
        retry { device.wait(Until.findObject(By.clazz("android.widget.EditText")), 5_000)!!.text = outputName }
        if (!pickerTap(By.res("com.google.android.documentsui", "button1"), required = false)) pickerTap(By.text("SAVE"))
        assertNotNull(device.scrollToText("Historial exportado en CSV."))
        val path = device.executeShellCommand("find /sdcard/Download -name $outputName").trim()
        assertTrue(path.isNotEmpty())
        val csv = device.executeShellCommand("cat $path")
        assertTrue(csv.startsWith("session_id,started_at,ended_at,program,"))
        assertTrue(csv.contains("Programa ficticio de historial,Semana 1,Día A,PARTIAL (ENDED_EARLY),set,Sentadilla ficticia,"))
        assertTrue(csv.contains(",Nota de historial,"))
        device.executeShellCommand("rm $path")
        device.pressHome()
    }
}
