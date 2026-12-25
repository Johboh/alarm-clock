package dev.johboh.alarmclock.update

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** The newest release: `latest.json` of the latest release on GitHub, made by tools/release-files.py. */
@Serializable
data class Release(
    @SerialName("package") val packageName: String,
    @SerialName("version_code") val versionCode: Long,
    @SerialName("version_name") val versionName: String,
    val size: Long,
    /** Of the APK, lower-case hex. */
    val sha256: String,
    /** The APK's whole address. */
    val url: String,
    /** Everything in the changelog, newest first. */
    val changes: List<ReleaseNote> = emptyList(),
) {
    val isBeta: Boolean get() = isBeta(versionName)
}

/** A build between two releases, such as 0.5.0-dev.7. */
fun isBeta(versionName: String): Boolean = '-' in versionName

/** One change, in a short line, and the version that brought it. */
@Serializable
data class ReleaseNote(
    @SerialName("version_code") val versionCode: Long,
    val note: String,
)
