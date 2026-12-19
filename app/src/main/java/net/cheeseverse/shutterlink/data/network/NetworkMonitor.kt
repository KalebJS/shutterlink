package net.cheeseverse.shutterlink.data.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest

class NetworkMonitor(context: Context) {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    @Volatile
    private var connectedWifiNetwork: Network? = null

    init {
        val manager = connectivity
        if (manager != null) {
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    connectedWifiNetwork = network
                }

                override fun onLost(network: Network) {
                    if (connectedWifiNetwork == network) connectedWifiNetwork = null
                }
            }
            // Track the connected Wi-Fi network regardless of whether it is the active/default
            // network. The camera's direct Wi-Fi has no internet, so Android often keeps
            // cellular as the active network while the camera Wi-Fi stays connected.
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()
            runCatching { manager.registerNetworkCallback(request, callback) }
        }
    }

    fun wifiTransportNetwork(): Network? {
        val manager = connectivity ?: return null
        val active = manager.activeNetwork
        val caps = active?.let { manager.getNetworkCapabilities(it) }
        if (active != null && caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) {
            return active
        }
        return connectedWifiNetwork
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
