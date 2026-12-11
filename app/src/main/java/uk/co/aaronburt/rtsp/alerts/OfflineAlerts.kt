package uk.co.aaronburt.rtsp.alerts

import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import uk.co.aaronburt.rtsp.data.Camera
import uk.co.aaronburt.rtsp.data.CameraConnectionStatus
import uk.co.aaronburt.rtsp.data.splitCredentials
import uk.co.aaronburt.rtsp.discovery.LocalAddress
import uk.co.aaronburt.rtsp.discovery.Subnet

/** What the offline alerts remember between runs, since background checks often start a fresh process. */
interface OfflineAlertStore {
    var enabled: Boolean

    /** Cameras already alerted as offline, so one outage gives one alert. */
    var alerted: Set<String>

    /** The local network each camera was last seen online from, or "*" for one on a public address. */
    var seenFrom: Map<String, String>
}

class InMemoryOfflineAlertStore(
    override var enabled: Boolean = false,
    override var alerted: Set<String> = emptySet(),
    override var seenFrom: Map<String, String> = emptyMap(),
) : OfflineAlertStore

class SharedOfflineAlertStore(private val prefs: SharedPreferences) : OfflineAlertStore {
    override var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_ENABLED, value).apply()

    override var alerted: Set<String>
        get() = prefs.getStringSet(KEY_ALERTED, null)?.toSet().orEmpty()
        set(value) = prefs.edit().putStringSet(KEY_ALERTED, value).apply()

    override var seenFrom: Map<String, String>
        get() = prefs.getStringSet(KEY_SEEN_FROM, null).orEmpty().mapNotNull { entry ->
            val split = entry.lastIndexOf(SEPARATOR)
            if (split <= 0) null else entry.substring(0, split) to entry.substring(split + 1)
        }.toMap()
        set(value) = prefs.edit().putStringSet(KEY_SEEN_FROM, value.map { (id, net) -> "$id$SEPARATOR$net" }.toSet()).apply()

    companion object {
        const val PREFS = "offline_alerts"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_ALERTED = "alerted"
        private const val KEY_SEEN_FROM = "seen_from"
        private const val SEPARATOR = '|'
    }
}

/** What to do after a status change: alert for these cameras, and clear the alerts of the recovered ones. */
data class OfflineAlertChanges(val wentOffline: List<Camera>, val recovered: List<String>) {
    val isEmpty: Boolean get() = wentOffline.isEmpty() && recovered.isEmpty()
}

/**
 * Decides when a camera's outage is worth a notification.
 *
 * A camera on a private address (192.168.x.x and the like) can only be reached from its own network, so
 * away from home every such camera looks offline. Those only alert while the phone is on the same local
 * network it last saw that camera online from. Cameras reached by host name or public address always can.
 * A camera never seen online from here does not alert, since it may never have worked.
 */
class OfflineAlerts(
    private val store: OfflineAlertStore,
    private val onEnabledChanged: (Boolean) -> Unit = {},
) {
    private val mutableEnabled = MutableStateFlow(store.enabled)
    val enabled: StateFlow<Boolean> = mutableEnabled.asStateFlow()

    fun setEnabled(enabled: Boolean) {
        store.enabled = enabled
        mutableEnabled.value = enabled
        onEnabledChanged(enabled)
    }

    /** [network] is [networkKey] of the phone's current local network, or null when it is on none. */
    @Synchronized
    fun update(cameras: List<Camera>, network: String?): OfflineAlertChanges {
        if (cameras.isEmpty()) return OfflineAlertChanges(emptyList(), emptyList())
        val ids = cameras.map { it.id }.toSet()
        val alerted = store.alerted.filterTo(mutableSetOf()) { it in ids }
        val seenFrom = store.seenFrom.filterKeys { it in ids }.toMutableMap()
        val wentOffline = mutableListOf<Camera>()
        val recovered = mutableListOf<String>()
        for (camera in cameras) {
            // Where this camera has to be seen from: its own local network, or anywhere for a public one.
            val from = if (isPrivateHost(cameraHost(camera.activeUrl))) network else ANYWHERE
            when (camera.connectionStatus) {
                CameraConnectionStatus.Online -> {
                    if (from != null) seenFrom[camera.id] = from
                    if (alerted.remove(camera.id)) recovered += camera.id
                }
                CameraConnectionStatus.Offline -> {
                    if (camera.id in alerted || !mutableEnabled.value) continue
                    if (from == null || seenFrom[camera.id] != from) continue
                    alerted += camera.id
                    wentOffline += camera
                }
                else -> Unit
            }
        }
        store.alerted = alerted
        store.seenFrom = seenFrom
        return OfflineAlertChanges(wentOffline, recovered)
    }

    private companion object {
        const val ANYWHERE = "*"
    }
}

/** Identifies a local network by its IPv4 subnet, such as "192.168.1.0/24". */
fun networkKey(local: LocalAddress?): String? {
    val address = local ?: return null
    val ip = Subnet.toInt(address.address) ?: return null
    val prefix = address.prefixLength.coerceIn(0, 32)
    val mask = if (prefix == 0) 0 else -1 shl (32 - prefix)
    return "${Subnet.fromInt(ip and mask)}/$prefix"
}

/** The host of an rtsp:// URL, without credentials, port or path. */
fun cameraHost(url: String): String? {
    val clean = splitCredentials(url).url
    val rest = clean.substringAfter("://", missingDelimiterValue = "")
    if (rest.isEmpty()) return null
    val authority = rest.substringBefore('/')
    if (authority.startsWith("[")) return authority.substringBefore(']').removePrefix("[")
    return authority.substringBefore(':').ifEmpty { null }
}

/** True for IPv4 addresses that only work inside a local network. */
fun isPrivateHost(host: String?): Boolean {
    val ip = host?.let(Subnet::toInt) ?: return false
    val a = (ip ushr 24) and 0xff
    val b = (ip ushr 16) and 0xff
    return a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168) || (a == 169 && b == 254)
}
