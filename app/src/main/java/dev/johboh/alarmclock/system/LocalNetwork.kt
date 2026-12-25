package dev.johboh.alarmclock.system

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.InetAddress

/**
 * Android 17 needs ACCESS_LOCAL_NETWORK to reach addresses on the local network. Without it,
 * connections aren't refused but silently time out, so failures need a hint.
 */
object LocalNetwork {

    /** Whether [url] points at the local network: a private or link-local IP, or a .local or dotless name. */
    fun isLocal(url: String): Boolean {
        val host = url.trim().toHttpUrlOrNull()?.host ?: return false
        if (host.endsWith(".local", ignoreCase = true) || !host.contains('.') && !host.contains(':')) {
            return true
        }
        val address = ipLiteral(host) ?: return false
        return address.isSiteLocalAddress || address.isLinkLocalAddress || address.isLoopbackAddress ||
            isUniqueLocalIpv6(address) || isCarrierGradeNat(address)
    }

    /** A sentence to add to a failure, or null when the permission isn't the likely cause. */
    fun failureHint(context: Context, url: String): String? =
        if (SystemStatus.localNetworkGranted(context) == false && isLocal(url)) {
            "Android doesn't let the app reach your home network. You can allow it on the app's first screen"
        } else {
            null
        }

    /** What the phone is connected with, for the log: "Wi-Fi", "mobile data, VPN". */
    fun connection(context: Context): String {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val network = manager.getNetworkCapabilities(manager.activeNetwork) ?: return "no network"
        return listOfNotNull(
            "Wi-Fi".takeIf { network.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) },
            "mobile data".takeIf { network.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) },
            "cable".takeIf { network.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) },
            "VPN".takeIf { network.hasTransport(NetworkCapabilities.TRANSPORT_VPN) },
        ).ifEmpty { listOf("another network") }.joinToString()
    }

    /** Parses an IP literal without DNS lookups; null for host names. */
    private fun ipLiteral(host: String): InetAddress? {
        val isIpv4 = host.matches(Regex("""\d{1,3}(\.\d{1,3}){3}"""))
        val isIpv6 = host.contains(':')
        if (!isIpv4 && !isIpv6) return null
        return runCatching { InetAddress.getByName(host) }.getOrNull()
    }

    private fun isUniqueLocalIpv6(address: InetAddress): Boolean {
        val bytes = address.address
        return bytes.size == 16 && (bytes[0].toInt() and 0xfe) == 0xfc
    }

    /** 100.64.0.0/10, used by e.g. Tailscale. */
    private fun isCarrierGradeNat(address: InetAddress): Boolean {
        val bytes = address.address
        return bytes.size == 4 && bytes[0].toInt() and 0xff == 100 && (bytes[1].toInt() and 0xc0) == 64
    }
}
