package app.stillwater.core.model

/**
 * How a video entered this device's library. This is the ONLY origin distinction
 * downstream code may branch on; everything after acquisition is origin-agnostic.
 */
enum class Origin { REMOTE_LINK, LOCAL_FILE }

/** Whether the library owns the bytes (copied/downloaded) or only references a user file. */
enum class StorageMode { MANAGED, REFERENCE }

/**
 * Which kind of library a row belongs to. Local rows (this device's own library) and
 * rows describing content that lives elsewhere are kept in separate tables and are
 * never merged into one list.
 *
 * A future server source would add a SERVER value here; it is intentionally not built yet.
 */
enum class Provenance { LOCAL, PEER }

enum class IngestStatus {
    PENDING, ACQUIRING, PROBING, READY, FAILED,
    /** Stopped by the user from the Downloads screen; resumes on request. */
    PAUSED,
}

/** Where the media bytes for a local video live. */
sealed interface MediaLocation {
    /** Path relative to the library storage root, e.g. `library/f3/<id>.mp4`. */
    data class Managed(val relativePath: String) : MediaLocation

    /** A content:// (or file://) URI the user already had; the library does not own it. */
    data class Reference(val uri: String) : MediaLocation
}

/** What a library file is, which decides how it is opened. */
enum class FileKind { VIDEO, PDF, MARKDOWN, OTHER }

/**
 * What a file is for (#65), separate from its format ([FileKind]): a PDF can be sheet music, a book or anything
 * else. Null means not asked yet, which keeps every feature available.
 */
enum class ContentRole(val label: String) {
    SHEET_MUSIC("Sheet music"), BOOK("Book"), OTHER("Other");

    companion object {
        /** Sheet-music features (conversion, recordings) unless the file was marked as something else. */
        fun isMusic(role: ContentRole?) = role == null || role == SHEET_MUSIC
        /** Read aloud unless the file was marked as something other than a book. */
        fun isReadable(role: ContentRole?) = role == null || role == BOOK
    }
}
