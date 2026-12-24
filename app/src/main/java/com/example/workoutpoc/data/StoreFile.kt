package com.example.workoutpoc.data

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.withContext
import kotlinx.serialization.descriptors.SerialDescriptor
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** The bytes of a document, for when they cannot be read as data. */
interface DocumentFile {
    /** Null when there is no file. */
    suspend fun read(): ByteArray?
    /** All of [bytes] or nothing: a failure leaves the file as it was. */
    suspend fun write(bytes: ByteArray)
}

class DeviceDocumentFile(private val file: File) : DocumentFile {
    override suspend fun read(): ByteArray? = withContext(Dispatchers.IO) { if (file.exists()) file.readBytes() else null }
    override suspend fun write(bytes: ByteArray) = withContext(Dispatchers.IO) {
        // Not the name DataStore gives its own temporary file.
        val pending = File(file.parentFile, "${file.name}.rescue")
        try {
            FileOutputStream(pending).use { it.write(bytes); it.fd.sync() }
            Files.move(pending.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            Unit
        } finally { pending.delete() }
    }
}

/**
 * A DataStore that says why its document cannot be read ([UnreadableDataException]) and reports it to [health], so that no
 * caller has to guess whether an empty value means "nothing yet". Its [data] and [updateData] never replace such a document.
 *
 * [bytes] and [overwrite] go around DataStore, for the rescue. That is safe only while DataStore has never read the document in
 * this process, which is what an unreadable one means: a failed read is not cached, so the next one opens the file again. Between
 * an [overwrite] and the end of the transaction nobody may read the store, or it would cache content that can still be undone.
 */
class StoreFile<T>(
    val part: DataPart, private val store: DataStore<T>, private val descriptor: SerialDescriptor,
    private val document: DocumentFile, private val health: DataHealth
) : DataStore<T> {
    override val data: Flow<T> = store.data.onEach { health.report(part, null) }.catch { throw explained(it) }

    override suspend fun updateData(transform: suspend (t: T) -> T): T {
        // An unreadable document stops here, with its reason, instead of inside DataStore.
        data.first()
        return store.updateData(transform)
    }

    suspend fun bytes(): ByteArray? = document.read()
    suspend fun overwrite(bytes: ByteArray) = document.write(bytes)

    private suspend fun explained(failure: Throwable): Throwable {
        if (failure is CancellationException || failure !is Exception || failure is UnreadableDataException) return failure
        // CorruptionException is an IOException too, but one about the content. Any other comes from the device.
        val content = if (failure is IOException && failure !is CorruptionException) null
            else try { document.read() } catch (_: IOException) { null }
        val problem = when {
            content == null -> ReadProblem.UNREADABLE
            withContext(Dispatchers.Default) { isNewerDocument(content, descriptor) } -> ReadProblem.NEWER
            else -> ReadProblem.DAMAGED
        }
        health.report(part, problem)
        return UnreadableDataException(part, problem, failure)
    }
}
