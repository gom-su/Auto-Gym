package com.example.workoutpoc.presentation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import com.example.workoutpoc.catalog.CatalogExercise
import com.example.workoutpoc.data.activePlan
import com.example.workoutpoc.domain.*
import com.example.workoutpoc.ui.AppIcons
import com.example.workoutpoc.ui.theme.Spacing
import com.example.workoutpoc.ui.theme.tabular
import kotlinx.coroutines.delay

@Composable
internal fun liveSurfaceTimer(state: WorkoutState, now: () -> ClockSnapshot): SurfaceTimer? {
    var timer by remember(state) { mutableStateOf(state.surfaceTimer(now())) }
    LaunchedEffect(state) {
        while (true) { timer = state.surfaceTimer(now()); delay(250) }
    }
    return timer
}

@Composable
internal fun WaitActions(state: WorkoutState, timer: SurfaceTimer?, dispatch: (WorkoutCommand) -> Unit) {
    if (state.source == null || !state.phase.inProgress || state.paused != null) return
    val event = when {
        timer?.waiting == true -> WorkoutEvent.EndMachineWait
        state.openMachineWait != null -> WorkoutEvent.CancelPendingWait
        else -> WorkoutEvent.StartMachineWait
    }
    if (state.openMachineWait?.pending != null && timer?.waiting != true)
        Text("Espera al terminar el descanso", style = MaterialTheme.typography.bodyMedium)
    OutlinedButton(onClick = { dispatch(state.command(event)) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(when (event) {
            WorkoutEvent.EndMachineWait -> "Terminar espera"
            WorkoutEvent.CancelPendingWait -> "Cancelar espera pendiente"
            else -> "Iniciar espera"
        })
    }
}

@Composable
internal fun ExerciseWaitControls(state: WorkoutState, now: () -> ClockSnapshot, dispatch: (WorkoutCommand) -> Unit) {
    val timer = liveSurfaceTimer(state, now)
    if (timer?.waiting == true) {
        Text(timer.label, style = MaterialTheme.typography.titleMedium)
        Text(timer.text, style = MaterialTheme.typography.headlineLarge.tabular())
    }
    WaitActions(state, timer, dispatch)
}

@Composable
internal fun CardioSurface(state: WorkoutState, now: () -> ClockSnapshot, dispatch: (WorkoutCommand) -> Unit) {
    val timer = liveSurfaceTimer(state, now) ?: return
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Text(state.currentCardio?.modality.orEmpty(), style = MaterialTheme.typography.titleLarge)
        Text(timer.label + if (state.paused != null) " · en pausa" else "", style = MaterialTheme.typography.titleMedium)
        Text(timer.text, style = MaterialTheme.typography.displayLarge.tabular())
        WaitActions(state, timer, dispatch)
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            OutlinedButton(onClick = { dispatch(state.command(if (state.paused == null) WorkoutEvent.PauseSession else WorkoutEvent.ResumeSession)) }) {
                Text(if (state.paused == null) "Pausar" else "Reanudar")
            }
            Button(onClick = { dispatch(state.command(WorkoutEvent.FinishCardio)) }, enabled = !timer.waiting) { Text("Terminar cardio") }
        }
    }
}

/**
 * Another exercise or cardio: the one tinted block of the session, so it is recognized before it is read. During the rest
 * it says what to prepare; on the first set it is the heading of the card and [showTarget] is off, because the set and
 * its values are below.
 */
@Composable
internal fun StepChangeCard(notice: SeriesNotice, showTarget: Boolean) {
    val shown = remember(notice.name) { MutableTransitionState(false) }.apply { targetState = true }
    AnimatedVisibility(shown, enter = fadeIn(tween(260)) + slideInVertically(tween(260)) { it / 8 }) {
        Surface(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {
            contentDescription = notice.spoken
            liveRegion = LiveRegionMode.Polite
        }, color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.large) {
            Column(Modifier.padding(Spacing.lg), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    val accent = MaterialTheme.colorScheme.primary
                    Icon(if (notice.change == StepChange.CARDIO) AppIcons.Run else AppIcons.Swap, contentDescription = null, modifier = Modifier.size(20.dp), tint = accent)
                    Text(notice.label, style = MaterialTheme.typography.labelLarge, color = accent)
                }
                Text(notice.name, style = MaterialTheme.typography.headlineSmall)
                if (showTarget) {
                    notice.position?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    Text(notice.target, style = MaterialTheme.typography.titleMedium.tabular())
                }
                notice.preparationText?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            }
        }
    }
}

/** The exercise on screen, as the card while it is another one than in the previous set. */
@Composable
internal fun ExerciseHeading(state: WorkoutState, catalog: List<CatalogExercise>, style: TextStyle) {
    val change = state.seriesNotice(catalog)?.takeIf { it.change.isNewStep }
    // While paused the values are not on screen, so the card says them.
    if (change != null) StepChangeCard(change, showTarget = state.paused != null)
    else Text(state.activePlan()[state.index].exercise, style = style)
}

/** What follows the rest: the card for another exercise or cardio, or a plain line with the accent only on what changes. */
@Composable
internal fun NextStep(notice: SeriesNotice) {
    if (notice.change.isNewStep) { StepChangeCard(notice, showTarget = true); return }
    Column(Modifier.semantics(mergeDescendants = true) { contentDescription = notice.spoken },
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        Text("${notice.label}: ${notice.position.orEmpty()}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xl)) {
            listOfNotNull(notice.load, notice.reps).forEach { value ->
                Column(Modifier.weight(1f, fill = false), horizontalAlignment = Alignment.CenterHorizontally) {
                    val changes = value.delta != null
                    Text(value.text, style = (if (changes) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyLarge).tabular(),
                        color = if (changes) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                    value.delta?.let { Text(it, style = MaterialTheme.typography.labelLarge.tabular(), color = MaterialTheme.colorScheme.primary) }
                }
            }
        }
    }
}
