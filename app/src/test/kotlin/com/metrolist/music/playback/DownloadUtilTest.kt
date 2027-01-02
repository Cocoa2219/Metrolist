package com.metrolist.music.playback

import androidx.media3.exoplayer.offline.Download
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadUtilTest {
    @Test
    fun `completed downloads are not prepared again`() {
        assertFalse(shouldPrepareDownload(Download.STATE_COMPLETED))
        assertTrue(shouldPrepareDownload(Download.STATE_FAILED))
        assertTrue(shouldPrepareDownload(null))
    }

    @Test
    fun `media3 download states map to the common enum`() {
        assertEquals(DownloadState.QUEUED, downloadStateOf(Download.STATE_QUEUED))
        assertEquals(DownloadState.DOWNLOADING, downloadStateOf(Download.STATE_DOWNLOADING))
        assertEquals(DownloadState.COMPLETED, downloadStateOf(Download.STATE_COMPLETED))
        assertEquals(DownloadState.STOPPED, downloadStateOf(Download.STATE_STOPPED))
        assertEquals(DownloadState.FAILED, downloadStateOf(Download.STATE_FAILED))
        assertEquals(DownloadState.REMOVING, downloadStateOf(Download.STATE_REMOVING))
        assertEquals(DownloadState.QUEUED, downloadStateOf(Download.STATE_RESTARTING))
    }
}
