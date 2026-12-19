package app.stillwater.ai

import app.stillwater.ai.data.AiDao
import app.stillwater.ai.keys.AiKeyStore

/** Stops AI requests before deleting local conversations, approvals, connections and key material. */
class AiDataWiper private constructor(
    private val dao: AiDao,
    private val keyStore: AiKeyStore,
    private val afterCancellation: suspend (suspend () -> Unit) -> Unit,
) {
    constructor(dao: AiDao, keys: AiKeyStore, cancelActive: () -> Unit) : this(dao, keys, { wipe ->
        cancelActive()
        wipe()
    })

    constructor(
        dao: AiDao,
        keys: AiKeyStore,
        client: AiClient,
        beforeWipe: suspend () -> Unit = {},
        clearExports: () -> Unit = {},
    ) : this(dao, keys, { wipe ->
        client.withoutRequests {
            beforeWipe()
            wipe()
            clearExports()
        }
    })

    suspend fun wipe() = afterCancellation {
        dao.wipeAll()
        useAiKey { keyStore.destroy() }
    }
}
