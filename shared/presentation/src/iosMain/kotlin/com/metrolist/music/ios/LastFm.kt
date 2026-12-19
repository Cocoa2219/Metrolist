package com.metrolist.music.ios

import com.metrolist.lastfm.LastFM
import com.metrolist.music.constants.LastFMSessionKey
import com.metrolist.music.constants.LastFMUsernameKey
import com.metrolist.music.core.PlatformContext
import com.metrolist.music.utils.safeDataStoreEdit

// The Last.fm account. Its options are settings ([BoolSetting], [IntSetting], [FloatSetting]); the
// scrobbling itself is done by the player.

/** False in a build that was given no Last.fm API key and secret: nothing on the Last.fm page can work then. */
fun lastFmHasKeys(): Boolean = LastFM.isInitialized()

/**
 * Logs in to Last.fm and stores the session, after which [TextSetting.LASTFM_USERNAME] holds the name.
 * Returns null on success and otherwise the message to show (in English, as on Android).
 */
@Throws(Throwable::class)
suspend fun lastFmLogin(username: String, password: String): String? {
    val session =
        LastFM.getMobileSession(username, password).getOrElse { error ->
            return when ((error as? LastFM.LastFmException)?.code) {
                null -> "Network error. Please check your connection."
                4 -> "Invalid username or password"
                6 -> "Invalid parameters"
                9 -> "Invalid session key"
                10 -> "Invalid API key"
                13 -> "Invalid method signature"
                14 -> "Unauthorized token"
                15 -> "Service temporarily unavailable"
                else -> "Login failed: ${error.message}"
            }
        }.session
    val saved =
        PlatformContext.INSTANCE.safeDataStoreEdit {
            it[LastFMUsernameKey] = session.name
            it[LastFMSessionKey] = session.key
        }
    if (!saved) return "Unexpected error occurred"
    LastFM.sessionKey = session.key
    return null
}

@Throws(Throwable::class)
suspend fun lastFmLogout() {
    PlatformContext.INSTANCE.safeDataStoreEdit {
        it.remove(LastFMUsernameKey)
        it.remove(LastFMSessionKey)
    }
}
