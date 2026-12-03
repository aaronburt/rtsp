package uk.co.aaronburt.rtsp.discovery

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import java.net.Inet4Address

/** The device's Wi-Fi or Ethernet address, and a multicast lock so ONVIF replies are not filtered out. */
class AndroidLocalNetwork(context: Context) : LocalNetwork {
    private val appContext = context.applicationContext

    override fun localAddress(): LocalAddress? {
        val connectivity = appContext.getSystemService(ConnectivityManager::class.java) ?: return null
        val network = connectivity.activeNetwork ?: return null
        val capabilities = connectivity.getNetworkCapabilities(network) ?: return null
        val local = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        if (!local) return null
        val link = connectivity.getLinkProperties(network) ?: return null
        val address = link.linkAddresses.firstOrNull { it.address is Inet4Address && !it.address.isLoopbackAddress }
            ?: return null
        val host = address.address.hostAddress ?: return null
        return LocalAddress(host, address.prefixLength)
    }

    override suspend fun <T> withMulticastLock(block: suspend () -> T): T {
        val wifi = appContext.getSystemService(WifiManager::class.java)
        val lock = wifi?.createMulticastLock("rtsp-camera-discovery")?.apply {
            setReferenceCounted(false)
            acquire()
        }
        try {
            return block()
        } finally {
            lock?.release()
        }
    }
}
