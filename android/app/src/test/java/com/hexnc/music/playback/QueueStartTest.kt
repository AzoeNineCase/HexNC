package com.hexnc.music.playback

import com.hexnc.music.data.model.Song
import com.hexnc.music.data.model.SongSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QueueStartTest {
    private fun songs(count: Int): List<Song> = (0 until count).map { index ->
        Song(id = "song-$index", title = "Track $index", source = SongSource.LOCAL)
    }

    private fun ids(songs: List<Song>): Set<String> = songs.map { it.id }.toSet()

    @Test
    fun startsAtTheTappedTrackWhenEverythingIsPlayable() {
        val all = songs(10)
        assertEquals("song-6", QueueStart.nearestSurvivingId(all, 6, ids(all)))
    }

    @Test
    fun fallsForwardWhenTheTappedTrackWasFilteredOut() {
        val all = songs(10)
        val playable = ids(all) - setOf("song-6", "song-7")
        assertEquals("song-8", QueueStart.nearestSurvivingId(all, 6, playable))
    }

    @Test
    fun fallsBackwardWhenTheLastTracksWereAllFilteredOut() {
        val all = songs(10)
        val playable = ids(all) - setOf("song-8", "song-9")
        assertEquals("song-7", QueueStart.nearestSurvivingId(all, 9, playable))
    }

    @Test
    fun returnsNullWhenNothingSurvived() {
        val all = songs(4)
        assertNull(QueueStart.nearestSurvivingId(all, 2, emptySet()))
    }

    @Test
    fun clampsAnOutOfRangeIndexInsteadOfThrowing() {
        val all = songs(5)
        val playable = ids(all)
        assertEquals("song-0", QueueStart.nearestSurvivingId(all, -3, playable))
        assertEquals("song-4", QueueStart.nearestSurvivingId(all, 99, playable))
    }

    @Test
    fun returnsNullForAnEmptyQueue() {
        assertNull(QueueStart.nearestSurvivingId(emptyList(), 0, setOf("song-0")))
    }
}