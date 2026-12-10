package com.hexnc.music.ui.screens

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hexnc.music.data.db.AlbumGroup
import com.hexnc.music.data.local.ScannedFolder
import com.hexnc.music.data.model.Playlist
import com.hexnc.music.data.model.Song
import com.hexnc.music.data.repo.CoverScope
import com.hexnc.music.data.repo.LibraryStats
import com.hexnc.music.di.AppContainer
import com.hexnc.music.ui.HexScaffold
import com.hexnc.music.ui.LibrarySection
import com.hexnc.music.ui.Route
import com.hexnc.music.ui.components.CollectionRow
import com.hexnc.music.ui.components.EmptyState
import com.hexnc.music.ui.components.HexList
import com.hexnc.music.ui.components.LoadingBox
import com.hexnc.music.ui.components.NavRow
import com.hexnc.music.ui.components.SectionHeader
import com.hexnc.music.ui.components.SongRow
import com.hexnc.music.ui.components.TrackActionsSheet
import com.hexnc.music.ui.design.Radius
import com.hexnc.music.ui.design.Space
import com.hexnc.music.ui.components.rememberLyricImporter
import com.hexnc.music.ui.i18n.LocalStrings
import com.hexnc.music.ui.i18n.Strings
import com.hexnc.music.ui.platform.DesktopDialogs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import coil3.compose.AsyncImage
import java.io.File
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.basic.ArrowRight
import top.yukonga.miuix.kmp.icon.extended.Album
import top.yukonga.miuix.kmp.icon.extended.Favorites
import top.yukonga.miuix.kmp.icon.extended.Folder
import top.yukonga.miuix.kmp.icon.extended.Import
import top.yukonga.miuix.kmp.icon.extended.Music
import top.yukonga.miuix.kmp.icon.extended.Play
import top.yukonga.miuix.kmp.icon.extended.Playlist
import top.yukonga.miuix.kmp.icon.extended.Recent
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.PressFeedbackType

private const val SECTION_LIMIT = 6

/**
 * How many rows each recent shelf shows.
 *
 * Deliberately shorter than [SECTION_LIMIT]: the library tab is a launch pad, not a history page —
 * everything past these rows is one tap away through the album and artist indexes, or the search tab.
 */
private const val RECENT_SHELF_LIMIT = 4

/**
 * Extensions the lyric picker accepts.
 *
 * `.txt` is included on purpose: plenty of downloaded lyrics are plain text with the same
 * `[mm:ss.xx]` lines, and the parser does not care about the file name.
 */
private val LYRIC_EXTENSIONS = setOf("lrc", "txt")

/**
 * The library tab: a scale summary, the play-history shelf, the recently-added shelf, the liked
 * shelf, then the album and artist indexes, with the import entry points behind one app-bar icon.
 */
@Composable
fun LibraryScreen(
    container: AppContainer,
    snackbarHostState: SnackbarHostState,
    onNavigate: (Route) -> Unit,
) {
    val strings = LocalStrings.current
    val revision by container.library.revision.collectAsStateWithLifecycle()
    val session by container.netease.session.collectAsStateWithLifecycle()
    val settingsState by container.settings.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    var stats by remember { mutableStateOf<LibraryStats?>(null) }
    var songs by remember { mutableStateOf<List<Song>>(emptyList()) }
    var recentlyPlayed by remember { mutableStateOf<List<Song>>(emptyList()) }
    var recentlyAdded by remember { mutableStateOf<List<Song>>(emptyList()) }
    var albums by remember { mutableStateOf<List<AlbumGroup>>(emptyList()) }
    var playlists by remember { mutableStateOf<List<Playlist>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    var showImport by remember { mutableStateOf(false) }
    var actionsSong by remember { mutableStateOf<Song?>(null) }
    var showActions by remember { mutableStateOf(false) }
    var showAddToPlaylist by remember { mutableStateOf(false) }

    suspend fun reload() {
        stats = container.library.libraryStats()
        songs = container.library.songs(limit = SECTION_LIMIT * 3)
        // The history is a list of ids this device remembers; deleted or unimported ids simply drop
        // out of the lookup, so the shelf never shows a row that cannot be played.
        recentlyPlayed = container.library.recentlyPlayed(container.settings.current.recentlyPlayedIds)
        // Newest first, by addedAt, rather than the alphabetical ordering the songs() default gives:
        // a shelf called "recently added" that lists A-Z is simply wrong.
        recentlyAdded = container.library.recentlyAdded(limit = RECENT_SHELF_LIMIT * 2)
        albums = container.library.albums()
        playlists = container.library.playlists()
        loaded = true
    }

    LaunchedEffect(revision) { reload() }

    // Play history lives in preferences, not in the database, so it is not covered by [revision]:
    // without this key, playing a track and coming back would show a stale shelf. It is keyed on the
    // id list alone so that an unrelated preference change does not reload the whole tab.
    LaunchedEffect(settingsState.recentlyPlayedIds) {
        recentlyPlayed = container.library.recentlyPlayed(settingsState.recentlyPlayedIds)
    }

    // Deliberately not part of reload(): the sync bumps the revision reload is keyed on, so doing it
    // there would reschedule itself forever. Once per screen instance is enough to backfill a device
    // whose library was scanned before the playlist existed.
    LaunchedEffect(Unit) { runCatching { container.library.ensureAllLocalPlaylist() } }

    fun message(text: String) {
        scope.launch { snackbarHostState.showSnackbar(text) }
    }

    /**
     * Scans the standard Windows music folder without asking for anything.
     *
     * The Android build had to request `READ_MEDIA_AUDIO` before it could read the system library;
     * on Windows the user's own files are readable, and the picker-free path is the one most people
     * want, so this is a plain scan of `%USERPROFILE%\Music`.
     */
    fun importFromDevice() {
        scope.launch {
            importing = true
            runCatching {
                val found = container.scanner.scanDefaultLibrary()
                val added = container.library.addSongs(found)
                // The folder scanner hands back the sidecars it paired; this picker-free path only
                // returns songs, so the same `.lrc` lookup is run over what it found.
                val lyricCount = container.library.importLyricTexts(container.scanner.lyricsFor(found))
                message(if (added > 0) strings.importFound.format(added, lyricCount) else strings.importNothing)
            }.onFailure { message(strings.importFailed.format(it.message.orEmpty())) }
            importing = false
        }
    }

    fun importFolder(dir: File) {
        scope.launch {
            importing = true
            runCatching {
                val scanned: ScannedFolder = container.scanner.scanFolder(dir)
                val added = container.library.addSongs(scanned.songs)
                // The scanner already paired each `.lrc` sidecar to its track's id, so this is a
                // direct lookup rather than a second pass over file names.
                val lyricCount = container.library.importLyricTexts(scanned.lyrics)
                message(strings.importFound.format(added, lyricCount))
            }.onFailure { message(strings.importFailed.format(it.message.orEmpty())) }
            importing = false
        }
    }

    fun playFrom(list: List<Song>, song: Song) {
        scope.launch { container.playback.playFrom(list, song.id) }
    }

    /**
     * Desktop replacement for the four `rememberLauncherForActivityResult` blocks this screen used
     * on Android.
     *
     * A Windows process has no Activity to hand a result back to, and it needs no runtime
     * permission for the user's own files — so every picker collapses into a plain modal call.
     * [DesktopDialogs] blocks until the dialog closes and is invoked from a click handler that
     * already runs on the AWT event thread, so the chosen path is available on the very next line:
     * no callbacks, and no `pending*` id left dangling between a request and its result.
     */
    fun pickFolder() {
        val dir = DesktopDialogs.chooseDirectory(strings.importFromFolder) ?: return
        importFolder(dir)
    }

    /** Imports an explicit multi-selection, which the desktop picker can return in one go. */
    fun importFiles(files: List<File>) {
        if (files.isEmpty()) return
        scope.launch {
            importing = true
            runCatching {
                val scanned: ScannedFolder = container.scanner.scanFiles(files)
                val added = container.library.addSongs(scanned.songs)
                var lyricCount = 0
                scanned.songs.forEach { song ->
                    val text = scanned.lyrics[song.id] ?: return@forEach
                    if (container.library.importLyricText(song.id, text)) lyricCount++
                }
                message(strings.importFound.format(added, lyricCount))
            }.onFailure { message(strings.importFailed.format(it.message.orEmpty())) }
            importing = false
        }
    }

    fun pickFiles() {
        importFiles(DesktopDialogs.chooseFiles(strings.importFromFiles, DesktopDialogs.AUDIO_EXTENSIONS))
    }

    fun pickCover(songId: String) {
        val file = DesktopDialogs.chooseFile(strings.chooseCoverTitle, DesktopDialogs.IMAGE_EXTENSIONS)
            ?: return
        scope.launch {
            // `setCover` still speaks in `Uri` on desktop: the `android.net.Uri` shim turns the
            // picked file into a `file:` URI and `CoverStore` reads the path straight back out.
            val ok = container.library.setCover(songId, Uri.fromFile(file), CoverScope.SONG)
            message(if (ok) strings.coverUpdated else strings.coverFailed)
        }
    }

    /**
     * Delegates to the shared importer so the tombstone rule (a song whose lyrics were deleted can
     * still be given a file) is applied here exactly as it is on every other screen.
     */
    val pickLyric = rememberLyricImporter(container, strings, ::message)

    fun requestDeviceScan() = importFromDevice()

    HexScaffold(
        container = container,
        strings = strings,
        selectedTab = 0,
        onNavigate = onNavigate,
        snackbarHostState = snackbarHostState,
        topBar = {
            TopAppBar(
                title = strings.library,
                subtitle = session.takeIf { it.isSignedIn }?.nickname.orEmpty(),
                actions = {
                    IconButton(onClick = { showImport = true }) {
                        Icon(
                            imageVector = MiuixIcons.Import,
                            contentDescription = strings.importTitle,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                },
            )
        },
    ) { padding ->
        Box(modifier = Modifier.fillMaxWidth().padding(top = padding.calculateTopPadding())) {
            when {
                !loaded -> LoadingBox()
                songs.isEmpty() -> EmptyState(
                    title = strings.libraryEmptyTitle,
                    body = strings.libraryEmptyBody,
                    actionLabel = strings.importMusic,
                    onAction = { showImport = true },
                )
                else -> {
                    val liked = songs.filter { it.favorite }
                    val all = songs
                    HexList(
                        contentPadding = PaddingValues(
                            top = Space.sm,
                            bottom = padding.calculateBottomPadding() + 24.dp,
                        ),
                    ) {
                        // The hero answers "what was I listening to" before any list: one wide 16:9
                        // card with the last opened track. It is skipped entirely on a fresh install,
                        // where the stats card is the useful first thing to see.
                        recentlyPlayed.firstOrNull()?.let { last ->
                            item(key = "hero") {
                                ContinueHero(
                                    song = last,
                                    strings = strings,
                                    onClick = { playFrom(recentlyPlayed, last) },
                                )
                            }
                        }

                        stats?.let { current ->
                            item(key = "stats") {
                                StatsCard(
                                    stats = current,
                                    albumCount = albums.size,
                                    playlistCount = playlists.size,
                                    strings = strings,
                                    onOpen = onNavigate,
                                )
                            }
                        }

                        // One row per collection, each opening its own second-level page. Five shelves
                        // stacked on one scroll was the "排版杂乱" complaint about this tab, and the
                        // artist index made the page longer without ever being what people opened. The
                        // index replaces all of them; only the two "recent" shelves stay inline.
                        item(key = "browse-header") { SectionHeader(strings.browse) }
                        item(key = "nav-songs") {
                            NavRow(
                                title = strings.allSongs,
                                subtitle = strings.songs(stats?.songCount ?: all.size),
                                icon = MiuixIcons.Music,
                                onClick = { onNavigate(Route.LibrarySection(LibrarySection.SONGS.key)) },
                            )
                        }
                        item(key = "nav-albums") {
                            NavRow(
                                title = strings.albums,
                                subtitle = strings.albums(albums.size),
                                icon = MiuixIcons.Album,
                                onClick = { onNavigate(Route.LibrarySection(LibrarySection.ALBUMS.key)) },
                            )
                        }
                        item(key = "nav-favorites") {
                            NavRow(
                                title = strings.favorites,
                                subtitle = strings.songs(stats?.favoriteCount ?: liked.size),
                                icon = MiuixIcons.Favorites,
                                onClick = { onNavigate(Route.LibrarySection(LibrarySection.FAVORITES.key)) },
                            )
                        }
                        item(key = "nav-recent-added") {
                            NavRow(
                                title = strings.recentlyAdded,
                                subtitle = strings.songs(recentlyAdded.size),
                                icon = MiuixIcons.Import,
                                onClick = { onNavigate(Route.LibrarySection(LibrarySection.RECENTLY_ADDED.key)) },
                            )
                        }
                        item(key = "nav-recent-played") {
                            NavRow(
                                title = strings.recentlyPlayed,
                                subtitle = strings.songs(recentlyPlayed.size),
                                icon = MiuixIcons.Recent,
                                onClick = { onNavigate(Route.LibrarySection(LibrarySection.RECENTLY_PLAYED.key)) },
                            )
                        }

                        if (recentlyPlayed.isNotEmpty()) {
                            item(key = "played-header") {
                                SectionHeader(strings.recentlyPlayed, actionLabel = strings.showAll) {
                                    onNavigate(Route.LibrarySection(LibrarySection.RECENTLY_PLAYED.key))
                                }
                            }
                            items(recentlyPlayed.take(RECENT_SHELF_LIMIT), key = { "played-" + it.id }) { song ->
                                SongRow(
                                    song = song,
                                    strings = strings,
                                    onClick = {
                                        playFrom(recentlyPlayed, song)
                                    },
                                    onLongClick = {
                                        actionsSong = song
                                        showActions = true
                                    },
                                )
                            }
                        }

                        if (recentlyAdded.isNotEmpty()) {
                            item(key = "recent-header") {
                                SectionHeader(strings.recentlyAdded, actionLabel = strings.showAll) {
                                    onNavigate(Route.LibrarySection(LibrarySection.RECENTLY_ADDED.key))
                                }
                            }
                            items(recentlyAdded.take(RECENT_SHELF_LIMIT), key = { "recent-" + it.id }) { song ->
                                SongRow(
                                    song = song,
                                    strings = strings,
                                    onClick = {
                                        playFrom(recentlyAdded, song)
                                    },
                                    onLongClick = {
                                        actionsSong = song
                                        showActions = true
                                    },
                                )
                            }
                        }
                    }
                }
            }

            if (importing) LoadingBox()
        }

        ImportSheet(
            show = showImport,
            strings = strings,
            onDismiss = { showImport = false },
            onScanDevice = {
                showImport = false
                requestDeviceScan()
            },
            onPickFolder = {
                showImport = false
                pickFolder()
            },
            onPickFiles = {
                showImport = false
                pickFiles()
            },
        )

        TrackActionsSheet(
            show = showActions,
            song = actionsSong,
            container = container,
            strings = strings,
            playlists = playlists,
            showAddToPlaylist = showAddToPlaylist,
            onDismiss = { showActions = false },
            onDismissAddToPlaylist = { showAddToPlaylist = false },
            onOpenAddToPlaylist = { showAddToPlaylist = true },
            onSetCover = {
                actionsSong?.id?.let(::pickCover)
            },
            onImportLyric = {
                actionsSong?.id?.let { pickLyric(it) }
            },
            onDeleted = { message(strings.delete) },
        )
    }
}

/** The numeric summary that gives the library a sense of scale at a glance. */
@Composable
private fun StatsCard(
    stats: LibraryStats,
    albumCount: Int,
    playlistCount: Int,
    strings: Strings,
    onOpen: (Route) -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = Space.md, vertical = Space.sm),
        cornerRadius = 20.dp,
        colors = CardDefaults.defaultColors(color = MiuixTheme.colorScheme.surfaceContainer),
        pressFeedbackType = PressFeedbackType.None,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Each figure is also a way in, so the card doubles as the top of the browse index
            // instead of being four numbers that go nowhere.
            StatCell(strings.songs, stats.songCount.toString(), MiuixIcons.Music) {
                onOpen(Route.LibrarySection(LibrarySection.SONGS.key))
            }
            StatCell(strings.albums, albumCount.toString(), MiuixIcons.Album) {
                onOpen(Route.LibrarySection(LibrarySection.ALBUMS.key))
            }
            StatCell(strings.favorites, stats.favoriteCount.toString(), MiuixIcons.Favorites) {
                onOpen(Route.LibrarySection(LibrarySection.FAVORITES.key))
            }
            StatCell(strings.tabPlaylists, playlistCount.toString(), MiuixIcons.Playlist) {
                onOpen(Route.Playlists)
            }
        }
    }
}

@Composable
private fun StatCell(label: String, value: String, icon: ImageVector, onClick: () -> Unit) {
    Column(
        modifier = Modifier.clickable(onClick = onClick).padding(horizontal = Space.sm, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = MiuixTheme.colorScheme.primary,
        )
        Spacer(Modifier.height(4.dp))
        Text(text = value, style = MiuixTheme.textStyles.title4, fontWeight = FontWeight.SemiBold)
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote2,
            color = MiuixTheme.colorScheme.onBackgroundVariant,
        )
    }
}

/**
 * One entry of the browse index. The row shape lives in [com.hexnc.music.ui.components.NavRow]
 * because the playlists tab needs the same one for its NetEase album entry.
 */

/** Import entry points, presented as a sheet so the app bar stays a single icon. */
@Composable
private fun ImportSheet(
    show: Boolean,
    strings: Strings,
    onDismiss: () -> Unit,
    onScanDevice: () -> Unit,
    onPickFolder: () -> Unit,
    onPickFiles: () -> Unit,
) {
    OverlayBottomSheet(show = show, title = strings.importTitle, onDismissRequest = onDismiss) {
        Column(modifier = Modifier.fillMaxWidth()) {
            BasicComponent(
                title = strings.importFromDevice,
                summary = strings.importFromDeviceSummary,
                startAction = {
                    Icon(
                        imageVector = MiuixIcons.Music,
                        contentDescription = null,
                        modifier = Modifier.size(22.dp),
                    )
                },
                onClick = onScanDevice,
            )
            BasicComponent(
                title = strings.importFromFolder,
                summary = strings.importFromFolderSummary,
                startAction = {
                    Icon(
                        imageVector = MiuixIcons.Folder,
                        contentDescription = null,
                        modifier = Modifier.size(22.dp),
                    )
                },
                onClick = onPickFolder,
            )
            BasicComponent(
                title = strings.importFromFiles,
                summary = strings.importFromFilesSummary,
                startAction = {
                    Icon(
                        imageVector = MiuixIcons.Folder,
                        contentDescription = null,
                        modifier = Modifier.size(22.dp),
                    )
                },
                onClick = onPickFiles,
            )
            BasicComponent(title = strings.supportsFormats, enabled = false)
            Spacer(Modifier.height(12.dp))
        }
    }
}

/**
 * The 16:9 "continue playing" card at the top of the home tab.
 *
 * The artwork is the whole card, with a bottom-up scrim so a bright cover cannot swallow the title;
 * the play badge sits on the right edge instead of the centre so it never covers the song name.
 */
@Composable
private fun ContinueHero(song: Song, strings: Strings, onClick: () -> Unit) {
    val model: Any? = remember(song.coverUrl, song.coverOverridePath) {
        when {
            !song.coverOverridePath.isNullOrBlank() -> File(song.coverOverridePath).takeIf { it.exists() }
            !song.coverUrl.isNullOrBlank() -> song.coverUrl
            else -> null
        }
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Space.md, vertical = Space.xs)
            .aspectRatio(16f / 9f)
            .clip(RoundedCornerShape(Radius.lg))
            .background(MiuixTheme.colorScheme.surfaceContainer)
            .clickable(onClick = onClick),
    ) {
        AsyncImage(
            model = model,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.78f)),
                    ),
                ),
        )
        Column(modifier = Modifier.align(Alignment.BottomStart).padding(Space.lg)) {
            Text(
                text = strings.continuePlaying,
                style = MiuixTheme.textStyles.footnote2,
                color = Color.White.copy(alpha = 0.82f),
            )
            Spacer(Modifier.height(Space.xs))
            Text(
                text = song.title,
                style = MiuixTheme.textStyles.title4,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = song.artist,
                style = MiuixTheme.textStyles.footnote1,
                color = Color.White.copy(alpha = 0.82f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            imageVector = MiuixIcons.Play,
            contentDescription = strings.playAll,
            tint = Color.Black,
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = Space.lg)
                .size(44.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.92f))
                .padding(10.dp),
        )
    }
}