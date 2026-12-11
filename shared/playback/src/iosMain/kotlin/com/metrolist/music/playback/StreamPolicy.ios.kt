package com.metrolist.music.playback

import com.metrolist.innertubex.extraction.AudioQuality as InnerTubeXAudioQuality
import com.metrolist.music.constants.AudioQuality

// AVPlayer cannot decode the Opus/WebM streams the other qualities select, so iOS always asks for AAC in MP4.
actual fun streamAudioQuality(
    userSetting: AudioQuality,
    isMetered: Boolean,
): InnerTubeXAudioQuality = InnerTubeXAudioQuality.MP4
