package ca.gibert.podcastplayer.ui

import android.Manifest
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.NewReleases
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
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
import ca.gibert.podcastplayer.ui.common.ScreenScaffold
import ca.gibert.podcastplayer.ui.discover.DiscoverScreen
import ca.gibert.podcastplayer.ui.discover.PodcastPreviewScreen
import ca.gibert.podcastplayer.ui.episode.EpisodeDetailScreen
import ca.gibert.podcastplayer.ui.lists.DownloadsScreen
import ca.gibert.podcastplayer.ui.lists.InProgressScreen
import ca.gibert.podcastplayer.ui.lists.NewReleasesScreen
import ca.gibert.podcastplayer.ui.player.FullPlayer
import ca.gibert.podcastplayer.ui.player.MiniPlayer
import ca.gibert.podcastplayer.ui.player.UpNextList
import ca.gibert.podcastplayer.ui.podcast.PodcastDetailScreen
import ca.gibert.podcastplayer.ui.podcasts.PodcastsScreen
import ca.gibert.podcastplayer.ui.settings.SettingsScreen
import io.sentry.compose.withSentryObservableEffect
import kotlinx.coroutines.flow.StateFlow

private object Routes {
    const val PODCASTS = "podcasts"
    const val NEW = "new"
    const val DISCOVER = "discover"
    const val PROFILE = "profile"
    const val PODCAST = "podcast/{id}"
    const val EPISODE = "episode/{id}"
    const val PREVIEW = "preview?url={url}&title={title}"
    const val UP_NEXT = "upnext"
    const val IN_PROGRESS = "inprogress"
    const val DOWNLOADS = "downloads"

    fun podcast(id: Long) = "podcast/$id"
    fun episode(id: Long) = "episode/$id"
    fun preview(url: String, title: String?) =
        "preview?url=${Uri.encode(url)}&title=${Uri.encode(title.orEmpty())}"
}

private data class Tab(val route: String, val label: String, val selected: ImageVector, val unselected: ImageVector)

private val tabs = listOf(
    Tab(Routes.PODCASTS, "Podcasts", Icons.Filled.GridView, Icons.Outlined.GridView),
    Tab(Routes.NEW, "New Releases", Icons.Filled.NewReleases, Icons.Outlined.NewReleases),
    Tab(Routes.DISCOVER, "Discover", Icons.Filled.Search, Icons.Outlined.Search),
    Tab(Routes.PROFILE, "Profile", Icons.Filled.Person, Icons.Outlined.Person),
)

@Composable
fun AppRoot(openEpisodeRequests: StateFlow<Long?>, onEpisodeRequestHandled: () -> Unit) {
    val nav = rememberNavController().withSentryObservableEffect()
    val snackbar = remember { SnackbarHostState() }
    var playerExpanded by rememberSaveable { mutableStateOf(false) }
    val backStack by nav.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route

    RequestNotificationPermission()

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
                    MiniPlayer(onExpand = { playerExpanded = true })
                    NavigationBar {
                        tabs.forEach { tab ->
                            val selected = currentRoute == tab.route
                            NavigationBarItem(
                                selected = selected,
                                onClick = { nav.navigateToTab(tab.route) },
                                icon = { Icon(if (selected) tab.selected else tab.unselected, contentDescription = null) },
                                label = { Text(tab.label) },
                            )
                        }
                    }
                }
            },
        ) { padding ->
            NavHost(nav, startDestination = Routes.PODCASTS, modifier = Modifier.padding(padding)) {
                composable(Routes.PODCASTS) {
                    PodcastsScreen(
                        snackbar = snackbar,
                        onOpenPodcast = { nav.navigate(Routes.podcast(it)) },
                        onDiscover = { nav.navigateToTab(Routes.DISCOVER) },
                    )
                }
                composable(Routes.NEW) {
                    NewReleasesScreen(snackbar, onOpenEpisode = { nav.navigate(Routes.episode(it)) })
                }
                composable(Routes.DISCOVER) {
                    DiscoverScreen(onPreview = { url, title -> nav.navigate(Routes.preview(url, title)) })
                }
                composable(Routes.PROFILE) {
                    SettingsScreen(
                        snackbar = snackbar,
                        onInProgress = { nav.navigate(Routes.IN_PROGRESS) },
                        onDownloads = { nav.navigate(Routes.DOWNLOADS) },
                        onUpNext = { nav.navigate(Routes.UP_NEXT) },
                    )
                }
                composable(Routes.PODCAST, arguments = listOf(navArgument("id") { type = NavType.LongType })) { entry ->
                    PodcastDetailScreen(
                        podcastId = entry.arguments?.getLong("id") ?: 0L,
                        snackbar = snackbar,
                        onBack = { nav.popBackStack() },
                        onOpenEpisode = { nav.navigate(Routes.episode(it)) },
                    )
                }
                composable(Routes.EPISODE, arguments = listOf(navArgument("id") { type = NavType.LongType })) { entry ->
                    EpisodeDetailScreen(
                        episodeId = entry.arguments?.getLong("id") ?: 0L,
                        onBack = { nav.popBackStack() },
                        onOpenPodcast = { nav.navigate(Routes.podcast(it)) },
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
                    ScreenScaffold(title = "Up Next", onBack = { nav.popBackStack() }) { inner ->
                        UpNextList(
                            onOpenEpisode = { nav.navigate(Routes.episode(it)) },
                            modifier = Modifier.padding(inner),
                        )
                    }
                }
                composable(Routes.IN_PROGRESS) {
                    InProgressScreen(onBack = { nav.popBackStack() }, onOpenEpisode = { nav.navigate(Routes.episode(it)) })
                }
                composable(Routes.DOWNLOADS) {
                    DownloadsScreen(onBack = { nav.popBackStack() }, onOpenEpisode = { nav.navigate(Routes.episode(it)) })
                }
            }
        }

        AnimatedVisibility(
            visible = playerExpanded,
            enter = slideInVertically { it },
            exit = slideOutVertically { it },
        ) {
            FullPlayer(
                onCollapse = { playerExpanded = false },
                onOpenPodcast = { nav.navigate(Routes.podcast(it)) },
                onOpenEpisode = { nav.navigate(Routes.episode(it)) },
            )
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

@Composable
private fun RequestNotificationPermission() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) { launcher.launch(Manifest.permission.POST_NOTIFICATIONS) }
}
