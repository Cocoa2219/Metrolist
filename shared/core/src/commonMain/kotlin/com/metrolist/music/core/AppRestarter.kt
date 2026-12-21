package com.metrolist.music.core

/**
 * Makes the app start over so that freshly stored credentials or data take effect.
 * Android relaunches the process; a platform that cannot relaunch itself re-initialises in place.
 */
fun interface AppRestarter {
    fun restart()
}
