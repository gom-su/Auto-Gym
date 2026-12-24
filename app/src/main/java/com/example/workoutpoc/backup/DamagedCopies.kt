package com.example.workoutpoc.backup

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import com.example.workoutpoc.data.DataPart
import com.example.workoutpoc.data.DeviceDocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Where the damaged documents were left before replacing them: the files [names] of [folder]. [lastBackup] is the file next to
 * them with the last automatic backup, and [keysInside] that the pairing keys were among them, whose copy stays inside the app.
 */
data class KeptCopies(val folder: String, val names: List<String>, val lastBackup: String? = null, val keysInside: Boolean = false)

/** Keeps the damaged documents out of the way of a rescue. It either keeps all of them or fails. */
interface DamagedCopies {
    /** As the person finds it. */
    val folder: String
    /**
     * [withLastBackup]: without a restore, the next automatic backup no longer has what was damaged, so the last one that
     * does is set apart under a name that automatic backups never replace.
     */
    suspend fun keep(documents: Map<DataPart, ByteArray>, withLastBackup: Boolean): KeptCopies
}

/** In the folder of the automatic backups: Descargas since Android 10, and the app's own external folder before. */
internal class DeviceDamagedCopies(private val context: Context) : DamagedCopies {
    private val shared = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) MediaFolder() else AppFolder()
    override val folder get() = shared.label

    override suspend fun keep(documents: Map<DataPart, ByteArray>, withLastBackup: Boolean): KeptCopies = withContext(Dispatchers.IO) {
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
        val undo = mutableListOf<() -> Unit>()
        try {
            val names = documents.filterKeys { it != DataPart.SYNC }.map { (part, bytes) ->
                "auto-gym-ilegible-${part.slug}-$stamp.json".also { undo += shared.save(it, bytes) }
            }
            documents[DataPart.SYNC]?.let { bytes ->
                val inside = File(context.filesDir, "rescued").apply { mkdirs() }.resolve("auto-gym-ilegible-${DataPart.SYNC.slug}-$stamp.json")
                DeviceDocumentFile(inside).write(bytes)
                undo += { inside.delete() }
            }
            val backup = if (withLastBackup) shared.newestBackup()?.let { bytes ->
                "auto-gym-anterior-$stamp.json".also { undo += shared.save(it, bytes) }
            } else null
            KeptCopies(shared.label, names, backup, DataPart.SYNC in documents)
        } catch (failure: Exception) {
            undo.forEach { try { it() } catch (cleanup: Exception) { failure.addSuppressed(cleanup) } }
            throw failure
        }
    }

    private interface Folder {
        val label: String
        /** Saves and reads back; returns how to take it back. */
        fun save(name: String, bytes: ByteArray): () -> Unit
        fun newestBackup(): ByteArray?
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private inner class MediaFolder : Folder {
        private val resolver = context.contentResolver
        private val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        private val path = "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER/"
        override val label = "Descargas → $FOLDER"

        override fun save(name: String, bytes: ByteArray): () -> Unit {
            val uri = resolver.insert(collection, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
                put(MediaStore.MediaColumns.RELATIVE_PATH, path)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }) ?: throw IOException("No file in Downloads")
            val delete = { resolver.delete(uri, null, null); Unit }
            try {
                (resolver.openOutputStream(uri, "w") ?: throw IOException("No output stream")).use { it.write(bytes) }
                if (!bytes.contentEquals(read(uri))) throw IOException("The copy does not read back as written")
                if (resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) != 1)
                    throw IOException("The copy was not published")
            } catch (failure: Exception) {
                try { delete() } catch (cleanup: Exception) { failure.addSuppressed(cleanup) }
                throw failure
            }
            return delete
        }

        override fun newestBackup(): ByteArray? {
            val uri = resolver.query(collection, arrayOf(MediaStore.MediaColumns._ID),
                "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.OWNER_PACKAGE_NAME} = ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?",
                arrayOf(path, context.packageName, "$BACKUP_PREFIX%"), "${MediaStore.MediaColumns.DATE_MODIFIED} DESC")
                ?.use { if (it.moveToFirst()) ContentUris.withAppendedId(collection, it.getLong(0)) else null } ?: return null
            // Deleted with a file manager: there is nothing to set apart.
            return try { read(uri) } catch (_: FileNotFoundException) { null }
        }

        private fun read(uri: Uri): ByteArray = (resolver.openInputStream(uri) ?: throw IOException("No input stream")).use { it.readBytes() }
    }

    private inner class AppFolder : Folder {
        override val label = "Android/data/${context.packageName}/files/Download/$FOLDER"
        private fun directory(): File {
            val downloads = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: throw IOException("No external storage")
            return File(downloads, FOLDER).also { if (!it.mkdirs() && !it.isDirectory) throw IOException("No folder for the copies") }
        }

        override fun save(name: String, bytes: ByteArray): () -> Unit {
            val file = File(directory(), name)
            try {
                file.outputStream().use { it.write(bytes); it.fd.sync() }
                if (!bytes.contentEquals(file.readBytes())) throw IOException("The copy does not read back as written")
            } catch (failure: Exception) { file.delete(); throw failure }
            return { file.delete() }
        }

        override fun newestBackup(): ByteArray? = directory().listFiles { file -> file.isFile && file.name.startsWith(BACKUP_PREFIX) }
            ?.maxByOrNull { it.lastModified() }?.readBytes()
    }

    private companion object {
        const val FOLDER = "Auto-Gym"
        /** Every automatic backup starts like this. */
        const val BACKUP_PREFIX = "auto-gym-respaldo"
    }
}
