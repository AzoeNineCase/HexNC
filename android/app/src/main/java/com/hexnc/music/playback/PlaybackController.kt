package com.hexnc.music.playback

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.hexnc.music.data.local.isDsdSource
import com.hexnc.music.data.model.Song
import com.hexnc.music.data.model.SongSource
import com.hexnc.music.data.netease.httpsStreamUrl
import com.hexnc.music.data.prefs.PlayMode
import com.hexnc.music.data.prefs.SettingsStore
import com.hexnc.music.data.repo.NeteaseRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Everything the UI needs to draw the transport bar, as one immutable snapshot. */
data class PlayerSnapshot(
    val connected: Boolean = false,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val playbackError: String? = null,
    val index: Int = 0,
    val count: Int = 0,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val bufferedMs: Long = 0L,
    val playMode: PlayMode = PlayMode.SEQUENCE,
    val hasNext: Boolean = false,
    val hasPrevious: Boolean = false,
) {
    val hasTrack: Boolean get() = count > 0
    val progress: Float
        get() = if (durationMs <= 0L) 0f else (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
}

/**
 * The app-facing half of playback.
 *
 * ExoPlayer lives inside [PlaybackService]; this class holds a `MediaController` bound to that
 * session and projects it onto Compose-friendly [StateFlow]s. Keeping the controller here (rather
 * than letting screens touch ExoPlayer) means the transport keeps working when no screen is alive.
 *
 * NetEase URLs expire after ~20 minutes, so the resolved queue is short-lived by design: tracks are
 * resolved to concrete URIs whenever a queue is handed to the player, and the [NeteaseRepository]
 * cache refills them transparently on the next play.
 */
class PlaybackController(
    private val context: Context,
    private val netease: NeteaseRepository,
    private val settings: SettingsStore,
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** Decodes local DSD tracks to a cached WAV before the player ever sees them. */
    private val dsd = DsdTranscoder(context)

    private var future: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var ticker: Job? = null

    /** The songs backing the current player queue, in player order. */
    private var queue: List<Song> = emptyList()

    /**
     * The last song id handed to the play history.
     *
     * Held so the history is written once per track *transition* rather than on every snapshot: the
     * transport tick republishes the same current song several times a second.
     */
    private var lastRecordedId: String? = null

    private val _snapshot = MutableStateFlow(PlayerSnapshot())
    val snapshot: StateFlow<PlayerSnapshot> = _snapshot.asStateFlow()

    private val _current = MutableStateFlow<Song?>(null)
    val current: StateFlow<Song?> = _current.asStateFlow()

    private val _queueFlow = MutableStateFlow<List<Song>>(emptyList())
    val queueFlow: StateFlow<List<Song>> = _queueFlow.asStateFlow()

    /** Non-fatal messages ("track unavailable, skipped") for the UI to surface as a snackbar. */
    private val _messages = MutableStateFlow<String?>(null)
    val messages: StateFlow<String?> = _messages.asStateFlow()

    fun consumeMessage() {
        _messages.value = null
    }

    /**
     * Pushes a one-shot message for the UI to show.
     *
     * Codes such as `"no_playable"` are translated by the host; anything the host does not know is
     * shown verbatim, which lets callers hand over an already-localised string.
     */
    fun postMessage(code: String) {
        _messages.value = code
    }

    // ------------------------------------------------------------------ connection

    /**
     * Binds to [PlaybackService]. Safe to call repeatedly; only the first call does work.
     *
     * The binding is asynchronous, so [snapshot] reports `connected = false` until the callback
     * fires — screens render an inert transport bar for that brief window rather than crashing.
     */
    fun connect() {
        if (future != null) return
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val pending = MediaController.Builder(context, token).buildAsync()
        future = pending
        pending.addListener(
            {
                val media = runCatching { pending.get() }.getOrNull() ?: return@addListener
                controller = media
                media.addListener(playerListener)
                applyPlayMode(settings.current.playMode)
                pushSnapshot()
                startTicker()
            },
            MoreExecutors.directExecutor(),
        )
    }

    fun release() {
        ticker?.cancel()
        ticker = null
        controller?.removeListener(playerListener)
        controller = null
        future?.let { MediaController.releaseFuture(it) }
        future = null
    }

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            pushSnapshot()
        }

        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            _snapshot.value = _snapshot.value.copy(playbackError = error.message)
            // Tell the user *why* rather than leaving a dead transport bar: a cleartext URL blocked
            // by the platform and an unreachable host look identical from the outside otherwise.
            postMessage(playbackMessageCodeFor(error.errorCode))
            // A failed stream should not stall the queue: move on unless this was the last track.
            val media = controller
            if (media != null && settings.current.skipOnError && media.hasNextMediaItem()) {
                media.seekToNextMediaItem()
                media.prepare()
                media.play()
            }
        }
    }

    private fun startTicker() {
        ticker?.cancel()
        ticker = scope.launch {
            while (true) {
                val media = controller
                if (media != null && media.isPlaying) {
                    _snapshot.value = _snapshot.value.copy(
                        positionMs = media.currentPosition.coerceAtLeast(0L),
                        durationMs = media.duration.takeIf { it > 0L } ?: 0L,
                        bufferedMs = media.bufferedPosition.coerceAtLeast(0L),
                    )
                }
                delay(if (media?.isPlaying == true) 250L else 1_000L)
            }
        }
    }

    private fun pushSnapshot() {
        val media = controller ?: run {
            _snapshot.value = _snapshot.value.copy(connected = false, isPlaying = false)
            return
        }
        val index = media.currentMediaItemIndex.coerceAtLeast(0)
        _snapshot.value = PlayerSnapshot(
            connected = true,
            isPlaying = media.isPlaying,
            isBuffering = media.playbackState == Player.STATE_BUFFERING,
            playbackError = null,
            index = index,
            count = media.mediaItemCount,
            positionMs = media.currentPosition.coerceAtLeast(0L),
            durationMs = media.duration.takeIf { it > 0L } ?: 0L,
            bufferedMs = media.bufferedPosition.coerceAtLeast(0L),
            playMode = playModeOf(media),
            hasNext = media.hasNextMediaItem(),
            hasPrevious = media.hasPreviousMediaItem(),
        )
        publish(queue.getOrNull(index))
    }

    /**
     * Publishes [song] as the current track and remembers it in the play history.
     *
     * The history is written here, where a track is *opened*, rather than from the engine's "started"
     * callback: a track that then fails to resolve still opened, and the history should read as what
     * the user asked to play. The write is guarded so it happens once per transition — an explicit
     * play, a `next()`/`previous()`, or the player advancing by itself — because the live
     * playback-state tick keeps publishing the same song and would otherwise rewrite that entry
     * every quarter second.
     */
    private fun publish(song: Song?) {
        _current.value = song
        if (song == null) return
        // Mirrors the Windows `startAt` hook: record when the track is opened, not when it starts.
        if (song.id != lastRecordedId) {
            lastRecordedId = song.id
            settings.addRecentlyPlayedId(song.id)
        }
    }

    // ------------------------------------------------------------------ queue building

    private fun mediaItemOf(song: Song, uri: String): MediaItem {
        val artwork: Uri? = song.coverOverridePath
            ?.let { File(it).takeIf(File::exists)?.let(Uri::fromFile) }
            ?: song.coverUrl?.takeIf { it.isNotBlank() }?.let(Uri::parse)
        val metadata = MediaMetadata.Builder()
            .setTitle(song.title)
            .setArtist(song.displayArtist)
            .setAlbumTitle(song.album)
            .setArtworkUri(artwork)
            .setIsPlayable(true)
            .setIsBrowsable(false)
            .build()
        return MediaItem.Builder()
            .setMediaId(song.id)
            .setUri(uri)
            .setMediaMetadata(metadata)
            .build()
    }

    private fun localUriOf(song: Song): String? {
        song.mediaUri?.takeIf { it.isNotBlank() }?.let { return it }
        val path = song.localPath?.takeIf { it.isNotBlank() } ?: return null
        val file = File(path)
        return if (file.exists()) Uri.fromFile(file).toString() else null
    }

    /**
     * Turns songs into playable media items, dropping anything without a reachable source.
     *
     * Resolution happens before anything reaches the player so that a queue containing unavailable
     * tracks (VIP-only, deleted locally, region-locked) starts on a track that actually plays
     * instead of immediately tripping the error listener.
     *
     * @return the resolvable songs paired with their media items, plus how many local DSD tracks were
     *   dropped on the way so the caller can tell the user why the queue got shorter.
     */
    private suspend fun resolve(songs: List<Song>): ResolvedQueue =
        withContext(Dispatchers.IO) {
            val neteaseIds = songs.filter { it.source == SongSource.NETEASE }.mapNotNull { it.neteaseId }
            val urlByNetease: Map<Long, String> =
                if (neteaseIds.isEmpty()) emptyMap()
                else runCatching {
                    netease.streamUrls(neteaseIds, settings.current.neteaseQuality)
                }.getOrDefault(emptyMap())

            var dsdSkipped = 0
            var blockedFormat: DecodeSupport? = null
            val items = songs.mapNotNull { song ->
                val uri = when (song.source) {
                    SongSource.LOCAL -> {
                        // Android has no DSD extractor, so a `.dsf`/`.dff` file would reach ExoPlayer
                        // and come back as an opaque container error a second later. It is decoded to
                        // a cached WAV here instead; only when *that* fails (DST-compressed DFF, a
                        // malformed header, an unreadable stream) is the song skipped and reported.
                        if (isDsdSource(song.localPath ?: song.mediaUri)) {
                            postMessage(MESSAGE_PLAYBACK_DSD_DECODING)
                            val pcm = dsd.pcmFor(song.id, localUriOf(song)?.let(Uri::parse))
                            if (pcm == null) {
                                dsdSkipped++
                                null
                            } else {
                                Uri.fromFile(pcm).toString()
                            }
                        } else {
                            // Formats no platform decoder can read (WMA, APE, DST) are refused before
                            // ExoPlayer is handed a MediaItem: the queue then still plays, and the
                            // user is told the format is the problem rather than the file.
                            val support = DecodeCapability.of(song.localPath ?: song.mediaUri)
                            if (support.isBlocked) {
                                if (blockedFormat == null) blockedFormat = support
                                null
                            } else {
                                localUriOf(song)
                            }
                        }
                    }

                    // Last stop before the URI becomes a MediaItem: the platform refuses cleartext
                    // on a modern targetSdk, and NetEase hands out `http://` media URLs, so the
                    // scheme is forced here as well as at the API boundary. Nothing downstream can
                    // bypass this, and a URL that is already https passes through untouched.
                    SongSource.NETEASE -> song.neteaseId
                        ?.let { urlByNetease[it] }
                        ?.let(::httpsStreamUrl)
                }
                uri?.let { song to mediaItemOf(song, it) }
            }
            ResolvedQueue(items, dsdSkipped, blockedFormat)
        }

    // ------------------------------------------------------------------ commands

    /** Replaces the queue and starts at [startIndex] within [songs]. */
    suspend fun play(songs: List<Song>, startIndex: Int = 0) {
        if (songs.isEmpty()) return
        connect()
        val resolved = resolve(songs)
        if (resolved.items.isEmpty()) {
            postMessage(
                when {
                    resolved.blockedFormat != null -> MESSAGE_PLAYBACK_UNSUPPORTED_FORMAT
                    resolved.dsdSkipped > 0 -> MESSAGE_PLAYBACK_DSD
                    else -> MESSAGE_NO_PLAYABLE
                },
            )
            return
        }
        if (resolved.blockedFormat != null) {
            postMessage(MESSAGE_PLAYBACK_UNSUPPORTED_FORMAT)
        } else if (resolved.dsdSkipped > 0) {
            postMessage(MESSAGE_PLAYBACK_DSD)
        }
        // Land on the nearest track that survived filtering. The old fallback was 0, which is why
        // tapping a track that could not be played started the queue from the top instead.
        val requested = startIndex.coerceIn(0, songs.lastIndex)
        val playableIds = resolved.items.mapTo(HashSet()) { it.first.id }
        val survivingId = QueueStart.nearestSurvivingId(songs, requested, playableIds)
        val start = if (survivingId == null) -1 else resolved.items.indexOfFirst { it.first.id == survivingId }

        queue = resolved.items.map { it.first }
        _queueFlow.value = queue

        if (start < 0) {
            postMessage(MESSAGE_NO_PLAYABLE)
            return
        }
        val media = controller ?: return
        media.setMediaItems(resolved.items.map { it.second }, start, 0L)
        media.prepare()
        media.play()
        pushSnapshot()
    }

    /**
     * Starts [songs] from the track with [songId].
     *
     * Screens used to hand in `indexOf(song).coerceAtLeast(0)`, which quietly turned a row that
     * was not part of the list into "play track one". Resolving by id lets that case say so.
     */
    suspend fun playFrom(songs: List<Song>, songId: String) {
        val index = songs.indexOfFirst { it.id == songId }
        if (index < 0) {
            postMessage(MESSAGE_NO_PLAYABLE)
            return
        }
        play(songs, index)
    }

    /** Appends to the end of the current queue without interrupting playback. */
    suspend fun enqueue(songs: List<Song>): Int {
        connect()
        val media = controller ?: return 0
        val resolved = resolve(songs.filter { candidate -> queue.none { it.id == candidate.id } })
        if (resolved.blockedFormat != null) {
            postMessage(MESSAGE_PLAYBACK_UNSUPPORTED_FORMAT)
        } else if (resolved.dsdSkipped > 0) {
            postMessage(MESSAGE_PLAYBACK_DSD)
        }
        if (resolved.items.isEmpty()) return 0
        queue = queue + resolved.items.map { it.first }
        _queueFlow.value = queue
        media.addMediaItems(resolved.items.map { it.second })
        return resolved.items.size
    }

    fun toggle() {
        val media = controller ?: return
        if (media.isPlaying) media.pause() else media.play()
    }

    fun play() {
        controller?.play()
    }

    fun pause() {
        controller?.pause()
    }

    fun next() {
        val media = controller ?: return
        if (media.hasNextMediaItem()) media.seekToNextMediaItem()
    }

    fun previous() {
        val media = controller ?: return
        // Match the platform convention: restart the track unless we are near its start.
        if (media.currentPosition > 3_000L || !media.hasPreviousMediaItem()) media.seekTo(0L)
        else media.seekToPreviousMediaItem()
    }

    fun seekTo(positionMs: Long) {
        controller?.seekTo(positionMs.coerceAtLeast(0L))
    }

    fun seekToIndex(index: Int) {
        val media = controller ?: return
        if (index in 0 until media.mediaItemCount) media.seekTo(index, 0L)
    }

    fun stop() {
        controller?.stop()
        controller?.clearMediaItems()
        queue = emptyList()
        _queueFlow.value = emptyList()
        lastRecordedId = null
        pushSnapshot()
    }

    fun setPlayMode(mode: PlayMode) {
        applyPlayMode(mode)
        pushSnapshot()
    }

    private fun applyPlayMode(mode: PlayMode) {
        val media = controller ?: return
        media.shuffleModeEnabled = mode == PlayMode.SHUFFLE
        media.repeatMode = when (mode) {
            PlayMode.SEQUENCE, PlayMode.SHUFFLE -> Player.REPEAT_MODE_OFF
            PlayMode.REPEAT_ALL -> Player.REPEAT_MODE_ALL
            PlayMode.REPEAT_ONE -> Player.REPEAT_MODE_ONE
        }
    }

    private fun playModeOf(media: Player): PlayMode = when {
        media.repeatMode == Player.REPEAT_MODE_ONE -> PlayMode.REPEAT_ONE
        media.repeatMode == Player.REPEAT_MODE_ALL -> PlayMode.REPEAT_ALL
        media.shuffleModeEnabled -> PlayMode.SHUFFLE
        else -> PlayMode.SEQUENCE
    }
}

// ------------------------------------------------------------------ messages

/**
 * The outcome of turning a list of songs into playable media items.
 *
 * [dsdSkipped] is carried alongside the items because "the queue is shorter than what you tapped" is
 * a question the user will ask, and the only place that knows the answer is the resolver.
 */
private data class ResolvedQueue(
    val items: List<Pair<Song, MediaItem>>,
    val dsdSkipped: Int,
    val blockedFormat: DecodeSupport? = null,
)

/** Nothing in the queue could be turned into a playable URI. */
internal const val MESSAGE_NO_PLAYABLE = "no_playable"

/** The platform refused the URL because it is plain HTTP. */
internal const val MESSAGE_PLAYBACK_CLEARTEXT = "playback_cleartext"

/** The host could not be reached, or answered with an HTTP error. */
internal const val MESSAGE_PLAYBACK_NETWORK = "playback_network"

/** The file is gone, or the app lost the permission it needs to read it. */
internal const val MESSAGE_PLAYBACK_FILE_MISSING = "playback_file_missing"

/** Android has no decoder for this container or bitstream (exotic hi-res, DRM). */
internal const val MESSAGE_PLAYBACK_UNSUPPORTED = "playback_unsupported"

/** A local DSD track could not be decoded (DST-compressed DFF, or a malformed header) and was skipped. */
internal const val MESSAGE_PLAYBACK_DSD = "playback_dsd"

/** A local DSD track is being decoded to PCM, which takes a moment on a long file. */
internal const val MESSAGE_PLAYBACK_DSD_DECODING = "playback_dsd_decoding"

/** Anything else ExoPlayer reported. */
internal const val MESSAGE_PLAYBACK_FAILED = "playback_failed"

/** The container or codec is known-unsupported here (WMA, APE, DST-compressed DSD). */
internal const val MESSAGE_PLAYBACK_UNSUPPORTED_FORMAT = "playback_unsupported_format"

/** A decoder exists but rejected the bitstream — a truncated, corrupt or DRM-wrapped file. */
internal const val MESSAGE_PLAYBACK_DECODE = "playback_decode"

/** The audio output could not be initialised or stopped accepting samples. */
internal const val MESSAGE_PLAYBACK_DEVICE = "playback_device"

/** The file exists but the app is not allowed to read it (an expired SAF grant, a locked folder). */
internal const val MESSAGE_PLAYBACK_ACCESS = "playback_access"

/**
 * Maps an ExoPlayer error code onto one of the codes the host knows how to translate.
 *
 * Kept as a pure function so the mapping can be unit-tested without an Android player; the cases are
 * the ones the user can actually act on — an unreachable host, a refused cleartext URL, a file that
 * is no longer readable, and a format Android simply cannot decode — and everything else deliberately
 * collapses to a single "playback failed" rather than leaking an English decoder string into a
 * Chinese UI.
 */
internal fun playbackMessageCodeFor(errorCode: Int): String = when (errorCode) {
    PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED -> MESSAGE_PLAYBACK_CLEARTEXT
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
    PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
    -> MESSAGE_PLAYBACK_NETWORK
    // A local song whose SAF grant expired, or whose file was moved or deleted, fails exactly here.
    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
    -> MESSAGE_PLAYBACK_FILE_MISSING
    // Present but unreadable: a revoked SAF grant or a protected directory. The fix is different
    // from re-scanning for a deleted file, so it gets its own sentence.
    PlaybackException.ERROR_CODE_IO_NO_PERMISSION,
    -> MESSAGE_PLAYBACK_ACCESS
    // No extractor/decoder for this container at all: WMA, APE, an exotic hi-res variant, DRM.
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
    -> MESSAGE_PLAYBACK_UNSUPPORTED_FORMAT
    // A decoder existed and rejected the bytes: truncated, corrupt, or beyond its capabilities.
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
    PlaybackException.ERROR_CODE_DECODING_FAILED,
    PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
    -> MESSAGE_PLAYBACK_DECODE
    // The output device, not the file: AudioTrack could not be created or stopped accepting writes.
    PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
    PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED,
    -> MESSAGE_PLAYBACK_DEVICE
    else -> MESSAGE_PLAYBACK_FAILED
}
