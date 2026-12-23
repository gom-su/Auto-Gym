package com.example.workoutpoc

import android.app.NotificationManager
import android.app.NotificationManager.Policy
import android.content.Intent
import android.os.SystemClock
import android.os.VibrationEffect
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.example.workoutpoc.data.*
import com.example.workoutpoc.domain.*
import com.example.workoutpoc.overlay.WorkoutOverlayService
import com.example.workoutpoc.timer.*
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

/**
 * What the system does with the vibration that ends a rest, read from its own record (`dumpsys vibrator_manager`), in
 * each ringer and Do Not Disturb mode. The phone's settings and the previous session are restored.
 */
@RunWith(AndroidJUnit4::class)
class RestAlertDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as WorkoutApplication
    private val device = UiDevice.getInstance(instrumentation)
    private val pkg = "com.example.workoutpoc"
    private val notifications = app.getSystemService(NotificationManager::class.java)
    private lateinit var previous: Pair<WorkoutState, WorkoutHistory>
    private var session = 0
    private val source = SessionSource("alert-program", "Prueba", "block", "week", "Semana", 1, "day", "Día")
    private val plan = (1..4).map { PlannedSet("Remo", it, 4, 400, 12, null, "row-$it", "row", restSeconds = REST, setType = SetType.APPROACH) }

    private fun shell(command: String): String = device.executeShellCommand(command)

    @Before fun prepare() {
        device.wakeUp(); shell("wm dismiss-keyguard")
        shell("pm grant $pkg android.permission.POST_NOTIFICATIONS")
        app.getSharedPreferences("rest-alert", 0).edit().clear().commit()
        runBlocking {
            app.repository.restore()
            previous = app.repository.withBackupAccess { it.workout to it.archive }
        }
    }

    @After fun restore() {
        app.stopService(Intent(app, WorkoutOverlayService::class.java))
        if (notifications.isNotificationPolicyAccessGranted) {
            notifications.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
            notifications.automaticZenRules.keys.forEach { notifications.removeAutomaticZenRule(it) }
            shell("cmd notification disallow_dnd $pkg")
        }
        shell("cmd notification set_dnd off"); shell("cmd audio set-ringer-mode NORMAL")
        shell("settings delete system vibrate_on"); shell("settings delete system alarm_vibration_intensity")
        device.wakeUp(); shell("wm dismiss-keyguard")
        app.getSharedPreferences("rest-alert", 0).edit().clear().commit()
        runBlocking { app.repository.replaceAll(previous.first, previous.second, allowInProgress = true) }
        device.pressHome()
    }

    private val state get() = app.repository.state.value
    private fun dispatch(event: WorkoutEvent) = runBlocking { app.repository.dispatch(state.command(event)) }

    /** A planned session resting since [restedSeconds] ago, with its service running. */
    private fun rest(restedSeconds: Int = REST - 1) {
        app.stopService(Intent(app, WorkoutOverlayService::class.java)); instrumentation.waitForIdleSync()
        val id = "alert-session-${++session}"
        val now = clockSnapshot(app)
        val at = now.copy(elapsedMillis = now.elapsedMillis - restedSeconds * 1000L, wallMillis = now.wallMillis - restedSeconds * 1000L)
        val reducer = WorkoutReducer(DemoWorkout.sets)
        var resting = reducer.load(WorkoutState(), plan, source, id)
        for (event in listOf(WorkoutEvent.StartWorkout, WorkoutEvent.CompleteSet)) resting = reducer.reduce(resting, resting.command(event), at, id)
        assertEquals(Phase.Resting, resting.phase)
        runBlocking { app.repository.replaceAll(resting, previous.second, allowInProgress = true) }
        app.startActivity(Intent(app, MainActivity::class.java).setAction("EDIT").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
        assertTrue("The app did not open", device.wait(Until.hasObject(By.pkg(pkg).depth(0)), 20_000))
        ContextCompat.startForegroundService(app, Intent(app, WorkoutOverlayService::class.java).setAction(WorkoutOverlayService.HIDE))
    }

    private fun await(message: String, timeoutMillis: Long = 8_000, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + timeoutMillis
        while (SystemClock.elapsedRealtime() < end) { if (condition()) return; SystemClock.sleep(100) }
        fail("$message. System record: ${history().takeLast(3)}")
    }

    /** The app's vibration in progress, as an alarm. */
    private fun vibrating(): Boolean = shell("dumpsys vibrator_manager").substringAfter("CurrentVibration:", "")
        .substringBefore("NextVibration:").let { pkg in it && "status = running" in it && "mUsage=ALARM" in it }

    /** The app's finished and ignored vibrations, oldest first: "date | effect | status | … | usage: …". */
    private fun history(): List<String> = shell("dumpsys vibrator_manager").lines()
        .filter { "|" in it && pkg in it }.map { it.trim().replace(Regex(" +"), " ").substringBefore(" | played") }.sorted()

    private fun assertDropped(mode: String, status: String) {
        // Not the count: the system keeps only the latest vibrations of each kind.
        val before = history().lastOrNull()
        rest()
        await("$mode: the system should record an ignored vibration") { history().lastOrNull() != before }
        assertTrue("$mode: ${history().last()}", history().last().let { status in it && "usage: ALARM" in it })
        assertFalse(mode, vibrating())
    }

    @Test fun theEndOfARestVibratesInEveryRingerModeUntilOk() {
        for (mode in listOf("NORMAL", "VIBRATE", "SILENT")) {
            shell("cmd audio set-ringer-mode $mode")
            assertNull(mode, restAlertBlock(app))
            rest()
            await("$mode: vibrating as an alarm") { vibrating() }
            dispatch(WorkoutEvent.ConfirmRest)
            await("$mode: stopped by OK", 1_500) { !vibrating() }
            assertEquals(Phase.ActiveSet, state.phase)
        }
    }

    @Test fun inSilentModePausingWaitingAndEndingStopIt() {
        shell("cmd audio set-ringer-mode SILENT")
        rest()
        await("Vibrating") { vibrating() }
        dispatch(WorkoutEvent.PauseSession); await("Stopped by the pause", 1_500) { !vibrating() }
        dispatch(WorkoutEvent.ResumeSession); await("Vibrating again after the pause") { vibrating() }
        dispatch(WorkoutEvent.StartMachineWait); await("Stopped by the machine wait", 1_500) { !vibrating() }
        dispatch(WorkoutEvent.EndMachineWait); await("Vibrating again after the wait") { vibrating() }
        dispatch(WorkoutEvent.FinishWorkout); await("Stopped at the end", 1_500) { !vibrating() }
    }

    @Test fun inSilentModeItVibratesWithTheScreenOff() {
        shell("cmd audio set-ringer-mode SILENT")
        // Time enough to open the app and turn the screen off before the rest ends.
        rest(REST - 12)
        device.sleep()
        SystemClock.sleep(1_000)
        assertFalse("The screen must be off", device.isScreenOn); assertFalse("The rest is not over yet", vibrating())
        await("Vibrating with the screen off", 20_000) { vibrating() }
        assertFalse(device.isScreenOn)
        dispatch(WorkoutEvent.ConfirmRest)
        await("Stopped with the screen off", 1_500) { !vibrating() }
    }

    @Test fun doNotDisturbLetsItThroughUnlessItSilencesAlarms() {
        for (mode in listOf("priority", "alarms")) {
            shell("cmd notification set_dnd $mode"); SystemClock.sleep(500)
            assertNull(mode, restAlertBlock(app))
            rest()
            await("$mode: vibrating as an alarm") { vibrating() }
            dispatch(WorkoutEvent.ConfirmRest)
            await("$mode: stopped", 1_500) { !vibrating() }
        }
        shell("cmd notification set_dnd none"); SystemClock.sleep(500)
        assertEquals(RestAlertBlock.DO_NOT_DISTURB, restAlertBlock(app))
        assertDropped("Total silence", "ignored_app_ops")
        shell("cmd notification set_dnd off")

        // Priority mode without alarms, set as a mode of its own: the phone's rules are not touched.
        shell("cmd notification allow_dnd $pkg")
        await("Access to set a mode") { notifications.isNotificationPolicyAccessGranted }
        notifications.notificationPolicy = Policy(Policy.PRIORITY_CATEGORY_CALLS, Policy.PRIORITY_SENDERS_ANY, Policy.PRIORITY_SENDERS_ANY)
        notifications.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
        await("Priority mode without alarms") { restAlertBlock(app) == RestAlertBlock.DO_NOT_DISTURB }
        assertDropped("Priority without alarms", "ignored_app_ops")
    }

    @Test fun withTheVibrationOffTheSessionSaysItOnce() {
        shell("settings put system vibrate_on 0")
        assertDropped("Vibration off", "ignored_for_settings")
        val text = RestAlertBlock.VIBRATION_OFF.message
        // "EDIT" opens the session under its quick-record sheet; close the sheet to read the session.
        assertNotNull(device.awaitFresh(By.text("Registro rápido"), 5_000)); device.pressBack()
        assertNotNull("Said during the rest", device.awaitFresh(By.text(text), 5_000))
        assertTrue(device.hasObject(By.text("Abrir ajustes")))
        device.clickText("Entendido")
        await("Closed", 3_000) { freshTree(); !device.hasObject(By.text(text)) }

        dispatch(WorkoutEvent.ConfirmRest); dispatch(WorkoutEvent.CompleteSet)
        SystemClock.sleep(1_500); freshTree()
        assertFalse("Not repeated in the next rest", device.hasObject(By.text(text)))

        // Turned on and later off again: it is said again.
        shell("settings delete system vibrate_on"); dispatch(WorkoutEvent.SkipRest); SystemClock.sleep(1_000)
        shell("settings put system vibrate_on 0"); dispatch(WorkoutEvent.CompleteSet)
        assertNotNull("Said again", device.awaitFresh(By.text(text), 5_000))
    }

    /** The one case that cannot be told: Android keeps this setting from apps. If this fails, it can now be read. */
    @Test fun theAlarmVibrationSettingCannotBeRead() {
        shell("settings put system alarm_vibration_intensity 0")
        assertDropped("Alarm vibration off", "ignored_for_settings")
        assertNull(restAlertBlock(app))
        assertThrows(SecurityException::class.java) { Settings.System.getInt(app.contentResolver, "alarm_vibration_intensity") }
    }

    /** Android 8 to 12 take the usage as audio attributes. This phone is newer, but it still accepts them. */
    @Test fun theOlderWayToAskIsAnAlarmToo() {
        shell("cmd audio set-ringer-mode SILENT")
        val vibrator = app.phoneVibrator()!!
        instrumentation.runOnMainSync {
            @Suppress("DEPRECATION") vibrator.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 220, 1800), 0), restAudioAttributes())
        }
        try { await("Vibrating as an alarm") { vibrating() } } finally { vibrator.cancel() }
        await("Stopped", 1_500) { !vibrating() }
    }

    private companion object { const val REST = 75 }
}
