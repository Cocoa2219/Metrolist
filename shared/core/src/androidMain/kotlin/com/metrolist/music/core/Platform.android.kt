package com.metrolist.music.core

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

actual typealias PlatformContext = android.content.Context

actual val ioDispatcher: CoroutineDispatcher get() = Dispatchers.IO
