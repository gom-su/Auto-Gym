package com.example.workoutpoc.proposal

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.workoutpoc.ui.*
import com.example.workoutpoc.ui.theme.Spacing
import com.example.workoutpoc.ui.theme.tabular

private fun Severity.label() = when (this) { Severity.OFF -> "Ignorar"; Severity.WARNING -> "Avisar"; Severity.BLOCKING -> "Bloquear" }

/** What the review checks in every proposal and how strict it is (AG-05). Its own view, away from the proposals. */
@Composable
internal fun RuleEditor(rules: RuleSettings, enabled: Boolean, onSave: (RuleSettings) -> Unit) {
    var edited by remember(rules) { mutableStateOf(rules) }
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.lg)) {
        SupportingText("Avisar te lo señala y puedes aprobar igual. Bloquear impide aprobar la semana. Lo que podría dañar tu programa siempre bloquea.")
        ContentCard {
            Threshold("Aumento máximo de carga", edited.maxLoadIncreasePercent) { edited = edited.copy(maxLoadIncreasePercent = it) }
            SeverityRow("Si la carga sube más", edited.loadIncrease) { edited = edited.copy(loadIncrease = it) }
        }
        ContentCard {
            Threshold("Aumento máximo de series", edited.maxSetIncreasePercent) { edited = edited.copy(maxSetIncreasePercent = it) }
            SeverityRow("Si las series suben más", edited.setIncrease) { edited = edited.copy(setIncrease = it) }
        }
        ContentCard {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
                SeverityRow("Carga en otra unidad", edited.unitChange) { edited = edited.copy(unitChange = it) }
                SeverityRow("Series al fallo (RIR 0)", edited.rirZero) { edited = edited.copy(rirZero = it) }
                SeverityRow("Ejercicio que no tienes registrado", edited.newExercise) { edited = edited.copy(newExercise = it) }
                SeverityRow("Cambio sin motivo o carga sin convertir", edited.unexplainedChange) { edited = edited.copy(unexplainedChange = it) }
                SeverityRow("Distinto de lo que pide tu plan", edited.outlineTargets) { edited = edited.copy(outlineTargets = it) }
            }
        }
        PrimaryAction("Guardar reglas", { onSave(edited) }, enabled = enabled && edited != rules, icon = AppIcons.Check)
    }
}

@Composable
private fun Threshold(label: String, value: Int, onChange: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        Text("$label: $value\u00A0%", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge.tabular())
        OutlinedButton(onClick = { onChange((value - 5).coerceAtLeast(0)) }, Modifier.heightIn(min = 48.dp), contentPadding = PaddingValues(horizontal = Spacing.md)) { Text("−5") }
        OutlinedButton(onClick = { onChange((value + 5).coerceAtMost(1000)) }, Modifier.heightIn(min = 48.dp), contentPadding = PaddingValues(horizontal = Spacing.md)) { Text("+5") }
    }
}

@Composable
private fun SeverityRow(label: String, value: Severity, onChange: (Severity) -> Unit) {
    SegmentedChoice(label, Severity.entries, value, { it.label() }, onChange)
}
