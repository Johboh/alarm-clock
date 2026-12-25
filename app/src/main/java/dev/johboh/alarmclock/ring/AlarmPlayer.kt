package dev.johboh.alarmclock.ring

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import dev.johboh.alarmclock.R
import dev.johboh.alarmclock.alarm.Alarm
import dev.johboh.alarmclock.alarm.SoundKind
import dev.johboh.alarmclock.log.Logger
import dev.johboh.alarmclock.log.error
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

/**
 * Plays an alarm over and over, at the alarm volume, and vibrates. If its sound can't be played it takes
 * the phone's alarm sound, and if that fails too, the beep that comes with the app. Main thread only.
 */
class AlarmPlayer(private val context: Context, private val sounds: SoundStore, private val scope: CoroutineScope, private val log: Logger) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ALARM)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(attributes).build()
    private val vibrator: Vibrator =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Vibrator::class.java)
        }

    private var player: MediaPlayer? = null
    private var job: Job? = null

    fun start(alarm: Alarm, fadeIn: Boolean) {
        stop()
        if (alarm.vibrate) vibrate()
        if (alarm.sound.kind == SoundKind.SILENT) return
        audio.requestAudioFocus(focus)
        play(candidates(alarm), fadeIn)
    }

    fun stop() {
        job?.cancel()
        job = null
        player?.release()
        player = null
        vibrator.cancel()
        audio.abandonAudioFocusRequest(focus)
    }

    /** Each a way to point a player at a sound, best first. The last one is part of the app. */
    private fun candidates(alarm: Alarm): List<MediaPlayer.() -> Unit> = buildList {
        if (alarm.sound.kind == SoundKind.FILE) add { setDataSource(sounds.file(alarm.sound).path) }
        add {
            val uri = RingtoneManager.getActualDefaultRingtoneUri(context, RingtoneManager.TYPE_ALARM)
                ?: error("The phone has no alarm sound")
            setDataSource(context, uri)
        }
        add { context.resources.openRawResourceFd(R.raw.beep).use { setDataSource(it.fileDescriptor, it.startOffset, it.length) } }
    }

    private fun play(candidates: List<MediaPlayer.() -> Unit>, fadeIn: Boolean) {
        val source = candidates.firstOrNull() ?: return
        val rest = candidates.drop(1)
        job?.cancel()
        job = scope.launch {
            val next = MediaPlayer()
            player = next
            try {
                next.setAudioAttributes(attributes)
                next.setWakeMode(context, PowerManager.PARTIAL_WAKE_LOCK)
                next.isLooping = true
                next.setOnErrorListener { failed, what, extra ->
                    log.error("The sound stopped (error $what/$extra). Takes the next one")
                    if (player === failed) {
                        failed.release()
                        player = null
                        play(rest, fadeIn = false)
                    }
                    true
                }
                withContext(Dispatchers.IO) {
                    next.source()
                    next.prepare()
                }
                val full = if (inCall()) IN_CALL_VOLUME else 1f
                val first = if (fadeIn) full * FADE_FROM else full
                next.setVolume(first, first)
                next.start()
                if (fadeIn) {
                    for (step in 1..FADE_STEPS) {
                        delay(FADE_MS / FADE_STEPS)
                        // Hearing is logarithmic: the square sounds even.
                        val volume = full * (FADE_FROM + (1 - FADE_FROM) * step * step / (FADE_STEPS * FADE_STEPS))
                        next.setVolume(volume, volume)
                    }
                }
            } catch (e: CancellationException) {
                throw e // stopped: whoever did that releases the player
            } catch (e: Exception) {
                if (player !== next) return@launch // stopped while it was getting ready
                log.error("Can't play the sound. Takes the next one", e)
                next.release()
                player = null
                play(rest, fadeIn)
            }
        }
    }

    /** During a call the alarm is a hint, not a blast in the ear. */
    private fun inCall() = audio.mode == AudioManager.MODE_IN_CALL || audio.mode == AudioManager.MODE_IN_COMMUNICATION

    @Suppress("DEPRECATION") // The replacement needs Android 13.
    private fun vibrate() = vibrator.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 500, 500), 0), attributes)

    private companion object {
        const val IN_CALL_VOLUME = 0.12f
        const val FADE_FROM = 0.1f
        const val FADE_MS = 30_000L
        const val FADE_STEPS = 60
    }
}
