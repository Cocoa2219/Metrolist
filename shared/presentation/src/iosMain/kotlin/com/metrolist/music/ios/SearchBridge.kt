package com.metrolist.music.ios

import com.metrolist.innertube.YouTube
import com.metrolist.innertube.pages.SearchSummary

// ponytail: plain suspend bridge for the first iOS screen; replaced by shared state holders in the presentation phase.
@Throws(Throwable::class)
suspend fun searchSummary(query: String): List<SearchSummary> = YouTube.searchSummary(query).getOrThrow().summaries
