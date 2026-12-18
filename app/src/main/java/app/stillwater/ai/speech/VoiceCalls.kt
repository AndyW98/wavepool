package app.stillwater.ai.speech

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update

/** Close the microphone and speaker when leaving the foreground while the sent reply finishes independently. */
internal class VoiceBackgrounded : CancellationException("Voice moved to the background")

/**
 * The voice call (voice mode, #67) under way, if any (#93). One call at a time across the app. The call runs in
 * [scope], which outlives the chat screen, so it keeps going while the owner opens Files, the browser or a file; the
 * shell shows a call strip there. The microphone closes when the app goes to the background unless the owner starts
 * the foreground voice service. Locking the app or turning off AI ends the call.
 */
class VoiceCalls(
    /** Where calls run: the app's scope on the main thread, not a screen's. */
    val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** A call: the chat it talks to, when it started, and the conversation (phase, transcript, controls). */
    class Call internal constructor(
        val chatId: String,
        val startedAt: Long,
        val conversation: VoiceConversation,
        private val job: Job?,
    ) {
        internal val foregroundService = MutableStateFlow(false)
        internal fun cancel(cause: CancellationException? = null) { job?.cancel(cause) }
    }

    private val _active = MutableStateFlow<Call?>(null)
    val active = _active.asStateFlow()

    /** Registers [conversation] as the call in [chatId], run by [job]; a call already under way is ended first. */
    fun begin(chatId: String, conversation: VoiceConversation, job: Job?): Call {
        val call = Call(chatId, clock(), conversation, job)
        _active.getAndUpdate { call }?.takeUnless { it.conversation === conversation }?.cancel()
        return call
    }

    /** The call's job ended: forget it (unless another call replaced it). */
    fun finished(conversation: VoiceConversation) {
        _active.update { if (it?.conversation === conversation) null else it }
    }

    fun background() {
        _active.value?.takeUnless { it.foregroundService.value }?.cancel(VoiceBackgrounded())
    }

    /** Hangs up the call under way, from anywhere (the strip's **End**, locking, AI turned off). */
    fun end() {
        _active.value?.cancel()
    }
}
