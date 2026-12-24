package com.example.workoutpoc

import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import com.example.workoutpoc.agent.*
import com.example.workoutpoc.domain.WorkoutEvent
import com.example.workoutpoc.domain.command
import com.example.workoutpoc.exchange.*
import com.example.workoutpoc.planning.*
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * With ten weeks trained, the app says that the last eight go complete and sends exactly that, to Claude and in the
 * exported context, while everything stays stored. A stand-in answers for Claude; nothing leaves the device.
 */
@RunWith(AndroidJUnit4::class)
class HistorySummaryDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as WorkoutApplication
    private val device = UiDevice.getInstance(instrumentation)
    private val programId = "summary-device-program"
    private val label = "Tus últimas 8 semanas entrenadas van completas; las anteriores, resumidas."
    private var prepared = false

    private fun week(n: Int) = WeekPlan("sum-$n", "Semana $n", 1, listOf(SessionPlan("sum-$n-a", "Día A", listOf(
        ExercisePrescription("sum-$n-a-e", "press-ficticio", "Press ficticio", listOf(
            SetPrescription("sum-$n-a-e-1", 10, 2, PrescribedLoad(20.0 + n, LoadUnit.KG, LoadBasis.TOTAL), 90)))))))
    private val program = TrainingProgram(programId, "Programa ficticio", listOf(TrainingBlock("sum-block", "Bloque 1", (1..10).map(::week))))
    private val outline = PlanOutline("summary-device-plan", 1, programId, program.name, "Plan ficticio", emptyList(), emptyList(),
        listOf(DayTemplate("a", "Día A", exercises = listOf(TemplateExercise("press-ficticio", "Press ficticio")))),
        listOf(OutlineBlock("sum-block", "Bloque 1")), (1..12).map { OutlineWeek(it, "sum-block", "Base", "Carga", false, emptyList()) })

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
        assumeTrue("Other sessions or plans are on this device", app.repository.archived.value.sessions.none { it.source != null && it.source!!.programId != programId } &&
            app.outlines.outlines.value.active.none { it.programId != programId })
        prepared = true
        runBlocking {
            clear()
            app.apiKey.save("fake-key-for-a-local-test-only")
            app.programs.importProgram(program); app.outlines.activate(outline, program)
            val repo = app.repository
            for (n in 1..10) {
                repo.loadDay(program.findDay("sum-$n", "sum-$n-a", 1)!!)
                repo.dispatch(repo.state.value.command(WorkoutEvent.StartWorkout))
                repo.dispatch(repo.state.value.command(WorkoutEvent.SelectRir, 2))
                for (event in listOf(WorkoutEvent.CompleteSet, WorkoutEvent.ResetDemo)) repo.dispatch(repo.state.value.command(event))
            }
        }
    }

    @After fun reset() { if (prepared) runBlocking { clear(); app.apiKey.clear() }; device.pressHome() }

    private fun assertShortened(pkg: ExchangePackage) {
        assertEquals(ExchangeCodec.SUMMARY_VERSION, pkg.schemaVersion)
        val context = pkg.context!!
        assertEquals((3..10).map { "sum-$it-a" }, context.history.sessions.map { it.sessionPlanId })
        assertEquals((3..10).map { "sum-$it" }, context.programs.single().blocks.single().weeks.map { it.id })
        assertEquals(listOf("sum-1", "sum-2"), context.historySummary!!.weeks.map { it.weekId })
        assertEquals(listOf(21.0, 22.0), context.historySummary!!.exercises.single().weeks.map { it.top.single().value })
    }

    @Test fun the_older_weeks_are_summarised_in_what_is_sent_and_kept_in_the_app() {
        val sent = mutableListOf<String>()
        val reply = AgentReply(ExchangeCodec.encode(ExchangePackage(2, ExchangeType.WeekProposal, "any", "2026-12-20T12:00:00Z",
            proposal = WeekProposal("summary-proposal", 1, programId, "sum-block", "Claude", week(11), emptyList(), listOf("Press ficticio: sube 1 kg.")))))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> ViewModelProvider(activity)[GenerateViewModel::class.java].chats = AgentChatFactory { _, _ ->
                object : AgentChat { override suspend fun send(text: String): AgentReply { sent += text; return reply } } } }
            device.awaitHome(); device.openTab("Agente")
            device.clickText("Generar siguiente semana")
            assertNotNull(device.scrollToText(label))
            device.clickText("Generar semana 11")
            assertNotNull(device.awaitFresh(By.textStartsWith("Semana 11 lista para revisar"), 8_000))
            assertShortened(ExchangeCodec.decode(sent.single().substringAfter("<contexto>\n").substringBefore("\n</contexto>")))

            device.clickText("Volver a Agente"); device.clickText("Intercambio JSON"); device.clickText("Preparar contexto local")
            assertNotNull(device.awaitFresh(By.text("Revisar intercambio"), 8_000))
            assertNotNull(device.scrollToText(label))
            device.clickText("Cerrar revisión")
            assertShortened(runBlocking { app.localExchange(ExchangeType.TrainingContext) })
            // Results and what is stored stay complete.
            assertEquals(10, runBlocking { app.localExchange(ExchangeType.TrainingResults) }.results!!.sessions.size)
            assertEquals(10, app.repository.archived.value.sessions.count { it.source?.programId == programId })
        }
    }
}
