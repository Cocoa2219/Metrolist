/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.connect

import platform.Network._nw_content_context_default_message
import kotlin.test.Test
import kotlin.test.assertNotNull

// Temporary control for the Connect crash: the old send path read this global into Kotlin. If this aborts
// the test run, the simulator reproduces the crash and the loopback test passing proves the fix.
class DefaultMessageContextControlTest {
    @Test
    fun readsTheDefaultMessageContext() {
        assertNotNull(_nw_content_context_default_message)
    }
}
