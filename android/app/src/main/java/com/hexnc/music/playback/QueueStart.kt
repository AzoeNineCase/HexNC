package com.hexnc.music.playback

import com.hexnc.music.data.model.Song

/**
 * Chooses where a queue starts after [PlaybackController] filtered out tracks it cannot play.
 *
 * The queue the user sees is not always the queue the engine gets: unsupported containers, DSD
 * without a decoder and unreachable NetEase URLs are dropped before playback. The old code mapped
 * the tapped position onto the filtered list and fell back to `0` when the tapped track was among
 * the dropped ones, so tapping track 7 could start track 1 with no explanation.
 *
 * Falling forward to the next surviving track — and backward when the tap was the last one — keeps
 * the queue starting where the user pointed it, and returning null lets the caller report that
 * nothing at all could be played instead of pretending track one was the request.
 */
internal object QueueStart {
    /**
     * Returns the id of the track [requestedIndex] should become once [playableIds] survived.
     *
     * @param songs the list the user sees, in visual order.
     * @param requestedIndex the position that was tapped; clamped to the list bounds.
     * @param playableIds ids of [songs] that the engine is actually going to play, in list order.
     */
    fun nearestSurvivingId(
        songs: List<Song>,
        requestedIndex: Int,
        playableIds: Set<String>,
    ): String? {
        if (songs.isEmpty() || playableIds.isEmpty()) return null
        val start = requestedIndex.coerceIn(0, songs.lastIndex)
        for (index in start..songs.lastIndex) {
            val song = songs[index]
            if (song.id in playableIds) return song.id
        }
        for (index in start - 1 downTo 0) {
            val song = songs[index]
            if (song.id in playableIds) return song.id
        }
        return null
    }
}