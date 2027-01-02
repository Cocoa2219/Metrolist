package com.metrolist.music.lyrics

import com.metrolist.music.core.PlatformContext
import com.mocharealm.accompanist.lyrics.phonetics.IosBundlePackLoader
import com.mocharealm.accompanist.lyrics.phonetics.PackLoader
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSMakeRange
import platform.Foundation.NSRegularExpression
import platform.Foundation.NSString
import platform.Foundation.firstMatchInString
import platform.Foundation.stringByApplyingTransform

internal actual fun platformPackLoader(context: PlatformContext): PackLoader = IosBundlePackLoader()

@Suppress("CAST_NEVER_SUCCEEDS")
internal actual fun icuHangulToLatin(text: String): String? =
    (text as NSString).stringByApplyingTransform("Hangul-Latin; Latin-ASCII", reverse = false)

@OptIn(ExperimentalForeignApi::class)
private val nonLatinLetter = NSRegularExpression.regularExpressionWithPattern("[\\p{L}--\\p{Latin}]", 0u, null)

@OptIn(ExperimentalForeignApi::class)
internal actual fun hasNonLatinLetters(text: String): Boolean =
    nonLatinLetter?.firstMatchInString(text, options = 0u, range = NSMakeRange(0u, text.length.toULong())) != null
