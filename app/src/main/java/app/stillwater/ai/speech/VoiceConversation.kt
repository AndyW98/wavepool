package app.stillwater.ai.speech

import app.stillwater.ai.provider.AiProviderException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the assistant's side of a voice conversation is doing now; [label] is what the chat shows. */
enum class VoicePhase(val label: String) {
    IDLE(""),
    LISTENING("Listening…"),
    TRANSCRIBING("Transcribing…"),
    THINKING("Thinking…"),
    SPEAKING("Speaking…"),
    WAITING_FOR_APPROVAL("Waiting for your approval…"),
}

/**
 * A hands-free, continuous conversation with the assistant (#67). Listening and replying run side by side: the
 * [ears] keep listening while the assistant thinks and runs tools, and (with [VoiceEars.fullDuplex] ears) while it
 * speaks. It works with any speech backends and connection, so with on-device speech and the on-device chat it
 * needs no network.
 *
 * Turn handling:
 * - What you say while the assistant is idle is sent at once.
 * - What you say while a reply is under way never stops it: it is queued ([queued]) and sent, joined, as the next
 *   turn once the reply (writing, tools and speech) is done.
 * - [heard] is the live transcript of what you are saying now (partial results from a streaming engine).
 * - With full duplex ears, an utterance that sounds like the reply coming back through the microphone is dropped.
 * - Push to talk: [finishTalking] ends your utterance now.
 * - Stop speaking is not stop work (#68). [stopSpeaking] silences the reply for the rest of the turn while the
 *   assistant keeps writing and running tools; the turn, its tools and the chat are untouched. Barge-in does the
 *   same by voice: with full duplex ears, talking over the reply ([isBargeIn]) or saying a stop phrase such as
 *   "stop" or "be quiet" ([isStopSpeakingCommand]) silences it. A stop phrase is not sent; anything else you say is
 *   queued as usual. Only [stopTask] (a button, never a voice command) cancels the work.
 * - While an action waits for approval the microphone stays off and nothing is sent; the approval is never skipped.
 * - Turning AI off ends the conversation with an [AiProviderException].
 */
class VoiceConversation(
    private val ears: VoiceEars,
    private val ask: suspend (String) -> Flow<String>,
    private val speak: suspend (reply: Flow<String>, onPlaying: () -> Unit) -> Unit,
    private val stopReply: () -> Unit,
    private val aiEnabled: Flow<Boolean>,
    private val approvalPending: Flow<Boolean>,
    /** Milliseconds, for the echo tail after speech ends; tests pass the test scheduler's clock. */
    private val clock: () -> Long = System::currentTimeMillis,
    private val steerReply: (String) -> Boolean = { false },
    private val requestTaskStatus: (() -> Unit)? = null,
) {
    private val _phase = MutableStateFlow(VoicePhase.IDLE)
    val phase: StateFlow<VoicePhase> = _phase.asStateFlow()

    private val _heard = MutableStateFlow("")

    /** What you are saying right now, as far as the engine has recognised it; empty between utterances. */
    val heard: StateFlow<String> = _heard.asStateFlow()

    private val _queued = MutableStateFlow<List<String>>(emptyList())

    /** What you said while a reply was under way, oldest first; sent as the next turn when the reply is done. */
    val queued: StateFlow<List<String>> = _queued.asStateFlow()

    private val _speechStopped = MutableStateFlow(false)

    /** True when speech was stopped for the reply under way; the assistant keeps working and the next reply speaks. */
    val speechStopped: StateFlow<Boolean> = _speechStopped.asStateFlow()

    /** True when [ears] keep listening while the assistant speaks. */
    val fullDuplex: Boolean get() = ears.fullDuplex

    private val speaking = MutableStateFlow(false)
    @Volatile private var turn: Job? = null
    @Volatile private var voice: Job? = null
    @Volatile private var micOpen = false
    @Volatile private var spoken = ""
    @Volatile private var speechEndedAt = Long.MIN_VALUE

    /** Runs until cancelled (or AI is turned off, or a turn or the microphone fails). */
    suspend fun run() {
        try {
            coroutineScope {
                val off = launch {
                    aiEnabled.first { !it }
                    throw AiProviderException("AI is off.")
                }
                val listening = launch { listen() }
                try {
                    converse()
                } finally {
                    listening.cancel()
                    off.cancel()
                }
            }
        } finally {
            turn = null
            voice = null
            micOpen = false
            speaking.value = false
            _speechStopped.value = false
            _heard.value = ""
            _queued.value = emptyList()
            _phase.value = VoicePhase.IDLE
        }
    }

    /** Push to talk: end what you are saying now and send it (or queue it while a reply is under way). */
    fun finishTalking() {
        if (micOpen) ears.finishUtterance()
    }

    /**
     * Barge-in: stop speaking now and stay quiet for the rest of this reply. The assistant keeps working (writing,
     * tools, approvals) and what you queued is sent when it is done. Does nothing when no reply is under way.
     */
    fun stopSpeaking() {
        if (turn?.isActive != true || _speechStopped.value) return
        _speechStopped.value = true
        voice?.cancel()
    }

    /** Stop work: cancel the reply under way (speech, writing and tools). What you already queued is sent next. */
    fun stopTask() {
        val current = turn ?: return
        if (current.isActive) {
            current.cancel()
            stopReply()
        }
    }

    /** Keeps the [ears] open except while an approval is pending, and (half duplex) while the reply is spoken. */
    private suspend fun listen() {
        combine(approvalPending, speaking) { approval, talking -> !approval && (ears.fullDuplex || !talking) }
            .distinctUntilChanged()
            .collectLatest { open ->
                micOpen = open
                _heard.value = ""
                if (_phase.value == VoicePhase.TRANSCRIBING) _phase.value = VoicePhase.LISTENING
                if (open) {
                    ears.hear().collect(::onInput)
                    throw AiProviderException("Voice mode stopped listening.")
                }
            }
    }

    private fun onInput(input: VoiceInput) {
        when (input) {
            is VoiceInput.Partial -> if (!isEcho(input.text)) {
                _heard.value = input.text.trim()
                if (speaking.value && isBargeIn(input.text)) stopSpeaking()
            }
            VoiceInput.Transcribing -> if (_phase.value == VoicePhase.LISTENING) _phase.value = VoicePhase.TRANSCRIBING
            is VoiceInput.Utterance -> {
                _heard.value = ""
                val words = input.text.trim()
                if (words.isEmpty() || isEcho(words)) {
                    if (_phase.value == VoicePhase.TRANSCRIBING) _phase.value = VoicePhase.LISTENING
                } else if (turn?.isActive == true && isStopSpeakingCommand(words)) {
                    // "Stop" while a reply is under way silences it; it is a command, not a message to send.
                    stopSpeaking()
                } else if (turn?.isActive == true && requestTaskStatus != null && commandWords(words) == listOf("task", "status")) {
                    requestTaskStatus.invoke()
                } else {
                    if (speaking.value) stopSpeaking()
                    val direction = words.takeIf { turn?.isActive == true && it.startsWith("redirect task ", ignoreCase = true) }
                        ?.drop("redirect task ".length)?.trim()
                    if (direction == null || !steerReply(direction)) _queued.update { it + words }
                }
            }
        }
    }

    private fun isEcho(text: String): Boolean {
        if (!ears.fullDuplex || spoken.isEmpty()) return false
        val recent = speaking.value || clock() - speechEndedAt < ECHO_TAIL_MS
        return recent && isLikelyEcho(text, spoken)
    }

    private suspend fun converse() = coroutineScope {
        _phase.value = VoicePhase.LISTENING
        while (true) {
            _queued.first { it.isNotEmpty() }
            if (approvalPending.first()) {
                _phase.value = VoicePhase.WAITING_FOR_APPROVAL
                approvalPending.first { !it }
            }
            val words = _queued.getAndUpdate { emptyList() }.joinToString(" ")
            if (words.isBlank()) continue
            var replyPhase = VoicePhase.THINKING
            _phase.value = replyPhase
            spoken = ""
            _speechStopped.value = false
            coroutineScope {
                val reply = launch {
                    val text = ask(words).onEach { spoken = it }
                    val talking = launch {
                        try {
                            speak(text) {
                                replyPhase = VoicePhase.SPEAKING
                                speaking.value = true
                                if (_phase.value != VoicePhase.WAITING_FOR_APPROVAL) _phase.value = replyPhase
                            }
                        } finally {
                            if (speaking.value) speechEndedAt = clock()
                            speaking.value = false
                        }
                    }
                    voice = talking
                    if (_speechStopped.value) talking.cancel()
                    talking.join()
                    voice = null
                    if (_speechStopped.value) {
                        // Speech was stopped, not the work: follow the reply quietly until the assistant is done.
                        replyPhase = VoicePhase.THINKING
                        if (_phase.value != VoicePhase.WAITING_FOR_APPROVAL) _phase.value = replyPhase
                        text.collect {}
                    }
                }
                turn = reply
                val approvals = launch {
                    approvalPending.collect { pending ->
                        _phase.value = if (pending) VoicePhase.WAITING_FOR_APPROVAL else replyPhase
                    }
                }
                reply.join()
                approvals.cancel()
                turn = null
                voice = null
            }
            if (approvalPending.first()) {
                // The reply ended while an approval is still pending: nothing is heard or sent until it is decided.
                _phase.value = VoicePhase.WAITING_FOR_APPROVAL
                approvalPending.first { !it }
            }
            _phase.value = VoicePhase.LISTENING
        }
    }

    companion object {
        /** How long after the reply stops playing an utterance is still checked for echo (an endpoint takes a pause). */
        const val ECHO_TAIL_MS = 2_000L

        /** Words of a (non-echo) partial transcript that count as talking over the reply. */
        const val BARGE_IN_WORDS = 2
    }

    /** Whether [partial], heard while the reply plays, means you are talking over it: a stop phrase or a few words. */
    private fun isBargeIn(partial: String): Boolean =
        isStopSpeakingCommand(partial) || commandWords(partial).size >= BARGE_IN_WORDS
}

/**
 * Whether [text] only asks the assistant to stop talking ("stop", "stop talking", "be quiet", "okay, stop please").
 * Such phrases silence speech; none of them cancel work.
 */
fun isStopSpeakingCommand(text: String): Boolean {
    val words = commandWords(text).filterNot { it in FILLER_WORDS }
    return words.isNotEmpty() && words.joinToString(" ") in STOP_SPEAKING_PHRASES
}

private fun commandWords(text: String): List<String> =
    text.lowercase().replace('’', '\'').split(Regex("[^\\p{L}\\p{N}']+")).filter { it.isNotEmpty() }

private val FILLER_WORDS = setOf("ok", "okay", "please", "hey", "um", "uh", "now", "just", "alright", "assistant")

private val STOP_SPEAKING_PHRASES = setOf(
    "stop", "stop it", "stop talking", "stop speaking", "stop reading", "be quiet", "quiet", "hush", "shush",
    "shh", "silence", "shut up", "that's enough", "enough", "pause", "mute", "wait",
)
