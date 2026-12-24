package com.example.workoutpoc.backup

import androidx.datastore.core.DataStore
import com.example.workoutpoc.body.MeasurementRepository
import com.example.workoutpoc.catalog.CatalogRepository
import com.example.workoutpoc.data.DataPart
import com.example.workoutpoc.data.ReadProblem
import com.example.workoutpoc.data.SessionCommentRepository
import com.example.workoutpoc.data.StoreFile
import com.example.workoutpoc.data.UnreadableDataException
import com.example.workoutpoc.data.WorkoutRepository
import com.example.workoutpoc.data.cannotRead
import com.example.workoutpoc.data.unreadableMessage
import com.example.workoutpoc.exchange.ExchangeRepository
import com.example.workoutpoc.migration.MigrationRepository
import com.example.workoutpoc.planning.*
import com.example.workoutpoc.proposal.ProposalRepository
import com.example.workoutpoc.questions.PlanningAnswerRepository
import com.example.workoutpoc.settings.AppSettingsRepository
import com.example.workoutpoc.sync.SyncRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.security.MessageDigest
import java.time.Instant

/** A binding to a repository, also usable with fault-injecting stores in persistence tests. */
internal class BackupStore(
    val mutex: Mutex, val read: suspend (BackupData) -> BackupData, store: DataStore<*>? = null,
    /** Reads the document again and shows it: a rescue may have written it without the repository. */
    val reload: suspend () -> Unit = {},
    /** Turns what a backup says into what this device has to write. Runs before anything is written. */
    val prepare: (BackupData) -> BackupData = { it },
    val replace: suspend (BackupData) -> Unit
) {
    /** The document itself: all there is while it cannot be read. */
    val file: StoreFile<*>? = store as? StoreFile<*>
}

/** [digest] identifies the content that was found, so that a confirmation cannot apply to another one. */
data class UnreadableDocument(val problem: ReadProblem, val digest: String?)

/** What the device holds. The parts in [unreadable] have their default value in [data], which says nothing about them. */
data class DeviceSnapshot(val data: BackupData, val unreadable: Map<DataPart, UnreadableDocument> = emptyMap()) {
    fun parts(problem: ReadProblem): List<DataPart> = unreadable.filterValues { it.problem == problem }.keys.sorted()
    /** A backup would write over these, and only what is damaged may be replaced. The pairing keys are never in a backup. */
    val blocking: List<DataPart> get() = unreadable.filter { (part, document) -> part != DataPart.SYNC && document.problem != ReadProblem.DAMAGED }.keys.sorted()
}

/**
 * Validates everything before writing; failed restores undo attempted writes in reverse order.
 *
 * A part that is damaged on this device does not stop a restore or [setAside]: its document is copied first, then written
 * whole, and its original bytes come back if anything fails. A part written by a later version or that the device did not
 * deliver is never written.
 */
class BackupRepository internal constructor(private val workout: WorkoutRepository, private val stores: List<BackupStore>,
                                            /** Never part of a backup: the pairing keys can only be set aside. */
                                            private val sync: BackupStore? = null, private val copies: DamagedCopies? = null) {
    private val mutex = Mutex()
    val copiesFolder: String? get() = copies?.folder

    constructor(workout: WorkoutRepository, programs: ProgramRepository, outlines: PlanOutlineRepository,
                exchanges: ExchangeRepository, proposals: ProposalRepository, measurements: MeasurementRepository,
                catalog: CatalogRepository, answers: PlanningAnswerRepository, annotations: WeekAnnotationRepository,
                migrations: MigrationRepository, settings: AppSettingsRepository, comments: SessionCommentRepository,
                sync: SyncRepository? = null, copies: DamagedCopies? = null) : this(workout, listOf(
        // Proposal approval calls other repositories while holding its own mutex: acquire it first.
        proposals.backupStore, programs.backupStore, outlines.backupStore, exchanges.backupStore,
        measurements.backupStore, catalog.backupStore, answers.backupStore, annotations.backupStore,
        migrations.backupStore, settings.backupStore, comments.backupStore
    ), sync?.backupStore, copies)

    /**
     * Holds every store. [block] gets the ones of a backup in writing order: the session goes last, so notification commands,
     * which wait for the same lock, cannot start one between checks.
     */
    private suspend fun <T> withStores(block: suspend (List<BackupStore>) -> T): T = mutex.withLock {
        // An accepted delivery saves its package while holding the pairing store: that one goes before all others.
        val locks = listOfNotNull(sync) + stores
        suspend fun lock(index: Int): T = if (index < locks.size) locks[index].mutex.withLock { lock(index + 1) }
            else workout.withBackupStores { history, session -> block(stores + history + session) }
        lock(0)
    }

    private suspend fun read(stores: List<BackupStore>): DeviceSnapshot {
        var data = BackupData()
        val unreadable = mutableMapOf<DataPart, UnreadableDocument>()
        for (store in stores) try { data = store.read(data) } catch (e: UnreadableDataException) {
            val digest = try { store.file?.bytes()?.let(::digest) } catch (_: IOException) { null }
            // Damage is only certain while its bytes can be read and kept.
            val problem = if (e.problem == ReadProblem.DAMAGED && digest == null) ReadProblem.UNREADABLE else e.problem
            unreadable[e.part] = UnreadableDocument(problem, digest)
        }
        return DeviceSnapshot(data, unreadable)
    }

    /** Everything, or nothing: a backup without the part that cannot be read would look complete. */
    suspend fun snapshot(): BackupData = withStores { stores ->
        val device = read(stores)
        if (device.unreadable.isNotEmpty()) throw BackupException("${cannotRead(device.unreadable.keys.sorted())}, y la copia quedaría incompleta. " +
            "En Ajustes → Recuperar datos puedes ver qué hacer.")
        device.data
    }

    /** Reads every store again, each on its own: what can be read is shown, and what cannot stays in the health board. */
    suspend fun diagnose() {
        for (store in listOfNotNull(sync) + stores) store.mutex.withLock { try { store.reload() } catch (_: UnreadableDataException) { } }
        workout.restoreReadable()
    }

    /** What there is to review before a restore or [setAside], including what cannot be read. */
    suspend fun inspect(): DeviceSnapshot = withStores { read(listOfNotNull(sync) + it) }

    suspend fun restore(data: BackupData, reviewedCurrent: BackupData): KeptCopies? = restore(data, DeviceSnapshot(reviewedCurrent))

    /** [reviewed] binds confirmation to the device data shown in the review. Returns where the damaged documents were left. */
    suspend fun restore(data: BackupData, reviewed: DeviceSnapshot): KeptCopies? {
        // Also validate callers that supplied a typed snapshot rather than decoding a file.
        BackupCodec.encode(data, Instant.EPOCH, BackupApp("validation", 1))
        return withStores { stores ->
            val before = read(stores)
            before.blocking.firstOrNull()?.let { throw BackupException("${unreadableMessage(it, before.unreadable.getValue(it).problem)} No se reemplazó nada.") }
            if (before.data.sessionInProgress) throw BackupException("Hay una sesión en curso. Termínala o ciérrala antes de restaurar. No se reemplazó nada.")
            if (before.data != reviewed.data || before.unreadable != reviewed.unreadable - DataPart.SYNC)
                throw BackupException("Los datos del dispositivo cambiaron. Vuelve a elegir el respaldo y revisa la comparación. No se reemplazó nada.")
            // The person was not asked about a full copy of the device, as before any other restore: none can be made.
            write(stores, data, before, before.data.takeIf { it.hasUserData }, withLastBackup = false,
                failed = "No se pudo restaurar el respaldo. Se revirtieron los cambios y tus datos anteriores se conservan.",
                stranded = "No se pudo completar la restauración ni revertir todos los almacenes. Conserva el archivo de respaldo y reintenta antes de registrar datos nuevos.")
        }
    }

    /**
     * Goes on without the damaged parts: each one is copied and starts again empty. The healthy ones are not written.
     * [reviewed] binds the confirmation to the damage that was shown.
     */
    suspend fun setAside(reviewed: DeviceSnapshot): KeptCopies? = withStores { stores ->
        val all = listOfNotNull(sync) + stores
        val before = read(all)
        if (before.unreadable != reviewed.unreadable) throw BackupException("Los datos del dispositivo cambiaron. Revisa otra vez qué partes no se pueden leer. No se reemplazó nada.")
        val damaged = before.parts(ReadProblem.DAMAGED)
        if (damaged.isEmpty()) return@withStores null
        write(all.filter { it.file?.part in damaged }, BackupData(), before, healthy = null, withLastBackup = damaged.any { it != DataPart.SYNC },
            failed = "No se pudo continuar sin estos datos. Se dejó todo como estaba.",
            stranded = "No se pudo completar ni revertir el cambio. Conserva la copia de los archivos dañados y vuelve a intentarlo antes de registrar datos nuevos.")
    }

    /**
     * Writes [target] in [stores], all or nothing. The damaged documents of [before] are copied first, with [healthy] if it is
     * replaced too, and written whole.
     */
    private suspend fun write(stores: List<BackupStore>, target: BackupData, before: DeviceSnapshot, healthy: BackupData?, withLastBackup: Boolean,
                              failed: String, stranded: String): KeptCopies? {
        class Rescue(val store: BackupStore, val file: StoreFile<*>, val original: ByteArray, val document: ByteArray)
        val next = try { stores.fold(target) { data, store -> store.prepare(data) } }
            catch (e: IllegalArgumentException) { throw BackupException("El respaldo no se puede usar en este dispositivo. No se reemplazó nada.", e) }
            catch (e: ArithmeticException) { throw BackupException("El respaldo no se puede usar en este dispositivo. No se reemplazó nada.", e) }
        val rescues = stores.mapNotNull { store ->
            val file = store.file?.takeIf { it.part in before.unreadable } ?: return@mapNotNull null
            val original = try { file.bytes() } catch (e: IOException) { null }
            if (original == null || digest(original) != before.unreadable[file.part]?.digest)
                throw BackupException("${unreadableMessage(file.part, ReadProblem.UNREADABLE)} No se reemplazó nada.")
            Rescue(store, file, original, BackupCodec.document(file.part, next))
        }
        val kept = if (rescues.isEmpty()) null else try {
            (copies ?: throw IOException("Nowhere to keep the damaged documents")).keep(rescues.associate { it.file.part to it.original }, healthy, withLastBackup)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { throw BackupException("No se pudo guardar la copia de los archivos dañados. No se reemplazó nada: revisa el espacio libre y vuelve a intentarlo.", e) }
        // Once writes start, lifecycle cancellation cannot abandon a half-restored transaction.
        withContext(NonCancellable) {
            val attempted = mutableListOf<BackupStore>()
            fun rescue(store: BackupStore) = rescues.find { it.store === store }
            try {
                for (store in stores) {
                    attempted += store
                    val rescue = rescue(store)
                    if (rescue == null) store.replace(next)
                    else {
                        rescue.file.overwrite(rescue.document)
                        if (!rescue.document.contentEquals(rescue.file.bytes())) throw IOException("${rescue.file.part} does not read back as written")
                    }
                }
            } catch (failure: Exception) {
                val rollbackErrors = mutableListOf<Exception>()
                for (store in attempted.asReversed()) {
                    try { rescue(store)?.let { it.file.overwrite(it.original) } ?: store.replace(before.data) } catch (e: Exception) { rollbackErrors += e }
                }
                if (rollbackErrors.isNotEmpty()) {
                    val error = BackupException(stranded, failure, rollbackErrors.toList())
                    rollbackErrors.forEach(error::addSuppressed)
                    throw error
                }
                throw BackupException(failed, failure)
            }
            // Only now: DataStore keeps what it reads, and until here it could still be undone. The documents are in place, so a
            // failed read is one more "try again" that the health board already announces.
            for (rescue in rescues) try { rescue.store.reload() } catch (_: Exception) { }
        }
        return kept
    }

    private fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
