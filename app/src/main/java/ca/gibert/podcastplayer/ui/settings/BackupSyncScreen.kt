package ca.gibert.podcastplayer.ui.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ca.gibert.podcastplayer.AppContainer
import ca.gibert.podcastplayer.backup.RestoreResult
import ca.gibert.podcastplayer.monitoring.ErrorReports
import ca.gibert.podcastplayer.sync.GpodderClient
import ca.gibert.podcastplayer.sync.SyncAccount
import ca.gibert.podcastplayer.sync.SyncEngine
import ca.gibert.podcastplayer.sync.SyncProviderType
import ca.gibert.podcastplayer.sync.SyncWorker
import ca.gibert.podcastplayer.ui.common.LocalContainer
import ca.gibert.podcastplayer.ui.common.ScreenScaffold
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val BACKUP_FILE_NAME = "podcast-player-backup.json"

@Composable
fun BackupSyncScreen(snackbar: SnackbarHostState, onBack: () -> Unit) {
    val c = LocalContainer.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val status by c.syncPrefs.status.collectAsStateWithLifecycle()
    var backingUp by remember { mutableStateOf(false) }
    var restoring by remember { mutableStateOf<String?>(null) }
    var restoreProblems by remember { mutableStateOf<RestoreResult?>(null) }
    var syncing by remember { mutableStateOf(false) }
    var signInFor by remember { mutableStateOf<SyncProviderType?>(null) }
    var confirmSignOut by remember { mutableStateOf(false) }

    // Refresh the name from the provider whenever the file changes (and for installs that saved only the URI).
    LaunchedEffect(status.backupUri) {
        val uri = status.backupUri ?: return@LaunchedEffect
        c.backup.displayName(Uri.parse(uri))?.let(c.syncPrefs::updateBackupName)
    }

    fun backupNow() {
        c.appScope.launch {
            backingUp = true
            val ok = runCatching { c.backup.backupNow() }
            backingUp = false
            snackbar.showSnackbar(if (ok.getOrDefault(false)) "Backed up" else "Backup failed")
        }
    }

    val chooseFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val readWrite = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        // Some providers grant only write access to a new document; that's all a backup needs.
        val accessModes = listOf(readWrite, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        val granted = accessModes.any { f ->
            runCatching { context.contentResolver.takePersistableUriPermission(uri, f) }.isSuccess
        }
        if (!granted) {
            ErrorReports.handled(
                SecurityException("No persistable permission for the backup file"),
                "backup_choose_file",
                network = false,
                tags = mapOf("provider" to (uri.authority ?: "unknown")),
            )
            scope.launch { snackbar.showSnackbar("That location doesn't allow ongoing access. Pick another.") }
            return@rememberLauncherForActivityResult
        }
        c.syncPrefs.backupUri?.let { old ->
            if (old != uri.toString()) {
                accessModes.any { f -> runCatching { context.contentResolver.releasePersistableUriPermission(Uri.parse(old), f) }.isSuccess }
            }
        }
        // Save the choice right away with the name we suggested; the provider's real name
        // (it may have renamed the file) replaces it once it can tell us.
        c.syncPrefs.setBackupFile(uri.toString(), BACKUP_FILE_NAME)
        c.syncPrefs.autoBackup = true
        backupNow()
    }

    val restoreFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        // App scope, so leaving the screen doesn't cancel a long restore.
        c.appScope.launch {
            restoring = "Restoring…"
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        c.backup.restore(input) { done, total -> restoring = "Subscribing $done of $total…" }
                    } ?: error("Couldn't open that file")
                }
            }
            restoring = null
            result.onSuccess { r ->
                val message = buildString {
                    append("Restored: ${r.subscribed} podcasts, ${r.episodesUpdated} episodes")
                    if (r.failed.isNotEmpty()) append(", ${r.failed.size} failed")
                }
                if (r.failed.isEmpty()) {
                    snackbar.showSnackbar(message)
                } else {
                    restoreProblems = r
                }
            }.onFailure {
                if (it is CancellationException) return@onFailure
                ErrorReports.handled(it, "backup_restore", network = false)
                snackbar.showSnackbar("Restore failed: ${it.message}")
            }
        }
    }

    ScreenScaffold(title = "Backup & sync", onBack = onBack) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(bottom = 32.dp),
        ) {
            SectionTitle("Backup file")
            Text(
                "Saves subscriptions, folders, Up Next and every episode's progress, played and archived " +
                    "state to one file. Put it in Google Drive, Nextcloud or a synced folder to keep it off the phone.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            ClickRow(
                "Backup file",
                subtitle = if (status.backupUri == null) "Not set. Tap to choose where to save it" else status.backupName ?: "Chosen",
            ) { chooseFile.launch(BACKUP_FILE_NAME) }
            SwitchRow(
                "Back up daily",
                status.autoBackup && status.backupUri != null,
                "Overwrites the file once a day",
                enabled = status.backupUri != null,
            ) { c.syncPrefs.autoBackup = it }
            ClickRow(
                "Back up now",
                subtitle = when {
                    backingUp -> "Backing up…"
                    status.lastBackupError != null -> "Last backup failed: ${status.lastBackupError}"
                    status.lastBackupAt != null -> "Last backup ${relative(status.lastBackupAt!!)}"
                    else -> null
                },
            ) {
                if (status.backupUri == null) chooseFile.launch(BACKUP_FILE_NAME) else if (!backingUp) backupNow()
            }
            ClickRow("Restore from file", subtitle = restoring ?: "Adds what's in the backup; nothing is deleted") {
                if (restoring == null) restoreFile.launch(arrayOf("application/json", "application/octet-stream", "text/plain"))
            }

            HorizontalDivider(Modifier.padding(top = 8.dp))
            SectionTitle("Sync")
            Text(
                "Keeps subscriptions and listening progress in step with other devices and apps (such as " +
                    "AntennaPod) through a free gPodder server or your Nextcloud. Archived state stays in the backup file.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            ChoiceRow("Sync service", status.provider, SyncProviderType.entries, label = { it.label }) { choice ->
                when {
                    choice == status.provider -> Unit
                    choice == SyncProviderType.NONE -> confirmSignOut = true
                    else -> signInFor = choice
                }
            }
            if (status.provider != SyncProviderType.NONE) {
                ClickRow("Account", subtitle = "${status.username} on ${hostOf(status.serverUrl)}") {
                    signInFor = status.provider
                }
                ClickRow(
                    "Sync now",
                    subtitle = when {
                        syncing -> "Syncing…"
                        status.lastSyncError != null -> "Last sync failed: ${status.lastSyncError}"
                        status.lastSyncAt != null -> "Last synced ${relative(status.lastSyncAt!!)}"
                        else -> "Not synced yet"
                    },
                ) {
                    if (syncing) return@ClickRow
                    c.appScope.launch {
                        syncing = true
                        val r = runCatching { c.syncEngine.runIfConfigured() }
                        syncing = false
                        r.onSuccess { res ->
                            snackbar.showSnackbar(
                                if (res == null) "Sync is off" else "Synced: ${res.episodesUpdated} episodes updated, ${res.uploadedActions} sent",
                            )
                        }.onFailure {
                            if (it !is CancellationException) snackbar.showSnackbar("Sync failed: ${SyncEngine.userMessage(it)}")
                        }
                    }
                }
                ClickRow("Sign out", subtitle = "Stop syncing on this device") { confirmSignOut = true }
            }
        }
    }

    signInFor?.let { provider ->
        SignInDialog(
            provider = provider,
            initialServer = if (status.provider == provider) status.serverUrl else provider.defaultServer,
            initialUser = if (status.provider == provider) status.username else "",
            onDismiss = { signInFor = null },
            onSignedIn = {
                signInFor = null
                scope.launch { snackbar.showSnackbar("Signed in. Syncing…") }
            },
        )
    }

    if (confirmSignOut) {
        AlertDialog(
            onDismissRequest = { confirmSignOut = false },
            title = { Text("Stop syncing?") },
            text = { Text("Changes on this device will no longer be sent. Nothing is deleted here or on the server.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmSignOut = false
                    c.appScope.launch { signOut(c, context) }
                }) { Text("Sign out") }
            },
            dismissButton = { TextButton(onClick = { confirmSignOut = false }) { Text("Cancel") } },
        )
    }

    restoreProblems?.let { r ->
        AlertDialog(
            onDismissRequest = { restoreProblems = null },
            title = { Text("Restored with problems") },
            text = {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    item {
                        Text("Restored ${r.subscribed} podcasts and ${r.episodesUpdated} episodes. These feeds couldn't be loaded:")
                    }
                    items(r.failed) { f ->
                        Column {
                            Text(f.title ?: f.feedUrl, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "${f.feedUrl}\n${f.reason}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { restoreProblems = null }) { Text("OK") } },
        )
    }
}

/**
 * Sign-in for either provider. gPodder takes a username and password; Nextcloud signs in
 * through the browser (Login Flow v2), with a manual app password as the fallback.
 * Credentials are checked before anything is saved.
 */
@Composable
private fun SignInDialog(
    provider: SyncProviderType,
    initialServer: String,
    initialUser: String,
    onDismiss: () -> Unit,
    onSignedIn: () -> Unit,
) {
    val c = LocalContainer.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var server by remember { mutableStateOf(initialServer) }
    var user by remember { mutableStateOf(initialUser) }
    var password by remember { mutableStateOf("") }
    var manual by remember { mutableStateOf(provider == SyncProviderType.GPODDER) }
    var busy by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }

    suspend fun finish(serverUrl: String, username: String, pass: String) {
        val account = SyncAccount(provider, serverUrl, username, pass, c.syncPrefs.deviceId())
        busy = "Checking…"
        GpodderClient(c.syncClient, c.json, account).verify()
        c.syncPrefs.signIn(provider, serverUrl, username, pass)
        c.syncRecorder.seedFromLibrary()
        SyncWorker.enqueue(context)
        onSignedIn()
    }

    fun runTask(block: suspend () -> Unit) {
        error = null
        job = scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ErrorReports.handled(e, "sync_sign_in", url = server, tags = mapOf("provider" to provider.name))
                error = SyncEngine.userMessage(e)
            } finally {
                busy = null
            }
        }
    }

    AlertDialog(
        onDismissRequest = {
            job?.cancel()
            onDismiss()
        },
        title = { Text("Sign in to ${provider.label}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(provider.help, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(
                    value = server,
                    onValueChange = { server = it },
                    label = { Text("Server address") },
                    singleLine = true,
                    enabled = busy == null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (GpodderClient.normalizeServerUrl(server)?.isHttps == false) {
                    Text(
                        "This address uses plain HTTP, so your password and listening history are sent " +
                            "unencrypted. Only use it on a network you trust.",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (manual) {
                    OutlinedTextField(
                        value = user,
                        onValueChange = { user = it },
                        label = { Text("Username") },
                        singleLine = true,
                        enabled = busy == null,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text(if (provider == SyncProviderType.NEXTCLOUD) "App password" else "Password") },
                        singleLine = true,
                        enabled = busy == null,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (provider == SyncProviderType.NEXTCLOUD && busy == null) {
                    TextButton(onClick = { manual = !manual }) {
                        Text(if (manual) "Sign in with the browser instead" else "Use an app password instead")
                    }
                }
                busy?.let {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text(it, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            val valid = GpodderClient.normalizeServerUrl(server) != null &&
                (!manual || (user.isNotBlank() && password.isNotEmpty()))
            TextButton(enabled = valid && busy == null, onClick = {
                val serverUrl = GpodderClient.normalizeServerUrl(server).toString().trimEnd('/')
                if (manual) {
                    runTask { finish(serverUrl, user.trim(), password) }
                } else {
                    runTask {
                        busy = "Opening Nextcloud…"
                        val login = c.nextcloudLogin.start(serverUrl)
                        openBrowser(context, login.loginUrl)
                        busy = "Finish signing in in your browser…"
                        val creds = c.nextcloudLogin.await(login)
                        finish(creds.server.ifBlank { serverUrl }, creds.loginName, creds.appPassword)
                    }
                }
            }) { Text(if (manual) "Sign in" else "Sign in with browser") }
        },
        dismissButton = {
            TextButton(onClick = {
                job?.cancel()
                onDismiss()
            }) { Text("Cancel") }
        },
    )
}

private suspend fun signOut(c: AppContainer, context: Context) {
    SyncWorker.cancel(context)
    c.syncPrefs.signOut()
    c.db.syncDao().clearActions()
    c.db.syncDao().clearSubscriptionChanges()
}

private fun openBrowser(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: ActivityNotFoundException) {
        throw java.io.IOException("No browser found to sign in with")
    }
}

private fun relative(epochMs: Long): String =
    DateUtils.getRelativeTimeSpanString(epochMs, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString().lowercase()

private fun hostOf(url: String): String = GpodderClient.normalizeServerUrl(url)?.host ?: url

private val SyncProviderType.label: String
    get() = when (this) {
        SyncProviderType.NONE -> "Off"
        SyncProviderType.GPODDER -> "gPodder server"
        SyncProviderType.NEXTCLOUD -> "Nextcloud"
    }

private val SyncProviderType.defaultServer: String
    get() = when (this) {
        SyncProviderType.GPODDER -> "https://gpodder.net"
        else -> ""
    }

private val SyncProviderType.help: String
    get() = when (this) {
        SyncProviderType.GPODDER ->
            "gpodder.net is free (sign up on its website), or use your own oPodSync, goPodder or other gPodder-compatible server."
        SyncProviderType.NEXTCLOUD ->
            "Needs the GPodder Sync app installed on your Nextcloud. You'll sign in in your browser."
        SyncProviderType.NONE -> ""
    }
