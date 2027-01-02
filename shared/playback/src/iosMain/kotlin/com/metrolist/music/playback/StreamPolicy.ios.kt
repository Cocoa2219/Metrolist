package com.metrolist.music.playback

import androidx.datastore.preferences.core.stringPreferencesKey
import com.metrolist.innertubex.extraction.AudioQuality as InnerTubeXAudioQuality
import com.metrolist.music.constants.AudioQuality

// AVPlayer cannot open the WebM the other qualities select, so this asks for AAC in MP4: downloads and the fallback use it.
// Streaming may still play Opus, rewrapped into CAF by IosOpusStream.
actual fun streamAudioQuality(
    userSetting: AudioQuality,
    isMetered: Boolean,
): InnerTubeXAudioQuality = InnerTubeXAudioQuality.MP4

/** iOS only: the AudioQuality name downloads are fetched at. Android downloads follow AudioQualityKey. */
val DownloadAudioQualityKey = stringPreferencesKey("downloadAudioQuality")
