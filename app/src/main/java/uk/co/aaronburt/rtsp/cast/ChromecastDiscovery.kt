package uk.co.aaronburt.rtsp.cast

import uk.co.aaronburt.rtsp.diagnostics.AppLog
import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import java.util.ArrayDeque
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

private const val SERVICE_TYPE = "_googlecast._tcp."

/**
 * Finds Google Cast devices (Chromecast, Google TV, Nest speakers with screens) with mDNS, through
 * Android's own service discovery, so no Google Play services are needed. Runs until collection stops.
 */
class ChromecastDiscovery(context: Context) {
    private val nsd = context.applicationContext.getSystemService(NsdManager::class.java)

    fun search(): Flow<CastDevice.Chromecast> = callbackFlow {
        val manager = nsd ?: run {
            close()
            return@callbackFlow
        }
        // Before Android 14, NSD can only resolve one service at a time, so resolve them in turn.
        val queue = ArrayDeque<NsdServiceInfo>()
        var resolving = false
        val seen = mutableSetOf<String>()

        fun resolveNext() {
            if (resolving) return
            val next = synchronized(queue) { queue.pollFirst() } ?: return
            resolving = true
            @Suppress("DEPRECATION")
            manager.resolveService(next, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    AppLog.w("Chromecast", "Could not resolve '${serviceInfo.serviceName}' (error $errorCode)")
                    resolving = false
                    resolveNext()
                }

                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    resolving = false
                    toDevice(serviceInfo)?.let { device ->
                        if (seen.add(device.id)) {
                            AppLog.i("Chromecast", "Found '${device.name}' at ${device.host}:${device.port}")
                            trySend(device)
                        }
                    }
                    resolveNext()
                }
            })
        }

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                AppLog.w("Chromecast", "Discovery failed to start (error $errorCode)")
                close()
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                synchronized(queue) { queue.addLast(serviceInfo) }
                // Callbacks arrive on one NSD thread, so this does not race with the resolve listener.
                resolveNext()
            }
        }
        manager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        awaitClose { runCatching { manager.stopServiceDiscovery(listener) } }
    }

    private fun toDevice(info: NsdServiceInfo): CastDevice.Chromecast? {
        @Suppress("DEPRECATION")
        val host = info.host?.hostAddress ?: return null
        val attributes = info.attributes
        fun attribute(key: String): String? = attributes[key]?.toString(Charsets.UTF_8)?.takeIf { it.isNotBlank() }
        val name = attribute("fn") ?: info.serviceName
        val id = attribute("id") ?: info.serviceName
        // Audio-only devices (speakers, groups) cannot show video.
        val capabilities = attribute("ca")?.toIntOrNull()
        if (capabilities != null && capabilities and 1 == 0) return null
        return CastDevice.Chromecast(id = "cast:$id", name = name, host = host, port = info.port)
    }
}
