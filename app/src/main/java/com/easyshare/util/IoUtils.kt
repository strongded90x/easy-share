package com.easyshare.util

import java.io.Closeable

fun Closeable?.closeQuietly() {
    try {
        this?.close()
    } catch (_: Exception) {
    }
}
