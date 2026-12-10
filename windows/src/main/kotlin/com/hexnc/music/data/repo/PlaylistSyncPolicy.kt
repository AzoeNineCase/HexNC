package com.hexnc.music.data.repo

import com.hexnc.music.data.model.Playlist
import com.hexnc.music.data.netease.NcPlaylist

/**
 * Decides whether a NetEase playlist's `trackIds` have to be re-read from the service.
 *
 * Why this is its own object: the previous check compared the stored `trackCount` against the
 * remote one *after* the remote row had already been written, so the two always matched and every
 * playlist was skipped forever after its first sync — adding songs on the phone only showed up
 * after clearing the app's data. The comparison now runs against a snapshot taken before any
 * write, and these rules are exercised directly by `PlaylistSyncPolicyTest`.
 */
internal object PlaylistSyncPolicy {

    /**
     * How often a playlist is re-read when the service gives no usable `updateTime`.
     *
     * `/api/user/playlist` does report `updateTime` today, but it is documented as optional and
     * older cached responses carry `0`; without this fallback such a playlist would never refresh.
     */
    const val STALE_SYNC_MS = 10L * 60L * 1000L

    /**
     * A playlist is re-read in full once a week even when every cheap signal says "unchanged".
     *
     * The cheap signals are hints, not proof: a track swap that keeps the count and does not bump
     * `updateTime` would otherwise stay invisible forever.
     */
    const val FULL_RESYNC_MS = 7L * 24L * 60L * 60L * 1000L

    /**
     * @param remote the listing entry for this playlist.
     * @param stored the local row **as it was before this sync wrote anything**; `null` when the
     *   playlist has never been mirrored.
     * @param now wall clock in milliseconds, passed in so the decision is pure and testable.
     */
    fun needsDetail(remote: NcPlaylist, stored: Playlist?, now: Long): Boolean {
        // Never mirrored, or mirrored but its ids were never fetched (a failed detail read leaves
        // `syncedAt` at 0 on purpose so the next pass retries instead of trusting an empty list).
        if (stored == null || stored.syncedAt <= 0L) return true
        if (now - stored.syncedAt >= FULL_RESYNC_MS) return true

        val remoteUpdated = remote.updateTime
        if (remoteUpdated > 0L && stored.updatedAt != remoteUpdated) return true
        if (remote.trackCount > 0 && stored.trackCount != remote.trackCount) return true

        // No trustworthy remote timestamp: poll, but not more often than [STALE_SYNC_MS].
        return remoteUpdated <= 0L && now - stored.syncedAt >= STALE_SYNC_MS
    }
}