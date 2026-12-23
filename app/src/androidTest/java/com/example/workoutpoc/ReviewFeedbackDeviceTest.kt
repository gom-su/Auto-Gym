package com.example.workoutpoc

import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.example.workoutpoc.agent.*
import com.example.workoutpoc.exchange.*
import com.example.workoutpoc.planning.*
import com.example.workoutpoc.proposal.*
import com.example.workoutpoc.ui.theme.AutoGymTheme
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Asking for another version happens inside the review: the feedback, the wait, Claude's questions and the way back. */
@RunWith(AndroidJUnit4::class)
class ReviewFeedbackDeviceTest {
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private fun week(id: String, name: String, kg: Double) = WeekPlan(id, name, 1, listOf(SessionPlan("$id-a", "Día A", listOf(
        ExercisePrescription("$id-e", "squat", "Sentadilla ficticia", listOf(SetPrescription("$id-s", 10, 2, PrescribedLoad(kg, LoadUnit.KG, LoadBasis.TOTAL), 90)))))))

    private fun shown(text: String) = assertTrue("Missing: $text", device.wait(Until.hasObject(By.textStartsWith(text)), 6_000))

    @Test fun feedbackIsWrittenSentAndFollowedWithoutLeavingTheReview() {
        device.wakeUp(); device.executeShellCommand("wm dismiss-keyguard")
        val library = ProgramLibrary(1, listOf(TrainingProgram("p", "Programa ficticio", listOf(TrainingBlock("b", "Base", listOf(week("w1", "Semana 1", 60.0)))))))
        val proposal = WeekProposal("x", 1, "p", "b", "Agente ficticio", week("w2", "Semana 2", 65.0), emptyList(), listOf("Sentadilla ficticia: completaste 3x10."))
        val evaluation = ProposalRules.evaluate(proposal, library, setOf("squat"), RuleSettings())
            .copy(changes = WeekChanges.compare(proposal, library.programs[0].blocks[0].weeks[0], emptyList()))
        val ui = ProposalUiState(ready = true, busy = false, proposals = listOf(ExchangePackage(1, ExchangeType.WeekProposal, "i", "2026-12-20T12:00:00Z", proposal = proposal)),
            selected = "i", evaluation = evaluation, evaluatedId = "i")
        var generation by mutableStateOf(GenerateUiState(ready = true, busy = false, key = ApiKeyStatus(true)))
        val sent = mutableListOf<Pair<String, String>>(); val answered = mutableListOf<List<String>>()
        var approved = 0
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent { AutoGymTheme {
                ProposalScreen(ProposalState(), ui, {}, {}, {}, { approved++ }, {}, {}, generation = generation, regeneration = RegenerationActions(
                    proposal = { id, text -> sent += id to text; generation = generation.copy(busy = true, generating = true, regeneratingId = id) },
                    // The questions stay until the reply arrives, so a failed answer can be sent again.
                    answer = { answered += it; generation = generation.copy(busy = true, generating = true) },
                    stop = { generation = generation.copy(busy = false, generating = false, questions = null, message = "Generación cancelada.") }))
            } } }
            shown("Aprobar semana")
            // From the exercise: its name is already in the feedback.
            device.clickText("Sentadilla ficticia"); device.clickText("Pedir un cambio")
            shown("Regenerar semana")
            assertEquals("Sentadilla ficticia: ", device.findObject(By.clazz("android.widget.EditText")).text)
            device.setFieldText("Sentadilla ficticia: menos carga")
            // The week stays behind the feedback.
            shown("Semana 2")
            device.clickText("Regenerar semana")
            shown("Rehaciendo la semana con tu feedback")
            assertEquals(listOf("i" to "Sentadilla ficticia: menos carga"), sent)
            assertFalse(device.hasObject(By.text("Aprobar semana")))
            scenario.onActivity { generation = generation.copy(busy = false, generating = false, questions = listOf(AgentQuestion("Molestias", "¿Te duele la rodilla?", listOf("No", "Un poco", "Sí")))) }
            shown("Falta 1 respuesta")
            device.clickText("Un poco"); device.clickText("Enviar respuestas")
            shown("Rehaciendo la semana con tu feedback")
            assertEquals(listOf(listOf("Un poco")), answered)
            device.clickText("Cancelar")
            // The version under review is still there, with its decision, and the reason why nothing changed.
            shown("Generación cancelada."); shown("Aprobar semana")
            assertEquals(0, approved)
        }
    }
}
