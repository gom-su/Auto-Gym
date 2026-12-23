package com.example.workoutpoc

import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityWindowInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.example.workoutpoc.body.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/** ANA-03 through the real UI: a visit typed in one form, kept apart from another method, corrected and deleted. */
@RunWith(AndroidJUnit4::class)
class BodyMeasurementDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as WorkoutApplication
    private val device = UiDevice.getInstance(instrumentation)
    private val zone = ZoneId.systemDefault()
    private val today = LocalDate.now(zone)
    private var before = MeasurementLog()

    private fun reading(id: String, daysAgo: Long, field: VisitField, value: Double, method: MeasureMethod = MeasureMethod.BIA) =
        BodyMeasurement(id, today.minusDays(daysAgo).atTime(12, 0).atZone(zone).toInstant().toEpochMilli(), field.metric, value, field.unit, method)

    @Before fun prepare() {
        device.wakeUp()
        device.executeShellCommand("wm dismiss-keyguard")
        runBlocking {
            app.measurements.restore()
            before = app.measurements.log.value
            // Synthetic: a bioimpedance visit a month ago, after a DEXA reading and a weight from a plain scale.
            app.measurements.replaceAll(MeasurementLog(measurements = listOf(
                reading("device-scale", 50, VisitField.Weight, 84.0, MeasureMethod.SCALE), reading("device-weight", 30, VisitField.Weight, 81.2), reading("device-fat", 30, VisitField.Fat, 23.0),
                reading("device-muscle", 30, VisitField.Muscle, 36.9), reading("device-dexa", 40, VisitField.Fat, 17.0, MeasureMethod.DEXA))))
        }
        app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        // Wait for the first screen: dragging before it is drawn would drag the launcher instead.
        device.awaitHome()
        device.openTab("Progreso")
        device.clickText("Cuerpo")
    }

    @After fun captureAndRestore() {
        val file = File(app.getExternalFilesDir(null), "body-last-ui.xml")
        device.dumpWindowHierarchy(file)
        device.executeShellCommand("cp ${file.absolutePath} /sdcard/Download/body-last-ui.xml")
        device.pressHome()
        runBlocking { app.measurements.replaceAll(before) }
    }

    private fun stored() = runBlocking { File(app.filesDir, "datastore/measurements-v1.json").inputStream().use { MeasurementLogSerializer.readFrom(it) } }.measurements
    private fun awaitStored(what: String, ready: (List<BodyMeasurement>) -> Boolean): List<BodyMeasurement> {
        val end = SystemClock.elapsedRealtime() + 6_000
        while (!ready(app.measurements.log.value.measurements) && SystemClock.elapsedRealtime() < end) SystemClock.sleep(100)
        return stored().also { assertTrue("$what: $it", ready(it)) }
    }
    private fun keyboard(): Rect? = instrumentation.uiAutomation.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        ?.let { w -> Rect().also(w::getBoundsInScreen) }
    /** Types with the keyboard into the focused field, whose previous value is selected, and moves on as "Siguiente" does. */
    private fun typeAndGoOn(value: String) {
        device.executeShellCommand("input text $value"); device.waitForIdle()
        assertTrue("$value replaces the previous one", device.wait(Until.hasObject(By.clazz("android.widget.EditText").focused(true).text(value.replace('.', ','))), 3_000))
        device.pressEnter(); device.waitForIdle()
    }

    @Test fun one_form_saves_the_visit_with_the_keyboard_alone_and_keeps_methods_apart() {
        device.clickText("Nueva medición")
        // The first value is ready to be typed over, and Save is above the keyboard.
        assertNotNull(device.wait(Until.findObject(By.clazz("android.widget.EditText").focused(true).text("81,2")), 5_000))
        val end = SystemClock.elapsedRealtime() + 5_000
        while (keyboard() == null && SystemClock.elapsedRealtime() < end) SystemClock.sleep(100)
        SystemClock.sleep(800)
        val save = device.findObject(By.text("Guardar medición")).visibleBounds
        assertTrue("Save $save, keyboard ${keyboard()}", save.bottom <= keyboard()!!.top)

        typeAndGoOn("80.6"); typeAndGoOn("22,4")
        // Muscle has not changed: "Siguiente" accepts it. The masses follow what is typed.
        device.pressEnter(); device.waitForIdle()
        assertTrue(device.wait(Until.hasObject(By.text("18,1${NBSP}kg")), 3_000))
        typeAndGoOn("8")

        val saved = awaitStored("Whole visit") { it.size == 9 }.takeLast(4)
        assertEquals(listOf(80.6, 22.4, 36.9, 8.0), saved.map { it.value })
        assertEquals(VisitField.entered, saved.map { it.field })
        assertTrue(saved.all { it.method == MeasureMethod.BIA && it.day(zone) == today && it.measuredAtMillis == saved.first().measuredAtMillis })
        assertTrue(device.wait(Until.hasObject(By.text("Medición guardada.")), 5_000))
        // The weight is one line from the plain scale to today; the fat keeps one per method.
        assertNotNull(device.scrollToText("−3,4${NBSP}kg desde el ${shortDate(today.minusDays(50), today)}"))
        assertNotNull(device.scrollToText("El peso va en una sola línea aunque cambie el método. Grasa, músculo"))
        assertNotNull(device.scrollToText("Calculado"))
    }

    @Test fun values_nobody_reviewed_are_asked_about_and_a_visit_is_corrected_and_deleted() {
        device.clickText("Nueva medición")
        device.wait(Until.findObject(By.clazz("android.widget.EditText")), 5_000)
        device.setFieldText("80,6")
        device.clickText("Guardar medición")
        assertTrue(device.wait(Until.hasObject(By.text("¿Siguen igual?")), 5_000))
        device.clickText("No guardarlos")
        val visit = awaitStored("Only the weight") { it.size == 6 }.last()
        assertEquals(VisitField.Weight, visit.field)

        val date = fullDate(today)
        fun tapIcon(description: String) {
            repeat(4) {
                val icon = device.findObject(By.desc(description))
                if (icon != null) { val b = icon.visibleBounds; device.click(b.centerX(), b.centerY()); device.waitForIdle(); return }
                try { device.scrollToText(date) } catch (_: StaleObjectException) { }
            }
            fail("Missing: $description")
        }
        device.scrollToText("Historial")
        tapIcon("Corregir medición del $date")
        assertTrue(device.wait(Until.hasObject(By.text("Corregir medición")), 5_000))
        assertFalse("The message of the earlier save is gone", device.hasObject(By.text("Medición guardada.")))
        device.setFieldText("812")
        device.clickText("Guardar cambios")
        assertNotNull("The missing comma is explained", device.wait(Until.findObject(By.textContains("¿Querías decir 81,2?")), 5_000))
        device.setFieldText("80,9")
        device.clickText("Guardar cambios")
        assertEquals(visit.copy(value = 80.9), awaitStored("Corrected in place") { all -> all.last().value == 80.9 }.last())

        tapIcon("Eliminar medición del $date")
        device.clickText("Eliminar")
        assertTrue(awaitStored("Deleted") { it.size == 5 }.none { it.id == visit.id })
    }
}
