/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.screens.wrapped

import org.koin.core.context.GlobalContext
import android.content.Context
import androidx.compose.runtime.compositionLocalOf
import com.metrolist.music.db.DatabaseDao

internal val LocalWrappedManager = compositionLocalOf<WrappedManager> { error("No WrappedManager found!") }

internal fun provideWrappedManager(context: Context): WrappedManager {
    return WrappedManager(
        databaseDao = GlobalContext.get().get(),
        context = context.applicationContext
    )
}
