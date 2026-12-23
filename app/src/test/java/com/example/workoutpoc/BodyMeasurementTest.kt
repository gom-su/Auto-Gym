package com.example.workoutpoc

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.okio.OkioSerializer
import androidx.datastore.core.okio.OkioStorage
import com.example.workoutpoc.body.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import okio.BufferedSink
import okio.BufferedSource
import okio.FileSystem
import okio.Path.Companion.toPath
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.time.ZoneOffset

/** ANA-03: measurements keep date, unit and method; trends never merge units, nor methods except in the weight. */
class BodyMeasurementTest {
    @get:Rule val folder = TemporaryFolder()
    private val day = 86_400_000L
    private fun m(id: String, d: Int, metric: BodyMetric, value: Double, unit: MeasureUnit, method: MeasureMethod) =
        BodyMeasurement(id, 1_800_000_000_000 + d * day, metric, value, unit, method)

    @Test fun `different methods and units become separate series`() {
        val log = MeasurementLog(measurements = listOf(
            m("a", 3, BodyMetric.BODY_FAT, 18.0, MeasureUnit.PERCENT, MeasureMethod.BIA),
            m("b", 1, BodyMetric.BODY_FAT, 20.0, MeasureUnit.PERCENT, MeasureMethod.BIA),
            m("c", 2, BodyMetric.BODY_FAT, 15.5, MeasureUnit.PERCENT, MeasureMethod.DEXA),
            m("d", 1, BodyMetric.BODY_MASS, 80.0, MeasureUnit.KG, MeasureMethod.SCALE),
            m("e", 2, BodyMetric.BODY_MASS, 176.0, MeasureUnit.LB, MeasureMethod.SCALE),
            m("f", 4, BodyMetric.BODY_MASS, 79.5, MeasureUnit.KG, MeasureMethod.BIA)))
        val t = trends(log, ZoneOffset.UTC)
        val fat = t.filter { it.title == "Grasa" }
        assertEquals(2, fat.size)
        val bia = fat.single { it.method == MeasureMethod.BIA }
        assertEquals(listOf(20.0, 18.0), bia.points.map { it.value })          // oldest first, BIA only
        assertEquals(listOf(15.5), fat.single { it.method == MeasureMethod.DEXA }.points.map { it.value })
        val mass = t.filter { it.title == "Peso" }
        // Weight is one series whatever weighed it. Units are never converted: kg and lb stay separate, as entered.
        assertEquals(listOf(80.0, 79.5), mass.single { it.unit == MeasureUnit.KG }.points.map { it.value })
        assertEquals(listOf(176.0), mass.single { it.unit == MeasureUnit.LB }.points.map { it.value })
        assertEquals(TrendKind.OLDER, mass.single { it.unit == MeasureUnit.LB }.kind)
    }

    @Test fun `validation rejects incoherent measurements`() {
        listOf(
            m("x", 1, BodyMetric.BODY_FAT, 18.0, MeasureUnit.KG, MeasureMethod.BIA),           // wrong unit for metric
            m("x", 1, BodyMetric.BODY_FAT, 120.0, MeasureUnit.PERCENT, MeasureMethod.BIA),     // > 100 %
            m("x", 1, BodyMetric.BODY_MASS, -1.0, MeasureUnit.KG, MeasureMethod.SCALE),
            m("x", 1, BodyMetric.BODY_MASS, Double.NaN, MeasureUnit.KG, MeasureMethod.SCALE),
            m("x", 1, BodyMetric.OTHER, 30.0, MeasureUnit.CM, MeasureMethod.TAPE),             // OTHER needs a name
            m("x", 1, BodyMetric.VISCERAL_FAT, 8.0, MeasureUnit.PERCENT, MeasureMethod.BIA),   // a rating, not a share
            m("bad id", 1, BodyMetric.BODY_MASS, 80.0, MeasureUnit.KG, MeasureMethod.SCALE),
            m("x", 1, BodyMetric.BODY_MASS, 80.0, MeasureUnit.KG, MeasureMethod.SCALE).copy(notes = " ")
        ).forEach { bad -> try { MeasurementCodec.validate(bad); fail("accepted $bad") } catch (_: MeasurementException) { } }
        MeasurementCodec.validate(m("x", 1, BodyMetric.OTHER, 30.0, MeasureUnit.CM, MeasureMethod.TAPE).copy(label = "Brazo"))
    }

    @Test fun `repository is idempotent, durable and never resets a corrupt file`() = runTest {
        val file = folder.newFolder().resolve("measurements-v1.json")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = DataStoreFactory.create(storage = OkioStorage(FileSystem.SYSTEM, object : OkioSerializer<MeasurementLog> {
            override val defaultValue = MeasurementLogSerializer.defaultValue
            override suspend fun readFrom(source: BufferedSource) = MeasurementLogSerializer.readFrom(source.inputStream())
            override suspend fun writeTo(t: MeasurementLog, sink: BufferedSink) { MeasurementLogSerializer.writeTo(t, sink.outputStream()) }
        }) { file.absolutePath.toPath() }, scope = scope)
        val repo = MeasurementRepository(store)
        repo.restore()
        val first = m("a", 1, BodyMetric.BODY_MASS, 80.0, MeasureUnit.KG, MeasureMethod.SCALE)
        val second = m("b", 1, BodyMetric.VISCERAL_FAT, 8.0, MeasureUnit.RATING, MeasureMethod.BIA)
        repo.save(VisitChange(listOf(first, second))); repo.save(VisitChange(listOf(first, second)))
        assertEquals(listOf(first, second), repo.log.value.measurements)
        // One value that cannot be stored keeps the whole visit out, including its valid values.
        try { repo.save(VisitChange(listOf(first.copy(value = 81.0), second.copy(value = -1.0)))); fail() } catch (_: MeasurementException) { }
        assertEquals(listOf(first, second), repo.log.value.measurements)
        // A correction replaces in place, adds and deletes in the same write.
        val third = m("c", 2, BodyMetric.BODY_MASS, 79.0, MeasureUnit.KG, MeasureMethod.SCALE)
        repo.save(VisitChange(listOf(first.copy(value = 81.0), third), setOf("b")))
        assertEquals(listOf(first.copy(value = 81.0), third), repo.log.value.measurements)
        scope.cancel(); scope.coroutineContext[Job]!!.join()
        assertEquals(repo.log.value, MeasurementLogSerializer.readFrom(ByteArrayInputStream(file.readBytes())))
        val corrupt = """{"schemaVersion":1,"measurements":[{"id":"a","measuredAtMillis":1,"metric":"BODY_FAT","value":10,"unit":"KG","method":"BIA"}]}"""
        try { MeasurementLogSerializer.readFrom(ByteArrayInputStream(corrupt.toByteArray())); fail() } catch (_: CorruptionException) { }
    }

    @Test fun `a file written before visceral fat existed is read and written back unchanged`() = runTest {
        // Every metric and unit of the previous version, including values today's form would question.
        val old = """{"schemaVersion":1,"measurements":[""" + listOf(
            "BODY_MASS" to "KG", "BODY_MASS" to "LB", "BODY_FAT" to "PERCENT", "LEAN_MASS" to "KG", "MUSCLE_MASS" to "KG",
            "MUSCLE_MASS" to "PERCENT", "WAIST" to "CM", "WAIST" to "IN", "OTHER" to "CM").mapIndexed { i, (metric, unit) ->
            """{"id":"old-$i","measuredAtMillis":${1_790_000_000_000 + i},"metric":"$metric","value":99.75,"unit":"$unit","method":"SCALE",""" +
                """"label":${if (metric == "OTHER") "\"Brazo\"" else "null"},"fasted":null,"timeOfDay":null,"device":null,"notes":null}"""
        }.joinToString(",") + "]}"
        val log = MeasurementLogSerializer.readFrom(ByteArrayInputStream(old.toByteArray()))
        assertEquals(9, log.measurements.size)
        assertEquals(old, java.io.ByteArrayOutputStream().also { MeasurementLogSerializer.writeTo(log, it) }.toString("UTF-8"))
        // Each one is still shown: in a visit and in a trend.
        assertEquals(9, visits(log, ZoneOffset.UTC).sumOf { it.measurements.size })
        assertEquals(9, trends(log, ZoneOffset.UTC).filter { it.kind != TrendKind.CALCULATED }.sumOf { it.points.size })
    }
}
