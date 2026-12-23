package com.example.workoutpoc

import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.example.workoutpoc.agent.*
import com.example.workoutpoc.domain.WorkoutEvent
import com.example.workoutpoc.domain.command
import com.example.workoutpoc.exchange.*
import com.example.workoutpoc.planning.*
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A saved week generated again, from Hoy to its replacement: it is the last of its block, its review takes feedback, and
 * every request is about that week and not the next one. A stand-in answers for Claude; nothing leaves the device.
 */
@RunWith(AndroidJUnit4::class)
class RegenerateSavedWeekDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as WorkoutApplication
    private val device = UiDevice.getInstance(instrumentation)
    private val programId = "regenerate-device-program"
    private var prepared = false

    private fun week(n: Int, kg: Double, version: String = "") = WeekPlan("regen-week-$n", "Semana $n", 1, listOf(SessionPlan("regen-$n$version-a", "Día A", listOf(
        ExercisePrescription("regen-$n$version-e", "press-ficticio", "Press ficticio", (1..3).map {
            SetPrescription("regen-$n$version-s$it", 10, 2, PrescribedLoad(kg, LoadUnit.KG, LoadBasis.TOTAL), 90) })))))
    private val program = TrainingProgram(programId, "Programa ficticio", listOf(TrainingBlock("regen-block-1", "Bloque 1", listOf(week(1, 20.0), week(2, 21.0)))))
    private val outline = PlanOutline("regenerate-device-plan", 1, programId, program.name, "Plan ficticio", emptyList(), emptyList(),
        listOf(DayTemplate("a", "Día A", exercises = listOf(TemplateExercise("press-ficticio", "Press ficticio")))),
        listOf(OutlineBlock("regen-block-1", "Bloque 1"), OutlineBlock("regen-block-2", "Bloque 2")),
        (1..3).map { OutlineWeek(it, if (it < 3) "regen-block-1" else "regen-block-2", "Base", "Carga", false, emptyList()) })

    private suspend fun trainDayA(attempt: Int) {
        val repo = app.repository
        repo.loadDay(program.findDay("regen-week-1", "regen-1-a", attempt)!!)
        repo.dispatch(repo.state.value.command(WorkoutEvent.StartWorkout))
        repo.dispatch(repo.state.value.command(WorkoutEvent.SelectRir, 2))
        for (event in listOf(WorkoutEvent.CompleteSet, WorkoutEvent.ResetDemo)) repo.dispatch(repo.state.value.command(event))
    }
    private suspend fun clear() {
        app.repository.dispatch(app.repository.state.value.command(WorkoutEvent.ResetDemo))
        PlanDeletion(app.outlines, app.programs, app.weekAnnotations, app.proposals, app.comments, app.exchanges, app.repository).delete(programId)
    }

    @Before fun prepare() {
        device.wakeUp(); device.executeShellCommand("wm dismiss-keyguard"); device.pressHome()
        runBlocking {
            app.apiKey.restore(); app.outlines.restore(); app.programs.restore(); app.weekAnnotations.restore(); app.repository.restore()
            app.proposals.restore(); app.exchanges.restore(); app.comments.restore()
        }
        assumeTrue("A key is saved on this device; the test would replace it", !app.apiKey.status.value.present)
        assumeTrue("Another plan is active on this device; Hoy follows it", app.outlines.outlines.value.active.none { it.programId != programId })
        prepared = true
        runBlocking {
            clear()
            app.apiKey.save("fake-key-for-a-local-test-only")
            app.programs.importProgram(program); app.outlines.activate(outline, program)
            // Week 2 was planned with the first attempt at week 1; the second one makes it outdated.
            trainDayA(1); app.repetition.repeat(programId, "regen-week-1"); trainDayA(2)
        }
    }

    @After fun reset() { if (prepared) runBlocking { clear(); app.apiKey.clear() }; device.pressHome() }

    private fun shown(text: String) = assertTrue("Missing: $text", device.wait(Until.hasObject(By.textStartsWith(text)), 8_000))
    private fun pending() = app.exchanges.archive.value.packages.filter { it.proposal?.programId == programId && app.proposals.decisionFor(it.importId) == null }

    @Test fun the_last_week_of_a_block_is_generated_again_corrected_and_replaced() {
        val sent = mutableListOf<String>()
        fun reply(kg: Double, version: String) = AgentReply(ExchangeCodec.encode(ExchangePackage(2, ExchangeType.WeekProposal, "any", "2026-12-20T12:00:00Z",
            proposal = WeekProposal("regen-proposal", 1, programId, "regen-block-1", "Claude", week(2, kg, version), emptyList(), listOf("Press ficticio: repetiste la semana 1.")))))
        val replies = ArrayDeque(listOf(reply(24.0, "b"), reply(22.0, "c")))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> ViewModelProvider(activity)[GenerateViewModel::class.java].chats = AgentChatFactory { _, _ ->
                object : AgentChat { override suspend fun send(text: String): AgentReply { sent += text; return replies.removeFirstOrNull() ?: awaitCancellation() } } } }
            device.awaitHome()
            device.clickText("Regenerar Semana 2 con lo que repetiste")
            assertNotNull(device.scrollToText("Regenerar la semana aprobada"))
            device.clickText("Regenerar con feedback")
            // One request: the rules did not send it back for being in the block of week 3.
            shown("Semana 2 lista para revisar"); assertEquals(1, sent.size)
            assertTrue(sent[0].contains("ya está guardada con el ID regen-week-2"))
            device.clickText("Revisar semana"); shown("Reemplazar…")

            val first = pending().single()
            device.clickText("Regenerar con feedback"); shown("Regenerar semana")
            device.setFieldText("Menos carga en el press."); device.clickText("Regenerar semana")
            shown("Nueva versión lista"); assertEquals(2, sent.size)
            assertTrue(sent[1].contains("ya está guardada con el ID regen-week-2") && sent[1].contains("Menos carga en el press."))
            assertEquals(first.proposal, ExchangeCodec.json.decodeFromString<WeekProposal>(sent[1].substringAfter("<version_anterior>\n").substringBefore("\n</version_anterior>")))
            val second = pending().single()
            assertNotEquals(first.importId, second.importId)

            // Cancelled: the version under review stays, with what can be done with it.
            device.clickText("Regenerar con feedback"); shown("Regenerar semana")
            device.setFieldText("Otra cosa"); device.clickText("Regenerar semana"); shown("Rehaciendo la semana")
            device.clickText("Cancelar"); shown("Generación cancelada."); shown("Reemplazar…")
            assertEquals(listOf(second.importId), pending().map { it.importId })

            device.clickText("Reemplazar…"); shown("Reemplaza Semana 2, que no tiene sesiones registradas. No se puede deshacer.")
            device.clickText("Confirmar reemplazo"); shown("Semana 2 aprobada: reemplaza la anterior.")
            assertEquals(week(2, 22.0, "c"), app.programs.library.value.programs.single { it.id == programId }.blocks.single().weeks.last())
            assertEquals("What was trained in week 1 stays", 2, app.repository.archived.value.sessions.count { it.source?.programId == programId })
        }
    }
}
