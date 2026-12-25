package dev.johboh.alarmclock.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * The newest release on GitHub. Read from the web address of the latest release, not GitHub's API,
 * which allows few requests.
 */
class GitHubReleases(
    private val url: String = LATEST,
    private val client: OkHttpClient = OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).build(),
) {
    /**
     * The newest release, or null when GitHub has none that says what it is. Throws IOException
     * without a connection, and SerializationException for an answer that can't be read.
     */
    suspend fun latest(): Release? = withContext(Dispatchers.IO) {
        client.newCall(Request.Builder().url(url).build()).execute().use { response ->
            when {
                response.code == 404 -> null
                !response.isSuccessful -> throw IOException("HTTP ${response.code} from GitHub")
                else -> json.decodeFromString(Release.serializer(), response.body.string())
            }
        }
    }

    companion object {
        const val PROJECT = "https://github.com/Johboh/alarm-clock"
        private const val LATEST = "$PROJECT/releases/latest/download/latest.json"
        private val json = Json { ignoreUnknownKeys = true }
    }
}
