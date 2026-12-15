package com.example.focusblocker

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.provider.Telephony
import android.telecom.TelecomManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.inputmethod.InputMethodManager
import androidx.core.content.edit
import androidx.core.os.bundleOf

/**
 * Durante una fase de enfoque:
 * - cierra el panel de notificaciones / ajustes rápidos en cuanto se despliega,
 * - saca al usuario de la app de Ajustes,
 * - vuelve a mostrar la pantalla de bloqueo si sale de Teléfono o Mensajes hacia otra app.
 */
class ShadeBlockerService : AccessibilityService() {

    private var dialerPackages: Set<String> = emptySet()
    private var messagingPackages: Set<String> = emptySet()
    private var ignoredPackages: Set<String> = emptySet()
    private var wasBlocking = false

    private val handler = Handler(Looper.getMainLooper())
    private val collapseAgain = Runnable { if (FocusState.isBlocking) collapseShade() }

    override fun onServiceConnected() {
        super.onServiceConnected()
        refreshPackages()
        returnToAppIfRequested()
    }

    /** Si el usuario vino desde el botón "Activar", lo devuelve a la app en cuanto se activa. */
    private fun returnToAppIfRequested() {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_RETURN_TO_APP, false)) return
        prefs.edit { remove(KEY_RETURN_TO_APP) }
        startActivity(
            Intent(this, MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP,
            ),
        )
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        val blocking = FocusState.isBlocking
        // Las apps predeterminadas pueden cambiar: se recalculan al empezar cada fase.
        if (blocking && !wasBlocking) refreshPackages()
        wasBlocking = blocking
        if (!blocking) return

        val pkg = event.packageName?.toString() ?: return
        if (pkg == SYSTEM_UI_PACKAGE) {
            onSystemUiEvent(event.eventType)
            return
        }
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return

        when {
            pkg == SETTINGS_PACKAGE -> {
                collapseShade()
                performGlobalAction(GLOBAL_ACTION_HOME)
            }
            pkg in ignoredPackages -> Unit
            !isAllowed(pkg) -> FocusState.onLeftAllowedApps?.invoke()
        }
    }

    private fun isAllowed(pkg: String): Boolean =
        (pkg in ALWAYS_ALLOWED) ||
            (FocusState.allowCalls && pkg in dialerPackages) ||
            (FocusState.allowMessages && pkg in messagingPackages)

    private fun refreshPackages() {
        val pm = packageManager

        val dialers = mutableSetOf<String>()
        getSystemService(TelecomManager::class.java)?.defaultDialerPackage?.let(dialers::add)
        pm.queryIntentActivities(Intent(Intent.ACTION_DIAL), 0)
            .mapTo(dialers) { it.activityInfo.packageName }
        dialerPackages = dialers

        val messaging = mutableSetOf<String>()
        Telephony.Sms.getDefaultSmsPackage(this)?.let(messaging::add)
        pm.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MESSAGING),
            0,
        ).mapTo(messaging) { it.activityInfo.packageName }
        messagingPackages = messaging

        // El teclado y los diálogos del sistema no cuentan como "salir" de una app.
        val ignored = mutableSetOf(packageName, ANDROID_PACKAGE)
        getSystemService(InputMethodManager::class.java)?.enabledInputMethodList
            ?.mapTo(ignored) { it.packageName }
        ignoredPackages = ignored
    }

    /**
     * Si el panel se baja despacio, el aviso de "ventana abierta" llega tarde o nunca, y da
     * tiempo de tocar el Wi-Fi. Por eso se cierra con cualquier movimiento del panel
     * ("contenido cambiado") y se insiste unas veces más por si termina de abrirse después.
     */
    private fun onSystemUiEvent(eventType: Int) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            // Antes de Android 12 se cierra con "Atrás": solo cuando el panel ya está abierto,
            // para no mandar "Atrás" a otra app con cada cambio de la barra de estado.
            if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) collapseShade()
            return
        }
        // Cerrar el panel cuando no está abierto no hace nada, así que no hay riesgo.
        collapseShade()
        handler.removeCallbacks(collapseAgain)
        for (delay in RETRY_DELAYS_MS) handler.postDelayed(collapseAgain, delay)
    }

    private fun collapseShade() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
        } else {
            // "Atrás" pliega el panel en versiones anteriores a Android 12.
            performGlobalAction(GLOBAL_ACTION_BACK)
        }
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    companion object {
        private const val SYSTEM_UI_PACKAGE = "com.android.systemui"
        private const val SETTINGS_PACKAGE = "com.android.settings"
        private const val ANDROID_PACKAGE = "android"
        private val RETRY_DELAYS_MS = longArrayOf(120, 300, 600, 1_000)

        private const val PREFS = "shade_blocker"
        private const val KEY_RETURN_TO_APP = "return_to_app"

        // Acción de Ajustes que abre directamente la página (con el interruptor) de un servicio.
        // No es pública en el SDK y algunos fabricantes la bloquean, por eso hay alternativa.
        private const val ACTION_ACCESSIBILITY_DETAILS = "android.settings.ACCESSIBILITY_DETAILS_SETTINGS"
        private const val EXTRA_FRAGMENT_ARG_KEY = ":settings:fragment_args_key"
        private const val EXTRA_SHOW_FRAGMENT_ARGS = ":settings:show_fragment_args"

        /**
         * Lleva al usuario lo más cerca posible del interruptor:
         * 1. La página propia del servicio (solo hay que tocar el interruptor).
         * 2. Si el teléfono no lo permite, la lista de Accesibilidad con FocusBlocker resaltado.
         */
        fun openEnableScreen(context: Context) {
            context.getSharedPreferences(PREFS, MODE_PRIVATE)
                .edit { putBoolean(KEY_RETURN_TO_APP, true) }

            val component = ComponentName(context, ShadeBlockerService::class.java).flattenToString()
            val details = Intent(ACTION_ACCESSIBILITY_DETAILS)
                .putExtra(Intent.EXTRA_COMPONENT_NAME, component)
            val highlightedList = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                .putExtra(EXTRA_FRAGMENT_ARG_KEY, component)
                .putExtra(EXTRA_SHOW_FRAGMENT_ARGS, bundleOf(EXTRA_FRAGMENT_ARG_KEY to component))

            try {
                context.startActivity(details)
            } catch (_: ActivityNotFoundException) {
                context.startActivity(highlightedList)
            } catch (_: SecurityException) {
                context.startActivity(highlightedList)
            }
        }

        /** Pantallas de llamada en curso: siempre permitidas para poder contestar o colgar. */
        private val ALWAYS_ALLOWED = setOf(
            "com.android.server.telecom",
            "com.android.incallui",
        )

        fun isEnabled(context: Context): Boolean {
            val manager = context.getSystemService(AccessibilityManager::class.java) ?: return false
            return manager
                .getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                .any {
                    val info = it.resolveInfo.serviceInfo
                    (info.packageName == context.packageName) &&
                        (info.name == ShadeBlockerService::class.java.name)
                }
        }
    }
}
