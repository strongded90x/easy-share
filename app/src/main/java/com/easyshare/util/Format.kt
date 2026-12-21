package com.easyshare.util

import java.util.Locale

fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes Б"
    val units = arrayOf("КБ", "МБ", "ГБ", "ТБ")
    var value = bytes / 1024.0
    var unit = 0
    while (value >= 1024 && unit < units.lastIndex) {
        value /= 1024
        unit++
    }
    val pattern = if (value < 10) "%.1f %s" else "%.0f %s"
    return String.format(Locale.getDefault(), pattern, value, units[unit])
}

fun formatSpeed(bytesPerSecond: Double): String = formatBytes(bytesPerSecond.toLong()) + "/с"

fun formatDuration(totalSeconds: Long): String {
    val s = totalSeconds.coerceAtLeast(0)
    return when {
        s < 60 -> "$s с"
        s < 3600 -> "${s / 60} мин ${s % 60} с"
        else -> "${s / 3600} ч ${(s % 3600) / 60} мин"
    }
}

/** "1 приложение", "3 приложения", "5 приложений". */
fun appsCount(n: Int): String {
    val mod10 = n % 10
    val mod100 = n % 100
    val word = when {
        mod10 == 1 && mod100 != 11 -> "приложение"
        mod10 in 2..4 && mod100 !in 12..14 -> "приложения"
        else -> "приложений"
    }
    return "$n $word"
}
