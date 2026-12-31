package com.slukhayka.audiobooks.data.downloads

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/** The current route's snapshot, read at trigger and actual-start checks. */
fun interface AutoDownloadNetworkGate {
    fun current(): AutoDownloadNetwork?
}

/**
 * #2062 — read the active Android network without listening in the
 * background: next-chapter auto-download is allowed only on Wi-Fi that is
 * not metered and is validated. Any failure/absence is "not eligible".
 */
class AndroidAutoDownloadNetworkGate(context: Context) : AutoDownloadNetworkGate {

    private val appContext = context.applicationContext

    override fun current(): AutoDownloadNetwork? = try {
        val manager = appContext.getSystemService(ConnectivityManager::class.java)
        val network = manager?.activeNetwork
        val capabilities = network?.let { manager.getNetworkCapabilities(it) }
        capabilities?.let { caps ->
            AutoDownloadNetwork(
                wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
                metered = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
                validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            )
        }
    } catch (_: Exception) {
        null
    }
}
