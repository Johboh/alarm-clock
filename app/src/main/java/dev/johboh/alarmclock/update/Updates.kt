package dev.johboh.alarmclock.update

import dev.johboh.alarmclock.describe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException
import java.io.IOException

/** The app as installed. */
data class InstalledApp(val packageName: String, val versionCode: Long, val versionName: String)

data class UpdateState(
    /** The newest release, when it is newer than this app; its changes are those since this app. */
    val available: Release? = null,
    /** The update dialog is open. */
    val prompt: Boolean = false,
    val checking: Boolean = false,
    /** 0..1 while downloading. */
    val progress: Float? = null,
    /** One line for the settings and the dialog: "Up to date", an error, … */
    val status: String? = null,
)

/**
 * Updates from the releases on GitHub: looked for when the app is opened and from the settings. A newer
 * release offers itself in a dialog; Update downloads, checks and installs it.
 *
 * [installer] is null for debug builds (another package): then nothing is looked for.
 */
class Updates(
    private val app: InstalledApp,
    private val releases: GitHubReleases,
    private val installer: Installer?,
    private val scope: CoroutineScope,
    private val log: suspend (String) -> Unit,
    /** May the app look by itself when it is opened? */
    private val mayLook: () -> Boolean = { true },
    /** Does the user want betas too? */
    private val wantsBeta: () -> Boolean = { false },
    private val now: () -> Long = System::currentTimeMillis,
) {
    val supported: Boolean get() = installer != null
    val currentVersion: String get() = app.versionName

    private val _state = MutableStateFlow(UpdateState())
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    /** When GitHub last answered, and what the user put off. The process can live for days. */
    @Volatile private var answeredAt: Long? = null
    @Volatile private var later: Later? = null

    private data class Later(val versionCode: Long, val at: Long)

    private var checkJob: Job? = null
    private var installJob: Job? = null

    /** Each time the app comes to the front; asks GitHub at most once an hour, unless turned off. */
    fun opened() {
        if (mayLook() && isPast(answeredAt, CHECK_EVERY_MS)) check(asked = false)
    }

    /** Settings: Check for updates. */
    fun checkNow() = check(asked = true)

    /** Stable or Beta was chosen: what was offered no longer counts, and GitHub is asked again. */
    fun channelChanged() {
        if (installJob?.isActive == true) return
        val before = checkJob
        checkJob = null
        before?.cancel()
        _state.value = UpdateState()
        check(asked = true, after = before)
    }

    /** For tests: waits for the check in progress, if any. */
    internal suspend fun awaitCheck() {
        checkJob?.join()
    }

    /** True when [at] is [ms] ago or more, was never, or is in the future (the clock was changed). */
    private fun isPast(at: Long?, ms: Long): Boolean = at == null || now() - at !in 0 until ms

    /** [after]: a cancelled check, which must be over before this one shows anything. */
    private fun check(asked: Boolean, after: Job? = null) {
        if (installer == null || checkJob?.isActive == true || installJob?.isActive == true) return
        checkJob = scope.launch {
            after?.join()
            _state.update { it.copy(checking = true, status = if (asked) "Checking…" else it.status) }
            val status = try {
                val release = releases.latest(wantsBeta(), app.versionCode)
                answeredAt = now()
                offer(release, asked)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                "Could not reach GitHub to check for updates (${e.describe()})"
            } catch (e: SerializationException) {
                "Could not read GitHub's answer about updates"
            } catch (e: Exception) {
                "Could not check for updates (${e.describe()})"
            }
            _state.update { it.copy(checking = false, status = status) }
            log(status)
        }
    }

    /** Takes in GitHub's answer; returns what to say about it. */
    private fun offer(release: Release?, asked: Boolean): String {
        if (release == null || release.packageName != app.packageName || release.versionCode <= app.versionCode) {
            _state.update { it.copy(available = null, prompt = false) }
            // Android refuses an older version.
            if (isBeta(app.versionName) && !wantsBeta()) return "You keep this beta until a newer stable version is released"
            return if (release == null) "There is no update on GitHub" else "You have the latest version"
        }
        val putOff = later?.let { it.versionCode == release.versionCode && !isPast(it.at, LATER_MS) } ?: false
        _state.update {
            it.copy(
                available = release.copy(changes = release.changes.filter { c -> c.versionCode > app.versionCode }),
                prompt = it.prompt || asked || !putOff,
            )
        }
        return "Version ${release.versionName} is available"
    }

    /** Settings: Update. Opens the dialog. */
    fun showPrompt() = _state.update { it.copy(prompt = it.available != null) }

    /** Dialog: Later. Offered again when the app is opened a day later. */
    fun dismiss() {
        if (installJob?.isActive == true) return
        _state.value.available?.let { later = Later(it.versionCode, now()) }
        _state.update { it.copy(prompt = false) }
    }

    /** Dialog: Update. */
    fun install() {
        val installer = installer ?: return
        val release = _state.value.available ?: return
        if (installJob?.isActive == true) return
        installJob = scope.launch {
            _state.update { it.copy(progress = 0f, status = "Downloading ${release.versionName}…") }
            log("Updating to ${release.versionName}")
            try {
                installer.install(
                    release,
                    onProgress = { p -> _state.update { it.copy(progress = p) } },
                    onEvent = { event -> done(event.text()) },
                )
                // Nothing heard from the installer yet.
                _state.update { if (it.progress == null) it else it.copy(progress = null, status = "Installing ${release.versionName}…") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                done("The update failed: ${if (e is IOException) e.message else e.describe()}")
            }
        }
    }

    private fun done(status: String) {
        _state.update { it.copy(progress = null, status = status) }
        scope.launch { log(status) }
    }

    private fun InstallEvent.text(): String = when (this) {
        InstallEvent.Confirming -> "Android asks you to confirm the update"
        InstallEvent.NeedsPermission -> "Allow HAlarm Clock to install apps, then tap Update again"
        InstallEvent.Cancelled -> "The update was cancelled"
        is InstallEvent.Failed -> "The update failed: $message"
    }

    companion object {
        const val CHECK_EVERY_MS = 60 * 60 * 1000L
        const val LATER_MS = 24 * 60 * 60 * 1000L
    }
}
