package dev.johboh.alarmclock.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * The newest release or beta on GitHub. Read from the web address of the latest release, not GitHub's API,
 * which allows few requests. GitHub never counts the betas, which are in a pre-release, as the latest release.
 */
class GitHubReleases(
    private val url: String = STABLE,
    private val betaUrl: String = BETA,
    private val client: OkHttpClient = OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).build(),
) {
    /**
     * The newest release, or with [beta] the newest of the releases and the betas; null when GitHub has none that
     * says what it is. Throws IOException without a connection, and SerializationException for an answer that can't
     * be read, unless the other one has something newer than version code [installed].
     */
    suspend fun latest(beta: Boolean, installed: Long): Release? = withContext(Dispatchers.IO) {
        val answers = listOfNotNull(url, betaUrl.takeIf { beta }).map { runCatching { read(it) } }
        val newest = answers.mapNotNull { it.getOrNull() }.maxByOrNull { it.versionCode }
        if (newest == null || newest.versionCode <= installed) answers.firstNotNullOfOrNull { it.exceptionOrNull() }?.let { throw it }
        newest
    }

    private fun read(url: String): Release? =
        client.newCall(Request.Builder().url(url).build()).execute().use { response ->
            when {
                response.code == 404 -> null
                !response.isSuccessful -> throw IOException("HTTP ${response.code} from GitHub")
                else -> json.decodeFromString(Release.serializer(), response.body.string())
            }
        }

    companion object {
        const val PROJECT = "https://github.com/Johboh/alarm-clock"
        const val PRIVACY = "$PROJECT/blob/main/PRIVACY.md"
        private const val STABLE = "$PROJECT/releases/latest/download/latest.json"
        private const val BETA = "$PROJECT/releases/download/beta/latest.json"
        private val json = Json { ignoreUnknownKeys = true }
    }
}
