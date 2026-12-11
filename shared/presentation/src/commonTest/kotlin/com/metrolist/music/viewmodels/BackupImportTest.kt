package com.metrolist.music.viewmodels

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BackupImportTest {
    @Test
    fun `csv line keeps quoted commas and trims quotes`() {
        assertEquals(
            listOf("Hello, World", "Artist", ""),
            parseCsvLine(""""Hello, World", Artist ,"""),
        )
    }

    @Test
    fun `csv preview takes six rows and detects the header`() {
        val state = previewCsv(List(8) { "a$it,b$it" })
        assertEquals(6, state.previewRows.size)
        assertEquals(listOf("a0", "b0"), state.previewRows.first())
        assertTrue(state.hasHeader)
        assertEquals(CsvImportState(hasHeader = false), previewCsv(emptyList()))
    }

    @Test
    fun `csv playlist skips the header and incomplete rows and splits artists`() {
        val progress = mutableListOf<Int>()
        var lastLog = emptyList<ConvertedSongLog>()
        val songs = parseCsvPlaylist(
            lines = listOf("Artist,Title", "\"A; B\",Song 1", "OnlyArtist", ",NoArtist", "C,Song 2"),
            columnMapping = CsvImportState(),
            onProgress = { progress += it },
            onLogUpdate = { lastLog = it },
        )
        assertEquals(listOf("Song 1", "Song 2"), songs.map { it.song.title })
        assertEquals(listOf("A", "B"), songs.first().artists.map { it.name })
        assertEquals(listOf(25, 50, 75, 100), progress)
        assertEquals(listOf(ConvertedSongLog("Song 2", "C"), ConvertedSongLog("Song 1", "A, B")), lastLog)
    }

    @Test
    fun `m3u playlist needs the header and reads artist and title`() {
        val entry = "#EXTINF:123,A;B - Song"
        assertTrue(parseM3uPlaylist(listOf(entry)).isEmpty())
        val song = parseM3uPlaylist(listOf("#EXTM3U", entry, "file.mp3")).single()
        assertEquals("Song", song.song.title)
        assertEquals(listOf("A", "B"), song.artists.map { it.name })
    }
}
