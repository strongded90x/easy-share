package com.easyshare.data

import android.content.Context
import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import java.io.ByteArrayOutputStream

object AppIcons {
    private const val SIZE_PX = 96
    private val cache = LruCache<String, ImageBitmap>(300)

    fun cached(packageName: String): ImageBitmap? = cache.get(packageName)

    /** Loads an installed app's icon. Call off the main thread. */
    fun load(context: Context, packageName: String): ImageBitmap? {
        cache.get(packageName)?.let { return it }
        val bitmap = renderIcon(context, packageName) ?: return null
        return bitmap.asImageBitmap().also { cache.put(packageName, it) }
    }

    /** A small PNG of the icon, sent along with the app so the receiver can show it. */
    fun png(context: Context, packageName: String): ByteArray? {
        val bitmap = renderIcon(context, packageName) ?: return null
        return ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            out.toByteArray()
        }
    }

    private fun renderIcon(context: Context, packageName: String): Bitmap? = runCatching {
        context.packageManager.getApplicationIcon(packageName)
            .toBitmap(SIZE_PX, SIZE_PX, Bitmap.Config.ARGB_8888)
    }.getOrNull()
}
