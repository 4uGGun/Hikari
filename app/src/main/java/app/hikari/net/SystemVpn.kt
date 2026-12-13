package app.hikari.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.stateIn

/** Tracks whether Android's default network for Hikari is a VPN. Hikari's own tunnel is a local proxy. */
internal fun observeSystemVpn(context: Context, scope: CoroutineScope): StateFlow<Boolean> {
    val connectivity = context.getSystemService(ConnectivityManager::class.java)
    fun isVpn(network: Network?) =
        network?.let { connectivity.getNetworkCapabilities(it) }?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true

    return callbackFlow {
        val lock = Any()
        var currentNetwork: Network? = null
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                synchronized(lock) {
                    currentNetwork = network
                    trySend(capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN))
                }
            }

            override fun onLost(network: Network) {
                synchronized(lock) {
                    if (network == currentNetwork) {
                        currentNetwork = null
                        trySend(false)
                    }
                }
            }
        }
        synchronized(lock) {
            connectivity.registerDefaultNetworkCallback(callback)
            currentNetwork = connectivity.activeNetwork
            trySend(isVpn(currentNetwork))
        }
        awaitClose { connectivity.unregisterNetworkCallback(callback) }
    }.conflate().stateIn(scope, SharingStarted.Eagerly, isVpn(connectivity.activeNetwork))
}