package com.example.workoutpoc.backup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.datastore.core.CorruptionException
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.workoutpoc.ui.AppIcons
import com.example.workoutpoc.ui.QuietAction
import com.example.workoutpoc.ui.theme.Spacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The actions that delete or replace data, in the words of the question asked when their copy fails. */
enum class CopiedAction(val before: String, val lost: String, val goOn: String) {
    DeleteSession("borrar una sesión", "la sesión", "Borrar sin copia"),
    DeletePlan("borrar un plan", "el plan ni sus entrenamientos", "Borrar sin copia"),
    DeleteMeasurement("eliminar una medición", "sus valores", "Eliminar sin copia"),
    ReplaceWeek("reemplazar una semana", "la semana anterior ni sus registros", "Reemplazar sin copia"),
    Restore("restaurar un respaldo", "los datos que tienes ahora", "Restaurar sin copia")
}

/** An action waiting for an answer because its copy could not be made. */
internal data class FailedCopy(val action: CopiedAction, val hint: String)

/** Makes the promised copy before an action. When it fails, the action waits for the person to decide. */
internal class CopyGuard(private val log: (String, Exception) -> Unit = { _, _ -> }, private val copy: suspend () -> Unit) {
    private val oneAtATime = Mutex()
    private val mutableFailed = MutableStateFlow<FailedCopy?>(null)
    val failed = mutableFailed.asStateFlow()
    private var answer: CompletableDeferred<Boolean>? = null

    /** True when [action] may go on: its copy exists, or the person chose to do without it. */
    suspend fun allows(action: CopiedAction): Boolean = oneAtATime.withLock {
        val hint = try { copy(); return true }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            log("No se pudo copiar antes de ${action.before}", e)
            if (e is CorruptionException || e is BackupException) "Hay datos guardados que la app no puede leer." else "Revisa si queda espacio en el teléfono."
        }
        val waiting = CompletableDeferred<Boolean>().also { answer = it }
        mutableFailed.value = FailedCopy(action, hint)
        // Also when the screen that asked is closed meanwhile: its action is cancelled and the question goes with it.
        try { waiting.await() } finally { mutableFailed.value = null }
    }

    fun answer(goOn: Boolean) { answer?.complete(goOn) }
}

/** Over any screen, because the actions are in several. */
@Composable
internal fun CopyFailedDialog(guard: CopyGuard) {
    val (action, hint) = guard.failed.collectAsStateWithLifecycle().value ?: return
    AlertDialog(onDismissRequest = { guard.answer(false) },
        icon = { Icon(AppIcons.Warning, contentDescription = null) },
        title = { Text("No se pudo hacer la copia") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
                Text("Antes de ${action.before} se guarda una copia de todos tus datos, y esta vez falló. $hint")
                Text("Si sigues sin copia, no podrás recuperar ${action.lost}.")
            }
        },
        confirmButton = { QuietAction(action.goOn, { guard.answer(true) }, destructive = true) },
        dismissButton = { QuietAction("Cancelar", { guard.answer(false) }) })
}
