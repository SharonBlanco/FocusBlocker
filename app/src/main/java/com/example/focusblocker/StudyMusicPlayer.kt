package com.example.focusblocker

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.util.Log

/**
 * Reproduce una lista de pistas en orden aleatorio y en bucle.
 *
 * Respeta el foco de audio: se pausa sola durante llamadas o alarmas y se reanuda después.
 */
class StudyMusicPlayer(
    private val context: Context,
    private val onStateChanged: () -> Unit,
) : MusicControls {
    private val audioManager = context.getSystemService(AudioManager::class.java)

    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()

    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(attributes)
        .setOnAudioFocusChangeListener(::onAudioFocusChange)
        .build()

    private var tracks: List<Track> = emptyList()
    private var index = 0
    private var player: MediaPlayer? = null
    private var prepared = false

    /** El usuario (o la fase de enfoque) quiere que suene. */
    private var wantsToPlay = false
    private var pausedByFocusLoss = false
    private var consecutiveFailures = 0

    val hasTracks: Boolean get() = tracks.isNotEmpty()
    override val showControls: Boolean get() = hasTracks
    /** Lo que eligió el usuario; una pausa por llamada no lo cambia. */
    override val isPlaying: Boolean get() = wantsToPlay
    override val currentTitle: String? get() = tracks.getOrNull(index)?.title

    fun setTracks(newTracks: List<Track>) {
        release()
        tracks = newTracks.shuffled()
        index = 0
    }

    override fun play() {
        if (tracks.isEmpty() || wantsToPlay) return
        if (audioManager.requestAudioFocus(focusRequest) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            return
        }
        wantsToPlay = true
        pausedByFocusLoss = false
        resumeOrPrepare()
        onStateChanged()
    }

    override fun pause() {
        if (!wantsToPlay) return
        wantsToPlay = false
        pausedByFocusLoss = false
        player?.takeIf { it.isPlaying }?.pause()
        audioManager.abandonAudioFocusRequest(focusRequest)
        onStateChanged()
    }

    override fun toggle() = if (wantsToPlay) pause() else play()

    override fun next() {
        if (tracks.isEmpty()) return
        index = (index + 1) % tracks.size
        releasePlayer()
        if (wantsToPlay) prepareCurrent()
        onStateChanged()
    }

    /** Como en cualquier reproductor: si ya avanzó unos segundos, reinicia la pista actual. */
    override fun previous() {
        if (tracks.isEmpty()) return
        val current = player
        if (prepared && current != null && current.currentPosition > RESTART_THRESHOLD_MS) {
            current.seekTo(0)
            return
        }
        index = (index - 1 + tracks.size) % tracks.size
        releasePlayer()
        if (wantsToPlay) prepareCurrent()
        onStateChanged()
    }

    override fun release() {
        wantsToPlay = false
        pausedByFocusLoss = false
        releasePlayer()
        audioManager.abandonAudioFocusRequest(focusRequest)
    }

    private fun prepareCurrent() {
        releasePlayer()
        val track = tracks[index]
        val mediaPlayer = MediaPlayer().apply {
            setAudioAttributes(attributes)
            setOnPreparedListener {
                prepared = true
                consecutiveFailures = 0
                if (wantsToPlay && !pausedByFocusLoss) it.start()
            }
            setOnCompletionListener { next() }
            setOnErrorListener { _, what, extra ->
                Log.w(TAG, "Error al reproducir '${track.title}': $what/$extra")
                skipBrokenTrack()
                true
            }
        }
        player = mediaPlayer
        try {
            mediaPlayer.setDataSource(context, track.uri)
            mediaPlayer.prepareAsync()
        } catch (e: Exception) {
            // Archivo borrado o permiso revocado: se salta a la siguiente.
            Log.w(TAG, "No se pudo abrir '${track.title}'", e)
            skipBrokenTrack()
        }
    }

    private fun skipBrokenTrack() {
        consecutiveFailures++
        if (consecutiveFailures >= tracks.size) {
            // Ninguna pista funciona: se detiene en lugar de reintentar para siempre.
            consecutiveFailures = 0
            release()
            onStateChanged()
        } else {
            next()
        }
    }

    private fun releasePlayer() {
        player?.release()
        player = null
        prepared = false
    }

    /** Si aún se está preparando, el listener de preparado la iniciará. */
    private fun resumeOrPrepare() {
        val current = player
        when {
            current == null -> prepareCurrent()
            prepared -> current.start()
        }
    }

    private fun onAudioFocusChange(change: Int) {
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK,
            -> {
                // Llamada, alarma, etc.: pausa temporal.
                if (wantsToPlay) {
                    pausedByFocusLoss = true
                    player?.takeIf { it.isPlaying }?.pause()
                    onStateChanged()
                }
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                if (wantsToPlay && pausedByFocusLoss) {
                    pausedByFocusLoss = false
                    resumeOrPrepare()
                    onStateChanged()
                }
            }
            AudioManager.AUDIOFOCUS_LOSS -> pause()
        }
    }

    private companion object {
        const val TAG = "StudyMusicPlayer"
        const val RESTART_THRESHOLD_MS = 3_000
    }
}
