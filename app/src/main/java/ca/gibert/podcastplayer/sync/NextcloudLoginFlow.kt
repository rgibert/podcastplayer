package ca.gibert.podcastplayer.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

@Serializable
internal data class LoginFlowPoll(val token: String, val endpoint: String)

@Serializable
internal data class LoginFlowStart(val poll: LoginFlowPoll, val login: String)

@Serializable
data class NextcloudCredentials(val server: String, val loginName: String, val appPassword: String)

/** A started login: open [loginUrl] in the browser, then [NextcloudLoginFlow.await] it. */
data class NextcloudLogin(val loginUrl: String, internal val pollEndpoint: HttpUrl, internal val token: String)

/**
 * Nextcloud Login Flow v2: the user signs in in their browser and Nextcloud hands the app a
 * dedicated app password, so their real password never touches the app.
 * https://docs.nextcloud.com/server/latest/developer_manual/client_apis/LoginFlow/
 */
class NextcloudLoginFlow(private val client: OkHttpClient, private val json: Json) {

    suspend fun start(serverUrl: String): NextcloudLogin = withContext(Dispatchers.IO) {
        val base = GpodderClient.normalizeServerUrl(serverUrl) ?: throw IOException("Not a valid server address")
        val url = base.newBuilder().addPathSegments("index.php/login/v2").build()
        val request = Request.Builder().url(url).post(ByteArray(0).toRequestBody()).build()
        val body = client.newCall(request).execute().use { r ->
            if (!r.isSuccessful) throw IOException("This doesn't look like a Nextcloud server (HTTP ${r.code})")
            r.body?.string().orEmpty()
        }
        val start = json.decodeFromString(LoginFlowStart.serializer(), body)
        val endpoint = start.poll.endpoint.toHttpUrlOrNull() ?: throw IOException("Nextcloud sent an invalid login address")
        NextcloudLogin(start.login, endpoint, start.poll.token)
    }

    /** Polls until the user finishes signing in in the browser (Nextcloud answers 404 until then). */
    suspend fun await(
        login: NextcloudLogin,
        intervalMs: Long = 2_000,
        timeoutMs: Long = 20 * 60 * 1000L,
    ): NextcloudCredentials {
        var waited = 0L
        while (waited < timeoutMs) {
            poll(login)?.let { return it }
            delay(intervalMs)
            waited += intervalMs
        }
        throw IOException("Sign-in timed out")
    }

    private suspend fun poll(login: NextcloudLogin): NextcloudCredentials? = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(login.pollEndpoint)
            .post(FormBody.Builder().add("token", login.token).build())
            .build()
        client.newCall(request).execute().use { r ->
            when {
                r.code == 404 -> null
                !r.isSuccessful -> throw IOException("Nextcloud sign-in failed (HTTP ${r.code})")
                else -> json.decodeFromString(NextcloudCredentials.serializer(), r.body?.string().orEmpty())
            }
        }
    }
}
