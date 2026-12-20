package app.stillwater.ai.phone

import app.stillwater.ai.sandbox.PhoneControlGrant
import app.stillwater.ai.sandbox.Sandboxes
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/**
 * #86: phone control's state for the app: whether Wave Pool's accessibility service is connected, whether any sandbox
 * grants phone control (with AI on), whether a tool is reading the screen right now, and the kill switch.
 *
 * The service reads nothing unless [allowed] (AI on and at least one sandbox grants it); each tool call is also checked
 * against its own chat's sandbox by `SandboxPolicy` and again in [PhoneReadScreenAction].
 */
class PhoneControl(
    private val sandboxes: Sandboxes,
    private val aiEnabled: StateFlow<Boolean>,
    /** Whether Wave Pool's service is connected now; [PhoneControlConnection.connected] in the app. */
    val connected: StateFlow<Boolean>,
    /** Turns the accessibility service off in Android (`disableSelf`); does nothing when it isn't connected. */
    private val disableService: () -> Unit = {},
) {
    private val readers = MutableStateFlow(0)

    /** True while a tool is reading the screen (the notification and the task card say so). */
    val reading: Flow<Boolean> = readers.map { it > 0 }

    /** AI is on and at least one sandbox grants phone control. */
    val granted: Flow<Boolean> = combine(aiEnabled, sandboxes.observeAnyPhoneControl()) { ai, any -> ai && any }

    /** What the persistent notification shows, or null when there is none (see [notificationFor]). */
    val notification: Flow<PhoneNotification?> =
        combine(connected, granted, reading) { connected, granted, reading -> notificationFor(connected, granted, reading) }

    /** The one check before the service reads anything. */
    suspend fun allowed(): Boolean = aiEnabled.value && sandboxes.all().any { it.phoneControl != PhoneControlGrant.OFF }

    /** Runs [block] with the observation indicator on. */
    suspend fun <T> observing(block: suspend () -> T): T {
        readers.update { it + 1 }
        try {
            return block()
        } finally {
            readers.update { it - 1 }
        }
    }

    /**
     * The kill switch (Settings, the notification's Stop, and AI turned off): every sandbox's grant goes back to Off and
     * the service turns itself off in Android. Returns how many sandboxes had a grant.
     */
    suspend fun stop(): Int {
        val revoked = sandboxes.revokeAllPhoneControl()
        disableService()
        return revoked
    }

    companion object {
        /**
         * The notification while the service is connected and phone control is granted; none otherwise. While a tool
         * reads, it says so.
         */
        fun notificationFor(connected: Boolean, granted: Boolean, reading: Boolean): PhoneNotification? = when {
            !connected || !granted -> null
            reading -> PhoneNotification("The assistant is reading your screen", "Stop turns phone control off in every sandbox.", reading = true)
            else -> PhoneNotification(
                "Phone control is on",
                "The assistant can read your screen in sandboxes you allowed. Stop turns it off everywhere.",
                reading = false,
            )
        }
    }
}

/** The text of phone control's persistent notification. */
data class PhoneNotification(val title: String, val text: String, val reading: Boolean)
