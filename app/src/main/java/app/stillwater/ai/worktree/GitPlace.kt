package app.stillwater.ai.worktree

import java.io.File

/**
 * #164: where a sandbox's files and its Git are: This phone ([hostId] null) or an execution host (Termux or a paired
 * computer). [folder] is the sandbox's folder there; for a host it's only a path, never opened on the phone.
 */
class GitPlace(val hostId: String?, val name: String, val folder: File, val git: GitRunner) {
    companion object {
        const val PHONE = "This phone"

        fun phone(folder: File, git: GitRunner) = GitPlace(null, PHONE, folder, git)
    }
}

/** A place, or why there is none. Nothing falls back from a host to the phone. */
sealed interface GitPlaceLookup {
    data class Ready(val place: GitPlace) : GitPlaceLookup

    /** The sandbox's folder or its host isn't set up any more. */
    data class Gone(val reason: String) : GitPlaceLookup
}
