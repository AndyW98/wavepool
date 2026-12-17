package app.stillwater.ai.actions

import app.stillwater.data.local.FolderNameException
import app.stillwater.data.local.LocalFile
import app.stillwater.data.local.LocalLibrary
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The assistant's library write tools (#18), offered only in a sandbox whose library access is Read and write
 * (`SandboxPolicy` classifies them as LIBRARY_WRITE). Each changes the library, so each defaults to "Ask every time".
 *
 * They work only on this device's own files (`local_files`), by the ids `search_library` returns: a peer's files
 * are never in that table, so they can't be named. A file in the Trash can't be changed either.
 */
class LibraryWriteActions(private val library: LocalLibrary) {
    val actions: List<AiAction> = listOf(CreateNote(), Rename(), Move(), Tag(), Trash())

    private val json = Json

    private suspend fun file(id: String): LocalFile? = id.trim().takeIf(String::isNotEmpty)?.let { library.get(it) }

    private suspend fun folder(name: String?): LibraryFolderChoice = library.folderChoice(name)

    private inner class CreateNote : AiAction {
        override val id = "create_library_note"
        override val description =
            "Create a new Markdown note in this device's library with the given title and text. " +
                "Optional: a folder name (created if it doesn't exist; omit for Unsorted)."
        override val readOnly = false
        override val parametersJsonSchema = """
            {"type":"object","properties":{
            "title":{"type":"string"},
            "text":{"type":"string","description":"The note's Markdown text"},
            "folder":{"type":"string","description":"Folder name; omit for Unsorted"}
            },"required":["title","text"],"additionalProperties":false}
        """.trimIndent()


        override suspend fun run(argumentsJson: String): String {
            val args = json.decodeFromString<NoteArguments>(argumentsJson)
            val title = args.title.trim()
            if (title.isEmpty()) return "The note needs a title. Nothing was created."
            if (title.length > MAX_TITLE) return "Titles can be at most $MAX_TITLE characters. Nothing was created."
            if (args.text.length > MAX_NOTE_CHARS) return "Notes can be at most $MAX_NOTE_CHARS characters. Nothing was created."
            val folder = try { folder(args.folder) } catch (e: FolderNameException) { return "${e.message}. Nothing was created." }
            val id = library.addNote(title, args.text, folder.id)
            return "Created the note \"$title\" (ID $id) in ${folder.describe()}."
        }
    }

    private inner class Rename : AiAction {
        override val id = "rename_library_file"
        override val description = "Rename a file in this device's library. Use the file ID from search_library."
        override val readOnly = false
        override val parametersJsonSchema = """
            {"type":"object","properties":{"file_id":{"type":"string"},"title":{"type":"string"}},
            "required":["file_id","title"],"additionalProperties":false}
        """.trimIndent()


        override suspend fun run(argumentsJson: String): String {
            val args = json.decodeFromString<RenameArguments>(argumentsJson)
            val file = file(args.file_id) ?: return NO_FILE
            val title = args.title.trim()
            if (title.isEmpty()) return "The new title is empty. Nothing was renamed."
            if (title.length > MAX_TITLE) return "Titles can be at most $MAX_TITLE characters. Nothing was renamed."
            library.renameVideo(file.id, title)
            return "Renamed \"${file.title}\" to \"$title\"."
        }
    }

    private inner class Move : AiAction {
        override val id = "move_library_file"
        override val description =
            "Move a file in this device's library to a folder (created if it doesn't exist), or to Unsorted when the folder " +
                "is empty or \"Unsorted\". Use the file ID from search_library."
        override val readOnly = false
        override val parametersJsonSchema = """
            {"type":"object","properties":{"file_id":{"type":"string"},
            "folder":{"type":"string","description":"Folder name; empty or \"Unsorted\" for no folder"}},
            "required":["file_id","folder"],"additionalProperties":false}
        """.trimIndent()


        override suspend fun run(argumentsJson: String): String {
            val args = json.decodeFromString<MoveArguments>(argumentsJson)
            val file = file(args.file_id) ?: return NO_FILE
            val folder = try { folder(args.folder) } catch (e: FolderNameException) { return "${e.message}. Nothing was moved." }
            if (file.folderId == folder.id) return "\"${file.title}\" is already in ${folder.describe()}."
            library.moveVideo(file.id, folder.id)
            return "Moved \"${file.title}\" to ${folder.describe()}."
        }
    }

    private inner class Tag : AiAction {
        override val id = "tag_library_file"
        override val description =
            "Add tags to or remove tags from a file in this device's library. New tags are created. " +
                "Use the file ID from search_library."
        override val readOnly = false
        override val parametersJsonSchema = """
            {"type":"object","properties":{"file_id":{"type":"string"},
            "add":{"type":"array","items":{"type":"string"},"maxItems":$MAX_TAGS},
            "remove":{"type":"array","items":{"type":"string"},"maxItems":$MAX_TAGS}},
            "required":["file_id"],"additionalProperties":false}
        """.trimIndent()


        override suspend fun run(argumentsJson: String): String {
            val args = json.decodeFromString<TagArguments>(argumentsJson)
            val file = file(args.file_id) ?: return NO_FILE
            val add = args.add.map(String::trim).filter(String::isNotEmpty)
            val remove = args.remove.map(String::trim).filter(String::isNotEmpty)
            if (add.isEmpty() && remove.isEmpty()) return "Name at least one tag to add or remove."
            if (add.size > MAX_TAGS || remove.size > MAX_TAGS) return "Send at most $MAX_TAGS tags at a time."
            if (add.any { it.length > MAX_TAG }) return "Tags can be at most $MAX_TAG characters. Nothing was changed."
            remove.forEach { library.removeTag(file.id, it) }
            add.forEach { library.addTag(listOf(file.id), it) }
            val now = library.tagsFor(file.id).first()
            return "\"${file.title}\" now has ${if (now.isEmpty()) "no tags" else "the tags " + now.joinToString(", ")}."
        }
    }

    private inner class Trash : AiAction {
        override val id = "trash_library_file"
        override val description =
            "Move a file in this device's library to the Trash. The owner can restore it from the Trash for " +
                "${LocalLibrary.TRASH_DAYS} days. Use the file ID from search_library."
        override val readOnly = false
        override val parametersJsonSchema = """
            {"type":"object","properties":{"file_id":{"type":"string"}},"required":["file_id"],"additionalProperties":false}
        """.trimIndent()


        override suspend fun run(argumentsJson: String): String {
            val args = json.decodeFromString<TrashArguments>(argumentsJson)
            val file = file(args.file_id) ?: return NO_FILE
            if (!library.moveToTrash(file.id)) return NO_FILE
            return "Moved \"${file.title}\" to the Trash. The owner can restore it for ${LocalLibrary.TRASH_DAYS} days."
        }
    }

    companion object {
        /** Every tool id here; all are LIBRARY_WRITE in `SandboxPolicy`. */
        val IDS = listOf("create_library_note", "rename_library_file", "move_library_file", "tag_library_file", "trash_library_file")
        private const val NO_FILE = "No file with that ID in this device's library. Use search_library to find one."
        private const val MAX_TITLE = 200
        private const val MAX_TAG = 40
        private const val MAX_TAGS = 20
        private const val MAX_NOTE_CHARS = 200_000
    }
}

@Serializable private data class NoteArguments(val title: String, val text: String, val folder: String? = null)
@Serializable private data class RenameArguments(val file_id: String, val title: String)
@Serializable private data class MoveArguments(val file_id: String, val folder: String)
@Serializable private data class TagArguments(val file_id: String, val add: List<String> = emptyList(), val remove: List<String> = emptyList())
@Serializable private data class TrashArguments(val file_id: String)

/** A library folder an assistant tool named: [id] null for Unsorted; [created] when the tool's call made it. */
internal data class LibraryFolderChoice(val id: Long?, val name: String, val created: Boolean) {
    /** "Unsorted", "the folder \"Work\"" or "the new folder \"Work\"", for the tool's answer. */
    fun describe() = when {
        id == null -> UNSORTED
        created -> "the new folder \"$name\""
        else -> "the folder \"$name\""
    }

    companion object {
        const val UNSORTED = "Unsorted"
    }
}

/**
 * The folder for [name]: null (Unsorted) for a blank name or "Unsorted", otherwise an existing folder of that name
 * (any case) or a new one. Throws `FolderNameException` for a name folders can't have.
 */
internal suspend fun LocalLibrary.folderChoice(name: String?): LibraryFolderChoice {
    val clean = name?.trim()?.replace(Regex("\\s+"), " ").orEmpty()
    if (clean.isEmpty() || clean.equals(LibraryFolderChoice.UNSORTED, ignoreCase = true)) {
        return LibraryFolderChoice(null, LibraryFolderChoice.UNSORTED, created = false)
    }
    val existing = folderOverview().first().folders.firstOrNull { it.name.equals(clean, ignoreCase = true) }
    if (existing != null) return LibraryFolderChoice(existing.id, existing.name, created = false)
    return LibraryFolderChoice(folderNamed(clean), clean, created = true)
}
