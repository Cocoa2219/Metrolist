package com.metrolist.music.ios

import okio.FileSystem
import okio.Path.Companion.toPath
import okio.openZip
import kotlin.test.Test
import kotlin.test.assertContentEquals

class BackupZipTest {
    @Test
    fun writtenZipReadsBack() {
        val target = (FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "backup-zip-test.backup").toString().toPath()
        val entries = listOf(
            "settings.preferences_pb" to ByteArray(0),
            "song.db" to ByteArray(70_000) { (it * 31).toByte() },
            "artist_name_aliases.json" to "{\"a\":\"b\"}".encodeToByteArray(),
        )
        writeStoredZip(target, entries)
        val zip = FileSystem.SYSTEM.openZip(target)
        for ((name, bytes) in entries) {
            assertContentEquals(bytes, zip.read(name.toPath()) { readByteArray() }, name)
        }
        FileSystem.SYSTEM.delete(target)
    }
}
