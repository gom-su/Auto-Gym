package com.example.workoutpoc

import com.example.workoutpoc.domain.SessionComment
import com.example.workoutpoc.planning.CardioPrescription
import com.example.workoutpoc.planning.ExercisePrescription
import com.example.workoutpoc.planning.LoadBasis
import com.example.workoutpoc.planning.LoadUnit
import com.example.workoutpoc.planning.PrescribedLoad
import com.example.workoutpoc.planning.SessionPlan
import com.example.workoutpoc.planning.SetKind
import com.example.workoutpoc.planning.SetPrescription
import com.example.workoutpoc.planning.WeekPlan
import com.example.workoutpoc.proposal.Direction
import com.example.workoutpoc.proposal.ReviewedComment
import com.example.workoutpoc.proposal.SavedDay
import com.example.workoutpoc.proposal.SavedNames
import com.example.workoutpoc.proposal.WeekChange
import com.example.workoutpoc.proposal.buildReviewedWeek
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Requirement 2: the whole proposed week, comments anchored to the day, exercise and set they refer to. */
class WeekApprovalTest {
    private val row = ExercisePrescription("ex-row-a", "row", "Remo", listOf(
        SetPrescription("s1", reps = 8, rir = 2, load = PrescribedLoad(30.0, LoadUnit.KG, LoadBasis.TOTAL), restSeconds = 90),
        SetPrescription("s2", reps = 10, rir = 1, kind = SetKind.APPROACH)))
    private val week = WeekPlan("week-1", "Semana 1", 1, listOf(
        SessionPlan("day-a", "Día A", listOf(row, ExercisePrescription("ex-press", "press", "Press", emptyList()))),
        SessionPlan("day-b", "Día B", listOf(ExercisePrescription("ex-row-b", "row", "Remo", listOf(
            SetPrescription("s3", reps = 12, rir = 3, restSeconds = 60))), ), cardio = CardioPrescription("Bicicleta", 1200))))

    private fun comment(id: String, text: String, dayId: String?, exerciseId: String? = null, setIndex: Int? = null) =
        SessionComment(id, text, 1L, "prog", "week-1", null, exerciseId, setIndex, null, dayId)

    @Test fun `an exercise that appears twice shows a comment only with the occurrence it refers to`() {
        val reviewed = buildReviewedWeek(week, "prog", listOf(comment("c1", "Más peso en Día B", "day-b", "row")))
        val dayA = reviewed.days.first { it.id == "day-a" }
        val dayB = reviewed.days.first { it.id == "day-b" }
        assertTrue(dayA.exercises.first { it.name == "Remo" }.comments.isEmpty())
        assertEquals(listOf("Más peso en Día B"), dayB.exercises.single { it.name == "Remo" }.comments.map { it.text })
    }

    @Test fun `set comments point at the set position and day comments sit under the day`() {
        val reviewed = buildReviewedWeek(week, "prog", listOf(
            comment("c2", "Serie de agarre neutro", "day-a", "row", setIndex = 1),
            comment("c3", "Día de empuje ligero", "day-a")))
        val remo = reviewed.days.first { it.id == "day-a" }.exercises.first { it.name == "Remo" }
        assertEquals(listOf(ReviewedComment("Serie de agarre neutro", set = 2)), remo.comments)
        assertEquals(listOf(ReviewedComment("Día de empuje ligero")), reviewed.days.first { it.id == "day-a" }.comments)
    }

    @Test fun `comments without a day stay visible at week level and resolved ones are not shown`() {
        val old = comment("c4", "Calentamiento largo", null, "row")
        val resolved = comment("c5", "Ya resuelto", "day-a").copy(resolvedAtMillis = 5L)
        val reviewed = buildReviewedWeek(week, "prog", listOf(old, resolved))
        // Old comments keep their exercise; the proposal's name is shown, not the internal identifier.
        assertEquals(listOf("Remo: Calentamiento largo"), reviewed.comments.map { it.text })
        assertTrue(reviewed.days.none { d -> d.comments.any { it.text == "Ya resuelto" } })
    }

    @Test fun `a comment from an earlier week is shown on the day that continues it`() {
        val saved = SavedNames(days = mapOf("old-b" to SavedDay("Día B", "Semana 0"), "old-z" to SavedDay("Día Z", "Semana 0")))
        val reviewed = buildReviewedWeek(week, "prog", listOf(comment("c7", "Me costó el agarre", "old-b", "row", setIndex = 0),
            comment("c8", "Sin tiempo", "old-z")), saved = saved)
        assertEquals(listOf(ReviewedComment("Me costó el agarre", set = 1, origin = "Semana 0")), reviewed.days.first { it.id == "day-b" }.exercises.single().comments)
        assertEquals(listOf(ReviewedComment("Día Z: Sin tiempo", origin = "Semana 0")), reviewed.comments)
    }

    @Test fun `the reason of an exercise on several days is told once`() {
        fun change(prescription: String, day: String, reason: String?) =
            WeekChange(Direction.UP, "row", "Remo", dayName = day, prescriptionId = prescription, reason = reason)
        val reviewed = buildReviewedWeek(week, "prog", emptyList(), listOf(change("ex-row-a", "Día A", "Progresión"), change("ex-row-b", "Día B", null)))
        val rows = reviewed.days.flatMap { it.exercises }.filter { it.name == "Remo" }
        assertEquals(listOf("Progresión", null), rows.map { it.reason })
        assertEquals(listOf(null, "Día A"), rows.map { it.reasonOnDay })
    }

    @Test fun `a comment for a day the proposal does not have is kept at week level`() {
        val reviewed = buildReviewedWeek(week, "prog", listOf(comment("c6", "Revisar el día borrado", "day-gone")))
        assertEquals(listOf("Un día que no está en esta propuesta: Revisar el día borrado"), reviewed.comments.map { it.text })
    }

    @Test fun `identical sets are one line, and only work sets show RIR`() {
        val load = PrescribedLoad(30.0, LoadUnit.KG, LoadBasis.PER_HAND)
        val sets = listOf(SetPrescription("w", 12, null, load.copy(value = 15.0), 60, SetKind.APPROACH)) + (1..3).map { SetPrescription("s$it", 10, 2, load, 120) } +
            SetPrescription("s4", 8, 1, load.copy(value = 32.5), 120)
        val one = WeekPlan("w", "Semana", 1, listOf(SessionPlan("d", "Día", listOf(ExercisePrescription("e", "press", "Press", sets)))))
        val groups = buildReviewedWeek(one, "prog", emptyList()).days.single().exercises.single().sets
        assertEquals(listOf("1 × 12 · 15 kg por mano · descanso 1 min", "3 × 10 · 30 kg por mano · RIR 2 · descanso 2 min",
            "1 × 8 · 32,5 kg por mano · RIR 1 · descanso 2 min"), groups.map { it.text })
        assertEquals(listOf("Aproximación", null, null), groups.map { it.label })
        assertEquals(listOf(1..1, 2..4, 5..5), groups.map { it.firstSet..it.lastSet })
    }

    @Test fun `what a set does not say is stated, and a cardio-only day is shown`() {
        val reviewed = buildReviewedWeek(week, "prog", emptyList())
        val remo = reviewed.days.first { it.id == "day-a" }.exercises.first { it.name == "Remo" }
        assertEquals("1 × 8 · 30 kg · RIR 2 · descanso 90 s", remo.sets[0].text)
        assertEquals("1 × 10 · sin carga indicada · descanso 90 s", remo.sets[1].text)
        assertEquals("Bicicleta · 20 min", reviewed.days.first { it.id == "day-b" }.cardio)
    }
}
