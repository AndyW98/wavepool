package app.stillwater.ai.hosts

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * #80: where a thread's agent runs. Today there is only [THIS_DEVICE], the phone the app runs on. On-device process
 * hosts (#77) and the owner's own remote machines (#78) add kinds here; until a kind is supported, a thread set to it
 * doesn't run (see [ThreadEnvironment.refusal]).
 */
enum class HostKind {
    THIS_DEVICE;

    companion object {
        /** A stored kind; null for one this version doesn't know. */
        fun fromId(id: String): HostKind? = entries.firstOrNull { it.name == id }
    }
}

/**
 * #80: an execution host, a row in `ai_hosts`. The built-in host [ExecutionHosts.THIS_DEVICE_ID] always exists
 * ([ExecutionHosts.ensureBuiltIn] creates it on first use). Hosts are separate from sandboxes: a sandbox is what the
 * agent may touch (folder, network, library, code), a host is where it runs. A sandbox names a default host; a chat
 * thread may override it.
 */
@Entity(tableName = "ai_hosts")
data class ExecutionHostEntity(
    @PrimaryKey val id: String,
    val name: String,
    /** A [HostKind] name, kept as text so a row from a newer version reads as an unknown kind instead of failing. */
    val kind: String,
    val createdAt: Long,
    val updatedAt: Long,
) {
    val hostKind: HostKind? get() = HostKind.fromId(kind)
}

/**
 * #80: the agent harness a thread runs in. Today only [WAVE_POOL], the app's own assistant (AiAgent and its tools).
 * Harness adapters (#74: OpenCode, Claude Code) add entries. Stored by [id] in `ai_sandboxes.defaultHarness` and
 * `ai_chats.harness`.
 */
enum class AgentHarness(val id: String, val label: String) {
    WAVE_POOL("wave_pool", "Wave Pool assistant");

    companion object {
        /** What a sandbox uses when it names no harness. */
        val DEFAULT = WAVE_POOL

        /** A stored harness id; null for one this version doesn't know. */
        fun fromId(id: String): AgentHarness? = entries.firstOrNull { it.id == id }
    }
}
