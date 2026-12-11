package com.metrolist.music.playback

import platform.Foundation.NSUserDefaults

/** Whether the app shows the built-in sample catalogue, playing 30-second previews, instead of the live service. */
object SampleMode {
    private const val KEY = "useSampleData"
    private var cached: Boolean? = null

    var isEnabled: Boolean
        get() =
            cached ?: NSUserDefaults.standardUserDefaults.let { defaults ->
                // On until the user turns it off.
                (defaults.objectForKey(KEY) == null || defaults.boolForKey(KEY)).also { cached = it }
            }
        set(value) {
            if (value == isEnabled) return
            // The queue belongs to the mode it was built in.
            IosPlayer.stop()
            cached = value
            NSUserDefaults.standardUserDefaults.setBool(value, KEY)
        }
}
