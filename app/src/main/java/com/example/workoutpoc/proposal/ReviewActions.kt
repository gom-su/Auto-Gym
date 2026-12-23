package com.example.workoutpoc.proposal

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.workoutpoc.ui.MaxContentWidth
import com.example.workoutpoc.ui.SupportingText
import com.example.workoutpoc.ui.theme.Spacing

/** Longest feedback sent to the agent, the same limit as the generation note. */
internal const val MAX_FEEDBACK = 2000

/** The surface pinned under the review: whatever can be done now, always in reach. */
@Composable
private fun ActionBar(content: @Composable ColumnScope.() -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Box(Modifier.navigationBarsPadding().imePadding(), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = MaxContentWidth).fillMaxWidth().padding(horizontal = Spacing.gutter, vertical = Spacing.sm),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm), content = content)
        }
    }
}

/** Two actions side by side, or stacked with the main one first when the text is too large for that. */
@Composable
private fun TwoActions(secondary: @Composable (Modifier) -> Unit, primary: @Composable (Modifier) -> Unit) {
    BoxWithConstraints {
        if (maxWidth / LocalDensity.current.fontScale < 340.dp) Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            primary(Modifier.fillMaxWidth()); secondary(Modifier.fillMaxWidth())
        } else Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) { secondary(Modifier.weight(1.2f)); primary(Modifier.weight(1f)) }
    }
}

@Composable
private fun Main(text: String, onClick: () -> Unit, modifier: Modifier, enabled: Boolean, destructive: Boolean = false) = Button(onClick, modifier.heightIn(min = 52.dp), enabled,
    colors = if (destructive) ButtonDefaults.buttonColors(MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.onError) else ButtonDefaults.buttonColors(),
    contentPadding = PaddingValues(horizontal = Spacing.md)) { Text(text, textAlign = TextAlign.Center) }

@Composable
private fun Other(text: String, onClick: () -> Unit, modifier: Modifier, enabled: Boolean = true) =
    OutlinedButton(onClick, modifier.heightIn(min = 52.dp), enabled, contentPadding = PaddingValues(horizontal = Spacing.md)) { Text(text, textAlign = TextAlign.Center) }

/** Approve or ask for changes on a pending proposal. A saved week with the same identity is replaced in two steps. */
@Composable
internal fun DecisionBar(evaluation: ProposalEvaluation, replacing: Boolean, enabled: Boolean, onApprove: () -> Unit, onReplacePreview: (Boolean) -> Unit, onFeedback: () -> Unit) {
    val blocks = notices(evaluation.blocking).size
    val exists = evaluation.blocking.any { it.code == "WEEK_EXISTS" }
    ActionBar {
        Text(when {
            // Says how many recorded sessions are deleted with the saved week.
            replacing && blocks == 0 -> evaluation.issues.firstOrNull { it.code == "WEEK_REPLACEMENT" }?.plain ?: "Reemplaza la semana guardada. No se puede deshacer."
            exists && blocks == 1 -> "Esta semana ya está guardada con otro contenido."
            blocks > 0 -> if (blocks == 1) "No se puede aprobar: hay 1 bloqueo por resolver." else "No se puede aprobar: hay $blocks bloqueos por resolver."
            else -> "Al aprobarla se añade a tu programa. Lo demás no cambia."
        }, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (replacing) TwoActions({ Other("Cancelar reemplazo", { onReplacePreview(false) }, it, enabled) }) {
            Main("Confirmar reemplazo", onApprove, it, enabled && evaluation.canApprove, destructive = true) }
        else TwoActions({ Other("Regenerar con feedback", onFeedback, it, enabled) }) {
            if (exists) Main("Reemplazar…", { onReplacePreview(true) }, it, enabled) else Main("Aprobar semana", onApprove, it, enabled && evaluation.canApprove) }
    }
}

/** Writing the feedback happens over the week it is about, which stays readable and scrollable above. */
@Composable
internal fun FeedbackBar(text: TextFieldValue, onText: (TextFieldValue) -> Unit, hasKey: Boolean, busyElsewhere: Boolean, enabled: Boolean, replacesSaved: Boolean,
                         onAddKey: () -> Unit, onCancel: () -> Unit, onSend: () -> Unit) {
    val focus = remember { FocusRequester() }
    ActionBar {
        if (!hasKey) {
            Text("Para regenerarla aquí falta tu llave API de Claude", style = MaterialTheme.typography.titleMedium)
            SupportingText("También puedes pedir los cambios a tu agente externo e importar la nueva versión.")
            TwoActions({ Other("Cancelar", onCancel, it) }) { Main("Añadir llave", onAddKey, it, true) }
            return@ActionBar
        }
        LaunchedEffect(Unit) { focus.requestFocus() }
        OutlinedTextField(text, { if (it.text.length <= MAX_FEEDBACK) onText(it) }, Modifier.fillMaxWidth().focusRequester(focus), enabled = enabled,
            minLines = 2, maxLines = 4, label = { Text("¿Qué quieres que cambie?") },
            placeholder = { Text("Por ejemplo: menos carga en peso muerto, me molesta la espalda.") },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences))
        SupportingText(when {
            busyElsewhere -> "El agente tiene otra semana en curso. Termínala o cancélala en Generar siguiente semana."
            replacesSaved -> "Claude recibe tu historial y tu feedback, y propone otra versión. Al aprobarla reemplaza la semana guardada y borra sus registros. Se cobra a tu cuenta de la API."
            else -> "Claude recibe tu historial y tu feedback, y propone otra versión. Esta se conserva hasta que llegue la nueva. Se cobra a tu cuenta de la API."
        }, small = true)
        TwoActions({ Other("Cancelar", onCancel, it) }) { Main("Regenerar semana", onSend, it, enabled && !busyElsewhere && text.text.isNotBlank()) }
    }
}

/** The new version is on its way, or waits for answers shown above in the review. */
@Composable
internal fun RegeneratingBar(questions: Int, onAnswer: () -> Unit, onCancel: () -> Unit) {
    ActionBar {
        if (questions > 0) {
            Text(if (questions == 1) "Falta 1 respuesta para rehacer la semana." else "Faltan $questions respuestas para rehacer la semana.",
                Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleSmall)
            TwoActions({ Other("Cancelar", onCancel, it) }) { Main("Responder", onAnswer, it, true) }
        } else {
            Text("Rehaciendo la semana con tu feedback", Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleSmall)
            SupportingText("Suele tardar entre uno y tres minutos. Deja la app abierta.", small = true)
            Other("Cancelar", onCancel, Modifier.fillMaxWidth())
        }
    }
}
