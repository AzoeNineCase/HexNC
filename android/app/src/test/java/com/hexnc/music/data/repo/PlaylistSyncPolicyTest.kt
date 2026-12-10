package com.hexnc.music.data.repo

import com.hexnc.music.data.model.Playlist
import com.hexnc.music.data.model.PlaylistSource
import com.hexnc.music.data.netease.NcPlaylist
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rules that decide when a NetEase playlist's track ids are re-read.
 *
 * These exist because the old check compared the stored `trackCount` with the remote one after the
 * remote row had already been written, so it always matched: a playlist that gained a song on the
 * phone stayed stale until the app's data was cleared. Each case here maps to a real scenario.
 */
class PlaylistSyncPolicyTest {

    private val now = 1_700_000_000_000L

    private fun remote(trackCount: Int, updateTime: Long) = NcPlaylist(
        id = 1L,
        name = "Morning",
        trackCount = trackCount,
        updateTime = updateTime,
    )

    private fun stored(trackCount: Int, updatedAt: Long, syncedAt: Long) = Playlist(
        id = "netease:1",
        name = "Morning",
        source = PlaylistSource.NETEASE,
        neteaseId = 1L,
        trackCount = trackCount,
        updatedAt = updatedAt,
        syncedAt = syncedAt,
    )

    @Test
    fun `a playlist that was never mirrored is read`() {
        assertTrue(PlaylistSyncPolicy.needsDetail(remote(10, 5_000L), null, now))
    }

    @Test
    fun `a playlist whose ids were never fetched is read even when the counts match`() {
        // `syncedAt == 0` means "we have the listing row but never reconciled its membership",
        // which is what a failed detail read leaves behind. Trusting it would keep it empty forever.
        val row = stored(trackCount = 10, updatedAt = 5_000L, syncedAt = 0L)
        assertTrue(PlaylistSyncPolicy.needsDetail(remote(10, 5_000L), row, now))
    }

    @Test
    fun `a count that grew from ten to eleven triggers a read`() {
        val row = stored(trackCount = 10, updatedAt = 5_000L, syncedAt = now - 60_000L)
        assertTrue(PlaylistSyncPolicy.needsDetail(remote(11, 5_000L), row, now))
    }

    @Test
    fun `an unchanged count with a newer remote updateTime still triggers a read`() {
        // A track swap keeps the count but bumps `updateTime`; the old check missed it completely.
        val row = stored(trackCount = 10, updatedAt = 5_000L, syncedAt = now - 60_000L)
        assertTrue(PlaylistSyncPolicy.needsDetail(remote(10, 6_000L), row, now))
    }

    @Test
    fun `a playlist that truly did not change is skipped`() {
        val row = stored(trackCount = 10, updatedAt = 5_000L, syncedAt = now - 60_000L)
        assertFalse(PlaylistSyncPolicy.needsDetail(remote(10, 5_000L), row, now))
    }

    @Test
    fun `a week old playlist is re-read even when every cheap signal matches`() {
        val row = stored(
            trackCount = 10,
            updatedAt = 5_000L,
            syncedAt = now - PlaylistSyncPolicy.FULL_RESYNC_MS,
        )
        assertTrue(PlaylistSyncPolicy.needsDetail(remote(10, 5_000L), row, now))
    }

    @Test
    fun `without a remote updateTime an old playlist is polled`() {
        val row = stored(
            trackCount = 10,
            updatedAt = 0L,
            syncedAt = now - PlaylistSyncPolicy.STALE_SYNC_MS,
        )
        assertTrue(PlaylistSyncPolicy.needsDetail(remote(10, 0L), row, now))
    }

    @Test
    fun `without a remote updateTime a freshly synced playlist is not polled repeatedly`() {
        val row = stored(
            trackCount = 10,
            updatedAt = 0L,
            syncedAt = now - PlaylistSyncPolicy.STALE_SYNC_MS / 2,
        )
        assertFalse(PlaylistSyncPolicy.needsDetail(remote(10, 0L), row, now))
    }
}