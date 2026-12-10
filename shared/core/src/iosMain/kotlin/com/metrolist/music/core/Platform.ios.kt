package com.metrolist.music.core

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO

actual abstract class PlatformContext private constructor() {
    companion object {
        val INSTANCE: PlatformContext = object : PlatformContext() {}
    }
}

actual val ioDispatcher: CoroutineDispatcher get() = Dispatchers.IO
