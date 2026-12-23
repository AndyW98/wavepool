package app.stillwater.data

import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import app.stillwater.data.db.MIGRATION_8_9
import app.stillwater.data.db.StillwaterDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Validates the exported schemas and that existing library rows survive every migration. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MigrationTest {
    @get:Rule val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), StillwaterDatabase::class.java)

    @Test fun `v1 library survives migration to latest`() {
        helper.createDatabase(DB, 1).apply {
            execSQL("INSERT INTO folders (id, name, createdAt) VALUES (1, 'Trips', 0)")
            execSQL(
                """INSERT INTO local_videos (id, title, titleIsExplicit, origin, storageMode, input, sourceUrl, location,
                   folderId, durationMs, sizeBytes, mimeType, width, height, thumbnailPath, addedAt, status, progress, error, provenance)
                   VALUES ('v1', 'Beach', 0, 'REMOTE_LINK', 'MANAGED', 'https://h/a.mp4', 'https://h/a.mp4', 'library/f1/v1.mp4',
                   1, 1000, 10, 'video/mp4', 1, 1, NULL, 5, 'READY', NULL, NULL, 'LOCAL')""",
            )
            close()
        }
        val db = helper.runMigrationsAndValidate(DB, LATEST, true, *StillwaterDatabase.migrations())
        db.query("SELECT title, folderId FROM local_files").use { c ->
            c.moveToFirst()
            assertEquals("Beach", c.getString(0))
            assertEquals(1L, c.getLong(1))
        }
        db.query("SELECT COUNT(*) FROM peers").use { c -> c.moveToFirst(); assertEquals(0, c.getInt(0)) }
        db.query("SELECT COUNT(*) FROM remote_files").use { c -> c.moveToFirst(); assertEquals(0, c.getInt(0)) }
        db.query("SELECT downloadQuality FROM local_files").use { c -> c.moveToFirst(); assertTrue(c.isNull(0)) }
        db.query("SELECT durationMs FROM video_details WHERE fileId = 'v1'").use { c -> c.moveToFirst(); assertEquals(1000L, c.getLong(0)) }
    }

    @Test fun `v8 library survives migration to v9`() {
        helper.createDatabase(DB, 8).apply {
            execSQL("INSERT INTO folders (id, name, createdAt) VALUES (1, 'Trips', 0)")
            execSQL(
                """INSERT INTO local_videos (id, title, titleIsExplicit, origin, storageMode, input, sourceUrl, location,
                   folderId, durationMs, sizeBytes, mimeType, width, height, thumbnailPath, addedAt, status, progress, error,
                   provenance, downloadQuality, favorite, pageUrl)
                   VALUES ('v1', 'Beach', 1, 'REMOTE_LINK', 'MANAGED', 'https://h/a.mp4', 'https://h/a.mp4', 'library/f1/v1.mp4',
                   1, 1000, 10, 'video/mp4', 1280, 720, 'thumbnails/v1.jpg', 5, 'READY', NULL, NULL,
                   'LOCAL', '720', 1, 'https://h/page')""",
            )
            execSQL(
                """INSERT INTO local_videos (id, title, titleIsExplicit, origin, storageMode, input, sourceUrl, location,
                   folderId, durationMs, sizeBytes, mimeType, width, height, thumbnailPath, addedAt, status, progress, error,
                   provenance, downloadQuality, favorite, pageUrl)
                   VALUES ('v2', 'Broken', 0, 'LOCAL_FILE', 'REFERENCE', 'content://x/2', NULL, NULL,
                   NULL, NULL, NULL, NULL, NULL, NULL, NULL, 6, 'FAILED', NULL, 'boom',
                   'LOCAL', NULL, 0, NULL)""",
            )
            execSQL("INSERT INTO tags (id, name) VALUES (7, 'sea')")
            execSQL("INSERT INTO video_tags (videoId, tagId) VALUES ('v1', 7)")
            execSQL("INSERT INTO playback_state (`key`, positionMs, durationMs, watched, updatedAt) VALUES ('local/v1', 500, 1000, 0, 9)")
            execSQL("INSERT INTO peers (installId, name, addedAt) VALUES ('p1', 'Tablet', 0)")
            execSQL(
                """INSERT INTO remote_videos (peerId, remoteId, title, folderId, durationMs, sizeBytes, mimeType, width, height,
                   addedAt, hasThumbnail, syncedAt, subtitleLangs, provenance)
                   VALUES ('p1', 'r1', 'Remote', NULL, 2000, 20, 'video/mp4', 640, 480, 3, 1, 4, 'en', 'PEER')""",
            )
            close()
        }
        val db = helper.runMigrationsAndValidate(DB, 9, true, MIGRATION_8_9)

        db.query("SELECT id, kind, status, favorite, folderId, title, titleIsExplicit, downloadQuality, pageUrl, error FROM local_files ORDER BY id").use { c ->
            assertEquals(2, c.count)
            c.moveToFirst()
            assertEquals("v1", c.getString(0)); assertEquals("VIDEO", c.getString(1)); assertEquals("READY", c.getString(2))
            assertEquals(1, c.getInt(3)); assertEquals(1L, c.getLong(4)); assertEquals("Beach", c.getString(5))
            assertEquals(1, c.getInt(6)); assertEquals("720", c.getString(7)); assertEquals("https://h/page", c.getString(8))
            c.moveToNext()
            assertEquals("v2", c.getString(0)); assertEquals("VIDEO", c.getString(1)); assertEquals("FAILED", c.getString(2))
            assertEquals(0, c.getInt(3)); assertTrue(c.isNull(4)); assertEquals("boom", c.getString(9))
        }
        db.query("SELECT fileId, durationMs, width, height FROM video_details ORDER BY fileId").use { c ->
            assertEquals(2, c.count)
            c.moveToFirst()
            assertEquals("v1", c.getString(0)); assertEquals(1000L, c.getLong(1)); assertEquals(1280, c.getInt(2)); assertEquals(720, c.getInt(3))
            c.moveToNext()
            assertEquals("v2", c.getString(0)); assertTrue(c.isNull(1)); assertTrue(c.isNull(2)); assertTrue(c.isNull(3))
        }
        db.query("SELECT COUNT(*) FROM pdf_details").use { c -> c.moveToFirst(); assertEquals(0, c.getInt(0)) }
        db.query("SELECT fileId, tagId FROM file_tags").use { c ->
            assertEquals(1, c.count); c.moveToFirst(); assertEquals("v1", c.getString(0)); assertEquals(7L, c.getLong(1))
        }
        db.query("SELECT positionMs FROM playback_state WHERE `key` = 'local/v1'").use { c -> assertTrue(c.moveToFirst()); assertEquals(500L, c.getLong(0)) }
        db.query("SELECT kind, title, hasThumbnail FROM remote_files WHERE peerId = 'p1' AND remoteId = 'r1'").use { c ->
            assertTrue(c.moveToFirst()); assertEquals("VIDEO", c.getString(0)); assertEquals("Remote", c.getString(1)); assertEquals(1, c.getInt(2))
        }
        db.query("SELECT durationMs, width, height, subtitleLangs FROM remote_video_details WHERE peerId = 'p1' AND remoteId = 'r1'").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(2000L, c.getLong(0)); assertEquals(640, c.getInt(1)); assertEquals(480, c.getInt(2)); assertEquals("en", c.getString(3))
        }
        for (old in listOf("local_videos", "video_tags", "remote_videos")) {
            db.query("SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = ?", arrayOf(old)).use { c ->
                c.moveToFirst(); assertFalse("$old should be dropped", c.getInt(0) > 0)
            }
        }
        // Cascades work on the new tables.
        db.execSQL("PRAGMA foreign_keys = ON")
        db.execSQL("DELETE FROM local_files WHERE id = 'v1'")
        db.query("SELECT COUNT(*) FROM video_details WHERE fileId = 'v1'").use { c -> c.moveToFirst(); assertEquals(0, c.getInt(0)) }
        db.query("SELECT COUNT(*) FROM file_tags").use { c -> c.moveToFirst(); assertEquals(0, c.getInt(0)) }
    }

    @Test fun `v8 rows with dangling folder and tag references still migrate`() {
        helper.createDatabase(DB, 8).apply {
            execSQL("PRAGMA foreign_keys = OFF")
            execSQL("INSERT INTO tags (id, name) VALUES (7, 'sea')")
            execSQL(
                """INSERT INTO local_videos (id, title, titleIsExplicit, origin, storageMode, input, sourceUrl, location,
                   folderId, durationMs, sizeBytes, mimeType, width, height, thumbnailPath, addedAt, status, progress, error,
                   provenance, downloadQuality, favorite, pageUrl)
                   VALUES ('v1', 'Lost', 0, 'LOCAL_FILE', 'MANAGED', 'content://x/1', NULL, 'library/f99/v1.mp4',
                   99, 1000, 10, 'video/mp4', 1280, 720, NULL, 5, 'READY', NULL, NULL, 'LOCAL', NULL, 0, NULL)""",
            )
            execSQL("INSERT INTO video_tags (videoId, tagId) VALUES ('v1', 7)") // valid
            execSQL("INSERT INTO video_tags (videoId, tagId) VALUES ('v1', 42)") // missing tag
            execSQL("INSERT INTO video_tags (videoId, tagId) VALUES ('gone', 7)") // missing video
            close()
        }
        val db = helper.runMigrationsAndValidate(DB, 9, true, MIGRATION_8_9)

        db.query("SELECT folderId FROM local_files WHERE id = 'v1'").use { c -> assertTrue(c.moveToFirst()); assertTrue(c.isNull(0)) }
        db.query("SELECT durationMs, width, height FROM video_details WHERE fileId = 'v1'").use { c ->
            assertTrue(c.moveToFirst()); assertEquals(1000L, c.getLong(0)); assertEquals(1280, c.getInt(1)); assertEquals(720, c.getInt(2))
        }
        db.query("SELECT fileId, tagId FROM file_tags").use { c ->
            assertEquals(1, c.count); c.moveToFirst(); assertEquals("v1", c.getString(0)); assertEquals(7L, c.getLong(1))
        }
        db.query("PRAGMA foreign_key_check").use { c -> assertEquals(0, c.count) }
    }

    @Test fun `v9 library survives migration to v10 and gains empty ai tables`() {
        helper.createDatabase(DB, 9).apply {
            execSQL("INSERT INTO folders (id, name, createdAt) VALUES (1, 'Trips', 0)")
            execSQL("INSERT INTO peers (installId, name, addedAt) VALUES ('p1', 'Tablet', 0)")
            close()
        }
        val db = helper.runMigrationsAndValidate(DB, 10, true, MIGRATION_8_9)
        db.query("SELECT name FROM folders").use { c -> assertTrue(c.moveToFirst()); assertEquals("Trips", c.getString(0)) }
        db.query("SELECT name FROM peers").use { c -> assertTrue(c.moveToFirst()); assertEquals("Tablet", c.getString(0)) }
        for (t in listOf("ai_connections", "ai_chats", "ai_messages", "ai_approvals")) {
            db.query("SELECT COUNT(*) FROM $t").use { c -> c.moveToFirst(); assertEquals(t, 0, c.getInt(0)) }
        }
    }

    @Test fun `v10 connections and linked chats survive the context window migration`() {
        helper.createDatabase(DB, 10).apply {
            execSQL("""INSERT INTO ai_connections
                (id, name, providerType, baseUrl, model, encryptedKey, canSeeImages, canUseTools, isDefault, createdAt)
                VALUES ('local', 'Local', 'OPENAI_COMPATIBLE', 'http://localhost/v1', 'model', NULL, 1, 0, 1, 0)""")
            execSQL("""INSERT INTO ai_chats (id, title, connectionId, createdAt, updatedAt)
                VALUES ('chat', 'Chat', 'local', 0, 0)""")
            close()
        }
        helper.runMigrationsAndValidate(DB, LATEST, true, *StillwaterDatabase.migrations()).use { db ->
            db.query("""SELECT model, contextWindowTokens, connectionId FROM ai_connections
                       JOIN ai_chats ON ai_chats.connectionId = ai_connections.id""").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("model", c.getString(0))
                assertTrue(c.isNull(1))
                assertEquals("local", c.getString(2))
            }
        }
    }

    @Test fun `v16 folders survive the music label tables being added and dropped again`() {
        helper.createDatabase(DB, 16).apply {
            execSQL("INSERT INTO folders (id, name, createdAt) VALUES (1, 'Scores', 0)")
            execSQL("INSERT INTO music_labels (id, kind, name, hidden) VALUES (99, 'GROUP', 'Recital', 0)")
            close()
        }
        helper.runMigrationsAndValidate(DB, LATEST, true, *StillwaterDatabase.migrations()).use { db ->
            db.query("SELECT name FROM folders").use { c -> assertTrue(c.moveToFirst()); assertEquals("Scores", c.getString(0)) }
            db.query("SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name LIKE '%music_labels'").use { c ->
                c.moveToFirst(); assertEquals(0, c.getInt(0))
            }
        }
    }

    @Test fun `v18 drops the music labels, keeps their files, and turns sheet music into other`() {
        helper.createDatabase(DB, 18).apply {
            for ((id, role) in listOf("s1" to "'SHEET_MUSIC'", "b1" to "'BOOK'", "o1" to "'OTHER'", "n1" to "NULL")) {
                execSQL(
                    "INSERT INTO local_files (id, title, titleIsExplicit, origin, storageMode, input, addedAt, status, kind, role) " +
                        "VALUES ('$id', '$id', 1, 'LOCAL_FILE', 'MANAGED', 'content://x/$id', 0, 'READY', 'PDF', $role)",
                )
            }
            execSQL("INSERT INTO music_labels (id, kind, name, hidden) VALUES (1, 'INSTRUMENT', 'Clarinet', 0)")
            execSQL("INSERT INTO file_music_labels (fileId, labelId) VALUES ('s1', 1)")
            close()
        }
        helper.runMigrationsAndValidate(DB, LATEST, true, *StillwaterDatabase.migrations()).use { db ->
            db.query("SELECT id, role FROM local_files ORDER BY id").use { c ->
                val rows = buildList { while (c.moveToNext()) add(c.getString(0) to c.getString(1)) }
                assertEquals(listOf("b1" to "BOOK", "n1" to null, "o1" to "OTHER", "s1" to "OTHER"), rows)
            }
            db.query("SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name IN ('music_labels', 'file_music_labels')").use { c ->
                c.moveToFirst(); assertEquals(0, c.getInt(0))
            }
        }
    }

    @Test fun `v17 drops the concert tables, keeps their files, and turns concert programmes into other`() {
        helper.createDatabase(DB, 17).apply {
            for ((id, role) in listOf("p1" to "'CONCERT_PROGRAM'", "s1" to "'SHEET_MUSIC'", "n1" to "NULL")) {
                execSQL(
                    "INSERT INTO local_files (id, title, titleIsExplicit, origin, storageMode, input, addedAt, status, kind, role) " +
                        "VALUES ('$id', '$id', 1, 'LOCAL_FILE', 'MANAGED', 'content://x/$id', 0, 'READY', 'PDF', $role)",
                )
            }
            execSQL("INSERT INTO concerts (id, name, createdAt) VALUES (1, 'Winter concert', 0)")
            execSQL("INSERT INTO concert_pieces (concertId, fileId, position, ordered) VALUES (1, 's1', 0, 1)")
            close()
        }
        helper.runMigrationsAndValidate(DB, LATEST, true, *StillwaterDatabase.migrations()).use { db ->
            db.query("SELECT id, role FROM local_files ORDER BY id").use { c ->
                val rows = buildList { while (c.moveToNext()) add(c.getString(0) to c.getString(1)) }
                assertEquals("sheet music becomes other in 18 → 19", listOf("n1" to null, "p1" to "OTHER", "s1" to "OTHER"), rows)
            }
            db.query("SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name IN ('concerts', 'concert_pieces')").use { c ->
                c.moveToFirst(); assertEquals(0, c.getInt(0))
            }
        }
    }

    @Test fun `v11 approvals survive and the site rules table starts empty`() {
        helper.createDatabase(DB, 11).apply {
            execSQL("INSERT INTO ai_approvals (actionId, tier) VALUES ('search_library', 'NEVER')")
            close()
        }
        helper.runMigrationsAndValidate(DB, LATEST, true, *StillwaterDatabase.migrations()).use { db ->
            db.query("SELECT tier FROM ai_approvals WHERE actionId = 'search_library'").use { c ->
                assertTrue(c.moveToFirst()); assertEquals("NEVER", c.getString(0))
            }
            db.query("SELECT COUNT(*) FROM ai_site_rules").use { c -> c.moveToFirst(); assertEquals(0, c.getInt(0)) }
        }
    }

    @Test fun `v12 files survive and the version tables start empty`() {
        helper.createDatabase(DB, 12).apply {
            execSQL("INSERT INTO folders (id, name, createdAt) VALUES (1, 'Trips', 0)")
            close()
        }
        helper.runMigrationsAndValidate(DB, LATEST, true, *StillwaterDatabase.migrations()).use { db ->
            db.query("SELECT name FROM folders").use { c -> assertTrue(c.moveToFirst()); assertEquals("Trips", c.getString(0)) }
            for (t in listOf("file_versions", "remote_file_versions", "file_hashes", "file_links")) {
                db.query("SELECT COUNT(*) FROM $t").use { c -> c.moveToFirst(); assertEquals(t, 0, c.getInt(0)) }
            }
        }
    }

    @Test fun `v13 chats start unpinned and without a collection`() {
        helper.createDatabase(DB, 13).apply {
            execSQL("INSERT INTO ai_chats (id, title, createdAt, updatedAt) VALUES ('chat', 'Saved', 0, 0)")
            close()
        }
        helper.runMigrationsAndValidate(DB, LATEST, true, *StillwaterDatabase.migrations()).use { db ->
            db.query("SELECT title, pinned, collectionJson FROM ai_chats").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("Saved", c.getString(0))
                assertEquals(0, c.getInt(1))
                assertTrue(c.isNull(2))
            }
        }
    }

    @Test fun `v19 chats survive and are bound to the Default sandbox`() {
        helper.createDatabase(DB, 19).apply {
            execSQL(
                """INSERT INTO ai_connections (id, name, providerType, baseUrl, model, encryptedKey, canSeeImages, canUseTools, isDefault, createdAt)
                   VALUES ('c1', 'Local', 'ON_DEVICE', '', 'm', NULL, 0, 1, 1, 0)""",
            )
            execSQL("INSERT INTO ai_chats (id, title, connectionId, createdAt, updatedAt, pinned) VALUES ('chat', 'Saved', 'c1', 0, 0, 1)")
            execSQL("INSERT INTO ai_messages (id, chatId, role, content, toolCallJson, createdAt) VALUES ('m1', 'chat', 'USER', 'hi', NULL, 0)")
            close()
        }
        helper.runMigrationsAndValidate(DB, LATEST, true, *StillwaterDatabase.migrations()).use { db ->
            db.query("SELECT title, connectionId, pinned, sandboxId FROM ai_chats").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("Saved", c.getString(0)); assertEquals("c1", c.getString(1)); assertEquals(1, c.getInt(2))
                assertEquals("bound to Default explicitly (#136)", "default", c.getString(3))
            }
            db.query("SELECT COUNT(*) FROM ai_messages").use { c -> c.moveToFirst(); assertEquals(1, c.getInt(0)) }
            db.query("SELECT id FROM ai_sandboxes").use { c ->
                assertEquals("the Default row the chat now points at", 1, c.count); c.moveToFirst(); assertEquals("default", c.getString(0))
            }
            // Column defaults keep a new sandbox's settings off.
            db.execSQL("INSERT INTO ai_sandboxes (id, name, folder, createdAt, updatedAt) VALUES ('s1', 'Work', 's1', 0, 0)")
            db.query("SELECT network, libraryAccess, codeExecution, browser FROM ai_sandboxes WHERE id = 's1'").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("OFF", c.getString(0)); assertEquals("NONE", c.getString(1))
                assertEquals("OFF", c.getString(2)); assertEquals(0, c.getInt(3))
            }
            db.execSQL("PRAGMA foreign_keys = ON")
            db.execSQL("INSERT INTO ai_chats (id, title, createdAt, updatedAt, sandboxId) VALUES ('work', 'Work chat', 0, 0, 's1')")
            db.execSQL("DELETE FROM ai_sandboxes WHERE id = 's1'")
            // Since 31 there is no cascade: the chat keeps its dangling sandbox id (see Sandboxes.delete).
            db.query("SELECT id FROM ai_chats ORDER BY id").use { c ->
                assertEquals(2, c.count); c.moveToFirst(); assertEquals("chat", c.getString(0))
            }
        }
    }

    @Test fun `v21 sandboxes survive, the activity log starts empty and goes with its sandbox`() {
        helper.createDatabase(DB, 21).apply {
            execSQL("INSERT INTO ai_sandboxes (id, name, folder, createdAt, updatedAt) VALUES ('s1', 'Work', 's1', 0, 0)")
            close()
        }
        helper.runMigrationsAndValidate(DB, LATEST, true, *StillwaterDatabase.migrations()).use { db ->
            db.query("SELECT name FROM ai_sandboxes").use { c -> c.moveToFirst(); assertEquals("Work", c.getString(0)) }
            db.query("SELECT COUNT(*) FROM ai_sandbox_activity").use { c -> c.moveToFirst(); assertEquals(0, c.getInt(0)) }
            db.execSQL("PRAGMA foreign_keys = ON")
            db.execSQL(
                """INSERT INTO ai_sandbox_activity (sandboxId, at, actor, kind, chatId, action, summary, outcome, result)
                   VALUES ('s1', 1, 'ASSISTANT', 'TOOL', 'chat', 'list_sandbox_files', '', 'DONE', 'Returned 3 characters')""",
            )
            db.execSQL("DELETE FROM ai_sandboxes WHERE id = 's1'")
            db.query("SELECT COUNT(*) FROM ai_sandbox_activity").use { c -> c.moveToFirst(); assertEquals(0, c.getInt(0)) }
        }
    }

    @Test fun `v22 sandboxes keep their settings and start without on-device model only`() {
        helper.createDatabase(DB, 22).apply {
            execSQL("""INSERT INTO ai_sandboxes (id, name, folder, createdAt, updatedAt, network, libraryAccess, codeExecution, browser)
                VALUES ('s1', 'Work', 's1', 0, 0, 'ASK', 'READ_ONLY', 'ON', 1)""")
            close()
        }
        helper.runMigrationsAndValidate(DB, LATEST, true, *StillwaterDatabase.migrations()).use { db ->
            db.query("SELECT network, libraryAccess, codeExecution, browser, onDeviceOnly FROM ai_sandboxes").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("ASK", c.getString(0))
                assertEquals("READ_ONLY", c.getString(1))
                assertEquals("ON", c.getString(2))
                assertEquals(1, c.getInt(3))
                assertEquals(0, c.getInt(4))
            }
        }
    }

    @Test fun `v23 site rules move to the Default sandbox and are kept per sandbox`() {
        helper.createDatabase(DB, 23).apply {
            execSQL("INSERT INTO ai_site_rules (host, capability, tier) VALUES ('example.com', 'browser.browse', 'NEVER')")
            close()
        }
        helper.runMigrationsAndValidate(DB, LATEST, true, *StillwaterDatabase.migrations()).use { db ->
            db.query("SELECT sandboxId, host, capability, tier FROM ai_site_rules").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("default", c.getString(0))
                assertEquals("example.com", c.getString(1))
                assertEquals("browser.browse", c.getString(2))
                assertEquals("NEVER", c.getString(3))
            }
            // The same site can have a different rule in another sandbox.
            db.execSQL("INSERT INTO ai_site_rules (sandboxId, host, capability, tier) VALUES ('s1', 'example.com', 'browser.browse', 'ALLOW')")
            db.query("SELECT COUNT(*) FROM ai_site_rules").use { c -> c.moveToFirst(); assertEquals(2, c.getInt(0)) }
        }
    }

    @Test fun `v25 sandboxes and their chats survive without a sandbox model override`() {
        helper.createDatabase(DB, 25).apply {
            execSQL("""INSERT INTO ai_sandboxes (id, name, folder, createdAt, updatedAt, network)
                VALUES ('work', 'Work', 'work', 0, 0, 'ASK')""")
            execSQL("""INSERT INTO ai_chats (id, title, createdAt, updatedAt, sandboxId)
                VALUES ('chat', 'Work chat', 0, 0, 'work')""")
            close()
        }
        helper.runMigrationsAndValidate(DB, LATEST, true, *StillwaterDatabase.migrations()).use { db ->
            db.query("SELECT network, defaultConnectionId FROM ai_sandboxes WHERE id = 'work'").use { row ->
                assertTrue(row.moveToFirst())
                assertEquals("ASK", row.getString(0))
                assertTrue(row.isNull(1))
            }
            db.query("SELECT sandboxId FROM ai_chats WHERE id = 'chat'").use { row ->
                assertTrue(row.moveToFirst())
                assertEquals("work", row.getString(0))
            }
        }
    }

    @Test fun `v27 chats with no sandbox are bound to Default and the others keep theirs`() {
        helper.createDatabase(DB, 27).apply {
            execSQL("""INSERT INTO ai_sandboxes (id, name, folder, createdAt, updatedAt, network, codeExecution)
                VALUES ('default', 'Default', 'default', 0, 0, 'ON', 'ASK')""")
            execSQL("INSERT INTO ai_sandboxes (id, name, folder, createdAt, updatedAt) VALUES ('work', 'Work', 'work', 0, 0)")
            execSQL("INSERT INTO ai_chats (id, title, createdAt, updatedAt, sandboxId) VALUES ('legacy', 'Old', 0, 0, NULL)")
            execSQL("INSERT INTO ai_chats (id, title, createdAt, updatedAt, sandboxId) VALUES ('work-chat', 'Work', 0, 0, 'work')")
            execSQL("INSERT INTO ai_chats (id, title, createdAt, updatedAt, sandboxId) VALUES ('default-chat', 'D', 0, 0, 'default')")
            close()
        }
        helper.runMigrationsAndValidate(DB, 28, true, *StillwaterDatabase.migrations()).use { db ->
            db.query("SELECT id, sandboxId FROM ai_chats ORDER BY id").use { c ->
                val rows = buildList { while (c.moveToNext()) add(c.getString(0) to c.getString(1)) }
                assertEquals(listOf("default-chat" to "default", "legacy" to "default", "work-chat" to "work"), rows)
            }
            db.query("SELECT network, codeExecution FROM ai_sandboxes WHERE id = 'default'").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("an existing Default keeps its settings", "ON", c.getString(0)); assertEquals("ASK", c.getString(1))
            }
            db.query("PRAGMA foreign_key_check").use { c -> assertEquals(0, c.count) }
        }
    }

    @Test fun `v27 creates a missing Default with its seeded settings only when chats need it`() {
        helper.createDatabase(DB, 27).apply {
            execSQL("INSERT INTO ai_chats (id, title, createdAt, updatedAt) VALUES ('legacy', 'Old', 0, 0)")
            close()
        }
        val seeded = app.stillwater.ai.sandbox.Sandboxes.seedDefault(pythonEnabled = true, pythonNetwork = false)
        helper.runMigrationsAndValidate(DB, 28, true, *StillwaterDatabase.migrations { seeded }).use { db ->
            db.query("SELECT sandboxId FROM ai_chats").use { c -> c.moveToFirst(); assertEquals("default", c.getString(0)) }
            db.query("SELECT name, folder, network, libraryAccess, codeExecution, browser, onDeviceOnly FROM ai_sandboxes").use { c ->
                assertEquals(1, c.count); c.moveToFirst()
                assertEquals("Default", c.getString(0)); assertEquals("default", c.getString(1))
                assertEquals("ASK", c.getString(2)); assertEquals("READ_WRITE", c.getString(3))
                assertEquals("ON", c.getString(4)); assertEquals(1, c.getInt(5)); assertEquals(0, c.getInt(6))
            }
            db.query("PRAGMA foreign_key_check").use { c -> assertEquals(0, c.count) }
        }
        helper.createDatabase("$DB-empty", 27).close()
        helper.runMigrationsAndValidate("$DB-empty", 28, true, *StillwaterDatabase.migrations()).use { db ->
            db.query("SELECT COUNT(*) FROM ai_sandboxes").use { c ->
                c.moveToFirst(); assertEquals("no chats, so Default is still made on first use", 0, c.getInt(0))
            }
        }
    }

    @Test fun `v28 chats survive and the worktrees table starts empty and goes with its chat`() {
        helper.createDatabase(DB, 28).apply {
            execSQL("INSERT INTO ai_sandboxes (id, name, folder, createdAt, updatedAt) VALUES ('default', 'Default', 'default', 0, 0)")
            execSQL("INSERT INTO ai_sandboxes (id, name, folder, createdAt, updatedAt) VALUES ('work', 'Work', 'work', 0, 0)")
            execSQL("INSERT INTO ai_chats (id, title, createdAt, updatedAt, sandboxId) VALUES ('chat', 'Chat', 0, 0, 'default')")
            execSQL("INSERT INTO ai_chats (id, title, createdAt, updatedAt, sandboxId) VALUES ('work-chat', 'Work chat', 0, 0, 'work')")
            close()
        }
        helper.runMigrationsAndValidate(DB, LATEST, true, *StillwaterDatabase.migrations()).use { db ->
            db.query("SELECT COUNT(*) FROM ai_worktrees").use { c ->
                c.moveToFirst(); assertEquals("new worktrees table is empty after migration", 0, c.getInt(0))
            }
            db.query("SELECT COUNT(*) FROM ai_chats").use { c ->
                c.moveToFirst(); assertEquals(2, c.getInt(0))
            }
            db.query("SELECT title FROM ai_chats WHERE id = 'chat'").use { c ->
                assertTrue(c.moveToFirst()); assertEquals("Chat", c.getString(0))
            }
            // Column defaults keep a new worktree record active and unchecked until the manager refreshes it.
            db.execSQL("INSERT INTO ai_worktrees (chatId, sandboxId, branch, baseBranch, path, createdAt, updatedAt) VALUES ('chat', 'default', 'wavepool/chat', 'main', '.worktrees/chat', 0, 0)")
            db.query("SELECT state, mergeStatus FROM ai_worktrees WHERE chatId = 'chat'").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("ACTIVE", c.getString(0)); assertEquals("UNKNOWN", c.getString(1))
            }
            db.execSQL("PRAGMA foreign_keys = ON")
            // Deleting a chat cascades to its worktree row.
            db.execSQL("DELETE FROM ai_chats WHERE id = 'chat'")
            db.query("SELECT COUNT(*) FROM ai_worktrees WHERE chatId = 'chat'").use { c ->
                c.moveToFirst(); assertEquals(0, c.getInt(0))
            }
            // Since 31 deleting a sandbox row no longer deletes its chats (Sandboxes.delete decides, and clears the worktree rows).
            db.execSQL("DELETE FROM ai_sandboxes WHERE id = 'work'")
            db.query("SELECT COUNT(*) FROM ai_chats WHERE id = 'work-chat'").use { c ->
                c.moveToFirst(); assertEquals(1, c.getInt(0))
            }
        }
    }

    @Test fun `v29 sandboxes keep their settings and start with phone control off`() {
        helper.createDatabase(DB, 29).apply {
            execSQL("""INSERT INTO ai_sandboxes (id, name, folder, createdAt, updatedAt, network, libraryAccess, codeExecution, browser, onDeviceOnly)
                VALUES ('s1', 'Work', 's1', 0, 0, 'ON', 'READ_WRITE', 'ASK', 1, 1)""")
            close()
        }
        helper.runMigrationsAndValidate(DB, 30, true, *StillwaterDatabase.migrations()).use { db ->
            db.query("SELECT network, libraryAccess, codeExecution, browser, onDeviceOnly, phoneControl FROM ai_sandboxes").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("ON", c.getString(0))
                assertEquals("READ_WRITE", c.getString(1))
                assertEquals("ASK", c.getString(2))
                assertEquals(1, c.getInt(3))
                assertEquals(1, c.getInt(4))
                assertEquals("OFF", c.getString(5))
            }
        }
    }

    @Test fun `v31 worktrees stay on this phone`() {
        helper.createDatabase(DB, 31).apply {
            execSQL("""INSERT INTO ai_worktrees (chatId, sandboxId, branch, baseBranch, path, createdAt, updatedAt, state, mergeStatus)
                VALUES ('c1', 's1', 'wavepool/c1', 'main', '.worktrees/c1', 1, 1, 'ACTIVE', 'CLEAN')""")
            close()
        }
        helper.runMigrationsAndValidate(DB, 32, true, *StillwaterDatabase.migrations()).use { db ->
            db.query("SELECT branch, hostId FROM ai_worktrees").use { c ->
                assertTrue(c.moveToFirst()); assertEquals("wavepool/c1", c.getString(0)); assertTrue(c.isNull(1))
            }
        }
    }

    @Test fun `v30 chats keep their sandbox id and no longer cascade from the sandbox`() {
        helper.createDatabase(DB, 30).apply {
            execSQL("""INSERT INTO ai_sandboxes (id, name, folder, createdAt, updatedAt, network, libraryAccess, codeExecution, browser, onDeviceOnly)
                VALUES ('s1', 'Work', 's1', 0, 0, 'OFF', 'OFF', 'OFF', 0, 0)""")
            execSQL("INSERT INTO ai_chats (id, title, createdAt, updatedAt, pinned, sandboxId) VALUES ('c1', 'Plan', 1, 1, 1, 's1')")
            execSQL("INSERT INTO ai_chats (id, title, createdAt, updatedAt, pinned, sandboxId) VALUES ('c2', 'Old', 1, 1, 0, NULL)")
            close()
        }
        helper.runMigrationsAndValidate(DB, 31, true, *StillwaterDatabase.migrations()).use { db ->
            db.query("SELECT id, sandboxId, pinned FROM ai_chats ORDER BY id").use { c ->
                assertTrue(c.moveToFirst()); assertEquals("c1", c.getString(0)); assertEquals("s1", c.getString(1)); assertEquals(1, c.getInt(2))
                assertTrue(c.moveToNext()); assertTrue(c.isNull(1))
            }
            // Deleting the sandbox row no longer deletes (or nulls) the chat.
            db.execSQL("DELETE FROM ai_sandboxes WHERE id = 's1'")
            db.query("SELECT sandboxId FROM ai_chats WHERE id = 'c1'").use { c ->
                assertTrue(c.moveToFirst()); assertEquals("s1", c.getString(0))
            }
            db.query("PRAGMA foreign_key_check").use { c -> assertEquals(0, c.count) }
        }
    }

    private companion object { const val DB = "migration-test"
        /** Bump with each schema version. */
        const val LATEST = 32 }
}
