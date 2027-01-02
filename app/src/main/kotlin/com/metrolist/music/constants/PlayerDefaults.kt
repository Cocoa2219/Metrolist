/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.constants

import android.os.Build

/** The richest background this Android version can draw; iOS starts with the same one. */
val DefaultPlayerBackgroundStyle =
    when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> PlayerBackgroundStyle.DYNAMIC
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> PlayerBackgroundStyle.BLUR
        else -> PlayerBackgroundStyle.GRADIENT
    }
