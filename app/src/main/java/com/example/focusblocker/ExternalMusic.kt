package com.example.focusblocker

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.util.Log
import androidx.core.app.NotificationManagerCompat

/**
 * Android solo deja ver y controlar la música de otras apps (YouTube Music, Spotify…) a las
 * apps con "Acceso a notificaciones". Este servicio existe solo para eso: no lee notificaciones.
 */
class MediaAccessService : NotificationListenerService()

object ExternalMusic {

    fun hasAccess(context: Context): Boolean =
        context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context)

    /** Abre la página del permiso de FocusBlocker o, si el teléfono no la tiene, la lista. */
    fun openAccessSettings(context: Context) {
        val list = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            context.startActivity(list)
            return
        }
        val component = ComponentName(context, MediaAccessService::class.java)
        val details = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
            .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component.flattenToString())
        try {
            context.startActivity(details)
        } catch (_: ActivityNotFoundException) {
            context.startActivity(list)
        }
    }
}

/** Lo que necesita la pantalla de bloqueo para mostrar y controlar la música. */
interface MusicControls {
    /** Si hay que mostrar los controles en la pantalla de bloqueo. */
    val showControls: Boolean
    val isPlaying: Boolean
    val currentTitle: String?
    fun play()
    fun pause()
    fun toggle()
    fun previous()
    fun next()
    fun release()
}

/**
 * Controla la música que suena en otra app, como los controles de la pantalla de bloqueo
 * de Android. Si hay varias, elige la que está sonando.
 */
class ExternalMusicController(
    private val context: Context,
    private val onStateChanged: () -> Unit,
) : MusicControls {

    private val sessionManager = context.getSystemService(MediaSessionManager::class.java)
    private val listenerComponent = ComponentName(context, MediaAccessService::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var controller: MediaController? = null
    private var listening = false

    private val callback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = onStateChanged()
        override fun onMetadataChanged(metadata: MediaMetadata?) = onStateChanged()
        override fun onSessionDestroyed() {
            attach(null)
            onStateChanged()
        }
    }

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { sessions ->
        attach(pickController(sessions.orEmpty()))
        onStateChanged()
    }

    init {
        if (sessionManager != null && ExternalMusic.hasAccess(context)) {
            try {
                sessionManager.addOnActiveSessionsChangedListener(
                    sessionsListener,
                    listenerComponent,
                    handler,
                )
                listening = true
                attach(pickController(sessionManager.getActiveSessions(listenerComponent)))
            } catch (e: SecurityException) {
                // Se quitó el permiso justo ahora.
                Log.w(TAG, "Sin acceso a la música de otras apps", e)
            }
        }
    }

    override val showControls: Boolean get() = listening

    override val isPlaying: Boolean
        get() = when (controller?.playbackState?.state) {
            PlaybackState.STATE_PLAYING, PlaybackState.STATE_BUFFERING -> true
            else -> false
        }

    /** "Canción · Artista"; si la app no da el título, su nombre. Nulo si no suena nada. */
    override val currentTitle: String?
        get() {
            val current = controller ?: return null
            val metadata = current.metadata
            val parts = listOfNotNull(
                metadata?.getString(MediaMetadata.METADATA_KEY_TITLE),
                metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST),
            ).filter { it.isNotBlank() }
            return parts.joinToString(" · ").ifBlank { appName(current.packageName) }
        }

    override fun play() {
        controller?.transportControls?.play()
    }

    override fun pause() {
        if (isPlaying) controller?.transportControls?.pause()
    }

    override fun toggle() = if (isPlaying) pause() else play()

    override fun previous() {
        controller?.transportControls?.skipToPrevious()
    }

    override fun next() {
        controller?.transportControls?.skipToNext()
    }

    override fun release() {
        if (listening) sessionManager?.removeOnActiveSessionsChangedListener(sessionsListener)
        listening = false
        attach(null)
    }

    private fun pickController(sessions: List<MediaController>): MediaController? {
        val others = sessions.filter { it.packageName != context.packageName }
        return others.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: others.firstOrNull()
    }

    private fun attach(newController: MediaController?) {
        if (newController?.sessionToken == controller?.sessionToken) return
        controller?.unregisterCallback(callback)
        controller = newController
        newController?.registerCallback(callback, handler)
    }

    private fun appName(packageName: String): String = try {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
    } catch (_: Exception) {
        packageName
    }

    private companion object {
        const val TAG = "ExternalMusic"
    }
}
