package dev.johboh.alarmclock.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.SigningInfo
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.net.toUri
import dev.johboh.alarmclock.describe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** Installs a release over this app. */
interface Installer {
    /** Returns once the release is with Android's installer; [onEvent] says what became of it. */
    suspend fun install(release: Release, onProgress: (Float) -> Unit, onEvent: (InstallEvent) -> Unit)
}

sealed interface InstallEvent {
    /** Android shows its "update this app?" dialog. */
    data object Confirming : InstallEvent

    /** "Install unknown apps" is off for this app: its settings page was opened. */
    data object NeedsPermission : InstallEvent

    data object Cancelled : InstallEvent

    data class Failed(val message: String) : InstallEvent
}

/**
 * Downloads the APK into the cache, checks it (size and SHA-256 as listed with the release, the same
 * package, the same signing key, a higher version code) and hands it to [PackageInstaller]. Android
 * replaces the app and closes it; the alarms and settings stay, and SystemReceiver sets the alarms again.
 */
class ApkInstaller(context: Context) : Installer {
    private val app = context.applicationContext
    private val packages = app.packageManager
    private val dir = File(app.cacheDir, "update")
    private val statusAction = "${app.packageName}.UPDATE_STATUS"

    @Volatile private var onEvent: (InstallEvent) -> Unit = {}
    private var receiverRegistered = false

    /** The APK is larger than what the app sends, and the connection can be slow. */
    private val client = OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS).build()

    override suspend fun install(release: Release, onProgress: (Float) -> Unit, onEvent: (InstallEvent) -> Unit) {
        if (!packages.canRequestPackageInstalls()) {
            app.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${app.packageName}".toUri())
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            onEvent(InstallEvent.NeedsPermission)
            return
        }
        this.onEvent = onEvent
        withContext(Dispatchers.IO) {
            try {
                val apk = download(release, onProgress)
                check(apk)
                commit(apk)
            } finally {
                // The installer has its own copy.
                dir.deleteRecursively()
            }
        }
    }

    /** Streams the APK to the cache, hashing as it goes; throws unless size and SHA-256 match. */
    private suspend fun download(release: Release, onProgress: (Float) -> Unit): File {
        // Plain HTTP is allowed in this app, for Home Assistant at home.
        if (!release.url.startsWith("https://")) throw IOException("The release has no secure address")
        dir.deleteRecursively()
        dir.mkdirs()
        val apk = File(dir, "update.apk")
        val digest = MessageDigest.getInstance("SHA-256")
        client.newCall(Request.Builder().url(release.url).build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException("Download failed: HTTP ${response.code}")
            var done = 0L
            response.body.byteStream().use { input ->
                apk.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        done += n
                        if (done > release.size) break
                        output.write(buffer, 0, n)
                        digest.update(buffer, 0, n)
                        onProgress(done.toFloat() / release.size)
                    }
                }
            }
            if (done != release.size) throw IOException("The download has the wrong size")
        }
        if (digest.digest().toHexString() != release.sha256.lowercase()) {
            throw IOException("The download does not match the release's SHA-256")
        }
        return apk
    }

    /** The same app, the same signing key (Android would refuse otherwise, less clearly), and newer. */
    private fun check(apk: File) {
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val new = packages.getPackageArchiveInfo(apk.path, flags) ?: throw IOException("The download is not an Android app")
        val current = packages.getPackageInfo(app.packageName, flags)
        if (new.packageName != app.packageName) throw IOException("The download is another app (${new.packageName})")
        if (new.longVersionCode <= current.longVersionCode) throw IOException("The download is not newer than this app")
        if (current.signingInfo.certificates().intersect(new.signingInfo.certificates()).isEmpty()) {
            throw IOException("The download is signed with another key than this app, so Android can't update it. Uninstall the app and install the new one by hand.")
        }
    }

    private fun SigningInfo?.certificates(): Set<String> {
        val signatures = this?.let { if (it.hasMultipleSigners()) it.apkContentsSigners else it.signingCertificateHistory }
        return signatures.orEmpty().map { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).toHexString() }.toSet()
    }

    private fun commit(apk: File) {
        registerReceiver()
        val installer = packages.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(app.packageName)
            setSize(apk.length())
        }
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                session.openWrite("update.apk", 0, apk.length()).use { output ->
                    apk.inputStream().use { it.copyTo(output) }
                    session.fsync(output)
                }
                // Mutable: the installer fills in the status. Explicit (setPackage), as Android 14 requires.
                val status = PendingIntent.getBroadcast(
                    app,
                    id,
                    Intent(statusAction).setPackage(app.packageName),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                )
                session.commit(status.intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(id) }
            throw e
        }
    }

    private fun registerReceiver() {
        if (receiverRegistered) return
        receiverRegistered = true
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                    PackageInstaller.STATUS_PENDING_USER_ACTION -> onEvent(confirm(intent))
                    PackageInstaller.STATUS_SUCCESS -> {} // the app is being replaced (and closed)
                    PackageInstaller.STATUS_FAILURE_ABORTED -> onEvent(InstallEvent.Cancelled)
                    else -> onEvent(
                        InstallEvent.Failed(intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "installer status $status"),
                    )
                }
            }
        }
        ContextCompat.registerReceiver(app, receiver, IntentFilter(statusAction), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    /** Opens Android's own "update this app?" dialog. */
    private fun confirm(status: Intent): InstallEvent {
        val dialog = IntentCompat.getParcelableExtra(status, Intent.EXTRA_INTENT, Intent::class.java)
            ?: return InstallEvent.Failed("Android did not show its install dialog")
        return try {
            app.startActivity(dialog.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            InstallEvent.Confirming
        } catch (e: Exception) {
            InstallEvent.Failed("Could not open Android's install dialog: ${e.describe()}")
        }
    }
}
