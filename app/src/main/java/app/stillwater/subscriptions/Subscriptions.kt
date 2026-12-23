package app.stillwater.subscriptions

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import app.stillwater.data.local.LocalLibrary
import app.stillwater.extract.LinkExtractor
import app.stillwater.extract.LinkInfo
import app.stillwater.ingest.IngestRequest
import kotlinx.coroutines.flow.Flow

/** A playlist or channel that is checked for new videos (MeTube-style "watch"). */
@Entity(tableName = "subscriptions", indices = [Index(value = ["url"], unique = true)])
data class SubscriptionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val url: String,
    val title: String?,
    val folderId: Long?,
    val quality: String?,
    val createdAt: Long,
    val lastCheckedAt: Long? = null,
    val lastError: String? = null,
)

/** Entries already seen for a subscription, so each video is only added once. */
@Entity(tableName = "subscription_seen", primaryKeys = ["subscriptionId", "entryUrl"])
data class SubscriptionSeenEntity(val subscriptionId: Long, val entryUrl: String)

@Dao
interface SubscriptionDao {
    @Query("SELECT * FROM subscriptions ORDER BY title COLLATE NOCASE")
    fun observeAll(): Flow<List<SubscriptionEntity>>

    @Query("SELECT * FROM subscriptions")
    suspend fun all(): List<SubscriptionEntity>

    @Query("SELECT * FROM subscriptions WHERE url = :url")
    suspend fun byUrl(url: String): SubscriptionEntity?

    @Insert
    suspend fun insert(s: SubscriptionEntity): Long

    @Query("UPDATE subscriptions SET lastCheckedAt = :at, lastError = :error, title = COALESCE(:title, title) WHERE id = :id")
    suspend fun checked(id: Long, at: Long, error: String?, title: String?)

    @Query("DELETE FROM subscriptions WHERE id = :id")
    suspend fun delete(id: Long)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun markSeen(rows: List<SubscriptionSeenEntity>)

    @Query("SELECT entryUrl FROM subscription_seen WHERE subscriptionId = :id")
    suspend fun seen(id: Long): List<String>

    @Query("DELETE FROM subscription_seen WHERE subscriptionId = :id")
    suspend fun clearSeen(id: Long)
}

data class CheckResult(val added: Int, val error: String? = null)

/**
 * Checks subscribed playlists/channels and queues videos it hasn't seen before through the normal
 * pipeline. Applies only to pasted links; nothing from peers is ever copied automatically.
 */
class SubscriptionManager(
    private val dao: SubscriptionDao,
    private val extractor: LinkExtractor,
    private val library: LocalLibrary,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    val subscriptions: Flow<List<SubscriptionEntity>> = dao.observeAll()

    /**
     * Subscribes to [playlist]. Its current videos are added now only if [addExisting];
     * otherwise they're marked seen and only future uploads are downloaded.
     */
    suspend fun subscribe(playlist: LinkInfo.Playlist, folderId: Long?, quality: String?, addExisting: Boolean): Long {
        dao.byUrl(playlist.webpageUrl)?.let { return it.id }
        val id = dao.insert(SubscriptionEntity(url = playlist.webpageUrl, title = playlist.title, folderId = folderId, quality = quality, createdAt = clock(), lastCheckedAt = clock()))
        if (addExisting) queue(id, playlist.entries, folderId, quality) else dao.markSeen(playlist.entries.map { SubscriptionSeenEntity(id, it.url) })
        return id
    }

    suspend fun unsubscribe(id: Long) {
        dao.clearSeen(id)
        dao.delete(id)
    }

    suspend fun check(sub: SubscriptionEntity): CheckResult = try {
        val info = extractor.inspect(sub.url)
        val entries = when (info) {
            // yt-dlp couldn't list it this time and the page was scanned instead: those aren't its uploads.
            is LinkInfo.Playlist -> if (info.foundOnPage) throw java.io.IOException("The site didn't list its videos this time.") else info.entries
            is LinkInfo.Single -> listOf(LinkInfo.Entry(info.webpageUrl, info.title, info.durationSec))
        }
        val seen = dao.seen(sub.id).toSet()
        val fresh = entries.filter { it.url !in seen }
        queue(sub.id, fresh, sub.folderId, sub.quality)
        dao.checked(sub.id, clock(), null, info.title)
        CheckResult(fresh.size)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        dao.checked(sub.id, clock(), e.message ?: "Check failed", null)
        CheckResult(0, e.message)
    }

    suspend fun checkAll(): Int = dao.all().sumOf { check(it).added }

    private suspend fun queue(id: Long, entries: List<LinkInfo.Entry>, folderId: Long?, quality: String?) {
        for (e in entries) {
            library.ingest(IngestRequest.Link(e.url, folderId, title = e.title, quality = quality))
            dao.markSeen(listOf(SubscriptionSeenEntity(id, e.url)))
        }
    }
}
