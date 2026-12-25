package dev.johboh.alarmclock.ring

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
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
import dev.johboh.alarmclock.system.RingSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

/** What is connected to listen with instead of the phone's speaker, best first. */
private val HEADPHONES = mapOf(
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES to "wired headphones",
    AudioDeviceInfo.TYPE_WIRED_HEADSET to "a wired headset",
    AudioDeviceInfo.TYPE_USB_HEADSET to "a USB headset",
    AudioDeviceInfo.TYPE_HEARING_AID to "a hearing aid",
    AudioDeviceInfo.TYPE_BLE_HEADSET to "a Bluetooth headset",
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP to "Bluetooth headphones or a Bluetooth speaker",
    AudioDeviceInfo.TYPE_BLE_SPEAKER to "a Bluetooth speaker",
)

/**
 * The type of the one output to play in, or null to leave it to Android, which plays alarms in the headphones and in
 * the speaker. [planned] is what Android would use now, if it tells: where that has no speaker, the speaker is
 * chosen, as it is what wakes somebody who doesn't wear the headphones.
 */
fun chooseOutput(alsoSpeaker: Boolean, connected: List<Int>, planned: List<Int>?): Int? {
    val headphones = HEADPHONES.keys.firstOrNull { it in connected } ?: return null
    val speaker = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
    return when {
        !alsoSpeaker -> headphones
        planned.isNullOrEmpty() || speaker in planned || speaker !in connected -> null
        else -> speaker
    }
}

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

    /** Where to play, if that isn't to be left to Android. */
    private var output: AudioDeviceInfo? = null

    fun start(alarm: Alarm, settings: RingSettings) {
        stop()
        if (alarm.vibrate ?: settings.vibrate) vibrate()
        if (alarm.sound.kind == SoundKind.SILENT) return
        audio.requestAudioFocus(focus)
        output = findOutput(settings.alsoSpeaker)
        play(candidates(alarm), settings.fadeIn)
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
                output?.let { if (!next.setPreferredDevice(it)) log.warn("Android doesn't let the app choose where the alarm is heard") }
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

    /** Without headphones, or during a call, Android knows best. */
    private fun findOutput(alsoSpeaker: Boolean): AudioDeviceInfo? {
        val connected = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
        val headphones = HEADPHONES.entries.firstOrNull { (type, _) -> connected.any { it.type == type } }?.value ?: return null
        val planned = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) audio.getAudioDevicesForAttributes(attributes).map { it.type } else null
        if (inCall()) return null
        log.info("Connected: $headphones. The alarm plays " + if (alsoSpeaker) "there and on the phone's speaker" else "only there")
        return chooseOutput(alsoSpeaker, connected.map { it.type }, planned)?.let { type -> connected.first { it.type == type } }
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
