package ca.gibert.podcastplayer.sync

import ca.gibert.podcastplayer.data.HttpStatusException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

/** The server rejected the username or password. */
class SyncAuthException : IOException("Sign-in failed: check the username and password")

/** The operations a sync run needs; [GpodderClient] implements it for both supported backends. */
interface SyncService {
    /** Checks the credentials (and registers this device where the API needs it). */
    suspend fun verify()
    suspend fun registerDevice()
    suspend fun uploadSubscriptions(add: List<String>, remove: List<String>)
    suspend fun subscriptionChanges(since: Long): GpodderSubscriptionChanges
    suspend fun episodeActions(since: Long): GpodderEpisodeActions
    suspend fun uploadEpisodeActions(actions: List<GpodderEpisodeAction>)
}

/**
 * Client for the gPodder sync API, in two flavours:
 *
 * - [SyncProviderType.GPODDER]: gPodder API v2 (gpodder.net, oPodSync, goPodder, gpodder2go, rpodder…),
 *   with HTTP Basic auth on every request.
 * - [SyncProviderType.NEXTCLOUD]: the Nextcloud "GPodder Sync" app, which mirrors the same payloads
 *   under `/index.php/apps/gpoddersync/`, authenticated with a Nextcloud app password.
 */
class GpodderClient(
    private val client: OkHttpClient,
    private val json: Json,
    private val account: SyncAccount,
) : SyncService {
    private val base: HttpUrl = normalizeServerUrl(account.serverUrl)
        ?: throw IllegalArgumentException("Not a valid server address")
    private val auth = Credentials.basic(account.username, account.password, Charsets.UTF_8)
    private val nextcloud = account.provider == SyncProviderType.NEXTCLOUD

    override suspend fun verify() {
        if (nextcloud) {
            // No login endpoint; an authenticated read that changes nothing.
            get(nc("subscriptions").newBuilder().addQueryParameter("since", "${System.currentTimeMillis() / 1000}").build())
        } else {
            post(api("auth", account.username, "login.json"), "")
            registerDevice()
        }
    }

    override suspend fun registerDevice() {
        if (nextcloud) return
        val body = json.encodeToString(GpodderDevice.serializer(), GpodderDevice(caption = "Podcast Player", type = "mobile"))
        post(api("devices", account.username, "${account.deviceId}.json"), body)
    }

    override suspend fun uploadSubscriptions(add: List<String>, remove: List<String>) {
        val body = json.encodeToString(GpodderSubscriptionUpload.serializer(), GpodderSubscriptionUpload(add, remove))
        val url = if (nextcloud) nc("subscription_change", "create") else api("subscriptions", account.username, "${account.deviceId}.json")
        post(url, body)
    }

    override suspend fun subscriptionChanges(since: Long): GpodderSubscriptionChanges {
        val url = (if (nextcloud) nc("subscriptions") else api("subscriptions", account.username, "${account.deviceId}.json"))
            .newBuilder().addQueryParameter("since", since.toString()).build()
        return json.decodeFromString(GpodderSubscriptionChanges.serializer(), get(url))
    }

    override suspend fun episodeActions(since: Long): GpodderEpisodeActions {
        val url = (if (nextcloud) nc("episode_action") else api("episodes", "${account.username}.json"))
            .newBuilder()
            .addQueryParameter("since", since.toString())
            .apply { if (!nextcloud) addQueryParameter("aggregated", "true") }
            .build()
        return json.decodeFromString(GpodderEpisodeActions.serializer(), get(url))
    }

    override suspend fun uploadEpisodeActions(actions: List<GpodderEpisodeAction>) {
        if (actions.isEmpty()) return
        val url = if (nextcloud) nc("episode_action", "create") else api("episodes", "${account.username}.json")
        val serializer = kotlinx.serialization.builtins.ListSerializer(GpodderEpisodeAction.serializer())
        post(url, json.encodeToString(serializer, actions))
    }

    private fun api(vararg segments: String): HttpUrl =
        base.newBuilder().addPathSegments("api/2").apply { segments.forEach { addPathSegment(it) } }.build()

    private fun nc(vararg segments: String): HttpUrl =
        base.newBuilder().addPathSegments("index.php/apps/gpoddersync").apply { segments.forEach { addPathSegment(it) } }.build()

    private suspend fun get(url: HttpUrl): String = execute(Request.Builder().url(url).get())

    private suspend fun post(url: HttpUrl, body: String): String =
        execute(Request.Builder().url(url).post(body.toRequestBody(JSON)))

    private suspend fun execute(builder: Request.Builder): String = withContext(Dispatchers.IO) {
        val request = builder
            .header("Authorization", auth)
            .header("Accept", "application/json")
            // Nextcloud rejects API calls without this as a CSRF precaution.
            .apply { if (nextcloud) header("OCS-APIRequest", "true") }
            .build()
        client.newCall(request).execute().use { response ->
            when {
                response.code == 401 || response.code == 403 -> throw SyncAuthException()
                !response.isSuccessful -> throw HttpStatusException(response.code)
                else -> response.body?.string().orEmpty()
            }
        }
    }

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()

        /**
         * Accepts `example.com`, `https://example.com/`, `https://example.com/sub/`, `http://192.168.1.10:8080`.
         * Adds https:// when no scheme is given; plain http:// is kept when typed explicitly.
         */
        fun normalizeServerUrl(raw: String): HttpUrl? {
            val trimmed = raw.trim().trimEnd('/')
            if (trimmed.isEmpty()) return null
            val withScheme = if ("://" in trimmed) trimmed else "https://$trimmed"
            return withScheme.toHttpUrlOrNull()?.takeIf { it.host.isNotBlank() }
        }
    }
}
