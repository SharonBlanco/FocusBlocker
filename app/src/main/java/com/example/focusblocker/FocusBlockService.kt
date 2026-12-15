package com.example.focusblocker

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.os.CountDownTimer
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.telephony.TelephonyCallback
import android.text.TextUtils
import android.telephony.TelephonyManager
import android.util.AttributeSet
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.RawRes
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.toColorInt
import androidx.core.view.isNotEmpty
import java.util.Locale

class FocusBlockService : Service() {

    private lateinit var windowManager: WindowManager
    private var overlayView: View? = null
    private var timer: CountDownTimer? = null

    private var focusMinutes = 25
    private var breakMinutes = 5
    private var totalCycles = 2
    private var currentCycle = 1
    private var allowCalls = true
    private var allowMessages = true
    private var playSound = true
    private var isFocusPhase = true
    private var isInCall = false

    private val handler = Handler(Looper.getMainLooper())

    /** Sin bloqueo estricto no se sabe cuándo sale de Teléfono/Mensajes: el bloqueo vuelve solo. */
    private val reshowOverlay = Runnable { if (isFocusPhase && !isInCall) showOverlay() }

    private var phaseTotalMillis = 0L
    private var remainingMillis = 0L

    private var telephonyCallback: TelephonyCallback? = null

    @Suppress("DEPRECATION")
    private var phoneStateListener: android.telephony.PhoneStateListener? = null

    private var timerTextView: TextView? = null
    private var statusTextView: TextView? = null
    private var ringView: RingProgressView? = null

    private var music: MusicControls? = null
    private var musicTitleView: TextView? = null
    private var musicToggleButton: TextView? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP_SERVICE") {
            stopSelf()
            return START_NOT_STICKY
        }

        focusMinutes = (intent?.getIntExtra("FOCUS_MIN", 25) ?: 25).coerceIn(1, MAX_FOCUS_MINUTES)
        breakMinutes = (intent?.getIntExtra("BREAK_MIN", 5) ?: 5).coerceIn(1, MAX_BREAK_MINUTES)
        totalCycles = intent?.getIntExtra("CYCLES", 2) ?: 2
        allowCalls = intent?.getBooleanExtra("ALLOW_CALLS", true) ?: true
        allowMessages = intent?.getBooleanExtra("ALLOW_MSG", true) ?: true
        playSound = intent?.getBooleanExtra("PLAY_SOUND", true) ?: true
        currentCycle = 1

        FocusState.allowCalls = allowCalls
        FocusState.allowMessages = allowMessages
        // Si el usuario sale de Teléfono/Mensajes hacia otra app, se vuelve a cubrir la pantalla.
        FocusState.onLeftAllowedApps = { if (isFocusPhase) showOverlay() }

        music?.release()
        music = if (MusicPrefs.source(this) == MusicSource.OTHER_APP) {
            ExternalMusicController(this, ::updateMusicViews)
        } else {
            StudyMusicPlayer(this, ::updateMusicViews).apply {
                setTracks(MusicPrefs.playlist(this@FocusBlockService))
            }
        }

        startForegroundNotification()
        registerCallDetector()
        startFocusPhase()

        return START_STICKY
    }

    private fun startForegroundNotification() {
        val channelId = "focus_blocker_channel"
        val channel = NotificationChannel(
            channelId,
            "Control de Enfoque",
            NotificationManager.IMPORTANCE_LOW,
        )
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(channel)

        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("FocusBlocker activo")
            .setContentText("Controlando tus intervalos de enfoque y pausa")
            .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
            .setOngoing(true)
            .build()

        startForeground(101, notification)
    }

    private fun startFocusPhase() {
        isFocusPhase = true
        FocusState.isBlocking = true

        phaseTotalMillis = focusMinutes * 60 * 1000L
        remainingMillis = phaseTotalMillis
        if (!isInCall) showOverlay()
        statusTextView?.text = getString(R.string.focus_status, currentCycle, totalCycles)
        // La música solo suena durante el enfoque.
        music?.play()

        timer?.cancel()
        timer = object : CountDownTimer(phaseTotalMillis, 1000) {
            override fun onTick(millisUntilFinished: Long) {
                remainingMillis = millisUntilFinished
                timerTextView?.text = formatTime(millisUntilFinished)
                ringView?.progress = millisUntilFinished.toFloat() / phaseTotalMillis
            }

            override fun onFinish() {
                val isLastCycle = currentCycle >= totalCycles
                playChime(if (isLastCycle) R.raw.chime_done else R.raw.chime_break)
                removeOverlay()
                if (!isLastCycle) {
                    startBreakPhase()
                } else {
                    stopSelf()
                }
            }
        }.start()
    }

    private fun startBreakPhase() {
        isFocusPhase = false
        FocusState.isBlocking = false
        music?.pause()
        updateNotification("¡Tiempo de pausa! Tienes $breakMinutes min libres.")

        val millis = breakMinutes * 60 * 1000L
        timer?.cancel()
        timer = object : CountDownTimer(millis, 1000) {
            override fun onTick(millisUntilFinished: Long) {
                updateNotification("Pausa activa: ${formatTime(millisUntilFinished)} restantes")
            }

            override fun onFinish() {
                playChime(R.raw.chime_focus)
                currentCycle++
                startFocusPhase()
            }
        }.start()
    }

    // region Overlay

    private fun showOverlay() {
        handler.removeCallbacks(reshowOverlay)
        if (overlayView != null) return
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager

        val root = FrameLayout(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(BG_TOP, BG_BOTTOM),
            )
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(32.dp, 32.dp, 32.dp, 32.dp)
        }

        val modeChip = TextView(this).apply {
            text = getString(R.string.focus_mode)
            setTextColor(ACCENT)
            textSize = 12f
            letterSpacing = 0.2f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(16.dp, 6.dp, 16.dp, 6.dp)
            background = GradientDrawable().apply {
                cornerRadius = 100.dp.toFloat()
                setColor(ACCENT_SOFT)
            }
        }

        statusTextView = TextView(this).apply {
            text = getString(R.string.focus_status, currentCycle, totalCycles)
            setTextColor(TEXT_SECONDARY)
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(0, 12.dp, 0, 0)
        }

        val ringSize = 260.dp
        val ringContainer = FrameLayout(this)
        ringView = RingProgressView(this).apply {
            progress = if (phaseTotalMillis > 0) remainingMillis.toFloat() / phaseTotalMillis else 1f
        }
        timerTextView = TextView(this).apply {
            text = formatTime(remainingMillis)
            setTextColor(Color.WHITE)
            // "1:59:59" necesita una fuente más pequeña para caber en el anillo.
            textSize = if (phaseTotalMillis >= HOUR_MILLIS) 46f else 60f
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            gravity = Gravity.CENTER
        }
        ringContainer.addView(ringView, FrameLayout.LayoutParams(ringSize, ringSize))
        ringContainer.addView(
            timerTextView,
            FrameLayout.LayoutParams(ringSize, ringSize, Gravity.CENTER),
        )

        val quote = TextView(this).apply {
            text = getString(R.string.focus_quote)
            setTextColor(TEXT_SECONDARY)
            textSize = 15f
            gravity = Gravity.CENTER
        }

        content.addView(modeChip, wrap())
        content.addView(statusTextView, wrap())
        content.addView(ringContainer, wrap().apply { topMargin = 40.dp; bottomMargin = 40.dp })
        content.addView(quote, wrap())
        addMusicControls(content)

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        if (allowCalls) {
            actions.addView(
                pillButton(getString(R.string.open_phone)) {
                    leaveToAllowedApp()
                    startActivity(
                        Intent(Intent.ACTION_DIAL).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                },
                wrap().apply { marginStart = 6.dp; marginEnd = 6.dp },
            )
        }
        if (allowMessages) {
            actions.addView(
                pillButton(getString(R.string.open_messages)) {
                    leaveToAllowedApp()
                    startActivity(
                        Intent(Intent.ACTION_MAIN)
                            .addCategory(Intent.CATEGORY_APP_MESSAGING)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                },
                wrap().apply { marginStart = 6.dp; marginEnd = 6.dp },
            )
        }
        if (actions.isNotEmpty()) {
            content.addView(actions, wrap().apply { topMargin = 40.dp })
        }

        root.addView(
            content,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER,
            ),
        )

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        )

        overlayView = root
        windowManager.addView(overlayView, params)
    }

    private fun addMusicControls(content: LinearLayout) {
        val player = music?.takeIf { it.showControls } ?: return

        musicTitleView = TextView(this).apply {
            text = musicTitle(player)
            setTextColor(ACCENT)
            textSize = 14f
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        musicToggleButton = pillButton(musicToggleLabel(player), compact = true) { player.toggle() }

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        // Tres botones en una fila: compactos para que quepan en pantallas angostas.
        val spacing = { wrap().apply { marginStart = 4.dp; marginEnd = 4.dp } }
        controls.addView(
            pillButton(getString(R.string.music_previous), compact = true) { player.previous() },
            spacing(),
        )
        controls.addView(musicToggleButton, spacing())
        controls.addView(
            pillButton(getString(R.string.music_next), compact = true) { player.next() },
            spacing(),
        )

        content.addView(musicTitleView, wrap().apply { topMargin = 32.dp })
        content.addView(controls, wrap().apply { topMargin = 12.dp })
    }

    private fun updateMusicViews() {
        val player = music ?: return
        musicTitleView?.text = musicTitle(player)
        musicToggleButton?.text = musicToggleLabel(player)
    }

    private fun musicTitle(player: MusicControls) =
        "♪  ${player.currentTitle ?: getString(R.string.music_external_idle)}"

    private fun musicToggleLabel(player: MusicControls) =
        getString(if (player.isPlaying) R.string.music_pause else R.string.music_resume)

    private fun pillButton(
        label: String,
        compact: Boolean = false,
        onClick: () -> Unit,
    ) = TextView(this).apply {
        text = label
        setTextColor(Color.WHITE)
        textSize = if (compact) 14f else 15f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        gravity = Gravity.CENTER
        maxLines = 1
        val horizontal = if (compact) 16.dp else 28.dp
        setPadding(horizontal, 14.dp, horizontal, 14.dp)
        val shape = GradientDrawable().apply {
            cornerRadius = 100.dp.toFloat()
            setColor(SURFACE_GLASS)
            setStroke(1.dp, STROKE_GLASS)
        }
        background = RippleDrawable(ColorStateList.valueOf(ACCENT_SOFT), shape, null)
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun wrap() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
    )

    private val Int.dp: Int get() = (this * resources.displayMetrics.density).toInt()

    private fun leaveToAllowedApp() {
        removeOverlay()
        handler.removeCallbacks(reshowOverlay)
        if (!ShadeBlockerService.isEnabled(this)) {
            handler.postDelayed(reshowOverlay, ALLOWED_APP_GRACE_MILLIS)
        }
    }

    private fun removeOverlay() {
        overlayView?.let {
            windowManager.removeView(it)
            overlayView = null
            timerTextView = null
            statusTextView = null
            ringView = null
            musicTitleView = null
            musicToggleButton = null
        }
    }

    // endregion

    /**
     * Campanita corta + vibración al cambiar de fase.
     *
     * Suena por el canal de alarma para que se oiga aunque el teléfono esté en vibrar
     * (el volumen lo controla el de alarmas).
     */
    private fun playChime(@RawRes sound: Int) {
        if (playSound) playChimeSound(sound)

        // Dos toques cortos: se distingue de una notificación cualquiera.
        getSystemService(Vibrator::class.java)?.vibrate(
            VibrationEffect.createWaveform(longArrayOf(0, 300, 150, 300), -1),
        )
    }

    private fun playChimeSound(@RawRes sound: Int) {
        try {
            chimePlayer?.release()
            val sessionId = getSystemService(AudioManager::class.java).generateAudioSessionId()
            chimePlayer = MediaPlayer.create(applicationContext, sound, CHIME_ATTRIBUTES, sessionId)
                ?.apply {
                    setOnCompletionListener {
                        it.release()
                        if (chimePlayer === it) chimePlayer = null
                    }
                    start()
                }
        } catch (e: Exception) {
            Log.w(TAG, "No se pudo reproducir el aviso", e)
        }
    }

    private fun updateNotification(text: String) {
        val manager = getSystemService(NotificationManager::class.java)
        val notification = NotificationCompat.Builder(this, "focus_blocker_channel")
            .setContentTitle("FocusBlocker")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
            .setOngoing(true)
            .build()
        manager.notify(101, notification)
    }

    private fun registerCallDetector() {
        // Avoid duplicate listeners when onStartCommand runs again.
        unregisterCallDetector()
        // Without READ_PHONE_STATE, registering throws a SecurityException.
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val telephonyManager = getSystemService(TelephonyManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val callback = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
                override fun onCallStateChanged(state: Int) {
                    handleCallState(state)
                }
            }
            telephonyManager.registerTelephonyCallback(mainExecutor, callback)
            telephonyCallback = callback
        } else {
            registerLegacyCallListener(telephonyManager)
        }
    }

    @Suppress("DEPRECATION")
    private fun registerLegacyCallListener(telephonyManager: TelephonyManager) {
        val listener = object : android.telephony.PhoneStateListener() {
            @Deprecated("Deprecated in Java")
            override fun onCallStateChanged(state: Int, phoneNumber: String?) {
                handleCallState(state)
            }
        }
        telephonyManager.listen(listener, android.telephony.PhoneStateListener.LISTEN_CALL_STATE)
        phoneStateListener = listener
    }

    @Suppress("DEPRECATION")
    private fun unregisterCallDetector() {
        val telephonyManager = getSystemService(TelephonyManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            telephonyCallback?.let { telephonyManager.unregisterTelephonyCallback(it) }
        }
        phoneStateListener?.let {
            telephonyManager.listen(it, android.telephony.PhoneStateListener.LISTEN_NONE)
        }
        telephonyCallback = null
        phoneStateListener = null
    }

    private fun formatTime(millis: Long): String {
        val totalSeconds = millis / 1000
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60
        return if (hours > 0) {
            String.format(Locale.getDefault(), "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.getDefault(), "%02d:%02d", minutes, seconds)
        }
    }

    private fun handleCallState(state: Int) {
        when (state) {
            TelephonyManager.CALL_STATE_RINGING,
            TelephonyManager.CALL_STATE_OFFHOOK,
            -> {
                isInCall = true
                if (allowCalls) removeOverlay()
            }
            TelephonyManager.CALL_STATE_IDLE -> {
                isInCall = false
                if (isFocusPhase) showOverlay()
            }
        }
    }

    override fun onDestroy() {
        FocusState.isBlocking = false
        FocusState.onLeftAllowedApps = null
        handler.removeCallbacksAndMessages(null)
        music?.release()
        music = null
        timer?.cancel()
        unregisterCallDetector()
        removeOverlay()
        super.onDestroy()
    }

    companion object {
        const val MAX_FOCUS_MINUTES = 120
        const val MAX_BREAK_MINUTES = 30
        private const val TAG = "FocusBlockService"

        private val CHIME_ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

        /** Estático para que el aviso final termine de sonar aunque el servicio ya se cerró. */
        private var chimePlayer: MediaPlayer? = null
        private const val HOUR_MILLIS = 60 * 60 * 1000L
        private const val ALLOWED_APP_GRACE_MILLIS = 2 * 60 * 1000L

        private val BG_TOP = "#0B0F1A".toColorInt()
        private val BG_BOTTOM = "#1A1433".toColorInt()
        private val ACCENT = "#A99BFF".toColorInt()
        private val ACCENT_SOFT = "#2EA99BFF".toColorInt()
        private val TEXT_SECONDARY = "#A5B0C8".toColorInt()
        private val SURFACE_GLASS = "#14FFFFFF".toColorInt()
        private val STROKE_GLASS = "#33FFFFFF".toColorInt()
    }
}

/** Anillo de progreso circular que muestra el tiempo restante de la fase. */
private class RingProgressView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    var progress: Float = 1f
        set(value) {
            field = value.coerceIn(0f, 1f)
            invalidate()
        }

    private val strokeWidthPx = 10f * resources.displayMetrics.density

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokeWidthPx
        color = "#1FFFFFFF".toColorInt()
    }

    private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokeWidthPx
        strokeCap = Paint.Cap.ROUND
        color = "#A99BFF".toColorInt()
    }

    private val bounds = RectF()

    override fun onDraw(canvas: Canvas) {


        super.onDraw(canvas)
        val inset = strokeWidthPx / 2
        bounds.set(inset, inset, width - inset, height - inset)
        canvas.drawOval(bounds, trackPaint)
        canvas.drawArc(bounds, -90f, 360f * progress, false, progressPaint)
    }
}
