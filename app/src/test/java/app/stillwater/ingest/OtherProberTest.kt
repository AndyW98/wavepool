package app.stillwater.ingest

import android.graphics.BitmapFactory
import androidx.test.core.app.ApplicationProvider
import app.stillwater.core.model.MediaLocation
import app.stillwater.storage.LibraryStorage
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBitmapFactory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OtherProberTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun `a picture gets a small thumbnail and another file gets none`() = runTest {
        ShadowBitmapFactory.setAllowInvalidImageData(false)
        val storage = LibraryStorage(tmp.root)
        val prober = OtherProber(ApplicationProvider.getApplicationContext(), storage)
        val thumb = File(tmp.root, "thumb.jpg")
        javax.imageio.ImageIO.write(java.awt.image.BufferedImage(2000, 1000, java.awt.image.BufferedImage.TYPE_INT_RGB), "png", File(tmp.root, "wide.png"))
        assertTrue(prober.probe(MediaLocation.Managed("wide.png"), thumb).wroteThumbnail)
        val small = BitmapFactory.decodeFile(thumb.path)
        assertEquals(640 to 320, small.width to small.height)

        thumb.delete()
        File(tmp.root, "notes.zip").writeText("not a picture")
        assertFalse(prober.probe(MediaLocation.Managed("notes.zip"), thumb).wroteThumbnail)
        assertFalse(thumb.exists())
    }
}
