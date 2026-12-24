package com.example.workoutpoc.backup

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.example.workoutpoc.data.DataPart
import com.example.workoutpoc.history.ShortDate
import com.example.workoutpoc.history.TimeOfDay
import com.example.workoutpoc.ui.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun BackupScreen(ui: BackupUiState, onBack: () -> Unit, onExport: () -> Unit, onChooseRestore: () -> Unit,
                 onCancel: () -> Unit, onConfirm: () -> Unit, automatic: AutomaticCopyStatus, copiesFolder: String = "",
                 unreadable: List<DataPart> = emptyList(), onRescue: () -> Unit = {}) {
    var confirming by remember(ui.review) { mutableStateOf(false) }
    BackHandler(ui.busy || ui.review != null) { if (!ui.busy) onCancel() }
    AppScreen("Respaldo completo", "Volver a Ajustes", { if (ui.review != null) onCancel() else onBack() },
        backEnabled = !ui.busy, busy = ui.busy, message = ui.message) {
        val review = ui.review
        if (review == null) {
            if (unreadable.isNotEmpty()) item { NoCopiesMeanwhile(unreadable, onRescue) }
            else if (automatic.error != null) item { Banner(automatic.error, tone = Tone.Warning) }
            item { AutomaticCopyCard(automatic) }
            item { PrimaryAction("Exportar respaldo completo", onExport, enabled = !ui.busy && unreadable.isEmpty(), icon = AppIcons.Download) }
            item { SecondaryAction("Restaurar respaldo", onChooseRestore, enabled = !ui.busy, icon = AppIcons.Upload) }
            item { SupportingText("El archivo incluye registros y mediciones personales. Guárdalo en un lugar seguro. Las claves de emparejamiento y la llave API de Claude no se incluyen.") }
        } else {
            val unread = review.device.unreadable.keys
            item { SectionHeader("Revisar respaldo") }
            if (unread.any { it != DataPart.SYNC }) item { UnreadableInReview(review.device, copiesFolder) }
            item { ContentCard {
                val date = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm z").withZone(ZoneId.systemDefault()).format(review.backup.createdAt)
                LabeledValue("Fecha", date)
                LabeledValue("Aplicación", "${review.backup.app.versionName} (${review.backup.app.versionCode})")
                SupportingText("Cada fila muestra: respaldo / este dispositivo.")
                LabeledValue("Modo de registro", "${review.backup.data.settings.loggingMode.label} / " +
                    if (DataPart.SETTINGS in unread) CANNOT_READ else review.current.settings.loggingMode.label)
                LabeledValue("Expectativas de propuestas", "${review.backup.data.proposals.expectations.size} / " +
                    if (DataPart.PROPOSALS in unread) CANNOT_READ else "${review.current.proposals.expectations.size}")
                SupportingText("También se reemplaza la configuración de reglas de propuestas.", small = true)
            } }
            val currentRows = review.current.counts().rows(unread)
            items(review.backup.data.counts().rows().withIndex().toList(), key = { it.index }) { row ->
                ContentCard { LabeledValue(row.value.first, "${row.value.second} / ${currentRows[row.index].second}") }
            }
            item { Banner("Se reemplazarán todos los datos locales y ajustes por los del respaldo. Esta acción no combina registros. Las claves de emparejamiento y la llave API de Claude del dispositivo se conservan.", tone = Tone.Warning) }
            if (review.current.sessionInProgress) item { Banner("Hay una sesión en curso. Termínala o ciérrala antes de restaurar.", tone = Tone.Warning) }
            item { QuietAction("Restaurar y reemplazar datos", { confirming = true },
                enabled = !ui.busy && !review.current.sessionInProgress && review.device.blocking.isEmpty(), destructive = true, fill = true) }
            item { SecondaryAction("Cancelar", onCancel, enabled = !ui.busy) }
        }
    }
    if (confirming && ui.review != null) AlertDialog(
        onDismissRequest = { confirming = false }, title = { Text("¿Reemplazar todos los datos?") },
        text = { Text("Se perderán los datos actuales que no estén en este respaldo. Confirma solo después de revisar la comparación.") },
        confirmButton = { QuietAction("Sí, restaurar y reemplazar", { confirming = false; onConfirm() }, destructive = true) },
        dismissButton = { QuietAction("Cancelar", { confirming = false }) })
}

/** When the last automatic copy was really made and where it is, or that there is none yet. */
@Composable
private fun AutomaticCopyCard(status: AutomaticCopyStatus) = ContentCard {
    val shared = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
    val folder = if (shared) "Descargas → Auto-Gym" else "la carpeta de la app"
    Text("Copias automáticas", style = MaterialTheme.typography.titleMedium)
    val last = status.last
    when {
        last != null -> {
            val at = Instant.ofEpochMilli(last.madeAtMillis).atZone(ZoneId.systemDefault())
            LabeledValue("Última copia", "${ShortDate.format(at)}, ${TimeOfDay.format(at)}")
            SupportingText("Está en $folder con el nombre «${last.name}».")
        }
        status.checked -> Text("Esta instalación todavía no ha hecho ninguna copia.", style = MaterialTheme.typography.bodyMedium)
    }
    SupportingText("Se hace una al terminar un entrenamiento y antes de borrar o reemplazar datos. Se conservan al menos las últimas cinco.")
    SupportingText(if (shared) "Si reinstalaste la app, en Descargas → Auto-Gym puede haber copias anteriores. La fecha del nombre indica cuál es la más reciente. Las que no la llevan son de versiones anteriores: al elegir una verás de cuándo es, antes de restaurar."
        else "Android borra la carpeta de la app al desinstalarla. Para conservar una copia, expórtala desde aquí.")
}
