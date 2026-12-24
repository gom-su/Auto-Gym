package com.example.workoutpoc

import android.app.Application
import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.dataStoreFile
import com.example.workoutpoc.backup.BackupExporter
import com.example.workoutpoc.backup.CopyGuard
import com.example.workoutpoc.backup.DeviceDamagedCopies
import com.example.workoutpoc.data.*
import com.example.workoutpoc.planning.ProgramRepository
import com.example.workoutpoc.planning.ProgramLibrarySerializer
import com.example.workoutpoc.timer.clockSnapshot
import com.example.workoutpoc.notification.WorkoutNotificationManager
import com.example.workoutpoc.wear.PhoneWearBridge
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.KSerializer

class WorkoutApplication : Application() {
    /** What cannot be read right now. The screens announce it instead of passing for empty (docs/FULL_BACKUP.md). */
    val health = DataHealth()
    private fun <T> storeFile(part: DataPart, serializer: Serializer<T>, document: KSerializer<T>): StoreFile<T> {
        val file = dataStoreFile(part.file)
        return StoreFile(part, DataStoreFactory.create(serializer, scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)) { file },
            document.descriptor, DeviceDocumentFile(file), health)
    }
    val backups: com.example.workoutpoc.backup.BackupRepository by lazy {
        com.example.workoutpoc.backup.BackupRepository(repository, programs, outlines, exchanges, proposals,
            measurements, catalog, planningAnswers, weekAnnotations, migrations, settings, comments, sync, DeviceDamagedCopies(this))
    }
    internal val backupExporter by lazy { BackupExporter(this, backups, scope) }
    /** Every action that deletes or replaces data asks it first (docs/FULL_BACKUP.md). */
    internal val copyGuard by lazy { CopyGuard({ message, e -> Log.e("AutoGymBackup", message, e) }) { backupExporter.copyNow() } }
    val comments: SessionCommentRepository by lazy {
        SessionCommentRepository(storeFile(DataPart.COMMENTS,
            com.example.workoutpoc.domain.SessionCommentLogSerializer, com.example.workoutpoc.domain.SessionCommentLog.serializer()))
    }
    val migrations: com.example.workoutpoc.migration.MigrationRepository by lazy {
        com.example.workoutpoc.migration.MigrationRepository(storeFile(DataPart.MIGRATIONS,
            com.example.workoutpoc.migration.MigrationArchiveSerializer, com.example.workoutpoc.migration.MigrationArchive.serializer()))
    }
    val catalog: com.example.workoutpoc.catalog.CatalogRepository by lazy {
        com.example.workoutpoc.catalog.CatalogRepository(storeFile(DataPart.EXERCISES,
            com.example.workoutpoc.catalog.ExerciseCatalogSerializer, com.example.workoutpoc.catalog.ExerciseCatalog.serializer()))
    }
    val proposals: com.example.workoutpoc.proposal.ProposalRepository by lazy {
        com.example.workoutpoc.proposal.ProposalRepository(storeFile(DataPart.PROPOSALS,
            com.example.workoutpoc.proposal.ProposalStateSerializer, com.example.workoutpoc.proposal.ProposalState.serializer()),
            programs, exchanges, {
                // Exercise IDs known from saved programs, the catalog and recorded sessions.
                programs.restore(); catalog.restore(); repository.restore()
                val sessions = repository.archived.value.sessions + repository.state.value
                (programs.library.value.programs.flatMap { p -> p.blocks.flatMap { b -> b.weeks.flatMap { w -> w.days.flatMap { d -> d.exercises.map { it.exerciseId } } } } } +
                    catalog.catalog.value.exercises.map { it.id } + sessions.flatMap { s -> s.plan.mapNotNull { it.exerciseId } }).toSet()
            }, sessions = { repository.restore(); repository.archived.value.sessions + repository.state.value },
            outlines = { outlines.restore(); outlines.outlines.value.active },
            weekRecords = { programId, weekId -> repository.restore(); repository.weekRecordCount(programId, weekId) },
            deleteWeekRecords = { programId, weekId -> repetition.deleteRecords(programId, weekId) },
            weekAttempts = { programId, weekId -> repetition.currentAttempt(programId, weekId) },
            preferredUnits = { catalog.restore(); catalog.catalog.value.exercises.mapNotNull { e -> e.preferredUnit?.let { e.id to it } }.toMap() })
    }
    val outlines: com.example.workoutpoc.planning.PlanOutlineRepository by lazy {
        com.example.workoutpoc.planning.PlanOutlineRepository(storeFile(DataPart.PLAN_OUTLINES,
            com.example.workoutpoc.planning.PlanOutlineStoreSerializer, com.example.workoutpoc.planning.PlanOutlineStore.serializer()))
    }
    val settings: com.example.workoutpoc.settings.AppSettingsRepository by lazy {
        com.example.workoutpoc.settings.AppSettingsRepository(storeFile(DataPart.SETTINGS,
            com.example.workoutpoc.settings.AppSettingsSerializer, com.example.workoutpoc.settings.AppSettings.serializer()))
    }
    val weekAnnotations: com.example.workoutpoc.planning.WeekAnnotationRepository by lazy {
        com.example.workoutpoc.planning.WeekAnnotationRepository(storeFile(DataPart.WEEK_ANNOTATIONS,
            com.example.workoutpoc.planning.WeekAnnotationsSerializer, com.example.workoutpoc.planning.WeekAnnotations.serializer()))
    }
    /** Repeats a saved week as a new attempt, and clears all of them when the week is replaced (docs/REPEAT_WEEK.md). */
    val repetition: com.example.workoutpoc.planning.WeekRepetition by lazy {
        com.example.workoutpoc.planning.WeekRepetition(repository, weekAnnotations)
    }
    val measurements: com.example.workoutpoc.body.MeasurementRepository by lazy {
        com.example.workoutpoc.body.MeasurementRepository(storeFile(DataPart.MEASUREMENTS,
            com.example.workoutpoc.body.MeasurementLogSerializer, com.example.workoutpoc.body.MeasurementLog.serializer()))
    }
    val planningAnswers: com.example.workoutpoc.questions.PlanningAnswerRepository by lazy {
        com.example.workoutpoc.questions.PlanningAnswerRepository(storeFile(DataPart.PLANNING_ANSWERS,
            com.example.workoutpoc.questions.PlanningAnswersSerializer, com.example.workoutpoc.questions.PlanningAnswers.serializer()))
    }
    val sync: com.example.workoutpoc.sync.SyncRepository by lazy {
        com.example.workoutpoc.sync.SyncRepository(storeFile(DataPart.SYNC,
            com.example.workoutpoc.sync.SyncStateSerializer, com.example.workoutpoc.sync.SyncState.serializer()))
    }
    /** The Claude API key for in-app week generation, encrypted with the Android Keystore (decision 0009). */
    val apiKey: com.example.workoutpoc.agent.ApiKeyRepository by lazy {
        com.example.workoutpoc.agent.ApiKeyRepository(com.example.workoutpoc.agent.KeystoreApiKeyVault(this))
    }
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val error: MutableStateFlow<String?> = MutableStateFlow(null)
    val programs: ProgramRepository by lazy {
        ProgramRepository(storeFile(DataPart.PROGRAMS, ProgramLibrarySerializer, com.example.workoutpoc.planning.ProgramLibrary.serializer()))
    }
    val exchanges: com.example.workoutpoc.exchange.ExchangeRepository by lazy {
        com.example.workoutpoc.exchange.ExchangeRepository(storeFile(DataPart.EXCHANGES,
            com.example.workoutpoc.exchange.ExchangeArchiveSerializer, com.example.workoutpoc.exchange.ExchangeArchive.serializer()))
    }
    /** Shared publisher deduplicates receiver and service observations of the same snapshot. */
    val notifications: WorkoutNotificationManager by lazy { WorkoutNotificationManager(this) }
    internal val wearBridge: PhoneWearBridge by lazy { PhoneWearBridge(this) }
    val repository: WorkoutRepository by lazy {
        val store = storeFile(DataPart.SESSION, WorkoutSerializer, com.example.workoutpoc.domain.WorkoutState.serializer())
        val historyStore = storeFile(DataPart.HISTORY, WorkoutHistorySerializer, WorkoutHistory.serializer())
        WorkoutRepository(DataStoreWorkoutStorage(store), { clockSnapshot(this) },
            history = DataStoreSessionHistory(historyStore),
            onWorkoutFinished = { scope.launch { backupExporter.exportAutomatically() } })
    }
    override fun onCreate() {
        super.onCreate()
        scope.launch { safely {
            repository.restoreReadable()
            // Even what no screen has asked for yet: a damaged document stops the automatic backup from then on.
            backups.diagnose()
        } }
        // The notification depends on them too, and it can be up without the Activity.
        scope.launch { safely { try { settings.restore() } catch (_: UnreadableDataException) { } } }
        // Gives a date to the copy of an earlier version, before the app could be reinstalled and lose the right to rename it.
        scope.launch(Dispatchers.IO) { backupExporter.refreshAutomatic() }
        scope.launch {
            try {
                wearBridge.publishChanges()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.d("AutoGymWear", "Data Layer no está disponible en el teléfono", e)
            }
        }
    }
    suspend fun safely(block: suspend () -> Unit) {
        try { block() }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            Log.e("WorkoutPoC", "Operación recuperable fallida", e)
            error.value = e.unreadableData()?.message ?: "No se pudo guardar o recuperar la sesión. Reintenta desde la aplicación."
        }
    }
}

val Context.workoutApp: WorkoutApplication get() = applicationContext as WorkoutApplication
