package com.example.workoutpoc

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.example.workoutpoc.backup.BackupApp
import com.example.workoutpoc.backup.BackupCodec
import com.example.workoutpoc.backup.BackupData
import com.example.workoutpoc.body.BodyMetric
import com.example.workoutpoc.body.MeasureMethod
import com.example.workoutpoc.body.MeasureUnit
import com.example.workoutpoc.body.MeasurementLog
import com.example.workoutpoc.data.DataPart
import com.example.workoutpoc.data.ReadProblem
import com.example.workoutpoc.data.WorkoutHistory
import com.example.workoutpoc.data.WorkoutRepository
import com.example.workoutpoc.data.WorkoutStorage
import com.example.workoutpoc.domain.WorkoutEvent
import com.example.workoutpoc.domain.WorkoutState
import com.example.workoutpoc.domain.command
import com.example.workoutpoc.planning.ProgramCodec
import com.example.workoutpoc.planning.ProgramLibrary
import com.example.workoutpoc.planning.findDay
import com.example.workoutpoc.planning.toPlannedSets
import com.example.workoutpoc.timer.clockSnapshot
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant

/**
 * Finding 4 of the December audit on the real app: it starts with a damaged workout.json among healthy files, says which part
 * cannot be read, and a backup from the system picker brings everything back (docs/FULL_BACKUP.md).
 */
@RunWith(AndroidJUnit4::class)
class DamagedFileDeviceTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as WorkoutApplication
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

    @After fun leave() { device.executeShellCommand("rm /sdcard/Download/$BACKUP"); device.pressHome() }

    @Test fun a_damaged_session_is_announced_and_a_backup_brings_everything_back() {
        assumeTrue("Needs a clean installation: it never damages data that was already there", expected != null)
        val data = expected!!
        device.wakeUp(); device.executeShellCommand("wm dismiss-keyguard")
        device.executeShellCommand("cp ${File(app.getExternalFilesDir(null), BACKUP).absolutePath} /sdcard/Download/$BACKUP")
        device.executeShellCommand("am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Download/$BACKUP")
        app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        device.awaitHome()

        assertNotNull(device.awaitFresh(By.text("No se puede leer la sesión actual"), 10_000))
        assertEquals(mapOf(DataPart.SESSION to ReadProblem.DAMAGED), app.health.problems.value)
        assertNotNull(device.awaitFresh(By.text("No se puede saber qué día toca"), 5_000))
        assertFalse(device.hasObject(By.textContains("Aún no hay programa")))
        assertFalse(device.hasObject(By.textContains("primera medición")))
        // The rest is there to use.
        device.openTab("Plan"); device.scrollToText(data.programs.programs.single().name)
        device.openTab("Progreso"); device.clickText("Sesiones"); device.scrollToText("Exportar CSV")

        device.openTab("Hoy"); device.clickText("Ver qué hacer")
        device.clickText("Elegir respaldo")
        // The picker opens where it was last used; the newest file is at the top of both Recent and Downloads.
        if (!device.wait(Until.hasObject(By.text(BACKUP)), 5_000)) {
            device.wait(Until.findObject(By.desc("Show roots")), 5_000)?.click()
            device.wait(Until.hasObject(By.text("Open from")), 5_000); SystemClock.sleep(500)
            // Inside a folder of Downloads the path at the top says so too: the drawer's entry is below it.
            device.findObjects(By.text("Downloads")).maxBy { it.visibleBounds.top }.click()
        }
        device.pickerClick(BACKUP)
        assertNotNull(device.awaitFresh(By.text("Revisar respaldo"), 10_000))
        device.scrollToText("no se puede leer", contains = true)
        assertTrue("Looking changes nothing", damaged.contentEquals(File(app.filesDir, "datastore/${DataPart.SESSION.file}").readBytes()))
        device.clickText("Restaurar y reemplazar datos"); device.clickText("Sí, restaurar y reemplazar")

        val done = device.awaitFresh(By.textStartsWith("Respaldo restaurado correctamente."), 15_000)
        assertNotNull(done)
        assertTrue(app.health.problems.value.isEmpty())
        assertEquals(data, runBlocking { app.backups.snapshot() })
        // The damaged file is where the message says.
        fun kept(what: String) = "/sdcard/Download/Auto-Gym/" + Regex("auto-gym-$what-\\S+\\.json").find(done!!.text)!!.value
        assertEquals(damaged.decodeToString(), device.executeShellCommand("cat ${kept("ilegible")}"))
        // So is what was fine and got replaced. Opening Progreso had already filled the exercise catalogue.
        val fine = runBlocking { BackupCodec.decode(device.executeShellCommand("cat ${kept("resto")}")) }.data
        assertEquals(data.copy(workout = WorkoutState(), exercises = fine.exercises), fine)
        for (what in listOf("ilegible", "resto")) device.executeShellCommand("rm ${kept(what)}")

        device.pressBack(); device.pressBack()
        device.awaitHome()
        assertFalse(device.wait(Until.hasObject(By.textStartsWith("No se puede")), 1_500))
        assertNotNull(device.scrollToText(data.programs.programs.single().name, contains = true))
    }

    companion object {
        private const val BACKUP = "damaged-file-device.json"
        /** What the device held before the damage; null when it was not prepared. */
        private var expected: BackupData? = null
        private var damaged = ByteArray(0)

        /** Called by [ColdStartRunner]. Synthetic data only, and only on a clean installation. */
        fun prepare(context: Context) {
            val stores = File(context.filesDir, "datastore")
            if (!stores.list().isNullOrEmpty()) return
            stores.mkdirs()
            runBlocking {
                val data = sample(context)
                DataPart.entries.forEach { File(stores, it.file).writeBytes(BackupCodec.document(it, data)) }
                damaged = File(stores, DataPart.SESSION.file).run { readBytes().let { it.copyOf(it.size / 2) }.also(::writeBytes) }
                File(context.getExternalFilesDir(null), BACKUP).writeText(BackupCodec.encode(data, Instant.now(), BackupApp("prueba", 1)))
                expected = data
            }
        }

        private suspend fun sample(context: Context): BackupData {
            val program = ProgramCodec.decode(context.assets.open("examples/variable-program-v1.json").use { it.readBytes().decodeToString() })
            val day = program.findDay("week-one", "day-one-a")!!
            val session = WorkoutRepository(object : WorkoutStorage {
                private var state = WorkoutState()
                override suspend fun read() = state
                override suspend fun write(state: WorkoutState) { this.state = state }
            }, { clockSnapshot(context) }).run {
                load(day.day.toPlannedSets(), day.source)
                for (event in listOf(WorkoutEvent.StartWorkout, WorkoutEvent.SelectRir, WorkoutEvent.CompleteSet, WorkoutEvent.FinishWorkout))
                    dispatch(state.value.command(event, if (event == WorkoutEvent.SelectRir) 3 else null))
                state.value
            }
            return BackupData(workout = session, history = WorkoutHistory(sessions = listOf(session.copy(sessionId = "archivada"))),
                programs = ProgramLibrary(1, listOf(program)),
                measurements = MeasurementLog(measurements = listOf(com.example.workoutpoc.body.BodyMeasurement("peso", System.currentTimeMillis(),
                    BodyMetric.BODY_MASS, 75.2, MeasureUnit.KG, MeasureMethod.SCALE))))
        }
    }
}
