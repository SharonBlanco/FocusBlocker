package com.example.focusblocker

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Descarga la biblioteca de una pieza en una, con una pausa entre archivos para no saturar
 * a Wikimedia. Si el servidor pide esperar (429) o se cae la red, devuelve `retry()` y
 * WorkManager la reanuda más tarde desde la pieza que faltaba, aunque la app esté cerrada.
 */
class LibraryDownloadWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        var failed = 0
        for (piece in ClassicalLibrary.missingPieces(applicationContext)) {
            when (val result = ClassicalLibrary.downloadPiece(applicationContext, piece)) {
                ClassicalLibrary.DownloadResult.Ok -> Unit
                ClassicalLibrary.DownloadResult.RateLimited,
                ClassicalLibrary.DownloadResult.NetworkError,
                -> {
                    Log.i(TAG, "Pausa en '${piece.title}': $result; se reintentará")
                    return@withContext Result.retry()
                }
                is ClassicalLibrary.DownloadResult.Failed -> {
                    // Archivo retirado de Commons, etc.: se salta y se informa al final.
                    Log.w(TAG, "No se pudo descargar '${piece.title}': HTTP ${result.httpCode}")
                    failed++
                }
            }
            delay(PAUSE_BETWEEN_FILES_MS)
        }
        if (failed > 0) Result.failure(workDataOf(KEY_FAILED to failed)) else Result.success()
    }

    companion object {
        const val KEY_FAILED = "failed"
        private const val TAG = "LibraryDownload"
        private const val PAUSE_BETWEEN_FILES_MS = 3_000L
    }
}
