package com.example.focusblocker

import android.content.Context
import android.net.Uri
import android.os.Environment
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

/** Pieza descargable de la biblioteca (ver `res/raw/classical_library.json`). */
data class LibraryPiece(
    val id: String,
    val title: String,
    val url: String,
    val sizeBytes: Long,
)

data class LibraryProgress(
    val totalPieces: Int,
    val downloadedPieces: Int,
    val isDownloading: Boolean,
    val failedPieces: Int,
    val missingBytes: Long,
    /** Wikimedia pidió esperar o no hay red: la descarga seguirá sola más tarde. */
    val isWaiting: Boolean = false,
) {
    val isComplete: Boolean get() = downloadedPieces >= totalPieces
    val fraction: Float get() = if (totalPieces == 0) 1f else downloadedPieces.toFloat() / totalPieces

    companion object {
        val Empty = LibraryProgress(0, 0, isDownloading = false, failedPieces = 0, missingBytes = 0)
    }
}

/**
 * Biblioteca de música clásica de dominio público / CC0 que se descarga una sola vez
 * desde Wikimedia Commons (archivos directos, sin API ni cuenta) y luego funciona sin internet.
 *
 * Wikimedia limita las descargas masivas, así que [LibraryDownloadWorker] baja las piezas
 * de una en una, con pausas, y si el servidor pide esperar lo reintenta más tarde.
 */
object ClassicalLibrary {
    private const val SUBDIR = "library"
    private const val WORK_NAME = "classical_library_download"

    // Wikimedia pide un User-Agent que identifique a la app (sin datos personales).
    private const val USER_AGENT = "FocusBlocker/1.0 (Android study-music app)"

    @Volatile
    private var cachedPieces: List<LibraryPiece>? = null

    fun pieces(context: Context): List<LibraryPiece> = cachedPieces ?: loadCatalog(context).also {
        cachedPieces = it
    }

    private fun loadCatalog(context: Context): List<LibraryPiece> {
        val json = context.resources.openRawResource(R.raw.classical_library)
            .bufferedReader()
            .use { it.readText() }
        val array = JSONArray(json)
        return List(array.length()) { i ->
            val item = array.getJSONObject(i)
            LibraryPiece(
                id = item.getString("id"),
                title = item.getString("title"),
                url = item.getString("url"),
                sizeBytes = item.getLong("size"),
            )
        }
    }

    private fun libraryDir(context: Context): File? =
        context.getExternalFilesDir(Environment.DIRECTORY_MUSIC)?.let { File(it, SUBDIR) }

    private fun file(context: Context, piece: LibraryPiece): File? {
        val extension = piece.url.substringAfterLast('.').substringBefore('?')
        return libraryDir(context)?.let { File(it, "${piece.id}.$extension") }
    }

    /** El archivo final solo aparece al terminar la descarga (se escribe primero como `.part`). */
    private fun isDownloaded(context: Context, piece: LibraryPiece): Boolean =
        file(context, piece)?.exists() == true

    fun missingPieces(context: Context): List<LibraryPiece> =
        pieces(context).filterNot { isDownloaded(context, it) }

    /** Pistas ya descargadas, listas para reproducir sin conexión. */
    fun downloadedTracks(context: Context): List<Track> = pieces(context)
        .filter { isDownloaded(context, it) }
        .mapNotNull { piece -> file(context, piece)?.let { Track(Uri.fromFile(it), piece.title) } }

    /** Bloqueante (consulta WorkManager): llamar fuera del hilo principal. */
    fun progress(context: Context): LibraryProgress {
        val all = pieces(context)
        val missing = missingPieces(context)
        val work = WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork(WORK_NAME)
            .get()
            .firstOrNull()

        val state = work?.state
        val active = state == WorkInfo.State.ENQUEUED ||
            state == WorkInfo.State.RUNNING ||
            state == WorkInfo.State.BLOCKED

        return LibraryProgress(
            totalPieces = all.size,
            downloadedPieces = all.size - missing.size,
            isDownloading = active && missing.isNotEmpty(),
            failedPieces = if (state == WorkInfo.State.FAILED) {
                work.outputData.getInt(LibraryDownloadWorker.KEY_FAILED, 0)
            } else {
                0
            },
            missingBytes = missing.sumOf { it.sizeBytes },
            isWaiting = state == WorkInfo.State.ENQUEUED && (work.runAttemptCount > 0),
        )
    }

    /** Empieza (o reintenta) la descarga de las piezas que faltan. */
    fun startDownload(context: Context) {
        val request = OneTimeWorkRequestBuilder<LibraryDownloadWorker>()
            .setConstraints(
                Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build(),
            )
            // Si Wikimedia pide esperar: reintenta a los 5 min, luego 10, 20...
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 5, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context)
            .enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.KEEP, request)
    }

    /** Detiene la descarga; las piezas ya completas se conservan y se pueden completar luego. */
    fun stopDownload(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
    }

    /** Cancela la descarga y borra la música descargada (las 6 piezas incluidas no se tocan). */
    fun deleteAll(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
        libraryDir(context)?.deleteRecursively()
    }

    sealed interface DownloadResult {
        data object Ok : DownloadResult
        data object RateLimited : DownloadResult
        data object NetworkError : DownloadResult
        data class Failed(val httpCode: Int) : DownloadResult
    }

    /** Descarga una pieza a `<id>.<ext>.part` y la renombra solo si llegó completa. */
    suspend fun downloadPiece(
        context: Context,
        piece: LibraryPiece,
    ): DownloadResult = withContext(Dispatchers.IO) {
        val target = file(context, piece) ?: return@withContext DownloadResult.Failed(0)
        target.parentFile?.mkdirs()
        val partial = File(target.path + ".part")

        val connection = URL(piece.url).openConnection() as HttpURLConnection
        connection.setRequestProperty("User-Agent", USER_AGENT)
        connection.connectTimeout = 20_000
        connection.readTimeout = 30_000
        try {
            when (val code = connection.responseCode) {
                HttpURLConnection.HTTP_OK -> {
                    connection.inputStream.use { input ->
                        partial.outputStream().use { output ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val read = input.read(buffer)
                                if (read < 0) break
                                output.write(buffer, 0, read)
                            }
                        }
                    }
                    val expected = connection.contentLengthLong
                    if ((expected > 0 && partial.length() != expected) || !partial.renameTo(target)) {
                        partial.delete()
                        DownloadResult.NetworkError
                    } else {
                        DownloadResult.Ok
                    }
                }
                429, HttpURLConnection.HTTP_UNAVAILABLE -> DownloadResult.RateLimited
                else -> DownloadResult.Failed(code)
            }
        } catch (_: IOException) {
            DownloadResult.NetworkError
        } finally {
            connection.disconnect()
            // Si se detuvo o falló a medias, se descarta solo esta pieza; las completas se quedan.
            if (partial.exists()) partial.delete()
        }
    }
}
