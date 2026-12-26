package dev.johboh.alarmclock.hass

import android.app.PendingIntent
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkCapabilities.TRANSPORT_BLUETOOTH
import android.net.NetworkCapabilities.TRANSPORT_CELLULAR
import android.net.NetworkCapabilities.TRANSPORT_ETHERNET
import android.net.NetworkCapabilities.TRANSPORT_VPN
import android.net.NetworkCapabilities.TRANSPORT_WIFI
import android.net.NetworkRequest
import dev.johboh.alarmclock.alarm.AlarmReceiver
import dev.johboh.alarmclock.log.Logger
import dev.johboh.alarmclock.log.error
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Has Android tell when the phone gets another connection, also while the app isn't running. Any kind can be the one
 * that leads to Home Assistant: the Wi-Fi at home, a VPN, or mobile data. [HassWorker] can be half an hour from its
 * next try by then.
 */
class HassNetwork(private val context: Context, private val log: Logger) {
    private val manager = context.getSystemService(ConnectivityManager::class.java)

    /**
     * Home Assistant couldn't be reached. [AlarmReceiver] hears of every kind of connection that the phone doesn't have
     * now and gets later. Of one that it has, Android would tell at once, and again after every try.
     */
    @Synchronized
    fun awaitChange() {
        // Android would keep the last ones too, and tell about each.
        stop()
        val present = connected()
        for (transport in TRANSPORTS) {
            val request = request(transport)
            if (present.any(request::canBeSatisfiedBy)) continue
            try {
                manager.registerNetworkCallback(request, intent(transport))
            } catch (e: RuntimeException) {
                // There are only so many for each app. HassWorker goes on without this.
                log.error("Could not ask Android to tell when the network changes", e)
            }
        }
    }

    /** There is nothing to send any more. */
    @Synchronized
    fun stop() = TRANSPORTS.forEach { manager.unregisterNetworkCallback(intent(it)) }

    /** Android tells about a new network a moment before the phone uses it. Waits for that, but not for long: it may never do. */
    suspend fun settle(transport: Int) {
        withTimeoutOrNull(SETTLE_MS) {
            while (manager.getNetworkCapabilities(manager.activeNetwork)?.hasTransport(transport) != true) delay(200)
        }
    }

    @Suppress("DEPRECATION") // What replaces it only works while the app runs.
    private fun connected(): List<NetworkCapabilities> = manager.allNetworks.mapNotNull(manager::getNetworkCapabilities)

    private fun request(transport: Int): NetworkRequest {
        val request = NetworkRequest.Builder()
            .addTransportType(transport)
            // Not mobile data that Android only keeps ready behind Wi-Fi.
            .addCapability(NetworkCapabilities.NET_CAPABILITY_FOREGROUND)
        // A VPN that only leads home doesn't count as a way to the internet.
        if (transport == TRANSPORT_VPN) request.removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        else request.addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        return request.build()
    }

    /** One for each, by its identifier: Android takes those that differ only in the extras for the same. */
    private fun intent(transport: Int): PendingIntent = PendingIntent.getBroadcast(
        context,
        0,
        AlarmReceiver.networkIntent(context, transport),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private companion object {
        val TRANSPORTS = listOf(TRANSPORT_WIFI, TRANSPORT_CELLULAR, TRANSPORT_ETHERNET, TRANSPORT_BLUETOOTH, TRANSPORT_VPN)
        const val SETTLE_MS = 5_000L
    }
}
