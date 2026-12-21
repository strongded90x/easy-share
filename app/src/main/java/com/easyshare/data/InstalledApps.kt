package com.easyshare.data

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import java.io.File
import java.text.Collator

/** An app installed on this device, with the APK files Android keeps for it. */
data class LocalApp(
    val packageName: String,
    val label: String,
    val versionName: String,
    val versionCode: Long,
    val minSdk: Int,
    /** base.apk first, then the split APKs (ABI, screen density, languages, features). */
    val apkFiles: List<File>,
    val totalSize: Long,
    val isSystem: Boolean,
)

object InstalledApps {

    fun load(context: Context): List<LocalApp> {
        val pm = context.packageManager
        val packages: List<PackageInfo> = if (Build.VERSION.SDK_INT >= 33) {
            pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getInstalledPackages(0)
        }
        val collator = Collator.getInstance()
        return packages
            .mapNotNull { toLocalApp(pm, it, context.packageName) }
            .sortedWith(compareBy(collator) { it.label })
    }

    private fun toLocalApp(pm: PackageManager, info: PackageInfo, ownPackage: String): LocalApp? {
        if (info.packageName == ownPackage) return null
        val appInfo = info.applicationInfo ?: return null
        // Installed APKs are world-readable, so no root or special access is needed to copy them.
        val base = appInfo.sourceDir?.let(::File) ?: return null
        val files = buildList {
            add(base)
            appInfo.splitSourceDirs?.forEach { add(File(it)) }
        }
        if (files.any { !it.canRead() }) return null
        val label = runCatching { appInfo.loadLabel(pm).toString() }.getOrNull()
            ?.takeIf { it.isNotBlank() } ?: info.packageName
        return LocalApp(
            packageName = info.packageName,
            label = label,
            versionName = info.versionName.orEmpty(),
            versionCode = PackageInfoCompat.getLongVersionCode(info),
            minSdk = appInfo.minSdkVersion,
            apkFiles = files,
            totalSize = files.sumOf { it.length() },
            isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0,
        )
    }
}
