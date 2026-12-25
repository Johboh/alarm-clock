package dev.johboh.alarmclock.ring

import android.content.Context
import android.media.MediaPlayer
import android.net.Uri
import dev.johboh.alarmclock.alarm.Alarm
import dev.johboh.alarmclock.alarm.AlarmSound
import dev.johboh.alarmclock.alarm.SoundKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * The app's own copies of the chosen sounds. A copy still plays when the original was deleted, when the
 * app lost access to it, and after a restart before the phone is unlocked. And a sound that can't be
 * read or played is found out when it is chosen, not in the morning.
 *
 * [context] is the device-protected one.
 */
class SoundStore(private val context: Context) {
    private val dir = File(context.filesDir, "sounds")

    /** Not in the backup: Android makes none at all of an app with more than 25 MB. */
    private val largeDir = File(context.filesDir, "large_sounds")

    fun file(sound: AlarmSound): File = File(largeDir, sound.file).takeIf { it.isFile } ?: File(dir, sound.file)

    /** Copies [source]; throws IOException, with a message for the user, if it can't be used. */
    suspend fun add(source: Uri, title: String): AlarmSound = withContext(Dispatchers.IO) {
        dir.mkdirs()
        val temp = File.createTempFile("new", null, dir)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            try {
                val input = context.contentResolver.openInputStream(source) ?: throw IOException("nothing to read")
                input.use {
                    temp.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var size = 0L
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            size += n
                            if (size > MAX_SIZE) throw TooLarge()
                            output.write(buffer, 0, n)
                            digest.update(buffer, 0, n)
                        }
                    }
                }
            } catch (e: TooLarge) {
                throw IOException("That file is too big. Choose one that is smaller than ${MAX_SIZE / 1024 / 1024} MB", e)
            } catch (e: Exception) {
                throw IOException("The app could not read that sound. Try another one", e)
            }
            if (!plays(temp)) throw IOException("The phone can't play that file. Try another one")
            val target = if (temp.length() > MAX_BACKUP_SIZE) largeDir.apply { mkdirs() } else dir
            val file = File(target, digest.digest().toHexString().take(24))
            if (!temp.renameTo(file)) throw IOException("The sound could not be saved")
            AlarmSound(SoundKind.FILE, file.name, title, source.toString())
        } finally {
            temp.delete()
        }
    }

    /** Deletes the copies that none of [alarms] uses. Only when no alarm is being edited. */
    suspend fun clean(alarms: List<Alarm>) = withContext(Dispatchers.IO) {
        val used = alarms.map { it.sound.file }.toSet()
        listOf(dir, largeDir).flatMap { it.listFiles().orEmpty().asList() }.filter { it.name !in used }.forEach { it.delete() }
    }

    private fun plays(file: File): Boolean {
        val player = MediaPlayer()
        return try {
            player.setDataSource(file.path)
            player.prepare()
            true
        } catch (e: Exception) {
            false
        } finally {
            player.release()
        }
    }

    private class TooLarge : Exception()

    private companion object {
        const val MAX_SIZE = 50L * 1024 * 1024
        const val MAX_BACKUP_SIZE = 2L * 1024 * 1024
    }
}
