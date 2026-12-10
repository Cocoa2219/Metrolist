package com.metrolist.music.core

import java.security.MessageDigest

actual fun md5Hex(text: String): String =
    MessageDigest.getInstance("MD5").digest(text.toByteArray()).toHexString()
