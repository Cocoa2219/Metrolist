package com.metrolist.music.ios

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LinksTest {
    @Test
    fun recognisesEveryKind() {
        assertEquals(LinkTarget(LinkKind.SONG, "dQw4w9WgXcQ"), parseLink("https://music.youtube.com/watch?v=dQw4w9WgXcQ&list=RDAMVM"))
        assertEquals(LinkTarget(LinkKind.SONG, "dQw4w9WgXcQ"), parseLink("Listen to this https://youtu.be/dQw4w9WgXcQ?si=x"))
        assertEquals(LinkTarget(LinkKind.ALBUM, "MPREb_abc"), parseLink("https://music.youtube.com/browse/MPREb_abc"))
        assertEquals(LinkTarget(LinkKind.ALBUM, "OLAK5uy_abc"), parseLink("https://music.youtube.com/playlist?list=OLAK5uy_abc"))
        assertEquals(LinkTarget(LinkKind.PLAYLIST, "PLabc"), parseLink("https://www.youtube.com/playlist?si=1&list=PLabc"))
        assertEquals(LinkTarget(LinkKind.ARTIST, "UCabc"), parseLink("https://music.youtube.com/channel/UCabc"))
        assertEquals(LinkTarget(LinkKind.ROOM, "AB12CD"), parseLink("https://metrolist.cc/listen?code=ab12cd"))
        assertEquals(LinkTarget(LinkKind.ROOM, "AB12CD"), parseLink("metrolist://listen/AB12CD"))
        assertNull(parseLink("never gonna give you up"))
    }
}
