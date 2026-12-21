package com.easyshare.util

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager

/** Keeps the CPU and Wi-Fi awake while a transfer runs, even if the screen turns off. */
class TransferLocks(context: Context) {
    private val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
    private val power = context.applicationContext.getSystemService(PowerManager::class.java)
    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null

    @Synchronized
    fun acquire() {
        if (wifiLock == null) {
            @Suppress("DEPRECATION")
            val mode = if (Build.VERSION.SDK_INT >= 29) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = runCatching {
                wifi?.createWifiLock(mode, "EasyShare:transfer")?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }.getOrNull()
        }
        if (wakeLock == null) {
            wakeLock = runCatching {
                power?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "EasyShare:transfer")?.apply {
                    setReferenceCounted(false)
                    acquire(MAX_HOLD_MS)
                }
            }.getOrNull()
        }
    }

    @Synchronized
    fun release() {
        wifiLock?.let { runCatching { if (it.isHeld) it.release() } }
        wakeLock?.let { runCatching { if (it.isHeld) it.release() } }
        wifiLock = null
        wakeLock = null
    }

    private companion object {
        const val MAX_HOLD_MS = 3 * 60 * 60 * 1000L
    }
}
