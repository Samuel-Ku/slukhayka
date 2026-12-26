package com.slukhayka.audiobooks.data.recommend

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.PowerManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Subscribed only by a resumed Home with a configured graph. No timer or background work. */
internal fun Context.graphDownloadConditions(): Flow<Boolean> {
    val connectivity = getSystemService(ConnectivityManager::class.java)
    val battery = getSystemService(BatteryManager::class.java)
    val power = getSystemService(PowerManager::class.java)
    return callbackFlow<Unit> {
        val changes = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { trySend(Unit) }
            override fun onLost(network: Network) { trySend(Unit) }
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) { trySend(Unit) }
        }
        val charging = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) { trySend(Unit) }
        }
        val filter = IntentFilter().apply {
            addAction(BatteryManager.ACTION_CHARGING)
            addAction(BatteryManager.ACTION_DISCHARGING)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        }
        val watchingNetwork = runCatching { connectivity?.registerDefaultNetworkCallback(changes) }.isSuccess
        val watchingPower = runCatching {
            ContextCompat.registerReceiver(this@graphDownloadConditions, charging, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        }.isSuccess
        if (watchingNetwork && watchingPower) trySend(Unit) else close()
        awaitClose {
            if (watchingNetwork) runCatching { connectivity?.unregisterNetworkCallback(changes) }
            if (watchingPower) runCatching { unregisterReceiver(charging) }
        }
    }.conflate().map {
        // Query the current default route outside the callback, including on initial subscription.
        runCatching {
            val caps = connectivity?.getNetworkCapabilities(connectivity.activeNetwork) ?: return@runCatching false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
                battery?.isCharging == true && power?.isPowerSaveMode == false
        }.getOrDefault(false)
    }.distinctUntilChanged()
}
