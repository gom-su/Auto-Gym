package com.example.workoutpoc

import com.example.workoutpoc.body.*
import com.example.workoutpoc.body.VisitField.Companion.Fat
import com.example.workoutpoc.body.VisitField.Companion.Muscle
import com.example.workoutpoc.body.VisitField.Companion.Visceral
import com.example.workoutpoc.body.VisitField.Companion.Weight
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** The one-form visit: what is typed, what is carried over, what is calculated and what is stored. Synthetic data. */
class BodyVisitTest {
    private val zone = ZoneId.of("America/Bogota")
    private val today = LocalDate.of(2026, 12, 22)
    private val november = LocalDate.of(2026, 11, 14)
    private val now = today.atTime(18, 0).atZone(zone).toInstant().toEpochMilli()
    private fun at(day: LocalDate, hour: Int = 0) = day.atTime(LocalTime.of(hour, 0)).atZone(zone).toInstant().toEpochMilli()
    private fun m(id: String, day: LocalDate, field: VisitField, value: Double, method: MeasureMethod = MeasureMethod.BIA) =
        BodyMeasurement(id, at(day), field.metric, value, field.unit, method, field.name)
    private val waist = VisitField(BodyMetric.WAIST, MeasureUnit.CM)

    private val previous = MeasurementLog(measurements = listOf(
        m("w1", LocalDate.of(2026, 10, 13), Weight, 82.4), m("f1", LocalDate.of(2026, 10, 13), Fat, 24.1),
        m("w2", november, Weight, 81.2), m("f2", november, Fat, 23.0), m("u2", november, Muscle, 36.9)))

    private fun form(log: MeasurementLog = previous, editing: BodyVisit? = null, edit: VisitDraft.() -> VisitDraft = { this }) =
        VisitForm(log, zone, editing, startingDraft(log, zone, editing, today).edit(), today)
    /** Units are joined to their number with a no-break space; expectations are written with a plain one. */
    private fun String.plain() = replace(NBSP, " ")
    private fun VisitDraft.type(vararg values: Pair<VisitField, String>) = copy(typed = typed + values)
    private fun VisitForm.saved(skip: Set<VisitField> = emptySet()): VisitChange { var n = 0; return change(now, { "new-${n++}" }, skip) }

    @Test fun `numbers are read with a comma or a point and nothing else`() {
        assertEquals(81.2, parseNumber("81,2")!!, 0.0)
        assertEquals(81.2, parseNumber(" 81.2 ")!!, 0.0)
        assertEquals(81.25, parseNumber("81,25")!!, 0.0)
        assertEquals(80.0, parseNumber("80")!!, 0.0)
        assertEquals(80.0, parseNumber("80,")!!, 0.0)
        listOf("", ",", "1,2,3", "-5", "1e3", "NaN", "Infinity", "12f", "81,234", "8 1").forEach { assertNull(it, parseNumber(it)) }
        assertEquals("81,2", numberText(81.2)); assertEquals("80", numberText(80.0)); assertEquals("81,25", numberText(81.25))
        assertEquals("nivel 8", measureText(8.0, MeasureUnit.RATING).plain()); assertEquals("23,1 %", measureText(23.1, MeasureUnit.PERCENT).plain())
        assertEquals("−0,6 kg", changeText(80.6 - 81.2, MeasureUnit.KG).plain())
        assertEquals("+1 nivel", changeText(1.0, MeasureUnit.RATING).plain())
        assertEquals("sin cambio", changeText(0.001, MeasureUnit.PERCENT))
    }

    @Test fun `masses come only from the inputs that are there`() {
        val all = calculateMasses(80.0, 20.0, 40.0)
        assertEquals(16.0, all.getValue(CalculatedMass.FAT), 1e-9)
        assertEquals(32.0, all.getValue(CalculatedMass.MUSCLE), 1e-9)
        assertEquals(64.0, all.getValue(CalculatedMass.FAT_FREE), 1e-9)
        assertEquals(setOf(CalculatedMass.MUSCLE), calculateMasses(80.0, null, 40.0).keys)
        assertTrue(calculateMasses(null, 20.0, 40.0).isEmpty())
        assertTrue(calculateMasses(80.0, null, null).isEmpty())
    }

    @Test fun `a new visit starts from the latest value of each field up to its date`() {
        val log = previous.copy(measurements = previous.measurements + m("v0", LocalDate.of(2026, 9, 1), Visceral, 9.0))
        val f = form(log)
        assertEquals(today, f.date)
        assertEquals(listOf("81,2", "23", "36,9", "9"), f.fields.map(f::text))
        assertEquals(LocalDate.of(2026, 9, 1), f.reference(Visceral)!!.date)
        // Backfilling an older visit never starts from a later one.
        val october = form(log) { copy(date = "2026-10-20") }
        assertEquals(listOf("82,4", "24,1", "", "9"), october.fields.map(october::text))
        assertEquals(listOf("", "", "", ""), form(log) { copy(date = "2026-01-01") }.let { it.fields.map(it::text) })
    }

    @Test fun `values carried over are neither saved nor used until the user looks at them`() {
        val f = form { type(Weight to "80,6", Fat to "22,4") }
        assertEquals(listOf(Muscle), f.unreviewed)
        assertTrue(f.note(Muscle)!!.contains("sin revisar"))
        assertEquals(listOf(CalculatedMass.FAT, CalculatedMass.FAT_FREE), f.masses.keys.toList())   // no November muscle on today's weight
        assertEquals(listOf(Weight, Fat), f.saved(skip = f.unreviewed.toSet()).save.map { it.field })
        // Confirming it with the keyboard's button, or in the question, is enough.
        val confirmed = form { type(Weight to "80,6", Fat to "22,4").copy(confirmed = setOf(Muscle)) }
        assertTrue(confirmed.unreviewed.isEmpty())
        assertEquals(80.6 * 0.369, confirmed.masses.getValue(CalculatedMass.MUSCLE), 1e-9)
        assertEquals(36.9, confirmed.saved().save.single { it.field == Muscle }.value, 0.0)
        assertTrue(form().masses.isEmpty())
        assertFalse(form().dirty); assertTrue(f.dirty)
    }

    @Test fun `the previous value stays in view with the change`() {
        assertTrue(form { type(Weight to "80,6") }.note(Weight)!!.plain().endsWith(": 81,2 kg (−0,6)"))
        assertTrue(form { type(Weight to "81,2") }.note(Weight)!!.startsWith("Igual que el 14 nov"))
        assertTrue(form { type(Weight to "") }.note(Weight)!!.plain().endsWith(": 81,2 kg"))
        // Another method's composition is shown as such, without a change that would mean nothing; a weight always compares.
        val dexa = form { copy(method = MeasureMethod.DEXA).type(Fat to "18", Weight to "80,6") }
        assertFalse(dexa.reference(Fat)!!.comparable)
        assertTrue(dexa.note(Fat)!!.plain().endsWith(": 23 % con Bioimpedancia"))
        assertTrue(dexa.note(Weight)!!.plain().endsWith("(−0,6)"))
    }

    @Test fun `one visit is one change with one time, and only its typed values`() {
        val f = form(MeasurementLog()) { type(Weight to "80,6", Fat to "22.4", Muscle to "37", Visceral to "8") }
        val save = f.saved().save
        assertEquals(listOf(80.6, 22.4, 37.0, 8.0), save.map { it.value })
        assertEquals(VisitField.entered, save.map { it.field })
        assertEquals(1, save.map { it.measuredAtMillis }.distinct().size)
        assertEquals(today, save.first().day(zone)); assertTrue(save.first().measuredAtMillis <= now)
        assertTrue(save.all { it.method == MeasureMethod.BIA && it.fasted == null && it.notes == null })
        save.forEach(MeasurementCodec::validate)
        // Noon keeps the day in UTC, where the agent reads it, east and west.
        for (id in listOf("America/Bogota", "Europe/Madrid", "Asia/Tokyo")) {
            val there = VisitForm(MeasurementLog(), ZoneId.of(id), null, VisitDraft("2026-11-14", MeasureMethod.BIA, typed = mapOf(Weight to "80")), today)
            assertEquals("2026-11-14", java.time.Instant.ofEpochMilli(there.saved().save.single().measuredAtMillis).toString().take(10))
        }
        // Just after midnight the time is the current one, never a later one.
        assertEquals(at(today, 1), form(MeasurementLog()) { type(Weight to "80") }.change(at(today, 1), { "x" }).save.single().measuredAtMillis)
    }

    @Test fun `any field can be left empty but not all`() {
        val f = form(MeasurementLog()) { type(Fat to "22,4") }
        assertNull(f.firstProblem); assertNull(f.visitProblem)
        assertEquals(listOf(Fat), f.saved().save.map { it.field })
        assertNotNull(form(MeasurementLog()).visitProblem)
        assertNotNull(form { type(Weight to "", Fat to "", Muscle to "") }.visitProblem)
    }

    @Test fun `implausible values say what is wrong`() {
        fun problem(field: VisitField, text: String, typing: Boolean = false) = form(MeasurementLog()) { type(field to text) }.problem(field, typing)?.plain()
        assertEquals("812 kg no parece real. ¿Querías decir 81,2?", problem(Weight, "812"))
        assertEquals("235 % no parece real. ¿Querías decir 23,5?", problem(Fat, "235"))
        assertEquals("nivel 80 no parece real. ¿Querías decir 8?", problem(Visceral, "80")?.replaceFirstChar(Char::lowercase))
        assertEquals("Debe estar entre 20 y 300 kg.", problem(Weight, "8,12"))
        assertEquals("Debe estar entre 1 y 59.", problem(Visceral, "0"))
        assertTrue(problem(Weight, "8,1,2")!!.startsWith("Escribe un número"))
        listOf(Weight to "81,2", Weight to "300", Fat to "2", Muscle to "80", Visceral to "1", Visceral to "59", Visceral to "8,5")
            .forEach { (field, text) -> assertNull(text, problem(field, text)) }
        // A value being typed is not called too low or incomplete, but one digit too many is reported at once.
        assertNull(problem(Weight, "8", typing = true)); assertNotNull(problem(Weight, "8"))
        assertNotNull(problem(Weight, "812", typing = true))
    }

    @Test fun `fat and muscle cannot exceed the whole body`() {
        val f = form(MeasurementLog()) { type(Weight to "80", Fat to "62", Muscle to "45,5") }
        assertEquals("Grasa y músculo suman 107,5 %. Revisa los dos.", f.problem(Fat))
        assertEquals(f.problem(Fat), f.problem(Muscle))
        assertNull(f.problem(Weight)); assertEquals(Fat, f.firstProblem)
        assertTrue(f.masses.isEmpty())
        assertNull(form(MeasurementLog()) { type(Fat to "20", Muscle to "80") }.firstProblem)
    }

    @Test fun `the method is remembered and starts as bioimpedance`() {
        assertEquals(MeasureMethod.BIA, lastMethod(MeasurementLog(), zone))
        val dexa = previous.copy(measurements = previous.measurements + m("d", LocalDate.of(2026, 12, 1), Fat, 19.0, MeasureMethod.DEXA))
        assertEquals(MeasureMethod.DEXA, lastMethod(dexa, zone))
        // In an older visit that mixes them, the one that matters is the body composition's.
        val mixed = MeasurementLog(measurements = listOf(m("w", november, Weight, 81.2, MeasureMethod.SCALE), m("f", november, Fat, 23.0)))
        assertEquals(MeasureMethod.BIA, lastMethod(mixed, zone))
        // A waist measured with a tape says nothing about the scale.
        assertEquals(MeasureMethod.BIA, lastMethod(MeasurementLog(measurements = listOf(m("c", november, waist, 90.0, MeasureMethod.TAPE))), zone))
    }

    @Test fun `visits group a day and split it only when a value repeats`() {
        val log = MeasurementLog(measurements = listOf(
            m("c", november, waist, 90.0, MeasureMethod.TAPE), m("f", november, Fat, 23.0), m("w", november, Weight, 81.2, MeasureMethod.SCALE),
            m("d", today, Fat, 18.0, MeasureMethod.DEXA), m("b", today, Fat, 22.0), m("k", today, Weight, 80.0),
            m("k2", today, Weight, 80.4)))
        val v = visits(log, zone)
        assertEquals(listOf(today, today, today, november), v.map { it.date })
        assertEquals(listOf(listOf("d"), listOf("k", "b"), listOf("k2"), listOf("w", "f", "c")), v.map { visit -> visit.measurements.map { it.id } })
        // The mass uses the weight of its own visit; the DEXA reading has none, so nothing is worked out for it.
        assertEquals(listOf("17,6", "62,4"), v[1].calculated.map { numberText(it.value) })
        assertTrue(v[0].calculated.isEmpty()); assertTrue(v[2].calculated.isEmpty())
        assertEquals(81.2 * 0.23, v[3].calculated.first().value, 1e-9)
    }

    @Test fun `weight is one line per unit whatever weighed it and body composition is not`() {
        val lb = VisitField(BodyMetric.BODY_MASS, MeasureUnit.LB)
        val log = MeasurementLog(measurements = listOf(
            m("s1", LocalDate.of(2026, 8, 1), Weight, 84.0, MeasureMethod.SCALE), m("s2", LocalDate.of(2026, 9, 1), Weight, 83.0, MeasureMethod.SCALE),
            m("b", november, Weight, 81.2), m("p1", LocalDate.of(2025, 11, 1), lb, 187.5, MeasureMethod.SCALE), m("p2", LocalDate.of(2025, 12, 1), lb, 186.0),
            m("f1", LocalDate.of(2026, 9, 1), Fat, 19.0, MeasureMethod.DEXA), m("f2", november, Fat, 23.0)))
        val weight = trends(log, zone).filter { it.title == "Peso" }
        assertEquals(listOf(listOf(84.0, 83.0, 81.2), listOf(187.5, 186.0)), weight.map { line -> line.points.map { it.value } })
        assertEquals(listOf(MeasureUnit.KG, MeasureUnit.LB), weight.map { it.unit })
        assertTrue(weight.all { it.method == null && it.joinsMethods })
        assertEquals(setOf(MeasureMethod.BIA, MeasureMethod.DEXA), trends(log, zone).filter { it.title == "Grasa" }.map { it.method }.toSet())
        // One method alone reads the same, without the note about joining them.
        assertFalse(trends(previous, zone).single { it.title == "Peso" }.joinsMethods)
    }

    @Test fun `several weights in a day are one point, the latest reading`() {
        fun weight(id: String, day: LocalDate, hour: Int, value: Double, method: MeasureMethod) =
            m(id, day, Weight, value, method).copy(measuredAtMillis = day.atTime(hour, 0).atZone(zone).toInstant().toEpochMilli())
        val log = MeasurementLog(measurements = listOf(
            weight("evening", november, 21, 82.0, MeasureMethod.SCALE), weight("morning", november, 7, 81.0, MeasureMethod.BIA),
            weight("noon-1", today, 12, 80.4, MeasureMethod.DEXA), weight("noon-2", today, 12, 80.6, MeasureMethod.SCALE)))
        val line = trends(log, zone).single { it.title == "Peso" }
        assertEquals("The latest of the day, or the last stored if the times are equal", listOf(82.0, 80.6), line.points.map { it.value })
        assertEquals(line.points.map { it.atMillis }, line.points.map { it.atMillis }.distinct().sorted())
        // The form starts from the same reading, and the others stay in the history.
        assertEquals(80.6, form(log).reference(Weight)!!.value, 0.0)
        assertEquals(4, visits(log, zone).sumOf { it.measurements.size })
        assertFalse("Both points come from the same method", line.joinsMethods)
    }

    @Test fun `calculated trends are labelled and never mix methods or convert units`() {
        val lb = VisitField(BodyMetric.BODY_MASS, MeasureUnit.LB)
        val log = MeasurementLog(measurements = previous.measurements + listOf(
            m("p", LocalDate.of(2026, 8, 1), lb, 180.0), m("pf", LocalDate.of(2026, 8, 1), Fat, 25.0),
            m("dw", LocalDate.of(2026, 9, 1), Weight, 83.0, MeasureMethod.DEXA), m("df", LocalDate.of(2026, 9, 1), Fat, 19.0, MeasureMethod.DEXA),
            m("lone", LocalDate.of(2026, 7, 1), Fat, 26.0)))
        val calculated = trends(log, zone).filter { it.kind == TrendKind.CALCULATED }
        val fat = calculated.filter { it.title == "Masa grasa" }
        assertEquals(setOf(MeasureUnit.KG to MeasureMethod.BIA, MeasureUnit.KG to MeasureMethod.DEXA, MeasureUnit.LB to MeasureMethod.BIA),
            fat.map { it.unit to it.method }.toSet())
        assertEquals(listOf(19.86, 18.68), fat.first().points.map { Math.round(it.value * 100) / 100.0 })     // the series in use first
        assertEquals(45.0, fat.single { it.unit == MeasureUnit.LB }.points.single().value, 1e-9)
        assertEquals(1, calculated.single { it.title == "Masa muscular" }.points.size)
        // Nothing calculated is ever part of what is stored.
        assertTrue(form { type(Weight to "80", Fat to "22", Muscle to "37") }.saved().save.none { it.unit == MeasureUnit.KG && it.field != Weight })
    }

    @Test fun `saving again on a recorded day corrects it instead of duplicating it`() {
        val f = form { copy(date = november.toString()).type(Weight to "81", Visceral to "8", Muscle to "") }
        assertTrue(f.correctsStored)
        val change = f.saved()
        assertEquals(listOf("w2" to 81.0, "new-0" to 8.0), change.save.map { it.id to it.value })
        assertEquals(at(november), change.save.first().measuredAtMillis)     // the stored time is not touched
        assertTrue("An empty field of a new visit deletes nothing", change.remove.isEmpty())
        assertTrue(f.unreviewed.isEmpty())
        // The same day with another method is another reading.
        val dexa = form { copy(date = november.toString(), method = MeasureMethod.DEXA).type(Fat to "18", Weight to "", Muscle to "") }
        assertFalse(dexa.correctsStored)
        assertEquals(listOf("new-0"), dexa.saved().save.map { it.id })
    }

    @Test fun `correcting a visit changes only what the user changed`() {
        val log = MeasurementLog(measurements = listOf(
            m("w", november, Weight, 812.0, MeasureMethod.SCALE), m("f", november, Fat, 23.0).copy(fasted = true, device = "Báscula A", notes = "Nota ficticia"),
            m("c", november, waist, 90.0, MeasureMethod.TAPE), m("other", today, Weight, 80.0)))
        val visit = visits(log, zone).single { it.date == november }
        val same = form(log, visit)
        assertFalse(same.dirty); assertTrue(same.saved().isEmpty); assertNull(same.draft.method)
        assertEquals(listOf(Weight, Fat, Muscle, Visceral, waist), same.fields)
        assertNull("An old value nobody touches does not block", same.firstProblem)
        val shares = MeasurementLog(measurements = listOf(m("sf", november, Fat, 62.0), m("sm", november, Muscle, 45.0)))
        assertNull(form(shares, visits(shares, zone).single()).firstProblem)
        assertEquals(Fat, form(shares, visits(shares, zone).single()) { type(Muscle to "44") }.firstProblem)

        val fixed = form(log, visit) { type(Weight to "81,2", Fat to "", waist to "89", Muscle to "37") }
        assertTrue(fixed.note(Fat)!!.contains("Se eliminará"))
        val change = fixed.saved()
        assertEquals(setOf("f"), change.remove)
        assertEquals(log.measurements[0].copy(value = 81.2), change.save.single { it.id == "w" })     // same date, method and context
        assertEquals(log.measurements[2].copy(value = 89.0), change.save.single { it.id == "c" })
        val added = change.save.single { it.field == Muscle }
        assertEquals(at(november), added.measuredAtMillis); assertEquals(MeasureMethod.BIA, added.method)

        val moved = form(log, visit) { copy(date = "2026-11-20", method = MeasureMethod.BIA) }.saved().save
        assertEquals(3, moved.size)
        assertTrue(moved.all { it.day(zone) == LocalDate.of(2026, 11, 20) && it.method == MeasureMethod.BIA })
        assertEquals(listOf("Báscula A", "Nota ficticia"), moved.single { it.id == "f" }.let { listOf(it.device, it.notes) })
    }

    @Test fun `a correction cannot land on another visit with the same values`() {
        val visit = visits(previous, zone).first()
        assertNotNull(form(previous, visit) { copy(date = "2026-10-13") }.visitProblem)
        assertNull(form(previous, visit) { copy(date = "2026-10-14") }.visitProblem)
        assertNotNull(form(previous, visit) { type(Weight to "", Fat to "", Muscle to "") }.visitProblem)
    }

    @Test fun `drafts survive being written as text`() {
        val json = kotlinx.serialization.json.Json { allowStructuredMapKeys = true }
        val draft = VisitDraft("2026-12-22", MeasureMethod.BIA, true, "nota", mapOf(Weight to "80,", waist to "9"), setOf(Fat))
        assertEquals(draft, json.decodeFromString(VisitDraft.serializer(), json.encodeToString(VisitDraft.serializer(), draft)))
    }
}
