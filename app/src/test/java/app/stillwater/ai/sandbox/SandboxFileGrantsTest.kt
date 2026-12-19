package app.stillwater.ai.sandbox

import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SandboxFileGrantsTest {
    private lateinit var preferences: SharedPreferences

    @Before fun setUp() {
        preferences = ApplicationProvider.getApplicationContext<Context>()
            .getSharedPreferences("sandbox-file-grants-test", Context.MODE_PRIVATE)
        preferences.edit().clear().commit()
    }

    @Test fun grantsPersistAndOnlyMatchTheExactPathAndSandbox() = runBlocking {
        val grants = SandboxFileGrants(preferences)
        assertTrue(grants.grant("a", "notes/one.txt"))
        assertFalse(grants.grant("a", "../outside.txt"))
        assertFalse(grants.grant("a", "notes//bad.txt"))

        val reopened = SandboxFileGrants(preferences)
        assertTrue(reopened.allows("a", "notes/one.txt"))
        assertFalse(reopened.allows("a", "notes/one.txt/other"))
        assertFalse(reopened.allows("a", "notes/./one.txt"))
        assertFalse(reopened.allows("b", "notes/one.txt"))

        assertTrue(reopened.revoke("a", "notes/one.txt"))
        assertFalse(SandboxFileGrants(preferences).allows("a", "notes/one.txt"))
    }

    @Test fun observerSeesGrantsAndRevocations() = runBlocking {
        val grants = SandboxFileGrants(preferences)
        assertEquals(emptySet<String>(), grants.paths("a").first())
        val granted = async { withTimeout(5_000) { grants.paths("a").first { it.isNotEmpty() } } }
        assertTrue(grants.grant("a", "note.txt"))
        assertEquals(setOf("note.txt"), granted.await())

        val revoked = async { withTimeout(5_000) { grants.paths("a").first { it.isEmpty() } } }
        assertTrue(grants.revoke("a", "note.txt"))
        assertEquals(emptySet<String>(), revoked.await())
    }

    @Test fun clearingRemovesGrantsFromTheirIntendedScope() = runBlocking {
        val grants = SandboxFileGrants(preferences)
        assertTrue(grants.grant("a", "note.txt"))
        assertTrue(grants.grant("b", "note.txt"))
        assertTrue(grants.clearSandbox("a"))
        assertFalse(grants.allows("a", "note.txt"))
        assertTrue(grants.allows("b", "note.txt"))
        assertTrue(grants.clear())
        assertFalse(SandboxFileGrants(preferences).allows("b", "note.txt"))
    }

    @Test fun unsuccessfulSaveDoesNotPublishAGrant() = runBlocking {
        val grants = SandboxFileGrants(failingPreferences())
        assertFalse(grants.grant("a", "note.txt"))
        assertFalse(grants.allows("a", "note.txt"))
        assertEquals(emptySet<String>(), grants.paths("a").first())
    }

    @Test fun failedRemovalStopsAccessInTheCurrentProcess() = runBlocking {
        val original = SandboxFileGrants(preferences)
        assertTrue(original.grant("a", "note.txt"))
        assertTrue(original.grant("b", "note.txt"))
        val grants = SandboxFileGrants(failingPreferences())
        assertTrue(grants.allows("a", "note.txt"))
        assertFalse(grants.revoke("a", "note.txt"))
        assertFalse(grants.allows("a", "note.txt"))
        assertTrue(grants.allows("b", "note.txt"))
        assertFalse(grants.clear())
        assertFalse(grants.allows("b", "note.txt"))
        assertEquals(emptySet<String>(), grants.paths("b").first())
    }

    private fun failingPreferences(): SharedPreferences = object : SharedPreferences by preferences {
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor by preferences.edit() {
            override fun putString(key: String?, value: String?): SharedPreferences.Editor = this

            override fun commit(): Boolean = false
        }
    }
}
