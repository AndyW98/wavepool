package app.stillwater.ai.phone

import app.stillwater.ai.sandbox.PhoneControlGrant
import app.stillwater.ai.sandbox.Sandboxes
import kotlinx.coroutines.CompletableDeferred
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
) : PhoneActSession {
    private val readers = MutableStateFlow(0)
    private val actors = MutableStateFlow(0)

    /** True while a tool is reading the screen (the notification and the task card say so). */
    val reading: Flow<Boolean> = readers.map { it > 0 }

    /** #87: true while a tool is acting on the phone (tapping, typing, scrolling, opening). */
    val acting: Flow<Boolean> = actors.map { it > 0 }

    /** #87: what the model last saw of the screen in each chat; acts check it and clear it. */
    override val memory = PhoneScreenMemory()

    private val _pending = MutableStateFlow<PendingPhoneConfirmation?>(null)

    /**
     * #88: the confirmation an act is waiting for, if any. The service shows it over the app in front (Wave Pool's own
     * overlay), in addition to the chat's approval card; either answers it.
     */
    val pending: StateFlow<PendingPhoneConfirmation?> = _pending.asStateFlow()

    @Volatile private var stops = 0L

    /** Changes every time [stop] runs, so an act approved before a Stop is refused after it. */
    override val stopCount: Long get() = stops

    /** AI is on and at least one sandbox grants phone control. */
    val granted: Flow<Boolean> = combine(aiEnabled, sandboxes.observeAnyPhoneControl()) { ai, any -> ai && any }

    /** What the persistent notification shows, or null when there is none (see [notificationFor]). */
    val notification: Flow<PhoneNotification?> =
        combine(connected, granted, reading, acting) { connected, granted, reading, acting -> notificationFor(connected, granted, reading, acting) }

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

    /** #87: runs [block] with the acting indicator on. */
    override suspend fun <T> acting(block: suspend () -> T): T {
        actors.update { it + 1 }
        try {
            return block()
        } finally {
            actors.update { it - 1 }
        }
    }

    /**
     * #88: publishes [confirmation] for the overlay and returns the answer it (or [stop]) gives; the chat's card waits on
     * it too. [closeConfirmation] must follow, whatever the outcome.
     */
    override fun openConfirmation(confirmation: PhoneConfirmation): CompletableDeferred<Boolean> {
        val answer = CompletableDeferred<Boolean>()
        _pending.value?.answer?.complete(false)
        _pending.value = PendingPhoneConfirmation(confirmation, answer)
        return answer
    }

    override fun closeConfirmation(answer: CompletableDeferred<Boolean>) {
        answer.complete(false)
        _pending.update { if (it?.answer === answer) null else it }
    }

    /**
     * The kill switch (Settings, the notification's Stop, and AI turned off): every sandbox's grant goes back to Off and
     * the service turns itself off in Android. Returns how many sandboxes had a grant.
     */
    suspend fun stop(): Int {
        stops++
        memory.forgetAll()
        // A pending confirmation is answered "no" at once.
        _pending.value?.answer?.complete(false)
        _pending.value = null
        val revoked = sandboxes.revokeAllPhoneControl()
        disableService()
        return revoked
    }

    companion object {
        /**
         * The notification while the service is connected and phone control is granted; none otherwise. While a tool
         * reads, it says so.
         */
        fun notificationFor(connected: Boolean, granted: Boolean, reading: Boolean, acting: Boolean = false): PhoneNotification? = when {
            !connected || !granted -> null
            acting -> PhoneNotification("The assistant is using your phone", "Stop turns phone control off in every sandbox.", reading = true)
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

/** #88: a confirmation waiting for the owner, and the answer the overlay gives (true: allow once). */
class PendingPhoneConfirmation(val confirmation: PhoneConfirmation, val answer: CompletableDeferred<Boolean>)
