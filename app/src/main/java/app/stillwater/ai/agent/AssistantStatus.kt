package app.stillwater.ai.agent

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * The assistant's live work across chats (#93), for the parts of the app outside a chat: the shell's strip shows what
 * is running, or waiting for an approval, while the owner is in Files, the browser or a file. Each [ChatSession]
 * publishes its [LiveTask]; only active tasks are kept.
 */
class AssistantStatus {
    private val _tasks = MutableStateFlow<Map<String, LiveTask>>(emptyMap())
    val tasks = _tasks.asStateFlow()

    private val _openRequest = MutableStateFlow<String?>(null)

    /** A chat the owner asked to open from outside the chat (the strip's **Open chat**), until the chat opens it. */
    val openRequest = _openRequest.asStateFlow()

    fun publish(task: LiveTask) {
        _tasks.update { if (task.active) it + (task.chatId to task) else it - task.chatId }
    }

    fun clear(chatId: String) { _tasks.update { it - chatId } }

    fun requestOpen(chatId: String) { _openRequest.value = chatId }

    fun opened(chatId: String) { _openRequest.update { if (it == chatId) null else it } }
}

/** The task to show when only one fits: one waiting for the owner's approval first, otherwise the latest started. */
fun Map<String, LiveTask>.mostUrgent(): LiveTask? =
    values.filter { it.active }.maxWithOrNull(
        compareBy<LiveTask> { it.phase == TaskPhase.WAITING_FOR_APPROVAL }.thenBy { it.startedAt },
    )
