package com.easyshare.util

import android.os.SystemClock

/**
 * Counts transferred bytes, throttles UI updates and estimates speed over the last few seconds.
 * Used from a single transfer thread.
 */
class TransferMeter(private val totalBytes: Long) {
    var doneBytes = 0L
        private set

    private var lastPublish = 0L
    private val samples = ArrayDeque<LongArray>()

    /** Adds [bytes]; returns true when it is time to show new progress. */
    fun add(bytes: Int): Boolean {
        doneBytes += bytes
        val now = SystemClock.elapsedRealtime()
        if (now - lastPublish < PUBLISH_INTERVAL_MS) return false
        lastPublish = now
        samples.addLast(longArrayOf(now, doneBytes))
        while (samples.size > 2 && now - samples.first()[0] > SPEED_WINDOW_MS) samples.removeFirst()
        return true
    }

    fun bytesPerSecond(): Double {
        if (samples.size < 2) return 0.0
        val first = samples.first()
        val last = samples.last()
        val seconds = (last[0] - first[0]) / 1000.0
        return if (seconds <= 0) 0.0 else (last[1] - first[1]) / seconds
    }

    fun etaSeconds(): Long? {
        val speed = bytesPerSecond()
        if (speed < 1) return null
        return ((totalBytes - doneBytes).coerceAtLeast(0) / speed).toLong()
    }

    private companion object {
        const val PUBLISH_INTERVAL_MS = 120L
        const val SPEED_WINDOW_MS = 3000L
    }
}
