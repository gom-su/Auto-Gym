package com.example.workoutpoc

import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.content.res.Configuration
import android.os.SystemClock
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.example.workoutpoc.data.*
import com.example.workoutpoc.domain.*
import com.example.workoutpoc.notification.WorkoutNotificationManager
import com.example.workoutpoc.overlay.WorkoutOverlayService
import com.example.workoutpoc.timer.clockSnapshot
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File

/** Real taps on the lock screen of a phone secured with a PIN. The PIN is always removed and prior data restored. */
@RunWith(AndroidJUnit4::class)
class LockScreenDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as WorkoutApplication
    private val device = UiDevice.getInstance(instrumentation)
    private val pkg = "com.example.workoutpoc"
    private val keyguard = app.getSystemService(KeyguardManager::class.java)
    private var pinSet = false
    private lateinit var previous: Pair<WorkoutState, WorkoutHistory>
    private val source = SessionSource("lock-program", "Prueba", "block", "week", "Semana", 1, "day", "Día")
    private val plan = listOf(
        PlannedSet("Remo en máquina", 1, 2, 400, 12, null, "row-1", "row", restSeconds = 75),
        PlannedSet("Remo en máquina", 2, 2, 400, 12, null, "row-2", "row", restSeconds = 75))
    private val cardio = listOf(PlannedCardio("bike", "Bicicleta", 600))
    private val state get() = app.repository.state.value

    @Before fun prepare() {
        unlock()
        device.executeShellCommand("pm grant $pkg android.permission.POST_NOTIFICATIONS")
        runBlocking {
            app.repository.restore(); app.settings.restore()
            previous = app.repository.withBackupAccess { it.workout to it.archive }
            app.settings.setLockScreenControls(true)
        }
    }

    @After fun restore() {
        if (pinSet) device.executeShellCommand("locksettings clear --old $PIN")
        unlock()
        app.stopService(Intent(app, WorkoutOverlayService::class.java))
        runBlocking {
            app.settings.setLockScreenControls(true)
            app.repository.replaceAll(previous.first, previous.second, allowInProgress = true)
        }
        device.pressHome()
    }

    private fun unlock() {
        val end = SystemClock.elapsedRealtime() + 8_000
        do {
            device.wakeUp(); device.executeShellCommand("wm dismiss-keyguard"); SystemClock.sleep(500)
        } while (keyguard.isKeyguardLocked && SystemClock.elapsedRealtime() < end)
        assertFalse("The phone could not be unlocked", keyguard.isKeyguardLocked)
    }

    private fun session(): WorkoutState {
        val reducer = WorkoutReducer(DemoWorkout.sets)
        val loaded = reducer.load(WorkoutState(), plan, source, "lock-session", cardioPlan = cardio)
        return reducer.reduce(loaded, loaded.command(WorkoutEvent.StartWorkout), clockSnapshot(app), "lock-session")
    }

    private fun startLocked() {
        runBlocking { app.repository.replaceAll(session(), previous.second, allowInProgress = true) }
        app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
        assertTrue(device.wait(Until.hasObject(By.pkg(pkg).depth(0)), 8_000))
        ContextCompat.startForegroundService(app, Intent(app, WorkoutOverlayService::class.java).setAction(WorkoutOverlayService.HIDE))
        SystemClock.sleep(1_000)
        pinSet = true
        device.executeShellCommand("locksettings set-pin $PIN")
        device.sleep(); SystemClock.sleep(1_500); device.wakeUp(); SystemClock.sleep(1_000)
        assertLocked()
    }

    private fun assertLocked() =
        assertTrue("The phone must stay locked", keyguard.isDeviceLocked)

    private fun await(message: String, condition: (WorkoutState) -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 6_000
        while (SystemClock.elapsedRealtime() < end) { if (condition(state)) return; SystemClock.sleep(50) }
        fail("$message: $state")
    }

    private fun find(id: String): UiObject2 {
        val end = SystemClock.elapsedRealtime() + 6_000
        while (SystemClock.elapsedRealtime() < end) {
            device.wakeUp() // the lock screen turns off after a few seconds without touches
            freshTree()
            device.wait(Until.findObject(By.res(pkg, id)), 500)?.let { return it }
        }
        screenshot("missing-$id")
        throw AssertionError("Missing on the lock screen: $id")
    }

    /** One tap on the collapsed row, at a person's pace: the double-tap guard has to be over. */
    private fun tap(id: String) {
        SystemClock.sleep(900)
        repeat(3) { try { find(id).click(); return } catch (_: StaleObjectException) { } }
        fail("Could not tap $id")
    }

    private fun screenshot(name: String) {
        SystemClock.sleep(800) // SystemUI draws an update a moment after it is posted
        val file = File(app.getExternalFilesDir("lock-evidence"), "$name.png")
        device.takeScreenshot(file)
        device.executeShellCommand("mkdir -p /sdcard/Download/lock-evidence")
        device.executeShellCommand("cp ${file.absolutePath} /sdcard/Download/lock-evidence/$name.png")
    }

    @Test fun wholeSessionRunsFromTheLockScreenWithoutUnlocking() {
        startLocked()
        screenshot("1-rir-missing")
        tap("compact_rir2"); await("RIR chosen") { it.values.rir == 2 }
        tap("compact_pause"); await("Paused during a set") { it.paused != null }
        screenshot("2-paused")
        tap("compact_complete"); await("Resumed") { it.paused == null }
        tap("compact_complete"); await("Set completed") { it.phase == Phase.Resting && it.records.size == 1 }
        screenshot("3-rest")
        tap("compact_pause"); await("Paused during the rest") { it.paused != null }
        tap("compact_complete"); await("Rest resumed") { it.paused == null && it.phase == Phase.Resting }
        tap("compact_complete"); await("Rest skipped") { it.phase == Phase.ActiveSet && it.index == 1 }
        // The RIR of the previous set is proposed, so this one needs a single tap.
        tap("compact_complete"); await("Second set completed") { it.records.size == 2 }
        tap("compact_complete"); await("Cardio started") { it.phase == Phase.ActiveCardio }
        tap("compact_pause"); await("Paused during cardio") { it.paused != null }
        tap("compact_complete"); await("Cardio resumed") { it.paused == null }
        screenshot("4-cardio")
        tap("compact_complete"); await("Cardio finished") { it.phase == Phase.Completed && it.cardio.size == 1 }
        assertLocked()
        assertEquals(listOf(2, 2), state.records.map { it.values.rir })
    }

    @Test fun aDoubleTapAdvancesOneStepOnly() {
        startLocked()
        tap("compact_rir1"); await("RIR chosen") { it.values.rir == 1 }
        SystemClock.sleep(900)
        val at = find("compact_complete").visibleCenter
        for (gap in listOf(120L, 550L)) {
            val before = state
            device.click(at.x, at.y); SystemClock.sleep(gap); device.click(at.x, at.y)
            SystemClock.sleep(1_500)
            assertEquals("Second tap after $gap ms", before.revision + 1, state.revision)
        }
        assertEquals(1, state.records.size)
        assertEquals(Phase.ActiveSet, state.phase)
        assertLocked()
    }

    @Test fun switchedOffItIsNotShownWhileLocked() {
        runBlocking { app.settings.setLockScreenControls(false) }
        startLocked()
        freshTree()
        assertFalse(device.wait(Until.hasObject(By.res(pkg, "compact_pause")), 3_000))
        runBlocking { app.settings.setLockScreenControls(true) }
        find("compact_pause")
    }

    @Test fun theChannelIsQuietAndReplacesTheOneHiddenOnTheLockScreen() {
        val manager = app.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(WorkoutNotificationManager.SILENT_CHANNEL, "Antiguo", NotificationManager.IMPORTANCE_LOW))
        WorkoutNotificationManager(app)
        assertNull(manager.getNotificationChannel(WorkoutNotificationManager.SILENT_CHANNEL))
        val channel = manager.getNotificationChannel(WorkoutNotificationManager.CHANNEL)
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, channel.importance)
        assertNull(channel.sound); assertFalse(channel.shouldVibrate())
    }

    @Test fun collapsedRowFitsItsHeightWithALargeFont() {
        val set = session()
        val reducer = WorkoutReducer(DemoWorkout.sets)
        fun WorkoutState.on(event: WorkoutEvent, rir: Int? = null) = reducer.reduce(this, command(event, rir), clockSnapshot(app), "lock-session")
        val ready = set.on(WorkoutEvent.SelectRir, 4)
        val states = listOf(set, ready, ready.on(WorkoutEvent.PauseSession), ready.on(WorkoutEvent.CompleteSet), ready.on(WorkoutEvent.StartMachineWait))
        instrumentation.runOnMainSync {
            val context = app.createConfigurationContext(Configuration(app.resources.configuration).apply { fontScale = 1.3f })
            val density = context.resources.displayMetrics.density
            for (state in states) {
                val row = WorkoutNotificationManager(context).build(state).contentView.apply(context, FrameLayout(context))
                row.measure(View.MeasureSpec.makeMeasureSpec((240 * density).toInt(), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                row.layout(0, 0, row.measuredWidth, row.measuredHeight)
                // Android 12+ clips anything over 48 dp.
                assertTrue(row.measuredHeight <= (48 * density).toInt() + 1)
                val text = row.findViewById<View>(R.id.compact_title).parent as View
                if (text.isShown || state !== set) assertTrue("Text is cut in ${state.phase}", text.measuredHeight <= row.measuredHeight)
                val button = row.findViewById<TextView>(R.id.compact_complete)
                if (state !== set) assertEquals("Button text is cut", 0, button.layout.getEllipsisCount(button.lineCount - 1))
                // The load and repetitions about to be recorded shrink before they are cut.
                val detail = row.findViewById<TextView>(R.id.compact_detail)
                if (state === ready) assertEquals("Load or reps are cut", 0, detail.layout.getEllipsisCount(0))
                val pause = row.findViewById<View>(R.id.compact_pause)
                if (state.paused == null) assertTrue(pause.width >= (48 * density).toInt() && pause.height >= (48 * density).toInt())
            }
        }
    }

    private companion object { const val PIN = "1234" }
}
