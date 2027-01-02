package com.metrolist.music.playback.alarm

import com.metrolist.music.core.currentTimeMillis
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MusicAlarmEntryTest {
    private val entry = MusicAlarmEntry("a-1", true, 6, 45, "PL\"x", randomSong = true, nextTriggerAt = 1_700_000_000_000L)

    @Test
    fun `serialize keeps the stored wire format`() {
        assertEquals(
            """[{"id":"a-1","enabled":true,"hour":6,"minute":45,"playlistId":"PL\"x","randomSong":true,"nextTriggerAt":1700000000000}]""",
            serializeAlarms(listOf(entry)),
        )
        assertEquals("[]", serializeAlarms(emptyList()))
    }

    @Test
    fun `parse round trips`() {
        assertEquals(listOf(entry, entry.copy(id = "b")), parseAlarms(serializeAlarms(listOf(entry, entry.copy(id = "b")))))
    }

    @Test
    fun `parse applies defaults and clamps and skips non objects`() {
        val parsed = parseAlarms("""[{"hour":99,"minute":-3}, 5, {"id":"x","hour":"8","enabled":"false","playlistId":"p"}]""")
        assertEquals(2, parsed?.size)
        val first = parsed.orEmpty()[0]
        assertTrue(first.id.isNotBlank())
        assertEquals(MusicAlarmEntry("", true, 23, 0, "", false, -1L), first.copy(id = ""))
        assertEquals(MusicAlarmEntry("x", false, 8, 0, "p", false, -1L), parsed.orEmpty()[1])
    }

    @Test
    fun `parse rejects what is not an array`() {
        assertNull(parseAlarms("{}"))
        assertNull(parseAlarms("not json"))
    }

    @Test
    fun `next trigger is within the coming day`() {
        val now = currentTimeMillis()
        val next = nextTriggerMillis(7, 30)
        // 25 hours covers a day lengthened by a clock change
        assertTrue(next > now && next <= now + 25 * 3_600_000L)
        assertEquals(0L, next % 60_000L)
    }
}
