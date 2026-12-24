package com.example.workoutpoc

import android.content.ContentValues
import android.content.Intent
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.example.workoutpoc.backup.*
import com.example.workoutpoc.body.*
import com.example.workoutpoc.body.BodyMeasurement
import com.example.workoutpoc.catalog.exerciseReferences
import com.example.workoutpoc.data.WorkoutHistory
import com.example.workoutpoc.domain.*
import com.example.workoutpoc.exchange.*
import com.example.workoutpoc.history.SessionDeletion
import com.example.workoutpoc.planning.*
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** The automatic copies as the person finds them in Downloads → Auto-Gym (docs/FULL_BACKUP.md). */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 34)
class AutomaticCopyDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as WorkoutApplication
    private val device = UiDevice.getInstance(instrumentation)
    private val storage = DownloadsCopyStorage(app)
    private val repo = app.repository
    private val folder = "/sdcard/Download/Auto-Gym"

    /** A real shell: executeShellCommand has neither quotes nor redirection, and these names have spaces. */
    private fun sh(script: String): String {
        val (out, input, _) = instrumentation.uiAutomation.executeShellCommandRwe("sh")
        ParcelFileDescriptor.AutoCloseOutputStream(input).use { it.write(script.encodeToByteArray()) }
        return ParcelFileDescriptor.AutoCloseInputStream(out).use { it.readBytes().decodeToString() }.trim()
    }

    private fun names() = storage.list().map { it.name }.sorted()
    private fun dataIn(name: String) = runBlocking { BackupCodec.decodeBytes(storage.read(storage.list().single { it.name == name })).data }
    private fun sessionsIn(name: String) = dataIn(name).run { (history.sessions + workout).filter { it.startedAtMillis != null }.map { it.sessionId } }
    private fun onlyCopy(besides: String? = null) = names().filter { it != besides }.let { assertEquals("Copies made: $it", 1, it.size); it.single() }
    private fun recorded() = repo.archived.value.sessions.map { it.sessionId }

    /** Copies and their tidying run in the background after a workout or a deletion. */
    private fun awaitNames(what: String, condition: (List<String>) -> Boolean): List<String> {
        val end = SystemClock.elapsedRealtime() + 15_000
        while (true) {
            val names = names()
            if (condition(names)) return names
            if (SystemClock.elapsedRealtime() > end) fail("$what: $names")
            SystemClock.sleep(200)
        }
    }

    private fun setHistory(sessions: List<WorkoutState>) = runBlocking { repo.replaceAll(WorkoutState(), WorkoutHistory(sessions = sessions), allowInProgress = true) }
    private fun session(id: String, sets: Int = 2, name: String = "Día de prueba") = WorkoutState(id, Phase.Completed, sets - 1, sets + 1L,
        plan = List(sets) { PlannedSet("Remo", it + 1, sets, 400, 12, 2, "row-$it", "row", restSeconds = 60) },
        records = List(sets) { SetRecord(it, "Remo", it + 1, SetValues(400, 12, 2), START + it * 90_000L, "row-$it") },
        source = SessionSource("copy-program", "Programa de copias", "block", "week", "Semana 1", 1, "day", name),
        startedAtMillis = START, endedAtMillis = START + 3_600_000)

    // The program those sessions belong to, and the plan that follows it.
    private fun week(name: String, kg: Double) = WeekPlan("week", name, 1, listOf(SessionPlan("day", "Día de prueba", listOf(
        ExercisePrescription("row-exercise", "row", "Remo", List(2) { SetPrescription("row-$it", 12, 2, PrescribedLoad(kg, LoadUnit.KG, LoadBasis.TOTAL), 60) })))))
    private val program = TrainingProgram("copy-program", "Programa de copias", listOf(TrainingBlock("block", "Bloque 1", listOf(week("Semana 1", 40.0)))))
    private val plan = PlanOutline("copy-plan", 1, program.id, program.name, "Plan de copias", emptyList(), emptyList(),
        listOf(DayTemplate("a", "Día de prueba", exercises = listOf(TemplateExercise("row", "Remo")))), listOf(OutlineBlock("block", "Bloque 1")),
        listOf(OutlineWeek(1, "block", "Base", "Carga", false, emptyList())))

    private fun seedPlan() {
        runBlocking { app.programs.importProgram(program); app.outlines.activate(plan, program) }
        setHistory(listOf(session("s1"), session("s2")))
    }
    private fun removePlan() = runBlocking {
        PlanDeletion(app.outlines, app.programs, app.weekAnnotations, app.proposals, app.comments, app.exchanges, repo).delete(program.id)
    }
    private fun savedProgram() = app.programs.library.value.programs.find { it.id == program.id }

    @Before fun prepare() {
        device.wakeUp(); device.executeShellCommand("wm dismiss-keyguard")
        sh("[ -f $folder ] && rm $folder")
        for (copy in storage.list()) storage.delete(copy)
        // Progreso adds an exercise it sees for the first time to the catalog, which is one more change to copy.
        runBlocking {
            app.programs.restore(); app.weekAnnotations.restore(); app.comments.restore()
            app.outlines.restore(); app.proposals.restore(); app.exchanges.restore(); app.measurements.restore()
            app.catalog.restore(); app.catalog.sync(exerciseReferences(emptyList(), listOf(session("any"))))
        }
        setHistory(emptyList()); removePlan()
    }

    @After fun clean() {
        sh("[ -f $folder ] && rm $folder")
        for (copy in storage.list()) storage.delete(copy)
        setHistory(emptyList()); removePlan()
        device.pressHome()
    }

    private fun open() {
        app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        device.awaitHome()
    }
    private fun openBackup() {
        device.openSettings(); device.scrollToText("Respaldo completo"); device.clickText("Respaldo completo")
        assertNotNull(device.awaitFresh(By.text("Copias automáticas"), 5_000))
    }
    /** Records one set of a two-set day, ends the workout and closes its review, as from the session screen. */
    private fun train(day: String): String = runBlocking {
        val plan = session("plan", name = day)
        repo.load(plan.plan, plan.source!!)
        for (event in listOf(WorkoutEvent.StartWorkout, WorkoutEvent.CompleteSet, WorkoutEvent.FinishWorkout)) {
            if (event == WorkoutEvent.CompleteSet) repo.dispatch(repo.state.value.command(WorkoutEvent.SelectRir, 2))
            repo.dispatch(repo.state.value.command(event))
        }
        repo.state.value.sessionId.also { repo.dispatch(repo.state.value.command(WorkoutEvent.ResetDemo)) }
    }
    private fun askToDelete(day: String) {
        device.openTab("Progreso"); device.clickText("Sesiones")
        val row = device.awaitFresh(By.textContains(day), 10_000)!!.visibleBounds
        device.click(row.centerX(), row.centerY())
        assertNotNull(device.scrollToText("Borrar sesión")); device.clickText("Borrar sesión")
        assertNotNull(device.awaitFresh(By.text("¿Borrar esta sesión?"), 5_000))
    }
    /** The dialog's own button: the one behind it has the same text. */
    private fun confirmButton() = device.awaitFresh(By.text("Cancelar"), 5_000)!!.visibleBounds.let { cancel ->
        device.findObjects(By.text("Borrar sesión")).map { it.visibleBounds }.single { it.centerY() in cancel.top..cancel.bottom } }

    private fun askToDeletePlan() {
        device.openTab("Plan"); device.clickText("Planes de periodización"); device.clickText("${plan.name} v${plan.version}")
        assertNotNull(device.scrollToText("Borrar plan y entrenamientos")); device.clickText("Borrar plan y entrenamientos")
        assertNotNull(device.awaitFresh(By.text("¿Borrar el plan y sus entrenamientos?"), 5_000))
    }
    /** A button by its whole text: others on the screen behind start with the same word. */
    private fun tapButton(text: String) {
        val button = device.awaitFresh(By.text(text), 8_000)
        assertNotNull("Missing: $text", button)
        button!!.visibleBounds.let { device.click(it.centerX(), it.centerY()) }
    }
    private fun restoreFromFolder(file: String) {
        device.clickText("Restaurar respaldo")
        assertNotNull(device.wait(Until.findObject(By.pkg(PICKER)), 10_000))
        if (!device.wait(Until.hasObject(By.text("Auto-Gym")), 3_000)) {
            // The drawer slides in, so a node found on the way can be gone by the time it is tapped.
            device.clickText("Show roots"); device.pickerClick("Downloads")
        }
        device.pickerClick("Auto-Gym"); device.pickerClick(file)
        assertNotNull(device.awaitFresh(By.text("Revisar respaldo"), 10_000))
        device.scrollToText("Restaurar y reemplazar datos"); device.clickText("Restaurar y reemplazar datos")
        device.clickText("Sí, restaurar y reemplazar")
        assertNotNull(device.awaitFresh(By.text("Respaldo restaurado correctamente."), 15_000))
    }
    /** A file of this app in the folder that is not one of its dated copies. */
    private fun putFile(name: String, data: BackupData, at: Instant) {
        val text = runBlocking { BackupCodec.encode(data, at, BackupApp("1.0.1", 2)) }
        val uri = app.contentResolver.insert(MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/Auto-Gym/")
        })!!
        app.contentResolver.openOutputStream(uri)!!.use { it.write(text.encodeToByteArray()) }
    }

    @Test fun a_session_deleted_by_mistake_comes_back_from_the_copy_made_before() {
        open(); openBackup()
        assertNotNull(device.awaitFresh(By.text("Esta instalación todavía no ha hecho ninguna copia."), 5_000))
        assertNotNull(device.scrollToText("Si reinstalaste la app, en Descargas → Auto-Gym puede haber copias anteriores."))
        device.pressBack(); device.pressBack(); device.awaitHome()

        val first = train("Día uno")
        awaitNames("one copy per workout, although its review was closed too") { it.size == 1 }
        val second = train("Día dos")
        val copies = awaitNames("the second workout") { it.size == 2 }
        assertEquals(listOf(listOf(first), listOf(first, second)), copies.map { sessionsIn(it).sorted().sortedBy { id -> id != first } })
        assertTrue("$copies", copies.all { it.matches(Regex("""\d{4}-\d\d-\d\d \d\dh\d\dm\d\d respaldo Auto-Gym [a-z0-9]{4}\.json""")) })

        askToDelete("Día dos")
        confirmButton().let { device.click(it.centerX(), it.centerY()) }
        assertNotNull(device.awaitFresh(By.textStartsWith("Sesión borrada: Día dos"), 10_000))
        assertEquals(listOf(first), recorded())
        assertEquals("the last copy already had it", copies, names())

        openBackup()
        assertNotNull("the screen names the last copy", device.awaitFresh(By.textContains(copies.last()), 5_000))
        restoreFromFolder(copies.last())
        assertEquals(setOf(first, second), recorded().toSet())
        assertEquals("what there was before restoring has its own copy", listOf(first), sessionsIn(awaitNames("before restoring") { it.size == 3 }.last()))
    }

    @Test fun many_deletions_in_a_row_keep_the_copy_that_had_everything() {
        setHistory((1..12).map { session("s$it") })
        val deletion = SessionDeletion(repo, app.comments, app.programs, app.weekAnnotations)
        for (i in 1..9) runBlocking { assertTrue(app.copyGuard.allows(CopiedAction.DeleteSession)); assertTrue(deletion.delete("s$i")) }
        val copies = awaitNames("the first one and the last five") { it.size == 6 }
        assertEquals((1..12).map { "s$it" }, sessionsIn(copies.first()))
        assertEquals((4..8).map { n -> (n + 1..12).map { "s$it" } }, copies.drop(1).map(::sessionsIn))
    }

    @Test fun after_a_reinstall_the_files_of_the_other_install_stay_as_they_were() {
        // Android takes the files of an uninstalled app away from it: to this install they are as those the shell writes.
        val names = listOf("auto-gym-respaldo-automatico.json", "2030-01-01 00h00m00 respaldo Auto-Gym zzzz.json", "2020-01-01 00h00m00 respaldo Auto-Gym zzzz.json")
        sh("mkdir -p $folder\n" + names.joinToString("\n") { "echo '$it' > '$folder/$it'" })
        try {
            runBlocking { app.backupExporter.refreshAutomatic() }
            assertEquals(AutomaticCopyStatus(checked = true), app.backupExporter.automatic.value)
            for (i in 1..7) { setHistory((1..i).map { session("s$it") }); runBlocking { app.backupExporter.copyNow() } }
            val own = awaitNames("the last five") { it.size == 5 }
            assertEquals(own.last(), app.backupExporter.automatic.value.last?.name)
            assertEquals((own + names).sorted(), sh("ls $folder").lines().sorted())
            for (name in names) assertEquals(name, sh("cat '$folder/$name'"))
        } finally { for (name in names) sh("rm '$folder/$name'") }
    }

    @Test fun the_single_file_of_an_earlier_version_gets_its_date() {
        val at = Instant.parse("2026-11-03T08:00:00Z")
        putFile("auto-gym-respaldo-automatico.json", BackupData(history = WorkoutHistory(sessions = listOf(session("old")))), at)

        runBlocking { app.backupExporter.refreshAutomatic() }
        val dated = names().single()
        assertEquals(at.atZone(ZoneId.systemDefault()).toLocalDateTime(), CopyName.time(dated))
        assertEquals(dated, app.backupExporter.automatic.value.last?.name)
        assertEquals("no file is left with the old name", dated, sh("ls $folder"))
        assertEquals(listOf("old"), sessionsIn(dated))
        setHistory(listOf(session("new"))); runBlocking { app.backupExporter.copyNow() }
        assertEquals("it is one more copy", 2, names().size); assertEquals(dated, names().first())
    }

    @Test fun when_the_copy_fails_the_person_decides_before_anything_is_deleted() {
        setHistory(listOf(session("kept", name = "Día de falla")))
        // Without its folder no copy can be written: a file is in its place.
        sh("rmdir $folder; echo x > $folder")
        open()
        askToDelete("Día de falla")
        confirmButton().let { device.click(it.centerX(), it.centerY()) }
        assertNotNull(device.awaitFresh(By.text("No se pudo hacer la copia"), 10_000))
        assertEquals(listOf("kept"), recorded())
        device.clickText("Cancelar")
        assertNotNull(device.awaitFresh(By.text("No se borró la sesión."), 5_000))
        assertEquals(listOf("kept"), recorded())
        assertNotNull(app.backupExporter.automatic.value.error)

        device.scrollToText("Borrar sesión"); device.clickText("Borrar sesión")
        confirmButton().let { device.click(it.centerX(), it.centerY()) }
        assertNotNull(device.awaitFresh(By.text("Borrar sin copia"), 10_000)); device.clickText("Borrar sin copia")
        assertNotNull(device.awaitFresh(By.textStartsWith("Sesión borrada: Día de falla"), 10_000))
        assertEquals(emptyList<String>(), recorded())
    }

    // The dialogs promise a copy. In each of these the folder is empty until the action, so the only copy is its own.

    @Test fun the_copy_before_deleting_a_plan_has_it_with_its_sessions() {
        seedPlan(); val trained = repo.archived.value.sessions
        open(); askToDeletePlan()
        assertEquals("asking copies nothing", emptyList<String>(), names())
        tapButton("Borrar")
        assertNotNull(device.awaitFresh(By.textStartsWith("Plan «${plan.name}» borrado"), 10_000))
        assertNull(savedProgram()); assertTrue(app.outlines.outlines.value.active.none { it.id == plan.id }); assertEquals(emptyList<String>(), recorded())
        val copy = dataIn(onlyCopy())
        assertEquals(plan, copy.planOutlines.active.single { it.programId == program.id })
        assertEquals(program, copy.programs.programs.single { it.id == program.id })
        assertEquals(trained, copy.history.sessions)
    }

    @Test fun the_copy_before_deleting_a_measurement_has_it() {
        val zone = ZoneId.systemDefault(); val day = LocalDate.now(zone).minusDays(1); val before = app.measurements.log.value
        val measured = BodyMeasurement("copy-weight", day.atTime(12, 0).atZone(zone).toInstant().toEpochMilli(), BodyMetric.BODY_MASS, 81.2, MeasureUnit.KG, MeasureMethod.SCALE)
        try {
            runBlocking { app.measurements.replaceAll(MeasurementLog(measurements = listOf(measured))) }
            open(); device.openTab("Progreso"); device.clickText("Cuerpo"); device.scrollToText("Historial"); device.scrollToText(fullDate(day))
            device.clickText("Eliminar medición del ${fullDate(day)}")
            assertNotNull(device.awaitFresh(By.textStartsWith("¿Eliminar la medición"), 5_000))
            assertEquals(emptyList<String>(), names())
            tapButton("Eliminar")
            assertNotNull(device.awaitFresh(By.text("Medición eliminada."), 10_000))
            assertEquals(emptyList<BodyMeasurement>(), app.measurements.log.value.measurements)
            assertEquals(listOf(measured), dataIn(onlyCopy()).measurements.measurements)
        } finally { runBlocking { app.measurements.replaceAll(before) } }
    }

    @Test fun the_copy_before_replacing_a_week_has_the_earlier_one_with_its_sessions() {
        seedPlan(); val trained = repo.archived.value.sessions
        val corrected = week("Semana 1 corregida", 41.0)
        runBlocking { app.exchanges.replaceAll(app.exchanges.archive.value.let { it.copy(packages = it.packages + ExchangePackage(2, ExchangeType.WeekProposal, "copy-import",
            "2026-12-20T12:00:00Z", proposal = WeekProposal("copy-proposal", 1, program.id, "block", "Claude", corrected, emptyList(), listOf("Remo: subes 1 kg.")))) }) }
        open(); device.openTab("Agente"); device.clickText("Propuestas de semana"); device.clickText(corrected.name)
        tapButton("Reemplazar…")
        assertNotNull(device.awaitFresh(By.textContains("Antes se guarda una copia de todos tus datos."), 8_000))
        assertEquals(emptyList<String>(), names())
        tapButton("Confirmar reemplazo")
        assertNotNull(device.awaitFresh(By.textStartsWith("${corrected.name} aprobada: reemplaza la anterior"), 10_000))
        assertEquals(corrected, savedProgram()!!.blocks.single().weeks.single()); assertEquals(emptyList<String>(), recorded())
        val copy = dataIn(onlyCopy())
        assertEquals(program, copy.programs.programs.single { it.id == program.id })
        assertEquals(trained, copy.history.sessions)
    }

    @Test fun the_copy_before_restoring_has_what_the_backup_replaced() {
        setHistory(listOf(session("only-here")))
        val export = "auto-gym-respaldo-2026-11-03.json"
        putFile(export, runBlocking { app.backups.snapshot() }.copy(history = WorkoutHistory(sessions = listOf(session("in-the-file")))), Instant.parse("2026-11-03T08:00:00Z"))
        open(); openBackup(); restoreFromFolder(export)
        assertEquals(listOf("in-the-file"), recorded())
        assertEquals(listOf("only-here"), sessionsIn(onlyCopy(besides = export)))
    }

    @Test fun cancelling_when_the_copy_fails_leaves_the_plan_and_everything_else_as_it_was() {
        seedPlan()
        sh("rmdir $folder; echo x > $folder")
        open(); askToDeletePlan()
        val before = runBlocking { app.backups.snapshot() }
        tapButton("Borrar")
        assertNotNull(device.awaitFresh(By.text("No se pudo hacer la copia"), 10_000))
        tapButton("Cancelar")
        assertNotNull(device.awaitFresh(By.text("No se borró el plan."), 8_000))
        assertEquals(before, runBlocking { app.backups.snapshot() })
        assertEquals(program, savedProgram()); assertEquals(listOf("s1", "s2"), recorded())
    }

    @Test fun a_double_tap_with_a_thousand_sets_deletes_once_and_soon() {
        val long = (1..50).map { session("long-$it", sets = 20) }
        setHistory(long + session("target", name = "Día doble").run { copy(startedAtMillis = START + 86_400_000, endedAtMillis = START + 90_000_000) }) // The newest: first in the list.
        open()
        askToDelete("Día doble")
        val button = confirmButton()
        val start = SystemClock.elapsedRealtime()
        repeat(2) { device.click(button.centerX(), button.centerY()) }
        assertNotNull(device.awaitFresh(By.textStartsWith("Sesión borrada: Día doble"), 10_000))
        val shown = SystemClock.elapsedRealtime() - start
        assertEquals(50, recorded().size)
        assertEquals(1, names().size); assertEquals(51, sessionsIn(names().single()).size)
        val times = (1..5).map { i ->
            setHistory(long + session("again-$i"))
            val from = SystemClock.elapsedRealtime(); runBlocking { app.backupExporter.copyNow() }; SystemClock.elapsedRealtime() - from
        }
        Log.i("AutoGymBackup", "1,000 sets: deleted and shown in $shown ms; copies of ${storage.list().first().let { storage.read(it).size / 1024 }} KiB in $times ms")
        assertTrue("A copy must not make an action feel stuck: $times", times.sorted()[2] < 2_000)
    }

    private companion object {
        const val START = 1_790_000_000_000
        const val PICKER = "com.google.android.documentsui"
    }
}
