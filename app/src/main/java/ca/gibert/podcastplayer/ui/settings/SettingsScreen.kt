package ca.gibert.podcastplayer.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DownloadForOffline
import androidx.compose.material.icons.outlined.HourglassTop
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ca.gibert.podcastplayer.adskip.AnalysisStatus
import ca.gibert.podcastplayer.data.db.AdSkipMode
import ca.gibert.podcastplayer.BuildConfig
import ca.gibert.podcastplayer.data.repo.OpmlImportResult
import ca.gibert.podcastplayer.data.settings.AppSettings
import ca.gibert.podcastplayer.data.settings.AutoDelete
import ca.gibert.podcastplayer.data.settings.LibraryGridSize
import ca.gibert.podcastplayer.data.settings.SwipeAction
import ca.gibert.podcastplayer.data.settings.DisplayMode
import ca.gibert.podcastplayer.data.settings.ThemeMode
import ca.gibert.podcastplayer.monitoring.ErrorReports
import ca.gibert.podcastplayer.sync.SyncProviderType
import ca.gibert.podcastplayer.ui.common.Formats
import ca.gibert.podcastplayer.ui.common.LocalContainer
import ca.gibert.podcastplayer.ui.common.ScreenScaffold
import ca.gibert.podcastplayer.ui.player.EffectsEditor
import ca.gibert.podcastplayer.ui.podcasts.label
import ca.gibert.podcastplayer.ui.theme.EInk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

@Composable
fun SettingsScreen(
    snackbar: SnackbarHostState,
    onInProgress: () -> Unit,
    onDownloads: () -> Unit,
    onNewReleases: () -> Unit,
    onBackupSync: () -> Unit,
    onAdDetection: () -> Unit,
) {
    val c = LocalContainer.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val s by c.settings.settings.collectAsStateWithLifecycle(AppSettings())
    val storage by c.downloads.totalBytes.collectAsStateWithLifecycle(0L)
    var crash by remember { mutableStateOf(c.privacy.crashReporting) }
    var perf by remember { mutableStateOf(c.privacy.performanceMonitoring) }
    var importing by remember { mutableStateOf<String?>(null) }
    var showLicences by remember { mutableStateOf(false) }
    var importProblems by remember { mutableStateOf<OpmlImportResult?>(null) }
    val syncStatus by c.syncPrefs.status.collectAsStateWithLifecycle()
    val backupSyncSummary = listOfNotNull(
        if (syncStatus.backupUri != null) syncStatus.backupName?.let { "Backing up to $it" } ?: "Backup file set" else null,
        when (syncStatus.provider) {
            SyncProviderType.NONE -> null
            SyncProviderType.GPODDER -> "Syncing with gPodder"
            SyncProviderType.NEXTCLOUD -> "Syncing with Nextcloud"
        },
    ).joinToString(" · ").ifEmpty { "Back up progress to a file, or sync it with gPodder or Nextcloud" }

    fun update(transform: (AppSettings) -> AppSettings) {
        scope.launch { c.settings.update(transform) }
    }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        // Runs in the app scope so leaving the screen doesn't cancel the import.
        c.appScope.launch {
            importing = "Importing…"
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        c.podcasts.importOpml(input) { done, total -> importing = "Importing $done of $total…" }
                    }
                }
            }
            importing = null
            result.onSuccess { r ->
                if (r == null) {
                    snackbar.showSnackbar("Couldn't open that file")
                } else {
                    val problems = r.failed.size + r.skipped.size
                    val message = buildString {
                        append("Imported ${r.imported} podcasts")
                        if (r.failed.isNotEmpty()) append(", ${r.failed.size} failed")
                        if (r.skipped.isNotEmpty()) append(", ${r.skipped.size} skipped")
                    }
                    if (problems == 0) {
                        snackbar.showSnackbar(message)
                    } else {
                        val action = snackbar.showSnackbar(
                            message,
                            actionLabel = "Details",
                            duration = SnackbarDuration.Long,
                        )
                        if (action == SnackbarResult.ActionPerformed) importProblems = r
                    }
                }
            }.onFailure {
                ErrorReports.handled(it, "opml_import")
                snackbar.showSnackbar("Import failed: ${it.message}")
            }
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/x-opml")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        c.appScope.launch {
            val result = runCatching {
                val xml = c.podcasts.exportOpml()
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri)?.use { it.write(xml.toByteArray()) }
                        ?: error("Couldn't write file")
                }
            }
            result.exceptionOrNull()?.let { ErrorReports.handled(it, "opml_export") }
            snackbar.showSnackbar(if (result.isSuccess) "Subscriptions exported" else "Export failed")
        }
    }

    ScreenScaffold(title = "Profile") { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(bottom = 32.dp),
        ) {
            ClickRow("New Releases", icon = Icons.Outlined.NewReleases, onClick = onNewReleases)
            ClickRow("In Progress", icon = Icons.Outlined.HourglassTop, onClick = onInProgress)
            ClickRow("Downloads", subtitle = Formats.bytes(storage), icon = Icons.Outlined.DownloadForOffline, onClick = onDownloads)
            HorizontalDivider()

            SectionTitle("Appearance")
            ChoiceRow("Theme", s.theme, ThemeMode.entries, label = {
                when (it) {
                    ThemeMode.DARK -> "Dark"
                    ThemeMode.LIGHT -> "Light"
                    ThemeMode.SYSTEM -> "Follow system"
                }
            }) { v -> update { it.copy(theme = v) } }
            ChoiceRow("Screen", s.display, DisplayMode.entries, label = {
                when (it) {
                    DisplayMode.AUTO -> if (EInk.thisDevice) "Automatic (E Ink)" else "Automatic (Standard)"
                    DisplayMode.STANDARD -> "Standard"
                    DisplayMode.EINK -> "E Ink"
                }
            }) { v -> update { it.copy(display = v) } }
            ChoiceRow("Podcast grid size", s.libraryGridSize, LibraryGridSize.entries, label = { it.label }) { v ->
                update { it.copy(libraryGridSize = v) }
            }

            SectionTitle("Playback")
            ChoiceRow("Skip back", s.skipBackSec, listOf(5, 10, 15, 20, 30), label = { "${it}s" }) { v ->
                update { it.copy(skipBackSec = v) }
            }
            ChoiceRow("Skip forward", s.skipForwardSec, listOf(10, 15, 30, 45, 60, 90), label = { "${it}s" }) { v ->
                update { it.copy(skipForwardSec = v) }
            }
            ChoiceRow(
                "Mark as played",
                s.playedThresholdSec,
                listOf(0, 15, 30, 60, 120),
                label = { if (it == 0) "At the very end" else "${it}s before the end" },
            ) { v -> update { it.copy(playedThresholdSec = v) } }
            SwitchRow("Auto-play Up Next", s.autoPlayQueue, "Play the next queued episode when one finishes") { v ->
                update { it.copy(autoPlayQueue = v) }
            }
            SwitchRow("Shake to extend sleep timer", s.shakeToExtendSleep, "Adds 5 minutes") { v ->
                update { it.copy(shakeToExtendSleep = v) }
            }
            ChoiceRow(
                "Skip ads",
                s.adSkipMode,
                listOf(AdSkipMode.OFF, AdSkipMode.BUTTON, AdSkipMode.AUTO),
                label = { adSkipLabel(it) },
            ) { mode ->
                scope.launch {
                    c.settings.update { it.copy(adSkipMode = mode) }
                    // Check existing downloads of podcasts that follow the default.
                    if (mode != AdSkipMode.OFF) c.adSkipRepository.checkAllDownloaded()
                }
            }
            Text(
                "For podcasts set to Default. Each podcast's settings can override it.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )

            SectionTitle("Default effects")
            EffectsEditor(
                speed = s.effects.speed,
                trimSilence = s.effects.trimSilence,
                volumeBoost = s.effects.volumeBoost,
                onSpeed = { v -> update { it.copy(effects = it.effects.copy(speed = v)) } },
                onTrim = { v -> update { it.copy(effects = it.effects.copy(trimSilence = v)) } },
                onBoost = { v -> update { it.copy(effects = it.effects.copy(volumeBoost = v)) } },
            )

            SectionTitle("Episode lists")
            val swipeLabel: (SwipeAction) -> String = {
                when (it) {
                    SwipeAction.NONE -> "Nothing"
                    SwipeAction.PLAY_NEXT -> "Play next"
                    SwipeAction.PLAY_LAST -> "Play last"
                    SwipeAction.TOGGLE_PLAYED -> "Mark played / unplayed"
                    SwipeAction.DOWNLOAD -> "Download"
                }
            }
            ChoiceRow("Swipe right", s.swipeStartToEnd, SwipeAction.entries, label = swipeLabel) { v ->
                update { it.copy(swipeStartToEnd = v) }
            }
            ChoiceRow("Swipe left", s.swipeEndToStart, SwipeAction.entries, label = swipeLabel) { v ->
                update { it.copy(swipeEndToStart = v) }
            }

            SectionTitle("Downloads & storage")
            SwitchRow("Download episodes added to Up Next", s.downloadQueued, "Follows the Wi-Fi and charging settings below") { v ->
                update { it.copy(downloadQueued = v) }
            }
            SwitchRow("Auto-download on Wi-Fi only", s.wifiOnlyDownloads) { v -> update { it.copy(wifiOnlyDownloads = v) } }
            SwitchRow("Auto-download only while charging", s.chargingOnlyDownloads) { v ->
                update { it.copy(chargingOnlyDownloads = v) }
            }
            ChoiceRow("Delete played downloads", s.autoDelete, AutoDelete.entries, label = {
                when (it) {
                    AutoDelete.OFF -> "Never"
                    AutoDelete.IMMEDIATELY -> "Immediately"
                    AutoDelete.AFTER_24H -> "After 24 hours"
                    AutoDelete.AFTER_7D -> "After 7 days"
                }
            }) { v -> update { it.copy(autoDelete = v) } }
            ClickRow("Delete all played downloads", subtitle = "Using ${Formats.bytes(storage)}") {
                c.appScope.launch {
                    c.downloads.deleteAllPlayed()
                    snackbar.showSnackbar("Played downloads deleted")
                }
            }

            SectionTitle("Refresh")
            ChoiceRow("Check for new episodes", s.refreshIntervalHours, listOf(1, 3, 6, 12), label = {
                if (it == 1) "Every hour" else "Every $it hours"
            }) { v -> update { it.copy(refreshIntervalHours = v) } }
            SwitchRow("New episode notifications", s.newEpisodeNotifications) { v ->
                update { it.copy(newEpisodeNotifications = v) }
            }

            SectionTitle("Privacy")
            val sentryBuilt = BuildConfig.SENTRY_DSN.isNotBlank()
            SwitchRow(
                "Crash reporting",
                crash,
                if (sentryBuilt) "Sends anonymous crash reports to Sentry. Applies on next launch." else "Not set up in this build",
                enabled = sentryBuilt,
            ) { v ->
                crash = v
                c.privacy.crashReporting = v
            }
            SwitchRow(
                "Performance monitoring",
                perf && crash,
                if (sentryBuilt) "Sends anonymous timing data to Sentry. Applies on next launch." else "Not set up in this build",
                enabled = sentryBuilt && crash,
            ) { v ->
                perf = v
                c.privacy.performanceMonitoring = v
            }

            SectionTitle("Data")
            ClickRow("Backup & sync", subtitle = backupSyncSummary, onClick = onBackupSync)
            val adJobs by remember { c.adSkipRepository.analyses() }.collectAsStateWithLifecycle(emptyList())
            val pending = adJobs.count { it.status.state != AnalysisStatus.State.DONE && it.status.state != AnalysisStatus.State.FAILED }
            ClickRow(
                "Ad detection",
                subtitle = if (pending > 0) "$pending episode${if (pending == 1) "" else "s"} to check" else "Checks downloads for repeated ads",
                onClick = onAdDetection,
            )
            ClickRow("Import OPML", subtitle = importing ?: "Subscribe to podcasts from another app") {
                if (importing == null) importLauncher.launch(arrayOf("*/*"))
            }
            ClickRow("Export OPML", subtitle = "Save your subscriptions to a file") {
                exportLauncher.launch("podcasts-${LocalDate.now()}.opml")
            }

            SectionTitle("About")
            ClickRow("Podcast Player", subtitle = "Version ${BuildConfig.APP_VERSION}") {}
            ClickRow("Open-source licences") { showLicences = true }
        }
    }

    importProblems?.let { r ->
        AlertDialog(
            onDismissRequest = { importProblems = null },
            title = { Text("Import problems") },
            text = {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (r.failed.isNotEmpty()) {
                        item { Text("Couldn't subscribe", style = MaterialTheme.typography.titleSmall) }
                        items(r.failed) { f ->
                            Column {
                                Text(f.entry.title ?: f.entry.feedUrl, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    "${f.entry.feedUrl}\n${f.reason}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    if (r.skipped.isNotEmpty()) {
                        item { Text("Skipped (not a feed URL)", style = MaterialTheme.typography.titleSmall) }
                        items(r.skipped) { url ->
                            Text(url, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { importProblems = null }) { Text("OK") } },
        )
    }

    if (showLicences) {
        AlertDialog(
            onDismissRequest = { showLicences = false },
            title = { Text("Open-source licences") },
            text = {
                Text(
                    "Built with AndroidX (Jetpack Compose, Media3, Room, WorkManager, DataStore), " +
                        "Kotlin and kotlinx libraries, OkHttp, Coil and Reorderable, all under the Apache License 2.0, " +
                        "and the Sentry SDK under the MIT License. Search by Podcast Index.",
                )
            },
            confirmButton = { TextButton(onClick = { showLicences = false }) { Text("OK") } },
        )
    }
}
