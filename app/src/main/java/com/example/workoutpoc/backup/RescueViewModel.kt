package com.example.workoutpoc.backup

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.workoutpoc.data.ReadProblem
import com.example.workoutpoc.data.spanishList
import com.example.workoutpoc.workoutApp
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class RescueUiState(
    val busy: Boolean = false, val message: String? = null,
    /** What the open confirmation is about. Only that is set aside. */
    val review: DeviceSnapshot? = null,
    val copies: KeptCopies? = null,
    /** Grows when something can be read again, so that every screen loads it. */
    val generation: Int = 0
)

/** What to do about the parts that [com.example.workoutpoc.data.DataHealth] reports. Restoring a backup is [BackupViewModel]'s. */
class RescueViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application.workoutApp
    val problems = app.health.problems
    /** Shared with the automatic backups. */
    val folder: String get() = app.backups.copiesFolder.orEmpty()
    private val mutableUi = MutableStateFlow(RescueUiState())
    val ui = mutableUi.asStateFlow()

    fun retry() = operation {
        val before = problems.value
        withContext(Dispatchers.IO) { app.backups.diagnose() }
        val still = problems.value
        mutableUi.value = mutableUi.value.copy(generation = mutableUi.value.generation + 1,
            message = if (still.isEmpty()) "Todos tus datos se leen correctamente." else if (still == before) "Sigue sin poder leerse. No se ha borrado nada." else null)
    }

    fun review() = operation { mutableUi.value = mutableUi.value.copy(review = withContext(Dispatchers.IO) { app.backups.inspect() }) }
    fun cancel() { mutableUi.value = mutableUi.value.copy(review = null) }

    fun setAside() {
        val review = ui.value.review ?: return
        cancel()
        operation {
            val copies = withContext(Dispatchers.IO) { app.backups.setAside(review) }
            mutableUi.value = mutableUi.value.copy(copies = copies, generation = mutableUi.value.generation + 1,
                message = "Copia guardada. Auto-Gym sigue sin ${review.parts(ReadProblem.DAMAGED).map { it.label }.spanishList("ni")}.")
        }
    }

    private fun operation(block: suspend () -> Unit) {
        if (ui.value.busy) return
        mutableUi.value = mutableUi.value.copy(busy = true, message = null)
        viewModelScope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                Log.w("AutoGymRescue", "La recuperación no se completó", e)
                mutableUi.value = mutableUi.value.copy(message = (e as? BackupException)?.message ?: "No se pudo completar. No se reemplazó nada. Reintenta.")
            } finally { mutableUi.value = mutableUi.value.copy(busy = false) }
        }
    }
}
