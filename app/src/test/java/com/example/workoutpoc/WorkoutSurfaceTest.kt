package com.example.workoutpoc

import com.example.workoutpoc.catalog.CatalogExercise
import com.example.workoutpoc.catalog.Equipment
import com.example.workoutpoc.domain.*
import com.example.workoutpoc.presentation.*
import com.example.workoutpoc.wearprotocol.PanelChange
import com.example.workoutpoc.wearprotocol.PanelProtocol
import com.example.workoutpoc.wearprotocol.PanelSnapshot
import kotlinx.serialization.Serializable
import org.junit.Assert.*
import org.junit.Test

class WorkoutSurfaceTest {
    private val a = PlannedSet("Remo", 1, 2, 400, 12, 2, "a", "row", basis = "TOTAL", restSeconds = 75)
    private val b = PlannedSet("Jalón", 1, 1, 450, 10, null, "b", "pulldown", basis = "TOTAL", setType = SetType.APPROACH)
    private val source = SessionSource("program", "Programa", "block", "week", "Semana", 1, "day", "Día")
    private fun rest() = WorkoutState(sessionId = "s", phase = Phase.Resting, plan = listOf(a, b), source = source,
        values = SetValues(400, 12, 2), records = listOf(SetRecord(0, a.exercise, 1, SetValues(400, 12, 2), 0, "a")),
        rest = RestDeadline(75_000, 175_000, 1), restSegments = listOf(RestSegment("r", "a", 100_000, 1, 75, startedAtElapsedMillis = 0)))
    private fun at(seconds: Long) = ClockSnapshot(seconds * 1000, 100_000 + seconds * 1000, 1)

    @Test fun `all countdowns have the same signed rounding across zero`() {
        assertEquals("00:05", counterText(4_001, true))
        assertEquals("00:00", counterText(0, true))
        assertEquals("00:00", counterText(-999, true))
        assertEquals("−00:01", counterText(-1_000, true))
        assertEquals("−00:20", counterText(-20_000, true))
        assertEquals("00:18", counterText(18_900))
        assertEquals("−00:03", rest().surfaceTimer(at(78))!!.text)
    }

    @Test fun `pending wait switches label and counts up even before the next reconciliation`() {
        val rest = rest()
        val pending = MachineWait("w", "a", WaitOrigin.REST, restSegmentId = "r", pending = rest.rest)
        val state = rest.copy(machineWaits = listOf(pending))
        assertEquals(SurfaceTimer("Descanso", "00:30", false), state.surfaceTimer(at(45)))
        assertEquals(SurfaceTimer("Espera por máquina", "00:00", true), state.surfaceTimer(at(75)))
        assertEquals(SurfaceTimer("Espera por máquina", "00:18", true), state.surfaceTimer(at(93)))
    }

    @Test fun `work RIR zero enables completion while non-work does not require a RIR`() {
        val active = rest().copy(phase = Phase.ActiveSet, values = SetValues(400, 12, null))
        assertEquals("Selecciona el RIR", active.completionHint())
        assertNull(active.copy(values = active.values.copy(rir = 0)).completionHint())
        assertNull(active.copy(index = 1).completionHint())
        assertFalse(prescriptionLabel(b).contains("RIR"))
        assertFalse(prescriptionLabel(b.copy(setType = SetType.WARMUP)).contains("RIR"))
    }

    /** The same exercise for both sets unless [next] says otherwise. The first one is recorded as planned. */
    private fun restBefore(next: PlannedSet, recorded: SetRecord = rest().records.single(), first: PlannedSet = a) =
        rest().copy(plan = listOf(first, next), records = listOf(recorded))
    private val second = a.copy(number = 2, prescriptionId = "a2")
    /** What the reducer does when the rest ends, with the values it proposes. */
    private fun WorkoutState.entered() = copy(phase = Phase.ActiveSet, index = 1, rest = null, restSegments = emptyList(),
        values = followingSetValues(plan[0], plan[1]))

    private val catalog = listOf(CatalogExercise("row", "Remo", equipment = Equipment.MACHINE, setup = "Asiento 4"),
        CatalogExercise("pulldown", "Jalón", equipment = Equipment.CABLE, variant = "Agarre ancho", setup = "Rodillo 3"))

    @Test fun `another exercise says what to prepare and is confirmed on its first set only`() {
        val state = rest().copy(plan = listOf(a, b, b.copy(number = 2, total = 2, prescriptionId = "b2")))
        val coming = state.seriesNotice(catalog)!!
        assertEquals(StepChange.EXERCISE, coming.change)
        assertEquals(listOf("Polea", "Agarre ancho", "Rodillo 3"), coming.preparation)
        assertEquals("Cambia el ejercicio: Jalón\nAproximación 1/1 · 45 kg total · 10 reps\nPolea · Agarre ancho · Rodillo 3", coming.text)
        assertEquals("Cambia el ejercicio: Jalón. Aproximación 1 de 1. 45 kg total. 10 reps. Polea. Agarre ancho. Rodillo 3", coming.spoken)
        // Two exercises have nothing to subtract: 40 kg of one say nothing about 45 kg of the other.
        assertNull(coming.load!!.delta); assertNull(coming.reps!!.delta)

        val first = state.copy(phase = Phase.ActiveSet, index = 1, values = SetValues(450, 10, null))
        assertEquals("Otro ejercicio", first.seriesNotice(catalog)!!.label)
        assertEquals(coming.copy(upcoming = false), first.seriesNotice(catalog))
        val done = first.records + SetRecord(1, b.exercise, 1, first.values, 0, "b")
        assertEquals(StepChange.NONE, first.copy(phase = Phase.Resting, records = done).seriesNotice(catalog)!!.change)
        assertNull(first.copy(index = 2, records = done).seriesNotice(catalog))
    }

    @Test fun `a set that repeats is announced quietly in the rest and not at all on the set`() {
        val state = restBefore(second)
        val notice = state.seriesNotice(catalog)!!
        assertEquals(StepChange.NONE, notice.change)
        // The equipment is already in place.
        assertEquals("Siguiente: Trabajo 2/2\n40 kg total · 12 reps", notice.text)
        assertNull(state.entered().seriesNotice(catalog))
    }

    @Test fun `only the value that changes carries its difference`() {
        fun values(next: PlannedSet) = restBefore(next).also { assertEquals(it.seriesNotice(), it.entered().seriesNotice()!!.copy(upcoming = true)) }.seriesNotice()!!
        val up = values(second.copy(weightTenths = 425))
        assertEquals(StepChange.VALUES, up.change)
        assertEquals(StepValue("42,5 kg total", "+2,5 kg", "2,5 kg más que la serie anterior"), up.load)
        assertEquals(StepValue("12 reps"), up.reps)
        assertEquals("−5 kg", values(second.copy(weightTenths = 350)).load!!.delta)
        val reps = values(second.copy(reps = 11))
        assertNull(reps.load!!.delta)
        assertEquals(StepValue("11 reps", "−1 rep", "1 repetición menos que la serie anterior"), reps.reps)
        val both = values(second.copy(weightTenths = 450, reps = 10))
        assertEquals("Siguiente: Trabajo 2/2\n45 kg total (+5 kg) · 10 reps (−2 reps)", both.text)
    }

    @Test fun `from warm-up to work the difference is what has to be added`() {
        val warmup = a.copy(weightTenths = 200, setType = SetType.WARMUP)
        val notice = restBefore(second.copy(number = 1), SetRecord(0, "Remo", 1, SetValues(200, 12, null), 0, "a"), warmup).seriesNotice()!!
        assertEquals("Trabajo 1/2", notice.position)
        assertEquals("+20 kg", notice.load!!.delta)
    }

    @Test fun `the comparison uses what was lifted and skips the sets that were not done`() {
        val lifted = SetRecord(0, "Remo", 1, SetValues(375, 9, 1), 0, "a")
        assertEquals("+2,5 kg", restBefore(second.copy(weightTenths = 400, loadPrescribed = false), lifted).seriesNotice()!!.load!!.delta)
        val skipped = lifted.copy(index = 1, number = 2, status = SetStatus.SKIPPED, values = SetValues(500, 5, null))
        val third = rest().copy(phase = Phase.ActiveSet, index = 2, plan = listOf(a, second, second.copy(number = 3)),
            records = listOf(lifted, skipped), values = SetValues(400, 9, 2))
        assertEquals("+2,5 kg", third.seriesNotice()!!.load!!.delta)
        // The difference follows the user's own corrections and goes when there is none.
        assertNull(third.copy(values = SetValues(375, 9, 2)).seriesNotice())
    }

    @Test fun `another unit or basis is named instead of subtracted`() {
        assertEquals(StepValue("90 lb total", "ahora en lb", "ahora en lb"), restBefore(second.copy(weightTenths = 900, unit = WeightUnit.LB)).seriesNotice()!!.load)
        assertEquals(StepValue("20 kg por mano", "ahora por mano", "ahora por mano"),
            restBefore(second.copy(weightTenths = 200, basis = "PER_HAND")).seriesNotice()!!.load)
        // The same number in another unit is a change too.
        assertEquals(StepChange.VALUES, restBefore(second.copy(unit = WeightUnit.LB)).seriesNotice()!!.change)
        val pin = a.copy(weightTenths = 50, unit = WeightUnit.MACHINE_SETTING, basis = null)
        val machine = restBefore(pin.copy(number = 2, weightTenths = 60), SetRecord(0, "Remo", 1, SetValues(50, 12, 2), 0, "a"), pin).seriesNotice()!!
        assertEquals(StepValue("posición 6", "+1 posición", "1 posición más que la serie anterior"), machine.load)
        val corrected = SetRecord(0, "Remo", 1, SetValues(900, 12, 2), 0, "a", recordedUnit = WeightUnit.LB)
        assertEquals("ahora en kg", restBefore(second, corrected).seriesNotice()!!.load!!.delta)
    }

    @Test fun `what the plan does not say is not compared`() {
        val notice = restBefore(second.copy(reps = 0, weightTenths = 0, loadPrescribed = false)).seriesNotice()!!
        assertEquals("Siguiente: Trabajo 2/2\ncarga sin indicar · reps sin indicar", notice.text)
        assertEquals(StepChange.NONE, notice.change)
    }

    @Test fun `cardio is another step and takes precedence over the following set`() {
        val state = rest().copy(cardioPlan = listOf(PlannedCardio("bike", "Bicicleta", 1800, beforeSetId = "b")))
        val notice = state.seriesNotice(catalog)!!
        assertEquals(StepChange.CARDIO, notice.change)
        assertEquals("Cambia a cardio: Bicicleta\n30 min", notice.text)
        assertEquals("01:30", state.copy(cardioPlan = listOf(PlannedCardio("bike", "Bicicleta", 90, "b"))).seriesNotice()!!.duration)
    }

    @Test fun `there is nothing to announce at the start nor after the last set`() {
        assertNull(rest().copy(phase = Phase.ActiveSet, index = 0).seriesNotice(catalog))
        assertNull(rest().copy(index = 1).seriesNotice(catalog))
        for (phase in listOf(Phase.Idle, Phase.ActiveCardio, Phase.Completed)) assertNull(rest().copy(phase = phase).seriesNotice(catalog))
    }

    @Test fun `alternating exercises change on every set, and pausing changes nothing`() {
        val state = rest().copy(plan = listOf(a, b, second), index = 1, records = rest().records + SetRecord(1, "Jalón", 1, SetValues(450, 10, null), 0, "b"))
        val back = state.seriesNotice(catalog)!!
        assertEquals("Cambia el ejercicio: Remo", back.text.lines().first())
        assertNull(back.load!!.delta)
        assertEquals(back, state.copy(paused = PauseMark(0, 100_000, 1)).seriesNotice(catalog))
    }

    @Test fun `skipping the rest and postponing keep the notice on the exercise that is on screen`() {
        val reducer = WorkoutReducer(listOf(a))
        val c = b.copy(exercise = "Curl", exerciseId = "curl", prescriptionId = "c", setType = SetType.WORK)
        val skipped = rest().copy(plan = listOf(a, b, c)).let { reducer.reduce(it, it.command(WorkoutEvent.SkipRest), at(10), "s") }
        assertEquals("Otro ejercicio" to "Jalón", skipped.seriesNotice(catalog)!!.let { it.label to it.name })
        val postponed = reducer.reduce(skipped, skipped.command(WorkoutEvent.PostponeExercise), at(11), "s")
        assertEquals("Otro ejercicio" to "Curl", postponed.seriesNotice(catalog)!!.let { it.label to it.name })
    }

    @Test fun `the watch gets the level and the differences next to the same words`() {
        val exercise = rest().panelSnapshot(at(10), catalog)
        assertEquals(PanelChange(newStep = true, label = "Cambia el ejercicio"), exercise.change)
        assertEquals("Jalón" to "45 kg total · 10 reps", exercise.watch!!.nextTitle to exercise.watch!!.nextDetail)
        assertEquals(PanelChange(label = "Siguiente", loadDelta = "+5 kg"), restBefore(second.copy(weightTenths = 450)).panelSnapshot(at(10)).change)
        val same = restBefore(second)
        assertNull(same.panelSnapshot(at(10)).change)
        assertNull(same.entered().panelSnapshot(at(10)).notice)
    }

    @Serializable private data class OlderSnapshot(val sessionId: String = "", val notice: String? = null, val title: String = "")

    @Test fun `phone and watch of different versions understand each other`() {
        val newer = rest().panelSnapshot(at(10), catalog)
        val onOlderWatch = PanelProtocol.decode<OlderSnapshot>(PanelProtocol.encode(newer))
        assertTrue(onOlderWatch.notice!!.startsWith("Cambia el ejercicio: Jalón\n"))
        val fromOlderPhone = PanelProtocol.decode<PanelSnapshot>(PanelProtocol.encode(OlderSnapshot("s", "Siguiente", "Descanso")))
        assertNull(fromOlderPhone.change)
        assertEquals("Siguiente", fromOlderPhone.notice)
    }

    @Test fun `the subtitle names the exercise while the title says paused or waiting`() {
        val active = restBefore(second).entered()
        assertEquals("Trabajo · serie 2/2", active.panelSnapshot(at(10)).subtitle)
        assertEquals("Remo · Trabajo · serie 2/2", active.copy(paused = PauseMark(9_000, 109_000, 1)).panelSnapshot(at(10)).subtitle)
    }
}
