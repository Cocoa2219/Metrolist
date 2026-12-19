package com.metrolist.paxsenix

import co.touchlab.kermit.Logger
import com.metrolist.music.core.PlatformContext

internal actual fun appVersionName(context: PlatformContext): String =
    try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
            ?: "Unknown"
    } catch (e: Exception) {
        Logger.e("Failed to get app version", e)
        "Unknown"
    }
