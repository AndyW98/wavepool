package app.stillwater.ai.harness

import app.stillwater.ai.workspace.SandboxPath

/**
 * Wave Pool's side of the file boundary: every path is normalised with the sandbox path rules ([SandboxPath]) and
 * refused (an `IllegalArgumentException`) when it is absolute, has `..`, a hidden segment or is too long, before the
 * adapter's [delegate] sees it. Listing results that come back outside the working directory are dropped.
 */
class ScopedHarnessFiles(private val delegate: HarnessFiles) : HarnessFiles {
    override suspend fun list(path: String): List<HarnessFileEntry> =
        delegate.list(SandboxPath.normalize(path, allowRoot = true)).filter { SandboxPath.isValid(it.path) }

    override suspend fun read(path: String): ByteArray = delegate.read(SandboxPath.normalize(path))

    override suspend fun write(path: String, bytes: ByteArray) = delegate.write(SandboxPath.normalize(path), bytes)

    override suspend fun delete(path: String) = delegate.delete(SandboxPath.normalize(path))
}

/** The session's files with Wave Pool's path checks in front; use this, not [HarnessSession.files] directly. */
val HarnessSession.scopedFiles: HarnessFiles get() = ScopedHarnessFiles(files)
