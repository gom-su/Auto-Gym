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
import com.example.workoutpoc.catalog.exerciseReferences
import com.example.workoutpoc.data.WorkoutHistory
import com.example.workoutpoc.domain.*
import com.example.workoutpoc.history.SessionDeletion
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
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

    @Before fun prepare() {
        device.wakeUp(); device.executeShellCommand("wm dismiss-keyguard")
        sh("[ -f $folder ] && rm $folder")
        for (copy in storage.list()) storage.delete(copy)
        // Progreso adds an exercise it sees for the first time to the catalog, which is one more change to copy.
        runBlocking {
            app.programs.restore(); app.weekAnnotations.restore(); app.comments.restore()
            app.catalog.restore(); app.catalog.sync(exerciseReferences(emptyList(), listOf(session("any"))))
        }
        setHistory(emptyList())
    }

    @After fun clean() {
        for (copy in storage.list()) storage.delete(copy)
        setHistory(emptyList())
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
        device.clickText("Restaurar respaldo")
        assertNotNull(device.wait(Until.findObject(By.pkg(PICKER)), 10_000))
        if (!device.wait(Until.hasObject(By.text("Auto-Gym")), 3_000)) {
            device.wait(Until.findObject(By.desc("Show roots")), 5_000)!!.click()
            device.wait(Until.findObject(By.text("Downloads")), 5_000)!!.click()
        }
        device.pickerClick("Auto-Gym"); device.pickerClick(copies.last())
        assertNotNull(device.awaitFresh(By.text("Revisar respaldo"), 10_000))
        device.scrollToText("Restaurar y reemplazar datos"); device.clickText("Restaurar y reemplazar datos")
        device.clickText("Sí, restaurar y reemplazar")
        assertNotNull(device.awaitFresh(By.text("Respaldo restaurado correctamente."), 15_000))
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
        val text = runBlocking { BackupCodec.encode(BackupData(history = WorkoutHistory(sessions = listOf(session("old")))), at, BackupApp("1.0.1", 2)) }
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = app.contentResolver.insert(collection, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "auto-gym-respaldo-automatico.json")
            put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/Auto-Gym/")
        })!!
        app.contentResolver.openOutputStream(uri)!!.use { it.write(text.encodeToByteArray()) }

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
