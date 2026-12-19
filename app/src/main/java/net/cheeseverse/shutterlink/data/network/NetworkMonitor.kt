package net.cheeseverse.shutterlink.data.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest

class NetworkMonitor(context: Context) {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)

    fun wifiTransportNetwork(): Network? {
        val active = connectivity?.activeNetwork ?: return null
        val caps = connectivity.getNetworkCapabilities(active) ?: return null
        return active.takeIf { caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) }
    }

    fun isInternetReadyWifi(): Boolean {
        val active = connectivity?.activeNetwork ?: return false
        val caps = connectivity.getNetworkCapabilities(active) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    fun isInternetReady(): Boolean {
        val active = connectivity?.activeNetwork ?: return false
        val caps = connectivity.getNetworkCapabilities(active) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    /** Calls [onInternetReady] whenever a validated internet network becomes the active one. */
    fun observeInternetReady(onInternetReady: () -> Unit): AutoCloseable? {
        val manager = connectivity ?: return null
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                ) {
                    onInternetReady()
                }
            }
        }
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            .build()
        return runCatching {
            manager.registerNetworkCallback(request, callback)
            AutoCloseable { runCatching { manager.unregisterNetworkCallback(callback) } }
        }.getOrNull()
    }
}
