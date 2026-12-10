package com.hexnc.music.data.repo

import android.content.Context
import com.hexnc.music.data.db.HexNCDatabase
import com.hexnc.music.data.db.LyricDao
import com.hexnc.music.data.db.PlaylistDao
import com.hexnc.music.data.db.SongDao
import com.hexnc.music.data.local.CoverStore
import com.hexnc.music.data.local.LocalScanner
import com.hexnc.music.data.local.ScannedFolder
import com.hexnc.music.data.model.SongSource
import java.io.File
import java.nio.charset.Charset
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * End-to-end cover for the local lyric import: a folder is scanned, the songs are written to a real
 * database, and the paired `.lrc` sheets must end up stored against those very rows.
 *
 * The bug this pins was invisible in unit isolation: the scanner happily returned `song.id → text`,
 * the repository happily stored whatever keys it was handed, but the two halves were asked in an
 * order where the ids did not describe the same rows. Anything that only exercises one of them
 * passes while the product imports nothing, so this test drags the database into it.
 */
class LocalLyricImportTest {

    private lateinit var root: File
    private lateinit var context: Context
    private lateinit var database: HexNCDatabase
    private lateinit var repository: LibraryRepository
    private lateinit var scanner: LocalScanner

    @Before
    fun setUp() {
        root = File.createTempFile("hexnc-lyric-import", "").let { file ->
            file.delete()
            file.mkdirs()
            file
        }
        context = Context(root)
        database = HexNCDatabase(context)
        repository = LibraryRepository(
            songs = SongDao(database),
            playlists = PlaylistDao(database),
            lyrics = LyricDao(database),
            covers = CoverStore(context),
        )
        scanner = LocalScanner(context)
    }

    @After
    fun tearDown() {
        runCatching { database.close() }
        root.deleteRecursively()
    }

    @Test
    fun `a scanned folder imports the sidecar lyrics it paired`() = runBlocking {
        val folder = File(root, "Album").apply { mkdirs() }
        writeWav(File(folder, "01 - Song.wav"))
        File(folder, "01 - Song.lrc").writeText(
            """
            [00:01.00]first line
            [00:03.50]second line
            """.trimIndent(),
            Charsets.UTF_8,
        )

        val scanned: ScannedFolder = scanner.scanFolder(folder)
        assertEquals(1, scanned.songs.size)
        assertEquals(1, scanned.lyrics.size)

        val song = scanned.songs.single()
        assertEquals("the scan pairs by song id", setOf(song.id), scanned.lyrics.keys)

        assertEquals(1, repository.addSongs(scanned.songs))
        assertEquals(1, repository.importLyricTexts(scanned.lyrics))
        assertTrue(repository.hasLyrics(song.id))
        assertEquals(2, repository.lyricsFor(song.id)?.lines?.size)
    }

    @Test
    fun `re-scanning the same folder neither duplicates nor loses the sheet`() = runBlocking {
        val folder = File(root, "Album").apply { mkdirs() }
        writeWav(File(folder, "01 - Song.wav"))
        File(folder, "01 - Song.lrc").writeText("[00:02.00]only line", Charsets.UTF_8)

        val first = scanner.scanFolder(folder)
        assertEquals(1, repository.addSongs(first.songs))
        assertEquals(1, repository.importLyricTexts(first.lyrics))

        // The same scan again: upsertAll touches the catalogue columns only, so the sheet survives.
        val second = scanner.scanFolder(folder)
        assertEquals(0, repository.addSongs(second.songs))
        assertEquals(1, repository.importLyricTexts(second.lyrics))
        assertTrue(repository.hasLyrics(second.songs.single().id))

        val stored = repository.lyricsFor(second.songs.single().id)
        assertEquals(1, stored?.lines?.size)
    }

    @Test
    fun `a gb18030 sidecar decodes instead of importing as mojibake`() = runBlocking {
        val folder = File(root, "Album").apply { mkdirs() }
        writeWav(File(folder, "02 - Chinese.wav"))
        File(folder, "02 - Chinese.lrc")
            .writeBytes("[00:01.00]夜色温柔\n".toByteArray(Charset.forName("GB18030")))

        val scanned = scanner.scanFolder(folder)
        assertEquals(1, repository.addSongs(scanned.songs))
        assertEquals(1, repository.importLyricTexts(scanned.lyrics))

        val text = repository.lyricsFor(scanned.songs.single().id)?.lines?.single()?.text
        assertEquals("夜色温柔", text)
    }

    @Test
    fun `songs imported without a sidecar are reported as missing and picked up later`() = runBlocking {
        val folder = File(root, "Album").apply { mkdirs() }
        writeWav(File(folder, "03 - Song.wav"))

        val scanned = scanner.scanFolder(folder)
        assertEquals(1, repository.addSongs(scanned.songs))
        assertTrue(scanned.lyrics.isEmpty())

        val missing = repository.localSongsMissingLyrics()
        assertEquals(1, missing.size)
        assertEquals(SongSource.LOCAL, missing.single().source)

        // The user drops the sheet in afterwards; the repair pass has to find it by that same id.
        File(folder, "03 - Song.lrc").writeText("[00:01.00]added later", Charsets.UTF_8)
        val repaired = scanner.lyricsFor(missing)
        assertEquals(setOf(missing.single().id), repaired.keys)
        assertEquals(1, repository.importLyricTexts(repaired))
        assertTrue(repository.hasLyrics(missing.single().id))
        assertTrue(repository.localSongsMissingLyrics().isEmpty())
    }

    @Test
    fun `a deleted sheet is not resurrected by a later scan`() = runBlocking {
        val folder = File(root, "Album").apply { mkdirs() }
        writeWav(File(folder, "04 - Song.wav"))
        File(folder, "04 - Song.lrc").writeText("[00:01.00]sheet", Charsets.UTF_8)

        val scanned = scanner.scanFolder(folder)
        repository.addSongs(scanned.songs)
        val songId = scanned.songs.single().id
        assertEquals(1, repository.importLyricTexts(scanned.lyrics))
        assertTrue(repository.hasLyrics(songId))

        repository.deleteLyrics(songId)
        assertFalse(repository.hasLyrics(songId))

        assertEquals(0, repository.importLyricTexts(scanned.lyrics))
        assertFalse(repository.hasLyrics(songId))
    }

    @Test
    fun `a sheet in a lyrics subfolder is found for an already imported track`() = runBlocking {
        val folder = File(root, "Album").apply { mkdirs() }
        writeWav(File(folder, "05 - Song.wav"))
        val sheets = File(folder, "lyrics").apply { mkdirs() }
        File(sheets, "05 - Song.lrc").writeText("[00:01.00]subfolder", Charsets.UTF_8)

        val scanned = scanner.scanFolder(folder)
        repository.addSongs(scanned.songs)
        val song = scanned.songs.single()

        // The repair pass does not get the scan's sidecar map, only the rows, so it has to walk the
        // folder itself — and it has to know that `lyrics/` is part of the usual album layout.
        val repaired = scanner.lyricsFor(listOf(song))
        assertEquals(1, repository.importLyricTexts(repaired))
        assertEquals("subfolder", repository.lyricsFor(song.id)?.lines?.single()?.text)
    }

    @Test
    fun `a sheet named after the tags, not the file, still pairs`() = runBlocking {
        val folder = File(root, "Album").apply { mkdirs() }
        writeWav(File(folder, "01 - Running In The Dark.wav"))
        File(folder, "MONKEY MAJIK - Running In The Dark.lrc")
            .writeText("[00:01.00]tag named", Charsets.UTF_8)

        val scanned = scanner.scanFolder(folder)
        repository.addSongs(scanned.songs)
        val tagged = scanned.songs.single().copy(
            title = "Running In The Dark",
            artist = "MONKEY MAJIK",
        )

        val repaired = scanner.lyricsFor(listOf(tagged))
        assertEquals(1, repository.importLyricTexts(repaired))
        assertEquals("tag named", repository.lyricsFor(tagged.id)?.lines?.single()?.text)
    }

    @Test
    fun `a sheet with a decorated title pairs by its normalised name`() = runBlocking {
        val folder = File(root, "Album").apply { mkdirs() }
        writeWav(File(folder, "06 - Song.wav"))
        File(folder, "Song（TV size）.lrc").writeText("[00:01.00]decorated", Charsets.UTF_8)

        val scanned = scanner.scanFolder(folder)
        repository.addSongs(scanned.songs)
        val song = scanned.songs.single().copy(title = "Song TV size")

        val repaired = scanner.lyricsFor(listOf(song))
        assertEquals(1, repository.importLyricTexts(repaired))
        assertEquals("decorated", repository.lyricsFor(song.id)?.lines?.single()?.text)
    }

    /** A minimal 8 kHz mono PCM WAV: enough for the scanner to read tags and measure a duration. */
    private fun writeWav(file: File) {
        val sampleRate = 8_000
        val frames = 400
        val data = ByteArray(frames * 2)
        for (i in 0 until frames) {
            val value = (Math.sin(2.0 * Math.PI * 440.0 * i / sampleRate) * 8_000).toInt().toShort()
            data[i * 2] = (value.toInt() and 0xFF).toByte()
            data[i * 2 + 1] = ((value.toInt() shr 8) and 0xFF).toByte()
        }
        val header = java.io.ByteArrayOutputStream()
        fun ascii(text: String) = header.write(text.toByteArray(Charsets.US_ASCII))
        fun int32(value: Int) {
            header.write(value and 0xFF)
            header.write((value shr 8) and 0xFF)
            header.write((value shr 16) and 0xFF)
            header.write((value shr 24) and 0xFF)
        }
        fun int16(value: Int) {
            header.write(value and 0xFF)
            header.write((value shr 8) and 0xFF)
        }
        ascii("RIFF")
        int32(36 + data.size)
        ascii("WAVE")
        ascii("fmt ")
        int32(16)
        int16(1)
        int16(1)
        int32(sampleRate)
        int32(sampleRate * 2)
        int16(2)
        int16(16)
        ascii("data")
        int32(data.size)
        file.writeBytes(header.toByteArray() + data)
    }
}