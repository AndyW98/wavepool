package app.stillwater.update

import android.content.Context
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UpdatePackageProviderTest {
    @Test fun `only the separate installer provider can grant a verified APK`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val installer = "${context.packageName}.updates"
        val library = "${context.packageName}.files"
        val verified = File(context.cacheDir, "stillwater-updates/wave-pool-2.1.0-arm64-v8a.apk")
        val partial = File(context.cacheDir, "update-123.apk")
        val peerScore = File(context.cacheDir, "peer-view/temp.pdf")

        assertEquals(installer, FileProvider.getUriForFile(context, installer, verified).authority)
        assertThrows(IllegalArgumentException::class.java) { FileProvider.getUriForFile(context, library, verified) }
        assertThrows(IllegalArgumentException::class.java) { FileProvider.getUriForFile(context, installer, partial) }
        assertThrows(IllegalArgumentException::class.java) { FileProvider.getUriForFile(context, installer, peerScore) }
    }
}
