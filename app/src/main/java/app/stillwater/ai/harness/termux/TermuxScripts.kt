package app.stillwater.ai.harness.termux

import app.stillwater.ai.harness.termux.TermuxLinux.CONTAINER
import app.stillwater.ai.harness.termux.TermuxLinux.IMAGE
import app.stillwater.ai.harness.termux.TermuxLinux.LOG_FILE
import app.stillwater.ai.harness.termux.TermuxLinux.PASSWORD_FILE
import app.stillwater.ai.harness.termux.TermuxLinux.PORT
import app.stillwater.ai.harness.termux.TermuxLinux.WORKSPACE

/**
 * The only commands Wave Pool ever runs in Termux (#77): fixed scripts that set up and start OpenCode in a Linux
 * container of its own. [TermuxBridge] takes one of these, never a command line, so nothing else (and never the chat
 * assistant) can run commands there. Anything that varies (the server password, `opencode.json`) goes in on stdin.
 *
 * Nothing is pinned to a version: proot-distro installs the current Debian, and npm the latest OpenCode. Whether that
 * OpenCode works with Wave Pool is detected when the host is added or checked (`OpenCodeApi.missingOperations`).
 */
enum class TermuxScript(val label: String, val body: String) {
    /** Termux's own proot-distro (installed or upgraded), then the container, unless it exists. */
    INSTALL_LINUX(
        "Installing Linux in Termux",
        """
        set -e
        pkg install -y proot-distro
        proot-distro list -q | grep -qx $CONTAINER || proot-distro install --name $CONTAINER $IMAGE
        """.trimIndent(),
    ),

    /** Node.js, npm and git from Debian, then OpenCode from npm. Also how OpenCode is updated. */
    INSTALL_OPENCODE(
        "Installing OpenCode",
        """
        set -e
        proot-distro login $CONTAINER -- bash -c 'set -e
        export DEBIAN_FRONTEND=noninteractive
        apt-get update
        apt-get install -y nodejs npm git ca-certificates
        npm install -g opencode-ai@latest
        opencode --version'
        """.trimIndent(),
    ),

    /** The workspace folder as a git repository, with the recommended `opencode.json` read from stdin. */
    MAKE_WORKSPACE(
        "Making the workspace",
        """
        set -e
        proot-distro login $CONTAINER -- bash -c 'set -e
        mkdir -p $WORKSPACE
        cd $WORKSPACE
        [ -d .git ] || git init -q
        cat > opencode.json'
        """.trimIndent(),
    ),

    /** Opens a terminal for `opencode auth login`, which asks questions, so it can't run in the background. */
    SIGN_IN(
        "Signing in",
        "proot-distro login $CONTAINER -- opencode auth login",
    ),

    /**
     * Stops whatever runs in the container, saves the password from stdin where only the server reads it (not on a
     * command line), and starts `opencode serve` in the background on 127.0.0.1 ([PORT]).
     */
    START_SERVER(
        "Starting OpenCode",
        """
        set -e
        IFS= read -r PW
        proot-distro kill $CONTAINER >/dev/null 2>&1 || true
        printf '%s' "${'$'}PW" | proot-distro login $CONTAINER -- bash -c 'umask 077; cat > $PASSWORD_FILE'
        proot-distro login $CONTAINER --detach -- bash -c 'export OPENCODE_SERVER_PASSWORD="${'$'}(cat $PASSWORD_FILE)"
        cd $WORKSPACE && exec opencode serve --port $PORT > $LOG_FILE 2>&1'
        """.trimIndent(),
    ),
    ;
}

/** Where Wave Pool's Termux setup puts things ([TermuxScript]). */
object TermuxLinux {
    /** proot-distro's name for Wave Pool's container, so it never touches a Linux the owner installed. */
    const val CONTAINER = "wavepool"
    const val IMAGE = "debian"
    const val WORKSPACE = "/root/wavepool"
    const val PORT = 4096
    const val URL = "http://127.0.0.1:$PORT"
    const val PASSWORD_FILE = "/root/.wavepool-opencode-password"
    const val LOG_FILE = "/root/wavepool-opencode.log"

    /** What the owner types in Termux once, so Termux accepts commands from other apps (it's off by default). */
    const val ALLOW_EXTERNAL_APPS =
        "mkdir -p ~/.termux && echo 'allow-external-apps = true' >> ~/.termux/termux.properties && termux-reload-settings"
}
