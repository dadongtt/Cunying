package com.myAllVideoBrowser.util

import com.myAllVideoBrowser.util.downloaders.super_x_downloader.HlsSegmentSources
import org.junit.Assert.*
import org.junit.Test

class HlsSourceRotationTest {
    private val key = "HLS:2"
    private val original = "https://old.test/video/2.ts?auth_key=old"
    private fun sources() = HlsSegmentSources(mapOf(key to original, "HLS:3" to "https://old.test/video/3.ts"))

    @Test fun playlistRefreshKeepsTheVerifiedOriginWhileUpdatingItsSignature() {
        val s = sources()
        s.failed(key, original)
        s.verified("HLS", "https://old.test/video/1.ts", "https://good.test/video/1.ts")
        s.refresh(mapOf(key to "https://old.test/video/2.ts?auth_key=new"))
        assertEquals("https://good.test/video/2.ts?auth_key=new", s.address(key, original))
    }

    @Test fun laterFailuresUseTheAlreadyVerifiedPoolWithoutAnotherProof() {
        val s = sources()
        s.verified("HLS", "https://old.test/video/1.ts", "https://good.test/video/1.ts")
        assertEquals(original, s.address(key, original))
        assertTrue(s.failed(key, original))
        assertEquals("https://good.test/video/2.ts?auth_key=old", s.address(key, original))
    }

    @Test fun anotherVerifiedOriginDoesNotOverwriteAnOriginWaitingToBeTried() {
        val s = sources()
        s.failed(key, original)
        s.verified("HLS", "https://old.test/video/1.ts", "https://first.test/video/1.ts")
        s.verified("HLS", "https://old.test/video/1.ts", "https://second.test/video/1.ts")
        val first = s.address(key, original)
        assertTrue(first.startsWith("https://first.test/"))
        assertTrue(s.failed(key, first))
        assertTrue(s.address(key, original).startsWith("https://second.test/"))
        assertTrue(s.failed(key, s.address(key, original)))
        assertEquals(original, s.address(key, original))
    }

    @Test fun proofCannotCrossTrackDirectoryOrDowngradeHttps() {
        val s = sources()
        s.failed(key, original)
        s.verified("HLS-Audio", "https://old.test/video/1.ts", "https://audio.test/video/1.ts")
        s.verified("HLS", "https://old.test/other/1.ts", "https://other.test/other/1.ts")
        s.verified("HLS", "https://old.test/video/1.ts", "http://unsafe.test/video/1.ts")
        assertEquals(original, s.address(key, original))
    }

    @Test fun aLateFailureCannotUndoANewerSignatureOrSourceSelection() {
        val s = sources()
        s.verified("HLS", "https://old.test/video/1.ts", "https://good.test/video/1.ts")
        s.failed(key, original)
        val before = s.address(key, original)
        s.refresh(mapOf(key to "https://old.test/video/2.ts?auth_key=fresh"))
        assertFalse(s.failed(key, before))
        assertEquals("https://good.test/video/2.ts?auth_key=fresh", s.address(key, original))
    }

    @Test fun completingASegmentDoesNotEnableFallbackForUnfailedSegments() {
        val s = sources()
        s.failed(key, original)
        s.verified("HLS", "https://old.test/video/1.ts", "https://good.test/video/1.ts")
        s.completed(key)
        assertEquals("https://old.test/video/3.ts", s.address("HLS:3", ""))
    }

    private class ForegroundServiceStartNotAllowedException : RuntimeException()
    @Test fun onlyAServiceStartRestrictionIsClassifiedForDeferredAutomaticRestart() {
        assertTrue(DownloadStartDeferrals.restricted(java.util.concurrent.ExecutionException(ForegroundServiceStartNotAllowedException())))
        assertFalse(DownloadStartDeferrals.restricted(java.io.IOException("Connection reset")))
        assertFalse(DownloadStartDeferrals.restricted(IllegalStateException("bad download state")))
        assertFalse(DownloadStartDeferrals.restricted(kotlinx.coroutines.CancellationException("paused")))
    }
}
