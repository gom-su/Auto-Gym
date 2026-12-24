package com.example.workoutpoc

import com.example.workoutpoc.backup.*
import com.example.workoutpoc.data.DataPart
import com.example.workoutpoc.data.DataPart.*
import com.example.workoutpoc.data.ReadProblem
import com.example.workoutpoc.data.UnreadableDataException
import com.example.workoutpoc.data.messageOr
import com.example.workoutpoc.home.HomeUiState
import com.example.workoutpoc.navigation.Destination
import com.example.workoutpoc.navigation.ProgressSection
import com.example.workoutpoc.navigation.Tab
import com.example.workoutpoc.ui.Tone
import com.example.workoutpoc.ui.toneOf
import org.junit.Assert.*
import org.junit.Test

/** What the screens say while something cannot be read. */
class RescueTextTest {
    private fun notice(vararg problems: Pair<DataPart, ReadProblem>) = dataNotice(mapOf(*problems))

    @Test fun `the notice names the part and says that the rest is fine`() {
        assertNull(dataNotice(emptyMap()))
        val damaged = notice(SESSION to ReadProblem.DAMAGED)!!
        assertEquals("No se puede leer la sesión actual", damaged.title)
        assertTrue(damaged.text.contains("El resto de tus datos está bien."))
        assertFalse(damaged.retry)
        val several = notice(SETTINGS to ReadProblem.DAMAGED, HISTORY to ReadProblem.DAMAGED, SESSION to ReadProblem.DAMAGED, PROGRAMS to ReadProblem.NEWER)!!
        assertEquals("No se pueden leer 4 partes de tus datos", several.title)
        assertTrue(several.text, several.text.startsWith("La sesión actual, el historial de sesiones, los programas y los ajustes. No se ha borrado nada."))
        assertFalse(dataNotice(DataPart.entries.associateWith { ReadProblem.DAMAGED })!!.text.contains("El resto"))
    }

    @Test fun `a newer version asks for the update and a failed read for another try`() {
        val newer = notice(HISTORY to ReadProblem.NEWER)!!
        assertEquals("Actualiza Auto-Gym", newer.title)
        assertTrue(newer.text.contains("el historial de sesiones"))
        assertTrue(notice(HISTORY to ReadProblem.UNREADABLE)!!.retry)
        // Next to real damage there is more to do than trying again.
        assertFalse(notice(HISTORY to ReadProblem.UNREADABLE, SESSION to ReadProblem.DAMAGED)!!.retry)
    }

    @Test fun `every part says what is lost and no text shows a file name`() {
        for (part in DataPart.entries) {
            assertTrue(part.loss.endsWith("."))
            val texts = listOf(part.loss, unavailableText(listOf(part))) + ReadProblem.entries.flatMap { problem ->
                listOf(problem.explanation, dataNotice(mapOf(part to problem))!!.let { it.title + it.text }) }
            texts.forEach { assertFalse(it, it.contains(".json") || it.contains(part.name)) }
        }
        assertEquals("La copia del archivo dañado está en Descargas → Auto-Gym: copia.json.", KeptCopies("Descargas → Auto-Gym", listOf("copia.json")).summary())
        assertFalse(KeptCopies("Descargas", emptyList(), keysInside = true).summary().contains("Descargas"))
    }

    @Test fun `the rescue says which copy to look for`() {
        val folder = "Descargas → Auto-Gym"
        val last = AutomaticCopyStatus(checked = true, last = AutomaticCopy("2026-12-23 18h05m09 respaldo Auto-Gym k7f3.json", 1_800_000_000_000))
        assertTrue(last.whereToLook(folder).contains("Está en $folder con el nombre «2026-12-23 18h05m09 respaldo Auto-Gym k7f3.json»."))
        assertTrue(AutomaticCopyStatus(checked = true).whereToLook(folder).startsWith("Esta instalación todavía no ha hecho ninguna copia automática."))
        // Before the folder was read nothing is said about the last one.
        assertEquals("Las copias automáticas están en $folder.", AutomaticCopyStatus().whereToLook(folder))
    }

    @Test fun `a screen whose data cannot be read is never drawn as empty`() {
        val screens = Tab.entries.associate { it.name to it.needs } + Destination.entries.associate { it.name to it.needs } +
            ProgressSection.entries.associate { it.name to it.needs(noHistory = true) }
        // Hoy and Agente leave out each piece on their own.
        for (part in DataPart.entries - setOf(SETTINGS, SYNC)) assertTrue("$part", screens.values.any { part in it })
        assertEquals(setOf(HISTORY), ProgressSection.Sesiones.needs(noHistory = false))
        assertEquals(setOf(HISTORY, SESSION), ProgressSection.Sesiones.needs(noHistory = true))
        // The way out never depends on what is damaged.
        for (way in listOf(Destination.Settings, Destination.Rescue, Destination.Backup)) assertTrue(way.needs.isEmpty())
        assertEquals(listOf(SESSION, HISTORY), HomeUiState(unread = setOf(HISTORY, MEASUREMENTS, SESSION)).summaryNeeds)
    }

    @Test fun `the comparison does not count what cannot be read`() {
        val rows = BackupData().counts().rows(setOf(SESSION, MEASUREMENTS)).toMap()
        for (row in listOf("Sesiones registradas", "Series registradas", "Entradas de cardio", "Sesión actual", "Mediciones corporales")) assertEquals(CANNOT_READ, rows[row])
        assertEquals("0", rows["Programas"])
        assertFalse(BackupData().counts().rows().any { it.second == CANNOT_READ })
    }

    @Test fun `a failure names the part behind it`() {
        val failure = IllegalStateException("otro", UnreadableDataException(MEASUREMENTS, ReadProblem.DAMAGED))
        assertTrue(failure.messageOr("No se pudo guardar.").startsWith("No se pueden leer las mediciones corporales"))
        assertEquals(Tone.Error, toneOf(failure.messageOr("")))
        assertEquals("No se pudo guardar.", IllegalStateException().messageOr("No se pudo guardar."))
        assertEquals(Tone.Success, toneOf("Respaldo restaurado correctamente. " + KeptCopies("Descargas", listOf("auto-gym-ilegible-historial.json")).summary()))
    }
}
