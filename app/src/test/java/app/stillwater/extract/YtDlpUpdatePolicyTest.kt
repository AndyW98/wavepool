package app.stillwater.extract

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class YtDlpUpdatePolicyTest {
    private val day = YtDlpUpdatePolicy.INTERVAL_MS

    @Test fun `due when never checked`() = assertTrue(YtDlpUpdatePolicy.isDue(null, 1_000))

    @Test fun `not due within a day of the last check`() {
        assertFalse(YtDlpUpdatePolicy.isDue(10_000, 10_000 + day - 1))
    }

    @Test fun `due once a day has passed`() = assertTrue(YtDlpUpdatePolicy.isDue(10_000, 10_000 + day))

    @Test fun `due if the clock went backwards`() = assertTrue(YtDlpUpdatePolicy.isDue(10_000 + day, 10_000))

    @Test fun `an update is tried after failures an old yt-dlp causes, at most hourly`() {
        val hour = 3_600_000L
        assertTrue(YtDlpUpdatePolicy.mayHelp("[youtube] abc: Unable to extract player response", null, 0))
        assertTrue(YtDlpUpdatePolicy.mayHelp("HTTP Error 403: Forbidden", 0, hour))
        assertFalse(YtDlpUpdatePolicy.mayHelp("HTTP Error 403: Forbidden", 0, hour - 1))
        assertFalse(YtDlpUpdatePolicy.mayHelp("Private video. Sign in if you've been granted access", null, 0))
        assertFalse(YtDlpUpdatePolicy.mayHelp(null, null, 0))
    }
}
