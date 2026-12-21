package com.easyshare.util

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.Settings
import java.net.Inet4Address
import java.net.NetworkInterface

object DeviceInfo {

    /** The name the user gave the device in Settings, or its model. */
    fun name(context: Context): String {
        val custom = if (Build.VERSION.SDK_INT >= 25) {
            Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
        } else {
            null
        }
        if (!custom.isNullOrBlank()) return custom.trim()
        val manufacturer = Build.MANUFACTURER.replaceFirstChar { it.uppercase() }
        val model = Build.MODEL
        return if (model.startsWith(manufacturer, ignoreCase = true)) model else "$manufacturer $model"
    }

    /** IPv4 addresses of this device on Wi-Fi / hotspot networks, best first. */
    fun localAddresses(): List<String> {
        val interfaces = try {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        } catch (e: Exception) {
            emptyList()
        }
        return interfaces
            .filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
            .filterNot { iface -> CELLULAR_PREFIXES.any { iface.name.startsWith(it) } }
            .sortedBy { iface -> if (LAN_PREFIXES.any { iface.name.startsWith(it) }) 0 else 1 }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .filter { !it.isLoopbackAddress && !it.isLinkLocalAddress }
            .mapNotNull { it.hostAddress }
            .distinct()
    }

    fun freeInternalBytes(): Long = try {
        StatFs(Environment.getDataDirectory().path).availableBytes
    } catch (e: Exception) {
        -1
    }

    private val CELLULAR_PREFIXES = listOf("rmnet", "ccmni", "pdp", "v4-", "clat", "dummy", "tun", "ppp")
    private val LAN_PREFIXES = listOf("wlan", "swlan", "ap", "softap", "eth", "p2p")
}
