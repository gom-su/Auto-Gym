package com.example.workoutpoc

import com.example.workoutpoc.exchange.*
import com.example.workoutpoc.planning.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import androidx.datastore.core.DataStore
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/** The size of a package is its content, not its layout. `mcp/tests/test_context_size.py` checks the same limits on the server. */
class ExchangeSizeTest {
    private val limit = ExchangeCodec.MAX_BYTES
    private fun refused(message: String, block: () -> Unit) {
        val error = assertThrows(ProgramValidationException::class.java) { block() }
        assertTrue(error.message, error.message!!.contains(message))
    }
    /** A context whose content is exactly [bytes], accents included. */
    private fun sized(bytes: Int): ExchangePackage {
        fun of(goals: List<String>) = ExchangePackage(2, ExchangeType.TrainingContext, "sized", "2026-12-23T12:00:00Z",
            context = TrainingContext(emptyList(), null, TrainingResults(emptyList()), emptyList(), goals))
        fun size(goals: List<String>) = ExchangeCodec.compact.encodeToString(of(goals)).toByteArray().size
        val full = List((bytes - 1_000) / 10_003) { "é".repeat(5_000) }
        val rest = bytes - size(full + "x") + 1
        val goals = if (rest <= 10_000) full + "x".repeat(rest) else full + "x".repeat(5_000) + "x".repeat(rest - 5_003)
        return of(goals).also { assertEquals(bytes, size(goals)) }
    }

    @Test fun `a 12 week cycle of 100 sets a week is prepared, exported and read again`() {
        val data = LongHistory.context(12, 100)
        assertEquals(1_200, data.context!!.history.sessions.sumOf { it.sets.size })
        val text = ExchangeCodec.encode(data)
        assertEquals(data, ExchangeCodec.decode(text))
        assertEquals("exported as it is sent, without indentation", ExchangeCodec.compact.encodeToString(data), text)
        // Room for the rest of the cycle's notes and comments, not just a fit.
        assertTrue("${text.length}", text.toByteArray().size < limit * 3 / 4)
    }

    @Test fun `the same package is accepted however it is laid out`() {
        val data = sized(limit)
        val compact = ExchangeCodec.encode(data)
        assertEquals(limit, compact.toByteArray().size)
        assertEquals(data, ExchangeCodec.decode(compact))
        assertEquals(data, ExchangeCodec.decode(ExchangeCodec.json.encodeToString(data)))
        val long = LongHistory.context(12, 100)
        val indented = ExchangeCodec.json.encodeToString(long)
        assertTrue("larger than the content limit", indented.toByteArray().size > limit)
        assertEquals(long, ExchangeCodec.decode(indented))
        assertEquals(long, ExchangeCodec.decode(ExchangeCodec.readText(indented.byteInputStream())))
    }

    @Test fun `one byte over the limit is refused with something to do about it`() {
        val data = sized(limit + 1)
        refused("borra tu plan más antiguo") { ExchangeCodec.encode(data) }
        for (json in listOf(ExchangeCodec.compact, ExchangeCodec.json)) {
            refused("Comprueba que elegiste el correcto") { ExchangeCodec.decode(json.encodeToString(data)) }
            refused("Comprueba que elegiste el correcto") { ExchangeCodec.readText(json.encodeToString(data).byteInputStream()) }
        }
    }

    @Test fun `results are never shortened and say where to save them complete when they do not fit`() {
        fun results(weeks: Int) = LongHistory.context(weeks, 100).let { ExchangePackage(2, ExchangeType.TrainingResults, "results", it.createdAt, results = it.context!!.history) }
        assertEquals(results(26), ExchangeCodec.decode(ExchangeCodec.encode(results(26))))
        refused("Exportar CSV") { ExchangeCodec.encode(results(52)) }
    }

    @Test fun `a text that only fits without the optional fields is refused before it is saved`() {
        // The app writes these fields out: accepting the text would leave a package that cannot be saved or exported.
        val short = ExchangeCodec.compact.encodeToString(sized(limit)).replace(",\"measurements\":[]", "").replace("\"goals\":[", "\"goals\":[\"0123456789\",")
        assertTrue(ExchangeCodec.contentBytes(short) <= limit)
        refused("demasiado grande") { ExchangeCodec.decode(short) }
    }

    @Test fun `only the whitespace between tokens is free`() {
        for ((text, bytes) in listOf("" to 0, " \t\r\n" to 0, "{ \"a\" : [ 1 , 2 ] }" to 11, "{\"a b\": \" c \"}" to 13, "\"a\\\" b\" 1" to 8,
            "\"\\\\\" 1" to 5, "\"é €\" \uD83D\uDCAA" to 12, "\"sin cerrar  " to 13, "\u00A0" to 2))
            assertEquals(text, bytes, ExchangeCodec.contentBytes(text))
        val data = LongHistory.context(1, 60)
        assertEquals(ExchangeCodec.encode(data).toByteArray().size, ExchangeCodec.contentBytes(ExchangeCodec.json.encodeToString(data)))
    }

    @Test fun `a huge or hostile file is refused without reading or parsing all of it`() {
        val endless = object : java.io.InputStream() {
            var read = 0L
            override fun read(): Int { read++; return ' '.code }
            override fun read(b: ByteArray, off: Int, len: Int): Int { b.fill(' '.code.toByte(), off, off + len); read += len; return len }
        }
        refused("demasiado grande") { ExchangeCodec.readText(endless) }
        assertEquals(ExchangeCodec.MAX_TEXT_BYTES + 1L, endless.read)
        refused("demasiado grande") { ExchangeCodec.readText(ByteArrayInputStream("[".repeat(limit + 1).toByteArray())) }
        refused("demasiado grande") { ExchangeCodec.decode("{\"a\":" + "[],".repeat(limit)) }
        refused("demasiado grande") { ExchangeCodec.decode(" ".repeat(ExchangeCodec.MAX_TEXT_BYTES + 1)) }
        refused("UTF-8") { ExchangeCodec.readText(ByteArrayInputStream(byteArrayOf(0x22, 0xc3.toByte(), 0x28))) }
        assertEquals("{ }", ExchangeCodec.readText("{ }".byteInputStream()))
    }

    private class MemoryStore : DataStore<ExchangeArchive> {
        override val data = MutableStateFlow(ExchangeArchiveSerializer.defaultValue)
        override suspend fun updateData(transform: suspend (ExchangeArchive) -> ExchangeArchive) = transform(data.value).also { data.value = it }
    }
    private suspend fun stored(archive: ExchangeArchive) = ByteArrayOutputStream().also { ExchangeArchiveSerializer.writeTo(archive, it) }.toByteArray()

    @Test fun `long contexts are archived, and archives written with indentation still load`() = runTest {
        val repository = ExchangeRepository(MemoryStore())
        val long = LongHistory.context(12, 100)
        assertTrue(repository.save(long)); assertTrue(repository.save(sized(limit)))
        val archive = repository.archive.value
        assertEquals(archive, ExchangeArchiveSerializer.readFrom(stored(archive).inputStream()))
        // Earlier versions indented the file.
        assertEquals(archive, ExchangeArchiveSerializer.readFrom(ExchangeCodec.json.encodeToString(archive).byteInputStream()))
        refused("demasiado grande") { ExchangeCodec.decode(ExchangeCodec.compact.encodeToString(sized(limit + 1))) }
        try { repository.save(sized(limit + 1)); fail() } catch (_: ProgramValidationException) { }
        assertEquals(archive, repository.archive.value)
    }

    @Test fun `the size of an archived package never makes the archive unreadable`() = runTest {
        // A later version can add fields that make a saved package larger. It has to open anyway.
        val archive = ExchangeArchive(1, listOf(sized(limit + 100)))
        assertEquals(archive, ExchangeArchiveSerializer.readFrom(stored(archive).inputStream()))
    }
}
