package app.stillwater.backup

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileNotFoundException
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Entry names in a backup are relative, `/`-separated and never climb out of the backup. */
object BackupPaths {
    fun isSafe(name: String): Boolean =
        name.isNotEmpty() && !name.startsWith("/") && !name.contains('\\') && !name.contains('\u0000') &&
            !Regex("^[A-Za-z]:").containsMatchIn(name) && name.split('/').none { it == ".." }

    fun requireSafe(name: String): String {
        require(isSafe(name)) { "Unsafe path in backup: $name" }
        return name
    }
}

/**
 * Writes a backup as one `.zip`, streamed straight to [out] (a SAF document): nothing is built in
 * memory or in a temporary copy. The manifest and ink/text layers are DEFLATED. Media is STORED
 * because video and PDF are already compressed, so deflating costs CPU for nothing; STORED needs
 * the size and CRC before the data, so [writeMedia] reads each file twice (CRC pass, then copy)
 * rather than buffering it. Entries are written one at a time, in the order the exporter asks.
 * `java.util.zip` switches to Zip64 by itself when an entry or the archive exceeds 4 GB.
 */
class ZipBackupTarget(override val displayName: String, private val out: OutputStream) : BackupTarget {
    private val zip = ZipOutputStream(out.buffered(256 * 1024)).apply { setLevel(java.util.zip.Deflater.DEFAULT_COMPRESSION) }
    private var finished = false

    override fun exists(path: String) = false
    override fun openInput(path: String): InputStream = throw UnsupportedOperationException("write-only")
    override fun uriFor(path: String): String = throw UnsupportedOperationException("write-only")

    override fun openOutput(path: String, mimeType: String): OutputStream {
        zip.putNextEntry(ZipEntry(BackupPaths.requireSafe(path)).apply { method = ZipEntry.DEFLATED })
        // The exporter writes one entry at a time; closing the stream ends just that entry.
        return object : FilterOutputStream(zip) {
            override fun write(b: ByteArray, off: Int, len: Int) = zip.write(b, off, len)
            override fun close() = zip.closeEntry()
        }
    }

    override fun writeMedia(path: String, src: File, mimeType: String) {
        val crc = CRC32()
        val buf = ByteArray(256 * 1024)
        var size = 0L
        src.inputStream().use { input ->
            while (true) { val n = input.read(buf); if (n < 0) break; crc.update(buf, 0, n); size += n }
        }
        zip.putNextEntry(ZipEntry(BackupPaths.requireSafe(path)).apply {
            method = ZipEntry.STORED; this.size = size; compressedSize = size; this.crc = crc.value
        })
        src.inputStream().use { it.copyTo(zip, buf.size) }
        zip.closeEntry()
    }

    /** Writes the central directory and closes the file. */
    override fun close() {
        if (finished) return
        finished = true
        zip.close()
    }

    /** Gives up without writing the central directory (the caller deletes the partial file). */
    fun abort() {
        finished = true
        runCatching { out.close() }
    }

    companion object {
        fun backupFileName(date: String) = "wave-pool-backup-$date.zip"
    }
}

/**
 * Reads a backup `.zip`. Entries are streamed from the archive; a media entry is copied to a
 * staging folder only when the restore asks for its [uriFor] (the ingest queue copies from a
 * URI later). Rejects the whole archive if any entry name tries to leave the backup.
 */
class ZipBackupSource private constructor(
    override val displayName: String,
    private val zip: ZipFile,
    private val staging: File,
    private val pfd: ParcelFileDescriptor? = null,
    private val tempCopy: File? = null,
) : BackupTarget {
    private var staged = 0

    init {
        try {
            val names = zip.entries()
            while (names.hasMoreElements()) BackupPaths.requireSafe(names.nextElement().name)
        } catch (e: Throwable) { close(); throw e }
    }

    override fun exists(path: String) = BackupPaths.isSafe(path) && zip.getEntry(path)?.isDirectory == false
    override fun openOutput(path: String, mimeType: String): OutputStream = throw UnsupportedOperationException("read-only")

    override fun openInput(path: String): InputStream {
        val entry = zip.getEntry(BackupPaths.requireSafe(path)) ?: throw FileNotFoundException(path)
        return zip.getInputStream(entry)
    }

    override fun uriFor(path: String): String {
        staging.mkdirs()
        // A unique name, never the entry's own: an earlier restore's files may still be queued here.
        val dest = File.createTempFile("r${staged++}-", "-" + BackupNames.sanitize(path.substringAfterLast('/'), 60), staging)
        openInput(path).use { input -> dest.outputStream().use { input.copyTo(it, 256 * 1024) } }
        return Uri.fromFile(dest).toString()
    }

    override fun close() {
        runCatching { zip.close() }
        runCatching { pfd?.close() }
        tempCopy?.delete()
    }

    companion object {
        /** Folder under [Context.getNoBackupFilesDir] where restored media waits for the ingest queue. */
        fun stagingDir(context: Context) = File(context.noBackupFilesDir, "backup-restore")

        /**
         * Deletes media an earlier restore staged more than [maxAgeMs] ago. Ingest removes each staged
         * file once it's in the library, so this only clears leftovers from failed items; recent files
         * may still be waiting in the queue (e.g. two restores back to back) and are kept.
         */
        fun purgeStaging(context: Context, now: Long = System.currentTimeMillis(), maxAgeMs: Long = 7L * 24 * 60 * 60 * 1000) =
            purgeStaging(stagingDir(context), now, maxAgeMs)

        internal fun purgeStaging(dir: File, now: Long, maxAgeMs: Long) {
            dir.listFiles()?.filter { now - it.lastModified() > maxAgeMs }?.forEach { it.deleteRecursively() }
        }

        fun open(file: File, staging: File, name: String = file.name): ZipBackupSource =
            ZipBackupSource(name, ZipFile(file), staging)

        /**
         * Opens a picked document. A seekable provider is read in place through its file descriptor;
         * otherwise (some cloud providers) the archive is copied to the cache first.
         */
        fun open(context: Context, uri: Uri): ZipBackupSource {
            val resolver = context.contentResolver
            val name = androidx.documentfile.provider.DocumentFile.fromSingleUri(context, uri)?.name ?: "backup.zip"
            val staging = stagingDir(context)
            val pfd = resolver.openFileDescriptor(uri, "r") ?: throw FileNotFoundException("Can't open that file")
            try {
                return ZipBackupSource(name, ZipFile(File("/proc/self/fd/${pfd.fd}")), staging, pfd)
            } catch (e: java.util.zip.ZipException) {
                pfd.close()
                throw e
            } catch (e: java.io.IOException) {
                pfd.close()
            }
            val copy = File.createTempFile("backup-", ".zip", context.cacheDir)
            try {
                (resolver.openInputStream(uri) ?: throw FileNotFoundException("Can't open that file")).use { i -> copy.outputStream().use { i.copyTo(it, 256 * 1024) } }
                return ZipBackupSource(name, ZipFile(copy), staging, null, copy)
            } catch (e: Throwable) { copy.delete(); throw e }
        }
    }
}
