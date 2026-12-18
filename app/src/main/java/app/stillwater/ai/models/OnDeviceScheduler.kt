package app.stillwater.ai.models

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.atomic.AtomicInteger

/**
 * How urgent on-device model work is, most urgent first (#95). Speech you hear or say must stay low-latency, so it
 * comes before the on-device chat model, and both come before background jobs (transcription, part isolation).
 */
enum class JobPriority {
    /** Speech recognition and read aloud: the owner is talking or listening right now. */
    VOICE,

    /** The on-device chat model writing a reply. */
    CHAT,

    /** WorkManager jobs that can wait: recording transcription, part isolation. */
    BACKGROUND,
}

/**
 * Who is using an on-device model right now, by [JobPriority] (#95). Interactive work never waits here: it takes a
 * lease with [hold] for as long as it runs, and lower-priority work asks [mustYield] whether to step aside.
 *
 * - Background jobs step aside (cancel and retry later, resuming from their work folder) while any voice or chat
 *   lease is held, exactly as they already do while the microphone records.
 * - Voice work runs on [voiceDispatcher], whose threads have a higher scheduling priority than the chat model's,
 *   so speech keeps up when recognition, read aloud and the chat model run at the same time (native engines start
 *   their worker threads from the calling thread, which passes the priority on).
 */
class OnDeviceScheduler(
    /** Where [JobPriority.VOICE] work runs; tests and the JVM use a plain dispatcher. */
    val voiceDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private val held = MutableStateFlow<Map<JobPriority, Int>>(emptyMap())

    /** How many leases each priority holds now (only priorities with at least one). */
    val active: StateFlow<Map<JobPriority, Int>> = held.asStateFlow()

    /** Runs [block] holding a [priority] lease, released however it ends. Never waits. */
    suspend fun <T> hold(priority: JobPriority, block: suspend () -> T): T {
        acquire(priority)
        try {
            return block()
        } finally {
            release(priority)
        }
    }

    /** True while any lease more urgent than [priority] is held. */
    fun mustYield(priority: JobPriority): Flow<Boolean> =
        held.map { leases -> leases.keys.any { it < priority } }.distinctUntilChanged()

    /** [mustYield] or [recording]: what background jobs watch to step aside. */
    fun mustYield(priority: JobPriority, recording: Flow<Boolean>): Flow<Boolean> =
        combine(mustYield(priority), recording) { busy, rec -> busy || rec }.distinctUntilChanged()

    private fun acquire(priority: JobPriority) = held.update { it + (priority to (it[priority] ?: 0) + 1) }

    private fun release(priority: JobPriority) = held.update { leases ->
        val left = (leases[priority] ?: 0) - 1
        if (left > 0) leases + (priority to left) else leases - priority
    }

    companion object {
        /**
         * Android's `THREAD_PRIORITY_DISPLAY` (-4): ahead of ordinary worker threads (0) such as the chat model's,
         * behind the UI's render thread and audio playback, so heavy speech work can't starve drawing.
         */
        const val VOICE_THREAD_PRIORITY = -4

        /** Threads for voice work that set [setPriority] (Android's `Process.setThreadPriority`) when they start. */
        fun voiceThreads(setPriority: (Int) -> Unit, threads: Int = 3): CoroutineDispatcher {
            val count = AtomicInteger()
            val factory = ThreadFactory { task ->
                Thread({
                    runCatching { setPriority(VOICE_THREAD_PRIORITY) }
                    task.run()
                }, "voice-${count.incrementAndGet()}").apply { isDaemon = true }
            }
            return Executors.newFixedThreadPool(threads, factory).asCoroutineDispatcher()
        }
    }
}
