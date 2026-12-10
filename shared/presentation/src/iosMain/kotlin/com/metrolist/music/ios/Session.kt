package com.metrolist.music.ios

import com.metrolist.music.core.PlatformContext
import com.metrolist.music.utils.LoginChannel
import com.metrolist.music.utils.completeLogin
import com.metrolist.music.utils.logout
import com.metrolist.music.utils.restoreSession

// The shared session functions, without the context parameter Swift has no use for.

private val context get() = PlatformContext.INSTANCE

@Throws(Throwable::class)
suspend fun restoreSession(): String? = restoreSession(context)

@Throws(Throwable::class)
suspend fun loginChannels(cookie: String, visitorData: String, dataSyncId: String, authUser: String): List<LoginChannel> =
    com.metrolist.music.utils.loginChannels(cookie, visitorData, dataSyncId, authUser)

@Throws(Throwable::class)
suspend fun completeLogin(cookie: String, visitorData: String, dataSyncId: String, authUser: String): String =
    completeLogin(context, cookie, visitorData, dataSyncId, authUser)

@Throws(Throwable::class)
suspend fun logout() {
    logout(context)
}
