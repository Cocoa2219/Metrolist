package com.metrolist.music.ios

import com.metrolist.innertube.YouTube
import com.metrolist.music.core.PlatformContext
import com.metrolist.music.utils.LoginChannel
import com.metrolist.music.utils.completeLogin
import com.metrolist.music.utils.initializeSettings
import com.metrolist.music.utils.logout
import com.metrolist.music.utils.observeSettings
import com.metrolist.music.utils.restoreSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import platform.Foundation.NSBundle

// The shared session functions, without the context parameter Swift has no use for.

private val context get() = PlatformContext.INSTANCE

private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

/** A value the build wrote into Info.plist; empty when the build was given none (see iosApp/scripts/pregen.sh). */
private fun buildSetting(name: String): String = (NSBundle.mainBundle.objectForInfoDictionaryKey(name) as? String).orEmpty()

/**
 * Applies the stored settings to the API clients and keeps them in step; call once at launch.
 * [conjunction] is the localized "and" that joins artist names.
 */
@Throws(Throwable::class)
suspend fun startSettingsSync(conjunction: String) {
    initializeSettings(
        context,
        lastFmApiKey = buildSetting("LastFMApiKey"),
        lastFmSecret = buildSetting("LastFMSecret"),
        artistConjunctions = listOf(conjunction),
    )
    observeSettings(context, applicationScope, onInvalidCookie = { logout(context) })
}

/** Never waits for the network: the launch screen goes straight to Home, and startSettingsSync fetches missing visitor data. */
@Throws(Throwable::class)
suspend fun restoreSession(): String? = restoreSession(context, fetchVisitorData = false).also { startAccountSync() }

@Throws(Throwable::class)
suspend fun loginChannels(cookie: String, visitorData: String, dataSyncId: String, authUser: String): List<LoginChannel> =
    com.metrolist.music.utils.loginChannels(cookie, visitorData, dataSyncId, authUser)

/** The login sheet runs the first sync itself, so that it can show its steps. */
@Throws(Throwable::class)
suspend fun completeLogin(cookie: String, visitorData: String, dataSyncId: String, authUser: String): String =
    completeLogin(context, cookie, visitorData, dataSyncId, authUser)

/** The stored session's cookie, for the login web view to switch channel in; null when signed out. */
fun sessionCookie(): String? = YouTube.cookie

/** The account's picture; [expired] when YouTube answers without an account, which a network failure never does. */
class AccountProfile(val photo: String?, val expired: Boolean)

@Throws(Throwable::class)
suspend fun accountProfile(): AccountProfile =
    YouTube.accountInfo().fold(
        onSuccess = { AccountProfile(it.thumbnailUrl, expired = false) },
        // accountInfo reads the active account header with `!!` and `actions[0]`.
        onFailure = { AccountProfile(null, expired = it is NullPointerException || it is IndexOutOfBoundsException) },
    )

@Throws(Throwable::class)
suspend fun logout() {
    logout(context)
    SharedDependencies.syncUtils.clearSyncSnapshots()
}
