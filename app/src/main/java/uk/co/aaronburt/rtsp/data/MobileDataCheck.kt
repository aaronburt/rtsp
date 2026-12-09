package uk.co.aaronburt.rtsp.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/** Tells whether the phone is using mobile data right now. */
fun interface MobileDataCheck {
    fun onMobileData(): Boolean
}

val NeverOnMobileData = MobileDataCheck { false }

class AndroidMobileDataCheck(context: Context) : MobileDataCheck {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)

    override fun onMobileData(): Boolean {
        val manager = connectivity ?: return false
        val capabilities = manager.getNetworkCapabilities(manager.activeNetwork ?: return false) ?: return false
        return isMobileData(
            cellular = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
            wifi = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
            ethernet = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET),
        )
    }
}

/** A VPN reports the transports under it, so a VPN over mobile data still counts as mobile data. */
internal fun isMobileData(cellular: Boolean, wifi: Boolean, ethernet: Boolean): Boolean = cellular && !wifi && !ethernet
