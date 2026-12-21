package com.metrolist.music.playback

import com.metrolist.innertubex.extraction.AudioQuality as InnerTubeXAudioQuality
import com.metrolist.music.constants.AudioQuality

/** The audio quality to request from InnerTubeX for the user's setting; each platform asks for what its player can decode. */
expect fun streamAudioQuality(
    userSetting: AudioQuality,
    isMetered: Boolean,
): InnerTubeXAudioQuality
