package com.metrolist.music.core

import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.CoreCrypto.CC_MD5
import platform.CoreCrypto.CC_MD5_DIGEST_LENGTH

actual fun md5Hex(text: String): String {
    // ponytail: one padding byte keeps addressOf(0) valid for empty input; the length passed excludes it.
    val bytes = text.encodeToByteArray()
    val input = bytes + 0
    val digest = UByteArray(CC_MD5_DIGEST_LENGTH)
    input.usePinned { src ->
        digest.usePinned { dst -> CC_MD5(src.addressOf(0), bytes.size.convert(), dst.addressOf(0)) }
    }
    return digest.toByteArray().toHexString()
}
