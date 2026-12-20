package app.stillwater.ai.harness.termux

/** What a [TermuxScript] ended with. [error] is Termux's own failure (not allowed, killed), apart from the script's. */
data class TermuxResult(val exitCode: Int?, val stdout: String, val stderr: String, val error: String? = null) {
    val ok get() = error == null && exitCode == 0

    /** A short reason to show the owner when this didn't work. */
    fun failure(): String = error
        ?: stderr.trim().lines().takeLast(3).joinToString("\n").ifEmpty { "It stopped with exit code $exitCode." }
}

/**
 * Termux on this phone, through its RUN_COMMAND service (#77). Only [TermuxScript]s run, so this can't be used to run
 * anything else. Termux allows it only after the owner grants Wave Pool its "Run commands in Termux" permission and
 * sets `allow-external-apps` in Termux ([TermuxLinux.ALLOW_EXTERNAL_APPS]).
 */
interface TermuxBridge {
    /** Whether the Termux app is installed. */
    fun installed(): Boolean

    /** Whether Wave Pool holds Termux's RUN_COMMAND permission. */
    fun permitted(): Boolean

    /** Runs [script] in the background in Termux's bash, with [stdin], and waits for it to end. */
    suspend fun run(script: TermuxScript, stdin: String? = null): TermuxResult

    /** Opens a Termux terminal that runs [script], for steps that ask the owner questions ([TermuxScript.SIGN_IN]). */
    fun openTerminal(script: TermuxScript)

    companion object {
        const val PACKAGE = "com.termux"
        const val PERMISSION = "com.termux.permission.RUN_COMMAND"
    }
}
