package app.stillwater.ai.agent

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Keeps the app running while the assistant works (#146). Without a foreground service, Android freezes or stops a
 * backgrounded app's process, so a reply streaming from a model (or a tool running) stalled and failed as soon as the
 * owner switched apps or locked the screen. This watches [AssistantStatus] and holds [Service] for as long as any
 * chat is replying or waiting for an approval, and lets it go the moment none is.
 */
class AssistantKeepAlive(private val status: AssistantStatus, private val service: Service) {
    /** What the service shows and holds. */
    data class Work(
        /** Chats thinking, writing or running an action: these need the CPU and network. */
        val working: Int,
        /** Chats waiting for the owner's approval: nothing runs, but the reply must survive until they answer. */
        val waiting: Int,
    ) {
        val any get() = working + waiting > 0
    }

    /** The Android side: a foreground service with a notification (`AssistantWorkService`). */
    interface Service {
        /** Starts the service, or updates what it shows; false when Android didn't allow it to start. */
        fun hold(work: Work): Boolean

        fun release()
    }

    fun start(scope: CoroutineScope): Job = scope.launch {
        status.tasks.map(::workOf).distinctUntilChanged().collect { work ->
            if (work.any) service.hold(work) else service.release()
        }
    }

    companion object {
        fun workOf(tasks: Map<String, LiveTask>): Work {
            val active = tasks.values.filter { it.active }
            val waiting = active.count { it.phase == TaskPhase.WAITING_FOR_APPROVAL || it.paused }
            return Work(working = active.size - waiting, waiting = waiting)
        }
    }
}
