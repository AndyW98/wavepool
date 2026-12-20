package app.stillwater.ai.diff

/** What happened to one changed path, as Git reports it for the index or the working tree. */
enum class ChangeStatus(val label: String) {
    ADDED("Added"),
    MODIFIED("Modified"),
    DELETED("Deleted"),
    RENAMED("Renamed"),
    COPIED("Copied"),
    TYPE_CHANGED("Type changed"),
    CONFLICT("Conflict"),
}

/**
 * #104: one changed path on one side of the index: either staged (index vs HEAD) or unstaged (working tree vs
 * index). A path changed both ways appears once per side with that side's status. [oldPath] is set for renames
 * and copies; [path] is always the current (destination) path. Untracked files are shown on the unstaged side as
 * [ChangeStatus.ADDED] with [untracked] set, because `git diff` doesn't include them.
 */
data class ChangedFile(
    /** Path relative to the repository root, with `/` separators. */
    val path: String,
    val oldPath: String? = null,
    val status: ChangeStatus,
    val staged: Boolean = false,
    val unstaged: Boolean = false,
    val untracked: Boolean = false,
    val additions: Int? = null,
    val deletions: Int? = null,
) {
    /** Identifies this entry for selection; the two sides of the same path have different keys. */
    val key: String
        get() = (if (staged && !unstaged) "staged" else if (untracked) "untracked" else "unstaged") + ":" + path

    /** Renames and copies show both paths; everything else just its path. */
    val displayPath: String
        get() = if (oldPath != null && oldPath != path) "$oldPath → $path" else path
}

/**
 * `git status` for one repository folder: the checked-out branch (or detached HEAD), upstream/ahead/behind
 * when porcelain v2 reported them, and the changed entries split into the staged and unstaged sides.
 */
data class GitStatus(
    val branch: String? = null,
    val detached: Boolean = false,
    val oid: String? = null,
    val upstream: String? = null,
    val ahead: Int? = null,
    val behind: Int? = null,
    val files: List<ChangedFile> = emptyList(),
) {
    val staged: List<ChangedFile> get() = files.filter { it.staged }
    val unstaged: List<ChangedFile> get() = files.filter { it.unstaged }
    val hasChanges: Boolean get() = files.isNotEmpty()

    /** Distinct paths with a change (a path changed on both sides counts once). */
    val changedPaths: Int get() = files.mapTo(HashSet()) { it.path }.size

    fun filesFor(stagedSide: Boolean): List<ChangedFile> = if (stagedSide) staged else unstaged
}
