package app.stillwater.ai.phone

import android.content.ComponentName
import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.stillwater.ai.sandbox.PhoneControlGrant
import app.stillwater.ai.sandbox.Sandboxes
import app.stillwater.data.db.StillwaterDatabase
import app.stillwater.ui.settings.ADVANCED_PROTECTION_HELP
import app.stillwater.ui.settings.RESTRICTED_SETTINGS_HELP
import app.stillwater.ui.settings.phoneControlCard
import app.stillwater.ui.settings.phoneControlLabel
import app.stillwater.ui.settings.sandboxSummary
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PhoneControlTest {
    private lateinit var db: StillwaterDatabase
    private lateinit var sandboxes: Sandboxes
    private val ai = MutableStateFlow(true)
    private var disabled = 0
    private lateinit var control: PhoneControl

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, StillwaterDatabase::class.java).allowMainThreadQueries().build()
        sandboxes = Sandboxes(db.sandboxes(), File(context.filesDir, "sandboxes-test"), context.getSharedPreferences("phone-test", 0))
        control = PhoneControl(sandboxes, ai, MutableStateFlow(true)) { disabled++ }
    }

    @After fun tearDown() = db.close()

    @Test fun `new sandboxes start with phone control off, and the grant is stored per sandbox`() = runBlocking {
        val work = sandboxes.create("Work")
        assertEquals(PhoneControlGrant.OFF, work.phoneControl)
        assertFalse(control.allowed())
        assertFalse(control.granted.first())
        sandboxes.setPhoneControl(work.id, PhoneControlGrant.READ)
        assertEquals(PhoneControlGrant.READ, sandboxes.settingsForChat(work.id).phoneControl)
        assertEquals(PhoneControlGrant.OFF, sandboxes.settingsForChat(null).phoneControl)
        assertTrue(control.allowed())
        assertTrue(control.granted.first())
        assertEquals("Phone control is on", control.notification.first()?.title)
        // The master switch off: nothing is allowed and there is no notification.
        ai.value = false
        assertFalse(control.allowed())
        assertNull(control.notification.first())
    }

    @Test fun `the kill switch turns every grant off and the service off`() = runBlocking {
        val a = sandboxes.create("A")
        val b = sandboxes.create("B")
        sandboxes.setPhoneControl(a.id, PhoneControlGrant.READ)
        sandboxes.setPhoneControl(b.id, PhoneControlGrant.READ_AND_ACT)
        sandboxes.setPhoneControl(Sandboxes.DEFAULT_ID, PhoneControlGrant.READ)
        for (chat in listOf("one", "two")) control.memory.remember(chat, chatScreen(), control.memory.era)
        assertEquals(3, control.stop())
        for (chat in listOf("one", "two")) assertNull(control.memory.seen(chat))
        assertEquals(1, disabled)
        assertTrue(sandboxes.all().all { it.phoneControl == PhoneControlGrant.OFF })
        assertFalse(control.allowed())
    }

    @Test fun `the indicator is on only while a read runs`() = runBlocking {
        assertFalse(control.reading.first())
        val during = control.observing { control.reading.first() }
        assertTrue(during)
        assertFalse(control.reading.first())
    }

    @Test fun `the service is found in Android's enabled list`() {
        val ours = ComponentName("app.wavepool", "app.stillwater.ai.phone.PhoneControlService")
        assertTrue(PhoneControlConnection.enabledIn("com.other/.Svc:app.wavepool/app.stillwater.ai.phone.PhoneControlService", ours))
        assertFalse(PhoneControlConnection.enabledIn("com.other/.Svc", ours))
        assertFalse(PhoneControlConnection.enabledIn(null, ours))
    }

    @Test fun `the settings card guides through restricted settings while the service is off`() {
        val off = phoneControlCard(serviceEnabled = false, connected = false, anyGrant = false, sdk = Build.VERSION_CODES.TIRAMISU)
        assertTrue(off.status.startsWith("Off in Android"))
        assertEquals(RESTRICTED_SETTINGS_HELP, off.restrictedHelp)
        assertTrue(off.showAppInfo)
        assertFalse(off.showStop)
        val old = phoneControlCard(false, false, false, Build.VERSION_CODES.S)
        assertNull(old.restrictedHelp)
        assertFalse(old.showAppInfo)
        assertEquals(ADVANCED_PROTECTION_HELP, phoneControlCard(false, false, false, 36, advancedProtection = true).advancedProtection)
        val idle = phoneControlCard(true, true, anyGrant = false, sdk = 35)
        assertTrue(idle.status.contains("no sandbox allows it"))
        assertNull(idle.restrictedHelp)
        assertTrue(idle.showStop)
        assertTrue(phoneControlCard(true, true, true, 35).status.startsWith("On."))
        assertTrue(phoneControlCard(false, false, anyGrant = true, sdk = 35).showStop)
    }

    @Test fun `the sandbox shows its grant in plain words`() = runBlocking {
        assertEquals(listOf("Off", "Read screen", "Read and act"), PhoneControlGrant.entries.map(::phoneControlLabel))
        val work = sandboxes.create("Work")
        assertFalse(sandboxSummary(work).contains("Phone"))
        sandboxes.setPhoneControl(work.id, PhoneControlGrant.READ)
        assertTrue(sandboxSummary(sandboxes.get(work.id)!!).endsWith("· Phone: read screen"))
    }
}
