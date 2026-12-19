package com.metrolist.paxsenix

import com.metrolist.music.core.PlatformContext
import platform.Foundation.NSBundle

internal actual fun appVersionName(context: PlatformContext): String =
    NSBundle.mainBundle.objectForInfoDictionaryKey("CFBundleShortVersionString") as? String ?: "Unknown"
