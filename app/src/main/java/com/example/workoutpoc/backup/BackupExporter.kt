package com.example.workoutpoc.backup

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.Instant

/** Writes full backups: the one the person exports and the automatic copies. [scope] outlives the screens. */
internal class BackupExporter(private val context: Context, private val backups: BackupRepository, private val scope: CoroutineScope) {
    private val copies = AutomaticCopies(copyStorage(context), context::installedBackupApp, backups::snapshot, log = { message, e -> Log.w(TAG, message, e) })
    val automatic = copies.status

    suspend fun encode(createdAt: Instant = Instant.now()): String = BackupCodec.encode(backups.snapshot(), createdAt, context.installedBackupApp())

    fun writeDocument(uri: Uri, text: String) {
        val stream = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("No output stream")
        stream.use { it.write(text.encodeToByteArray()) }
    }

    /** After a workout nobody is waiting for the copy: a failure is shown in the backup screen. */
    suspend fun exportAutomatically() {
        try { copyNow() }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { Log.e(TAG, "No se pudo hacer la copia automática", e) }
    }

    /** Returns once a verified copy holds the current data, or throws. The older ones are tidied up afterwards. */
    suspend fun copyNow() {
        if (withContext(Dispatchers.IO) { copies.make() }) scope.launch(Dispatchers.IO) {
            try { copies.prune() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { Log.w(TAG, "Quedan copias de más hasta la próxima", e) }
        }
    }

    suspend fun refreshAutomatic() = withContext(Dispatchers.IO) { copies.refresh() }

    private companion object { const val TAG = "AutoGymBackup" }
}

/** The app version that a backup made now says it comes from. */
internal fun Context.installedBackupApp(): BackupApp {
    @Suppress("DEPRECATION")
    val info = packageManager.getPackageInfo(packageName, 0)
    return BackupApp(info.versionName ?: "desconocida", PackageInfoCompat.getLongVersionCode(info).toInt())
}
