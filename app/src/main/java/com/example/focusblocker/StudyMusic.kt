package com.example.focusblocker

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.edit
import androidx.core.net.toUri

enum class MusicSource { NONE, CLASSICAL, MY_MUSIC, OTHER_APP }

data class Track(val uri: Uri, val title: String)

/** Piezas incluidas en `res/raw` (dominio público / CC0, ver MUSIC_CREDITS.md). */
object BuiltInTracks {
    val titles = listOf(
        R.raw.satie_gymnopedie_1 to "Satie · Gymnopédie n.º 1",
        R.raw.bach_goldberg_aria to "Bach · Variaciones Goldberg: Aria",
        R.raw.bach_prelude_c_major to "Bach · Preludio en do mayor",
        R.raw.chopin_nocturne_op15_1 to "Chopin · Nocturno op. 15 n.º 1",
        R.raw.chopin_nocturne_op55_1 to "Chopin · Nocturno op. 55 n.º 1",
        R.raw.chopin_nocturne_op72_1 to "Chopin · Nocturno op. 72 n.º 1",
    )

    fun tracks(context: Context): List<Track> = titles.map { (resId, title) ->
        Track("android.resource://${context.packageName}/$resId".toUri(), title)
    }
}

/** Preferencias de música; las lee [FocusBlockService] al iniciar cada sesión. */
object MusicPrefs {
    private const val FILE = "study_music"
    private const val KEY_SOURCE = "source"
    private const val KEY_USER_TRACKS = "user_tracks"

    private fun prefs(context: Context) =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun source(context: Context): MusicSource {
        val name = prefs(context).getString(KEY_SOURCE, null)
        return MusicSource.entries.firstOrNull { it.name == name } ?: MusicSource.NONE
    }

    fun setSource(context: Context, source: MusicSource) {
        prefs(context).edit { putString(KEY_SOURCE, source.name) }
    }

    fun userTrackUris(context: Context): List<Uri> =
        prefs(context).getStringSet(KEY_USER_TRACKS, emptySet()).orEmpty().map { it.toUri() }

    fun setUserTrackUris(context: Context, uris: List<Uri>) {
        prefs(context).edit { putStringSet(KEY_USER_TRACKS, uris.map(Uri::toString).toSet()) }
    }

    /** Canciones elegidas por el usuario, con el nombre del archivo (sin extensión) como título. */
    fun userTracks(context: Context): List<Track> = userTrackUris(context).map { uri ->
        Track(uri, displayName(context, uri) ?: "Canción")
    }

    /** Lista de reproducción según la fuente elegida (vacía si no hay música). */
    fun playlist(context: Context): List<Track> = when (source(context)) {
        MusicSource.NONE -> emptyList()
        MusicSource.CLASSICAL ->
            BuiltInTracks.tracks(context) + ClassicalLibrary.downloadedTracks(context)
        MusicSource.MY_MUSIC -> userTracks(context)
        // La música la pone otra app; FocusBlocker solo la controla.
        MusicSource.OTHER_APP -> emptyList()
    }

    private fun displayName(context: Context, uri: Uri): String? = try {
        context.contentResolver
            .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0)?.substringBeforeLast('.') else null
            }
    } catch (_: SecurityException) {
        // Se perdió el permiso sobre el archivo (por ejemplo, se borró).
        null
    }
}
