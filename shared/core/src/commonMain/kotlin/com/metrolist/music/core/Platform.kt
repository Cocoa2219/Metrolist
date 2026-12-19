package com.metrolist.music.core

import kotlinx.coroutines.CoroutineDispatcher

/** Android's `Context`; a placeholder on iOS, so shared signatures keep the parameter Android needs. */
expect abstract class PlatformContext

/** `Dispatchers.IO`, which common code can't name. */
expect val ioDispatcher: CoroutineDispatcher
