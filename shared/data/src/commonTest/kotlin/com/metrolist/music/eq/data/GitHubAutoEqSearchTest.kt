package com.metrolist.music.eq.data

import io.ktor.http.Url
import kotlin.test.Test
import kotlin.test.assertEquals

class GitHubAutoEqSearchTest {
    // Expected values are what java.net.URLEncoder.encode(segment, "UTF-8").replace("+", "%20") produces.
    @Test
    fun encodesPathSegmentsLikeUrlEncoder() {
        assertEquals(
            "results/oratory1990/Bruel%20%26%20Kjaer%205128%20over-ear/Sony%20WH-1000XM4%20%28ANC%20On%29/a_b.c*d%2B%7E",
            "results/oratory1990/Bruel & Kjaer 5128 over-ear/Sony WH-1000XM4 (ANC On)/a_b.c*d+~".encodePathSegments(),
        )
        assertEquals("Br%C3%BCel%20%E2%82%AC", "Brüel €".encodePathSegments())
    }

    @Test
    fun ktorSendsTheEncodedPathUnchanged() {
        val url = "https://raw.githubusercontent.com/o/r/master/" + "a b/c (d) & e*~.txt".encodePathSegments()
        assertEquals(url, Url(url).toString())
    }
}
