package com.example.focusblocker

/**
 * Estado compartido entre [FocusBlockService] y [ShadeBlockerService]
 * (ambos corren en el mismo proceso y en el hilo principal).
 */
object FocusState {
    /** `true` mientras una fase de enfoque está activa. */
    @Volatile
    var isBlocking: Boolean = false

    /** Excepciones elegidas para la sesión actual. */
    @Volatile
    var allowCalls: Boolean = true

    @Volatile
    var allowMessages: Boolean = true

    /**
     * Lo llama [ShadeBlockerService] cuando, durante el enfoque, el usuario abre una app
     * que no está permitida (por ejemplo, sale del teléfono hacia el inicio).
     */
    var onLeftAllowedApps: (() -> Unit)? = null
}
