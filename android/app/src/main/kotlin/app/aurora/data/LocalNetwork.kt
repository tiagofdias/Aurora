package app.aurora.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import java.net.Inet4Address
import java.net.InetAddress
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/** This device's address on the local network, or null when it isn't on one. */
fun localAddress(context: Context): InetAddress? {
    val network = context.getSystemService(ConnectivityManager::class.java)
    val links = network.getLinkProperties(network.activeNetwork)?.linkAddresses.orEmpty().map { it.address }
    return links.firstOrNull { it is Inet4Address && it.isSiteLocalAddress } ?: links.firstOrNull { it is Inet4Address }
}

/** Sends each time this device gets a working connection, and once at the start if it has one. */
fun connections(context: Context): Flow<Unit> = callbackFlow {
    val manager = context.getSystemService(ConnectivityManager::class.java)
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            trySend(Unit)
        }
    }
    manager.registerDefaultNetworkCallback(callback)
    awaitClose { manager.unregisterNetworkCallback(callback) }
}
