package ca.gibert.podcastplayer.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import ca.gibert.podcastplayer.data.feed.Durations
import ca.gibert.podcastplayer.ui.common.LocalContainer
import ca.gibert.podcastplayer.ui.common.ScreenScaffold
import ca.gibert.podcastplayer.ui.discover.DiscoverScreen
import ca.gibert.podcastplayer.ui.discover.PodcastPreviewScreen
import ca.gibert.podcastplayer.ui.episode.EpisodeDetailScreen
import ca.gibert.podcastplayer.ui.youtube.CommentsScreen
import ca.gibert.podcastplayer.ui.lists.DownloadsScreen
import ca.gibert.podcastplayer.ui.lists.InProgressScreen
import ca.gibert.podcastplayer.ui.lists.NewReleasesScreen
import ca.gibert.podcastplayer.ui.player.FullPlayer
import ca.gibert.podcastplayer.ui.player.MiniPlayer
import ca.gibert.podcastplayer.ui.player.UpNextList
import ca.gibert.podcastplayer.ui.podcast.PodcastDetailScreen
import ca.gibert.podcastplayer.ui.podcasts.FolderEditScreen
import ca.gibert.podcastplayer.ui.podcasts.FolderScreen
import ca.gibert.podcastplayer.ui.podcasts.PodcastsScreen
import ca.gibert.podcastplayer.ui.settings.AdDetectionScreen
import ca.gibert.podcastplayer.ui.settings.BackupSyncScreen
import ca.gibert.podcastplayer.ui.settings.KnownAdsScreen
import ca.gibert.podcastplayer.ui.settings.SettingsScreen
import ca.gibert.podcastplayer.ui.theme.LocalEInk
import io.sentry.compose.withSentryObservableEffect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.StateFlow

private object Routes {
    const val PODCASTS = "podcasts"
    const val NEW = "new"
    const val DISCOVER = "discover"
    const val PROFILE = "profile"
    const val PODCAST = "podcast/{id}"
    const val EPISODE = "episode/{id}"
    const val COMMENTS = "episode/{id}/comments"
    const val PREVIEW = "preview?url={url}&title={title}"
    const val UP_NEXT = "upnext"
    const val IN_PROGRESS = "inprogress"
    const val DOWNLOADS = "downloads"
    const val BACKUP_SYNC = "backupsync"
    const val AD_DETECTION = "addetection"
    const val KNOWN_ADS = "knownads"
    const val FOLDER = "folder/{id}"
    const val FOLDER_EDIT = "folderedit?id={id}&podcast={podcast}"

    fun podcast(id: Long) = "podcast/$id"
    fun episode(id: Long) = "episode/$id"
    fun comments(id: Long) = "episode/$id/comments"
    fun folder(id: Long) = "folder/$id"
    fun folderEdit(id: Long? = null, podcast: Long? = null) = "folderedit?id=${id ?: -1}&podcast=${podcast ?: -1}"
    fun preview(url: String, title: String?) =
        "preview?url=${Uri.encode(url)}&title=${Uri.encode(title.orEmpty())}"
}

private data class Tab(val route: String, val label: String, val selected: ImageVector, val unselected: ImageVector)

private val tabs = listOf(
    Tab(Routes.PODCASTS, "Podcasts", Icons.Filled.GridView, Icons.Outlined.GridView),
    Tab(Routes.UP_NEXT, "Up Next", Icons.AutoMirrored.Filled.PlaylistPlay, Icons.AutoMirrored.Outlined.PlaylistPlay),
    Tab(Routes.DISCOVER, "Discover", Icons.Filled.Search, Icons.Outlined.Search),
    Tab(Routes.PROFILE, "Profile", Icons.Filled.Person, Icons.Outlined.Person),
)

@Composable
fun AppRoot(openEpisodeRequests: StateFlow<Long?>, onEpisodeRequestHandled: () -> Unit) {
    val nav = rememberNavController().withSentryObservableEffect()
    val snackbar = remember { SnackbarHostState() }
    var playerExpanded by rememberSaveable { mutableStateOf(false) }
    val backStack by nav.currentBackStackEntryAsState()
    // The tab whose stack is showing: its root may sit below a subsection.
    val activeTab = remember(backStack) { nav.activeTabRoute() }

    RequestNotificationPermission()

    val container = LocalContainer.current
    LaunchedEffect(container) {
        container.player.errors.collect { snackbar.showSnackbar(it) }
    }
    LaunchedEffect(container) {
        // collectLatest: a newer skip replaces the previous snackbar.
        container.adSkipper.skips.collectLatest { skipped ->
            val seconds = skipped.lengthMs / 1000
            val result = snackbar.showSnackbar(
                "Skipped ${Durations.format(seconds)} ad",
                actionLabel = "Undo",
                duration = SnackbarDuration.Short,
            )
            if (result == SnackbarResult.ActionPerformed) container.adSkipper.undo(skipped)
        }
    }

    val pendingEpisode by openEpisodeRequests.collectAsStateWithLifecycle()
    LaunchedEffect(pendingEpisode) {
        pendingEpisode?.let {
            playerExpanded = false
            nav.navigate(Routes.episode(it))
            onEpisodeRequestHandled()
        }
    }

    Box(Modifier.fillMaxSize()) {
        Scaffold(
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            snackbarHost = { SnackbarHost(snackbar) },
            bottomBar = {
                Column {
                    // The full player covers the mini player, so hide it there; the
                    // navigation bar stays visible below the full player.
                    if (!playerExpanded) MiniPlayer(onExpand = { playerExpanded = true })
                    NavigationBar {
                        tabs.forEach { tab ->
                            val selected = activeTab == tab.route
                            NavigationBarItem(
                                selected = selected,
                                onClick = {
                                    playerExpanded = false
                                    if (selected) {
                                        // Reselecting the tab returns to its main page.
                                        nav.popBackStack(tab.route, inclusive = false)
                                    } else {
                                        nav.navigateToTab(tab.route)
                                    }
                                },
                                icon = { Icon(if (selected) tab.selected else tab.unselected, contentDescription = null) },
                                label = { Text(tab.label) },
                            )
                        }
                    }
                }
            },
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding)) {
                NavHost(nav, startDestination = Routes.PODCASTS) {
                    composable(Routes.PODCASTS) {
                        PodcastsScreen(
                            snackbar = snackbar,
                            onOpenPodcast = { nav.navigate(Routes.podcast(it)) },
                            onOpenFolder = { nav.navigate(Routes.folder(it)) },
                            onNewFolder = { nav.navigate(Routes.folderEdit()) },
                            onDiscover = { nav.navigateToTab(Routes.DISCOVER) },
                        )
                    }
                    composable(Routes.FOLDER, arguments = listOf(navArgument("id") { type = NavType.LongType })) { entry ->
                        val id = entry.arguments?.getLong("id") ?: 0L
                        FolderScreen(
                            folderId = id,
                            onBack = { nav.popBackStack() },
                            onOpenPodcast = { nav.navigate(Routes.podcast(it)) },
                            onEdit = { nav.navigate(Routes.folderEdit(id = id)) },
                        )
                    }
                    composable(
                        Routes.FOLDER_EDIT,
                        arguments = listOf(
                            navArgument("id") { type = NavType.LongType; defaultValue = -1L },
                            navArgument("podcast") { type = NavType.LongType; defaultValue = -1L },
                        ),
                    ) { entry ->
                        val id = entry.arguments?.getLong("id")?.takeIf { it >= 0 }
                        val podcast = entry.arguments?.getLong("podcast")?.takeIf { it >= 0 }
                        FolderEditScreen(
                            folderId = id,
                            preselectPodcastId = podcast,
                            onBack = { nav.popBackStack() },
                            onSaved = { savedId ->
                                if (id == null && podcast == null) {
                                    // A new folder from the library: show it.
                                    nav.navigate(Routes.folder(savedId)) {
                                        popUpTo(Routes.FOLDER_EDIT) { inclusive = true }
                                    }
                                } else {
                                    nav.popBackStack()
                                }
                            },
                        )
                    }
                    composable(Routes.NEW) {
                        NewReleasesScreen(
                            snackbar,
                            onBack = { nav.popBackStack() },
                            onOpenEpisode = { nav.navigate(Routes.episode(it)) },
                        )
                    }
                    composable(Routes.DISCOVER) {
                        DiscoverScreen(onPreview = { url, title -> nav.navigate(Routes.preview(url, title)) })
                    }
                    composable(Routes.PROFILE) {
                        SettingsScreen(
                            snackbar = snackbar,
                            onInProgress = { nav.navigate(Routes.IN_PROGRESS) },
                            onDownloads = { nav.navigate(Routes.DOWNLOADS) },
                            onNewReleases = { nav.navigate(Routes.NEW) },
                            onBackupSync = { nav.navigate(Routes.BACKUP_SYNC) },
                            onAdDetection = { nav.navigate(Routes.AD_DETECTION) },
                        )
                    }
                    composable(Routes.PODCAST, arguments = listOf(navArgument("id") { type = NavType.LongType })) { entry ->
                        PodcastDetailScreen(
                            podcastId = entry.arguments?.getLong("id") ?: 0L,
                            snackbar = snackbar,
                            onBack = { nav.popBackStack() },
                            onOpenEpisode = { nav.navigate(Routes.episode(it)) },
                            onNewFolder = { nav.navigate(Routes.folderEdit(podcast = it)) },
                        )
                    }
                    composable(Routes.EPISODE, arguments = listOf(navArgument("id") { type = NavType.LongType })) { entry ->
                        EpisodeDetailScreen(
                            episodeId = entry.arguments?.getLong("id") ?: 0L,
                            onBack = { nav.popBackStack() },
                            onOpenPodcast = { nav.navigate(Routes.podcast(it)) },
                            onOpenComments = { nav.navigate(Routes.comments(it)) },
                        )
                    }
                    composable(Routes.COMMENTS, arguments = listOf(navArgument("id") { type = NavType.LongType })) { entry ->
                        CommentsScreen(
                            episodeId = entry.arguments?.getLong("id") ?: 0L,
                            onBack = { nav.popBackStack() },
                        )
                    }
                    composable(
                        Routes.PREVIEW,
                        arguments = listOf(
                            navArgument("url") { type = NavType.StringType; defaultValue = "" },
                            navArgument("title") { type = NavType.StringType; defaultValue = "" },
                        ),
                    ) { entry ->
                        PodcastPreviewScreen(
                            feedUrl = entry.arguments?.getString("url").orEmpty(),
                            title = entry.arguments?.getString("title")?.takeIf { it.isNotBlank() },
                            onBack = { nav.popBackStack() },
                            onOpenPodcast = { id ->
                                nav.navigate(Routes.podcast(id)) {
                                    popUpTo(Routes.PREVIEW) { inclusive = true }
                                }
                            },
                        )
                    }
                    composable(Routes.UP_NEXT) {
                        ScreenScaffold(title = "Up Next") { inner ->
                            UpNextList(
                                onOpenEpisode = { nav.navigate(Routes.episode(it)) },
                                modifier = Modifier.padding(inner),
                            )
                        }
                    }
                    composable(Routes.IN_PROGRESS) {
                        InProgressScreen(onBack = { nav.popBackStack() }, onOpenEpisode = { nav.navigate(Routes.episode(it)) })
                    }
                    composable(Routes.BACKUP_SYNC) {
                        BackupSyncScreen(snackbar, onBack = { nav.popBackStack() })
                    }
                    composable(Routes.AD_DETECTION) {
                        AdDetectionScreen(
                            onBack = { nav.popBackStack() },
                            onOpenEpisode = { nav.navigate(Routes.episode(it)) },
                            onOpenCatalog = { nav.navigate(Routes.KNOWN_ADS) },
                        )
                    }
                    composable(Routes.KNOWN_ADS) {
                        KnownAdsScreen(onBack = { nav.popBackStack() }, onOpenEpisode = { nav.navigate(Routes.episode(it)) })
                    }
                    composable(Routes.DOWNLOADS) {
                        DownloadsScreen(onBack = { nav.popBackStack() }, onOpenEpisode = { nav.navigate(Routes.episode(it)) })
                    }
                }

                // The full player covers the screens but not the navigation bar, which
                // stays usable: its Up Next tab stands in for a queue inside the player.
                AnimatedVisibility(
                    visible = playerExpanded,
                    // E Ink can't draw a slide smoothly; the player just appears there.
                    enter = if (LocalEInk.current) EnterTransition.None else slideInVertically { it },
                    exit = if (LocalEInk.current) ExitTransition.None else slideOutVertically { it },
                ) {
                    FullPlayer(
                        onCollapse = { playerExpanded = false },
                        onOpenPodcast = { nav.navigate(Routes.podcast(it)) },
                        onOpenEpisode = { nav.navigate(Routes.episode(it)) },
                        onOpenComments = { nav.navigate(Routes.comments(it)) },
                    )
                }
            }
        }
    }
}

private fun NavHostController.navigateToTab(route: String) {
    navigate(route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

/**
 * The route of the tab the back stack belongs to. Switching tabs pops back to the start
 * destination, so at most one other tab sits on the stack; with none, it's the start tab.
 */
private fun NavHostController.activeTabRoute(): String =
    tabs.map { it.route }
        .filter { it != Routes.PODCASTS }
        .firstOrNull { route -> runCatching { getBackStackEntry(route) }.isSuccess }
        ?: Routes.PODCASTS

/**
 * Asks for the notification permission once per install. The composable runs on every
 * activity creation (reopening the app, process death, config changes), so the "already
 * asked" flag is persisted; a denial is respected rather than re-prompted on each launch.
 */
@Composable
private fun RequestNotificationPermission() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        val prefs = context.getSharedPreferences(PERMISSION_PREFS, Context.MODE_PRIVATE)
        if (granted || prefs.getBoolean(KEY_NOTIFICATIONS_ASKED, false)) return@LaunchedEffect
        prefs.edit().putBoolean(KEY_NOTIFICATIONS_ASKED, true).apply()
        launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}

private const val PERMISSION_PREFS = "permissions"
private const val KEY_NOTIFICATIONS_ASKED = "notifications_asked"
