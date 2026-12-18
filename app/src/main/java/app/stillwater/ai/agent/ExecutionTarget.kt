package app.stillwater.ai.agent

import app.stillwater.ai.data.AiChatEntity

/** Where tool calls execute and which agent runtime handles them. The model endpoint is configured separately. */
data class ExecutionTarget(val hostId: String, val harnessId: String) {
    fun withThreadOverrides(chat: AiChatEntity): ExecutionTarget =
        ExecutionTarget(chat.executionHostId ?: hostId, chat.harnessId ?: harnessId)

    companion object {
        val BUILT_IN = ExecutionTarget(hostId = "android", harnessId = "wavepool")
    }
}
