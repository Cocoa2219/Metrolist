package com.metrolist.music.ios

import com.metrolist.innertube.YouTube
import com.metrolist.music.constants.AccountChannelHandleKey
import com.metrolist.music.constants.AccountEmailKey
import com.metrolist.music.constants.AccountNameKey
import com.metrolist.music.constants.DataSyncIdKey
import com.metrolist.music.constants.InnerTubeAuthUserKey
import com.metrolist.music.constants.InnerTubeCookieKey
import com.metrolist.music.constants.VisitorDataKey
import com.metrolist.music.core.PlatformContext
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.safeDataStoreEdit
import kotlinx.coroutines.flow.first

// ponytail: session restore/login/logout for iOS, mirroring App.kt and LoginScreen.kt on Android;
// both platforms share one implementation once app startup moves to shared code.
// Brand-channel selection after login is not offered yet: the signed-in default channel is used.

private val context get() = PlatformContext.INSTANCE

/** Applies the stored account to the API client; returns the account name when signed in. */
@Throws(Throwable::class)
suspend fun restoreSession(): String? {
    val settings = context.dataStore.data.first()
    YouTube.cookie = settings[InnerTubeCookieKey]
    YouTube.dataSyncId = settings[DataSyncIdKey]
    YouTube.authUser = settings[InnerTubeAuthUserKey] ?: "0"
    YouTube.visitorData = settings[VisitorDataKey]?.takeIf { it != "null" }
        ?: YouTube.visitorData().getOrNull()?.also { fresh ->
            context.safeDataStoreEdit { it[VisitorDataKey] = fresh }
        }
    return settings[AccountNameKey]?.takeIf { settings[InnerTubeCookieKey] != null }
}

/** Validates the web session against the account endpoint and stores it; returns the account name. */
@Throws(Throwable::class)
suspend fun completeLogin(cookie: String, visitorData: String, dataSyncId: String, authUser: String): String {
    YouTube.cookie = cookie
    YouTube.visitorData = visitorData
    YouTube.dataSyncId = dataSyncId.substringBefore("||")
    YouTube.authUser = authUser.filter(Char::isDigit).ifBlank { "0" }
    val account = try {
        YouTube.accountInfo().getOrThrow()
    } catch (e: Throwable) {
        restoreSession()
        throw e
    }
    val saved = context.safeDataStoreEdit { settings ->
        settings[InnerTubeCookieKey] = cookie
        settings[VisitorDataKey] = visitorData
        settings[DataSyncIdKey] = YouTube.dataSyncId.orEmpty()
        settings[InnerTubeAuthUserKey] = YouTube.authUser
        settings[AccountNameKey] = account.name
        settings[AccountEmailKey] = account.email.orEmpty()
        settings[AccountChannelHandleKey] = account.channelHandle.orEmpty()
    }
    check(saved) { "Failed to persist account data" }
    return account.name
}

@Throws(Throwable::class)
suspend fun logout() {
    context.safeDataStoreEdit { settings ->
        settings.remove(InnerTubeCookieKey)
        settings.remove(VisitorDataKey)
        settings.remove(DataSyncIdKey)
        settings.remove(InnerTubeAuthUserKey)
        settings.remove(AccountNameKey)
        settings.remove(AccountEmailKey)
        settings.remove(AccountChannelHandleKey)
    }
    YouTube.cookie = null
    YouTube.visitorData = null
    YouTube.dataSyncId = null
    YouTube.authUser = "0"
}
