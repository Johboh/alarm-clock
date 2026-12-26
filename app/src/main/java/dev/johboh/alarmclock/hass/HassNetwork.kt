package dev.johboh.alarmclock.hass

import android.app.PendingIntent
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import dev.johboh.alarmclock.alarm.AlarmReceiver
import dev.johboh.alarmclock.log.Logger
import dev.johboh.alarmclock.log.error
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Has Android tell when the phone joins Wi-Fi, also while the app isn't running: Home Assistant can often only be
 * reached at home, and [HassWorker] can be half an hour from its next try by then.
 */
class HassNetwork(private val context: Context, private val log: Logger) {
    private val manager = context.getSystemService(ConnectivityManager::class.java)

    fun isOnWifi(): Boolean = capabilities()?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true

    /**
     * Home Assistant couldn't be reached, [onWifi] or not. [AlarmReceiver] hears of it, once, when that is different.
     * From one Wi-Fi to the next it is told about the time between them, as Android would name the first one at once.
     */
    @Synchronized
    fun awaitChange(onWifi: Boolean) {
        // Android would keep the last one too, and tell about each.
        stop()
        val request = NetworkRequest.Builder()
            .addTransportType(if (onWifi) NetworkCapabilities.TRANSPORT_CELLULAR else NetworkCapabilities.TRANSPORT_WIFI)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            // Before that, the phone still uses the network it had.
            .addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            .build()
        try {
            manager.registerNetworkCallback(request, intent(toWifi = !onWifi))
        } catch (e: RuntimeException) {
            // There are only so many for each app. HassWorker goes on without this.
            log.error("Could not ask Android to tell when the network changes", e)
        }
    }

    /** There is nothing to send any more. */
    @Synchronized
    fun stop() {
        manager.unregisterNetworkCallback(intent(toWifi = true))
        manager.unregisterNetworkCallback(intent(toWifi = false))
    }

    /** Waits a moment until the phone uses the network that Android told about. False if it doesn't. */
    suspend fun settled(onWifi: Boolean): Boolean = withTimeoutOrNull(SETTLE_MS) {
        while (capabilities() == null || isOnWifi() != onWifi) delay(200)
        true
    } ?: false

    private fun capabilities(): NetworkCapabilities? = manager.getNetworkCapabilities(manager.activeNetwork)

    /** Two that Android can tell apart: it forgets the one it has sent, some seconds later. */
    private fun intent(toWifi: Boolean): PendingIntent = PendingIntent.getBroadcast(
        context,
        0,
        AlarmReceiver.intent(context, if (toWifi) AlarmReceiver.ACTION_ON_WIFI else AlarmReceiver.ACTION_OFF_WIFI),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private companion object {
        const val SETTLE_MS = 5_000L
    }
}
