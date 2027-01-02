package com.metrolist.music.playback

import com.metrolist.innertubex.extraction.AudioQuality as InnerTubeXAudioQuality
import com.metrolist.music.constants.AudioQuality
import com.metrolist.music.constants.toInnerTubeX

actual fun streamAudioQuality(
    userSetting: AudioQuality,
    isMetered: Boolean,
): InnerTubeXAudioQuality = userSetting.toInnerTubeX(isMetered)
