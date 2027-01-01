package com.forgetwolf.lyrafx.visualizer.hook.visualizer

/** Independent of host classes so transition precedence can be checked on the JVM. */
internal data class VisualizerGate(
    val enabled: Boolean,
    val attached: Boolean,
    val awake: Boolean,
    val dozing: Boolean,
    val keyguard: Boolean,
    val blocked: Boolean,
    val notificationVisible: Boolean,
    val controlCenterVisible: Boolean,
    val playing: Boolean,
    val bouncer: Boolean = false,
    val backgroundLayer: Boolean = false,
    val bouncerExiting: Boolean = false,
    val notificationPreparing: Boolean = false,
    val wakingPreparation: Boolean = false,
) {
    val capture: Boolean
        get() = enabled && attached && !blocked &&
            ((awake && !dozing) || (keyguard && wakingPreparation)) &&
            !controlCenterVisible && (keyguard || bouncer || notificationVisible || notificationPreparing) && playing

    val visible: Boolean
        get() = capture && awake && !dozing && (keyguard || bouncer || notificationVisible) &&
            !(bouncer && backgroundLayer && !bouncerExiting)
}
