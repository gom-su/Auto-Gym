package com.example.workoutpoc.wearapp

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performRotaryScrollInput
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.workoutpoc.wearprotocol.PanelAction
import com.example.workoutpoc.wearprotocol.PanelChange
import com.example.workoutpoc.wearprotocol.PanelControl
import com.example.workoutpoc.wearprotocol.PanelMode
import com.example.workoutpoc.wearprotocol.PanelSnapshot
import com.example.workoutpoc.wearprotocol.WatchLoadUnit
import com.example.workoutpoc.wearprotocol.WatchSet
import com.example.workoutpoc.wearprotocol.WatchSetValues
import com.example.workoutpoc.wearprotocol.WatchWorkout
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WearPanelDeviceTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    @OptIn(ExperimentalTestApi::class)
    fun watchFaceConfirmsPrefilledRirAdjustsRepsAndOpensLastSetFromSwipe() {
        val set = WatchSet(1, "Press mancuernas", 2, 3, "Trabajo", WatchSetValues(300, 8, 2),
            WatchLoadUnit.KG, 5, 1000, 30, requiresRir = true)
        val last = set.copy(index = 0, number = 1, editable = true)
        val snapshot = PanelSnapshot(sessionId = "workout", index = 1, revision = 4, mode = PanelMode.SET,
            title = set.exercise, watch = WatchWorkout(activeSet = set, lastSet = last))
        val state = mutableStateOf(WearPanelState(snapshot = snapshot, connected = true))
        val submissions = mutableListOf<Pair<PanelAction, WatchSetValues>>()
        compose.setContent {
            AutoGymWatchPanel(
                state = state.value,
                onAction = { _, _ -> },
                onRefresh = {},
                onLoadSummary = {},
                onClose = {},
                onSubmitSet = { action, _, values, _ -> submissions.add(action to values) },
            )
        }

        compose.onNodeWithText("Press mancuernas").assertIsDisplayed()
        compose.onNodeWithText("Completar serie").assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithContentDescription("8 repeticiones").assertIsDisplayed().performClick()
        val picker = compose.onNodeWithTag("number_picker")
        picker.assertIsDisplayed().performRotaryScrollInput { rotateToScrollVertically(40f) }
        compose.waitForIdle()
        compose.onNodeWithText("Confirmar").assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("RIR 2 · confirmar").performClick()
        compose.onNodeWithContentDescription("RIR 2").assertIsDisplayed().performClick()
        compose.onNodeWithText("Completar serie").performClick()
        compose.runOnIdle {
            val (action, values) = submissions.single()
            assertEquals(PanelAction.RECORD_WATCH_SET, action)
            assertEquals(2, values.rir)
            org.junit.Assert.assertNotEquals(8, values.reps)
            val rest = snapshot.copy(revision = 5, mode = PanelMode.REST, title = "Descanso",
                controls = listOf(PanelControl(PanelAction.REST_SKIP, "Saltar descanso")),
                watch = WatchWorkout(lastSet = last, nextTitle = set.exercise, nextDetail = "30 kg · 8 reps", restAddSeconds = 30))
            state.value = state.value.copy(snapshot = rest, timerText = "01:30")
        }
        compose.onNodeWithText("01:30").assertIsDisplayed()
        compose.onNodeWithText("+30 s").assertIsDisplayed()
        compose.onNodeWithText("Saltar").assertIsDisplayed()
        compose.onNodeWithTag("watch_panel").performTouchInput {
            swipe(Offset(width * 0.23f, height * 0.44f), Offset(width * 0.78f, height * 0.44f))
        }
        compose.onNodeWithText("Última serie").assertIsDisplayed()
        compose.onNodeWithText("Guardar cambios").assertIsNotEnabled()
    }

    @Test
    fun anotherExerciseStandsApartAndNewValuesCarryTheirDifference() {
        val row = WatchSet(0, "Remo", 3, 3, "Trabajo", WatchSetValues(400, 12, 2), WatchLoadUnit.KG, 25, 3000, 30, requiresRir = true, editable = true)
        val pull = row.copy(index = 1, exercise = "Jalón al pecho", number = 1, values = WatchSetValues(450, 10, 2), editable = false)
        val rest = PanelSnapshot(sessionId = "workout", revision = 5, mode = PanelMode.REST, title = "Descanso",
            controls = listOf(PanelControl(PanelAction.REST_SKIP, "Saltar descanso")),
            watch = WatchWorkout(lastSet = row, nextTitle = pull.exercise, nextDetail = "45 kg total · 10 reps"),
            change = PanelChange(newStep = true, label = "Cambia el ejercicio"))
        val state = mutableStateOf(WearPanelState(snapshot = rest, connected = true, timerText = "01:30"))
        compose.setContent {
            AutoGymWatchPanel(state = state.value, onAction = { _, _ -> }, onRefresh = {}, onLoadSummary = {}, onClose = {})
        }
        compose.onNodeWithText("Cambia el ejercicio").assertIsDisplayed()
        compose.onNodeWithText("Jalón al pecho").assertIsDisplayed()
        compose.onNodeWithText("Saltar").assertIsDisplayed()

        val set = PanelSnapshot(sessionId = "workout", index = 1, revision = 6, mode = PanelMode.SET, title = pull.exercise,
            watch = WatchWorkout(activeSet = pull, lastSet = row), change = PanelChange(newStep = true, label = "Otro ejercicio"))
        compose.runOnIdle { state.value = state.value.copy(snapshot = set) }
        compose.onNodeWithText("Otro ejercicio").assertIsDisplayed()

        // The same exercise again: no label, only the difference next to the value that changed.
        val heavier = set.copy(index = 2, revision = 7, watch = WatchWorkout(activeSet = pull.copy(index = 2, number = 2), lastSet = row),
            change = PanelChange(label = "Ahora", loadDelta = "+5 kg"))
        compose.runOnIdle { state.value = state.value.copy(snapshot = heavier) }
        compose.onNodeWithText("Otro ejercicio").assertDoesNotExist()
        compose.onNodeWithContentDescription("Carga 45 kg, +5 kg").assertIsDisplayed()
        compose.onNodeWithContentDescription("10 repeticiones").assertIsDisplayed()

        // An older phone sends no change: the panel looks as it did.
        compose.runOnIdle { state.value = state.value.copy(snapshot = heavier.copy(change = null)) }
        compose.onNodeWithContentDescription("Carga 45 kg").assertIsDisplayed()
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    fun setControlsScrollIntoViewAndRespectPhoneGating() {
        val snapshot = PanelSnapshot(
            sessionId = "workout",
            index = 1,
            revision = 4,
            mode = PanelMode.SET,
            title = "Remo sentado",
            subtitle = "Trabajo · serie 2/3",
            weight = "35 kg",
            reps = 8,
            completionHint = "Selecciona el RIR",
            controls = listOf(
                PanelControl(PanelAction.COMPLETE_SET, "Completar serie", enabled = false),
                PanelControl(PanelAction.WEIGHT_DOWN, "Reducir peso"),
                PanelControl(PanelAction.WEIGHT_UP, "Aumentar peso"),
                PanelControl(PanelAction.REPS_DOWN, "Reducir repeticiones"),
                PanelControl(PanelAction.REPS_UP, "Aumentar repeticiones")
            ) + (0..4).map { PanelControl(PanelAction.SELECT_RIR, if (it == 4) "4+" else it.toString(), argument = it) }
        )
        val controlCalls = mutableListOf<Pair<PanelControl, PanelSnapshot>>()
        compose.setContent {
            AutoGymWatchPanel(
                state = WearPanelState(snapshot = snapshot, connected = true),
                onAction = { control, displayed -> controlCalls.add(control to displayed) },
                onRefresh = {},
                onLoadSummary = {},
                onClose = {}
            )
        }

        val panel = compose.onNodeWithTag("watch_panel")
        compose.onNodeWithText("Remo sentado").assertIsDisplayed()
        panel.performScrollToNode(hasText("Completar serie"))
        compose.onNodeWithText("Completar serie").assertIsNotEnabled()
        val beforeRotation = panel.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        panel.performRotaryScrollInput { rotateToScrollVertically(80f) }
        compose.waitUntil(2_000) {
            panel.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value() > beforeRotation
        }
        panel.performScrollToNode(hasContentDescription("RIR 4+"))
        compose.onNodeWithContentDescription("RIR 4+").assertIsDisplayed().performClick()

        compose.runOnIdle {
            assertEquals(snapshot.controls.last() to snapshot, controlCalls.single())
        }
    }

    @Test
    fun disconnectedRestIsReadOnlyAndReconnectRestoresConfirmation() {
        val confirm = PanelControl(PanelAction.REST_OK, "OK")
        val rest = PanelSnapshot(
            sessionId = "workout",
            revision = 8,
            restSegmentId = "one-rest",
            mode = PanelMode.REST,
            title = "Descanso",
            alert = true,
            notice = "Siguiente · Remo",
            controls = listOf(confirm)
        )
        val state = mutableStateOf(WearPanelState(snapshot = rest, connected = false, timerText = "00:00"))
        val controlCalls = mutableListOf<Pair<PanelControl, PanelSnapshot>>()
        compose.setContent {
            AutoGymWatchPanel(
                state = state.value,
                onAction = { control, displayed -> controlCalls.add(control to displayed) },
                onRefresh = {},
                onLoadSummary = {},
                onClose = {}
            )
        }

        val panel = compose.onNodeWithTag("watch_panel")
        panel.performScrollToNode(hasText("OK"))
        compose.onNodeWithText("OK").assertIsNotEnabled()
        compose.runOnIdle { state.value = state.value.copy(connected = true) }
        panel.performScrollToNode(hasText("OK"))
        compose.onNodeWithText("OK").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(confirm to rest, controlCalls.single()) }
    }
}
