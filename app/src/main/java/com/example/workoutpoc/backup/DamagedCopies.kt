package com.example.workoutpoc.backup

import android.content.Context
import android.os.Build
import com.example.workoutpoc.data.DataPart
import com.example.workoutpoc.data.DeviceDocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Where the damaged documents were left before replacing them: the files [names] of [folder]. Next to them can be [healthy], a
 * backup of all that was fine, or [lastBackup], the last automatic copy. [keysInside]: the pairing keys were among the damaged
 * documents, and their copy stays inside the app.
 */
data class KeptCopies(val folder: String, val names: List<String>, val healthy: String? = null, val lastBackup: String? = null,
                      val keysInside: Boolean = false)

/** Keeps out of the way of a rescue what it is about to replace. It either keeps all of it or fails. */
interface DamagedCopies {
    /** As the person finds it. */
    val folder: String
    /**
     * [healthy]: what a restore replaces besides the damaged [documents]. No full copy of the device can be made then, so this
     * one is a backup without those parts, under a name that does not pass for a complete one.
     * [withLastBackup]: without a restore, the next automatic copies no longer have what was damaged, so the last one that does
     * is set apart under a name that they never remove.
     */
    suspend fun keep(documents: Map<DataPart, ByteArray>, healthy: BackupData?, withLastBackup: Boolean): KeptCopies
}

/** In the folder of the automatic copies, with other names. */
internal class DeviceDamagedCopies(private val context: Context) : DamagedCopies {
    private val storage = copyStorage(context)
    override val folder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) "Descargas → Auto-Gym"
        else "Android/data/${context.packageName}/files/Download/Auto-Gym"

    override suspend fun keep(documents: Map<DataPart, ByteArray>, healthy: BackupData?, withLastBackup: Boolean): KeptCopies = withContext(Dispatchers.IO) {
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
        val inside = File(context.filesDir, "rescued").resolve("auto-gym-ilegible-${DataPart.SYNC.slug}-$stamp.json")
        val published = mutableListOf<String>()
        fun publish(what: String, bytes: ByteArray) = "auto-gym-$what-$stamp.json".also { storage.publish(it, bytes); published += it }
        try {
            val names = documents.filterKeys { it != DataPart.SYNC }.map { (part, bytes) -> publish("ilegible-${part.slug}", bytes) }
            documents[DataPart.SYNC]?.let { inside.parentFile!!.mkdirs(); DeviceDocumentFile(inside).write(it) }
            KeptCopies(folder, names,
                healthy?.let { publish("resto", BackupCodec.encode(it, Instant.now(), context.installedBackupApp()).encodeToByteArray()) },
                if (withLastBackup) storage.list().lastCopy()?.let { publish("anterior", storage.read(it)) } else null,
                DataPart.SYNC in documents)
        } catch (failure: Exception) {
            try {
                inside.delete()
                storage.list().filter { it.name in published }.forEach(storage::delete)
            } catch (cleanup: Exception) { failure.addSuppressed(cleanup) }
            throw failure
        }
    }
}

/** The last automatic copy, also when it still has the name of earlier versions. */
internal fun List<StoredCopy>.lastCopy(): StoredCopy? =
    filter { CopyName.time(it.name) != null }.maxByOrNull { it.name } ?: filter { CopyName.isUndated(it.name) }.maxByOrNull { it.modifiedMillis }
