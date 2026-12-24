package com.example.workoutpoc.backup

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import java.io.File
import java.io.IOException
import java.io.InputStream

private const val FOLDER = "Auto-Gym"

/** Downloads → Auto-Gym on Android 10 and later; the app's own folder, which Android removes with the app, before that. */
internal fun copyStorage(context: Context): CopyStorage =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) DownloadsCopyStorage(context)
    else FolderCopyStorage {
        val downloads = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: throw IOException("El almacenamiento externo de la app no está disponible")
        File(downloads, FOLDER)
    }

/** After a reinstall Android no longer counts the earlier files as this app's: they are not listed, nor can they be changed. */
@RequiresApi(Build.VERSION_CODES.Q)
internal class DownloadsCopyStorage(private val context: Context) : CopyStorage {
    private val resolver get() = context.contentResolver
    private val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    private val path = "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER/"
    private val StoredCopy.uri get() = key as Uri

    override fun list(): List<StoredCopy> = resolver.query(collection,
        arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.DATE_MODIFIED),
        "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.OWNER_PACKAGE_NAME} = ?",
        arrayOf(path, context.packageName), null)?.use { rows ->
            buildList { while (rows.moveToNext())
                add(StoredCopy(rows.getString(1), rows.getLong(2) * 1000, ContentUris.withAppendedId(collection, rows.getLong(0)))) }
        } ?: throw IOException("No se pudo consultar la carpeta de respaldos")

    override fun read(copy: StoredCopy): ByteArray =
        resolver.openInputStream(copy.uri)?.use { it.readBytes() } ?: throw IOException("No se pudo leer el respaldo")

    override fun publish(name: String, bytes: ByteArray) {
        val metadata = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
            put(MediaStore.MediaColumns.RELATIVE_PATH, path)
            // Nobody else sees the file until it is verified.
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, metadata) ?: throw IOException("No se pudo crear el archivo en Descargas")
        try {
            resolver.openOutputStream(uri, "w")?.use { it.write(bytes) } ?: throw IOException("No se pudo escribir el respaldo")
            verifyContents(resolver.openInputStream(uri) ?: throw IOException("No se pudo releer el respaldo"), bytes)
            update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, "No se pudo publicar el respaldo")
        } catch (failure: Exception) {
            try { resolver.delete(uri, null, null) }
            catch (cleanup: Exception) { failure.addSuppressed(cleanup) }
            throw failure
        }
    }

    override fun rename(copy: StoredCopy, name: String) =
        update(copy.uri, ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, name) }, "No se pudo renombrar el respaldo")

    override fun delete(copy: StoredCopy) { resolver.delete(copy.uri, null, null) }

    private fun update(uri: Uri, values: ContentValues, failure: String) {
        if (resolver.update(uri, values, null, null) != 1) throw IOException(failure)
    }
}

internal class FolderCopyStorage(private val folder: () -> File) : CopyStorage {
    override fun list(): List<StoredCopy> =
        folder().listFiles().orEmpty().filter { it.isFile }.map { StoredCopy(it.name, it.lastModified()) }

    override fun read(copy: StoredCopy): ByteArray = File(folder(), copy.name).readBytes()

    override fun publish(name: String, bytes: ByteArray) {
        val directory = folder()
        if (!directory.mkdirs() && !directory.isDirectory) throw IOException("No se pudo crear la carpeta de respaldos")
        val staged = File.createTempFile(".respaldo-", ".tmp", directory)
        try {
            staged.outputStream().use {
                it.write(bytes)
                it.fd.sync()
            }
            verifyContents(staged.inputStream(), bytes)
            move(staged, File(directory, name))
        } finally {
            staged.delete()
        }
    }

    override fun rename(copy: StoredCopy, name: String) = folder().let { move(File(it, copy.name), File(it, name)) }

    override fun delete(copy: StoredCopy) { File(folder(), copy.name).delete() }

    /** Never onto another file: on Android a rename replaces it without a word. */
    private fun move(from: File, to: File) {
        if (to.exists() || !from.renameTo(to)) throw IOException("No se pudo renombrar el respaldo")
    }
}

private fun verifyContents(input: InputStream, expected: ByteArray) {
    input.use {
        val buffer = ByteArray(8192)
        var offset = 0
        while (true) {
            val count = input.read(buffer)
            if (count == -1) break
            if (count > expected.size - offset || (0 until count).any { buffer[it] != expected[offset + it] }) {
                throw IOException("El respaldo guardado no coincide con el JSON exportado")
            }
            offset += count
        }
        if (offset != expected.size) throw IOException("El respaldo guardado está incompleto")
    }
}
