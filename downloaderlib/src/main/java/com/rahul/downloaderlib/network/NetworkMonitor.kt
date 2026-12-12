package com.rahul.downloaderlib.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged

internal data class NetworkStatus(
    val connected: Boolean,
    val metered: Boolean,
    val roaming: Boolean,
) {
    /** Highest [com.rahul.downloaderlib.NetworkPolicy.code] runnable right now; -1 when offline. */
    val maxPolicyAllowed: Int
        get() = when {
            !connected -> -1
            !metered -> 2
            !roaming -> 1
            else -> 0
        }

    companion object {
        val OFFLINE: NetworkStatus = NetworkStatus(connected = false, metered = true, roaming = false)
    }
}

/** Current network capabilities as a StateFlow (no CONNECTIVITY_ACTION broadcasts, no polling). */
internal class NetworkMonitor(context: Context) {

    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private val _status = MutableStateFlow(read(cm?.let { it.getNetworkCapabilities(it.activeNetwork) }))
    val status: StateFlow<NetworkStatus> = _status.asStateFlow()

    /** Debounced: Wi-Fi ↔ LTE flaps in ~200 ms must not trigger policy decisions. */
    @OptIn(FlowPreview::class)
    val changes: Flow<NetworkStatus> = status.debounce(DEBOUNCE_MS).distinctUntilChanged()

    init {
        try {
            cm?.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    _status.value = read(caps)
                }

                override fun onLost(network: Network) {
                    _status.value = NetworkStatus.OFFLINE
                }
            })
        } catch (e: RuntimeException) {
            // SecurityException without ACCESS_NETWORK_STATE, or too many callbacks: stay with the snapshot.
        }
    }

    fun current(): NetworkStatus = _status.value

    private fun read(caps: NetworkCapabilities?): NetworkStatus {
        if (caps == null) return NetworkStatus.OFFLINE
        val connected = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        val metered = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        val roaming = if (Build.VERSION.SDK_INT >= 28) {
            !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING)
        } else {
            false
        }
        return NetworkStatus(connected, metered, roaming)
    }

    private companion object {
        const val DEBOUNCE_MS = 1_500L
    }
}
