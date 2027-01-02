package com.metrolist.music.core

import kotlin.math.roundToLong

/** `%0<length>d`. */
fun Long.padZero(length: Int): String = toString().padStart(length, '0')

fun Int.padZero(length: Int): String = toString().padStart(length, '0')

/** `%0<width>.<decimals>f` for non-negative values. */
fun Double.toFixed(decimals: Int, width: Int = 0): String {
    var scale = 1L
    repeat(decimals) { scale *= 10 }
    val scaled = (this * scale).roundToLong()
    val text = if (decimals == 0) "$scaled" else "${scaled / scale}.${(scaled % scale).padZero(decimals)}"
    return text.padStart(width, '0')
}
