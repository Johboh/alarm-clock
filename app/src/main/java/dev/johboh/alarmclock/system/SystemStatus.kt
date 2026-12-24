package dev.johboh.alarmclock.system

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.PowerManager
import androidx.concurrent.futures.await
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.PackageManagerCompat
import androidx.core.content.UnusedAppRestrictionsConstants
import dev.johboh.alarmclock.alarm.AndroidAlarmScheduler

/** Everything outside the app that decides whether an alarm rings and can be seen. */
data class SystemStatus(
    val exactAlarms: Boolean,
    val notifications: Boolean,
    /** The ringing screen may open over the lock screen. */
    val fullScreen: Boolean,
    val alarmVolumeOn: Boolean,
    /** "Do not disturb" is set to total silence, which silences alarms too. */
    val totalSilence: Boolean,
    val ignoringBatteryOptimizations: Boolean,
    /** Android pauses ("hibernates") apps that aren't opened for months, and their alarms with them. */
    val hibernationEnabled: Boolean,
    /** Null before Android 17, which is when the permission was added. */
    val localNetwork: Boolean?,
) {
    companion object {
        suspend fun read(context: Context) = SystemStatus(
            exactAlarms = AndroidAlarmScheduler.canBeExact(context),
            notifications = NotificationManagerCompat.from(context).areNotificationsEnabled(),
            fullScreen = Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE ||
                context.getSystemService(NotificationManager::class.java).canUseFullScreenIntent(),
            alarmVolumeOn = context.getSystemService(AudioManager::class.java).getStreamVolume(AudioManager.STREAM_ALARM) > 0,
            totalSilence = context.getSystemService(NotificationManager::class.java).currentInterruptionFilter ==
                NotificationManager.INTERRUPTION_FILTER_NONE,
            ignoringBatteryOptimizations = context.getSystemService(PowerManager::class.java)
                .isIgnoringBatteryOptimizations(context.packageName),
            hibernationEnabled = hibernationEnabled(context),
            localNetwork = localNetworkGranted(context),
        )

        fun localNetworkGranted(context: Context): Boolean? =
            if (Build.VERSION.SDK_INT >= 37) {
                ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED
            } else {
                null
            }

        /** Before Android 12 an unused app only loses its permissions. It has none that an alarm needs. */
        private suspend fun hibernationEnabled(context: Context): Boolean =
            PackageManagerCompat.getUnusedAppRestrictionsStatus(context).await() == UnusedAppRestrictionsConstants.API_31
    }
}
