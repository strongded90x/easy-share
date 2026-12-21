package com.easyshare

import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import com.easyshare.install.InstallSessions
import com.easyshare.net.TransferApp
import org.robolectric.Shadows.shadowOf
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/** Stands in for Android's installer and records what was written into each session. */
class FakeInstallSessions : InstallSessions {
    private val nextId = AtomicInteger(1000)
    val created = ConcurrentHashMap<Int, String>()
    private val written = ConcurrentHashMap<Int, MutableMap<String, ByteArrayOutputStream>>()
    val committed = CopyOnWriteArrayList<Int>()
    val abandoned = CopyOnWriteArrayList<Int>()

    override fun abandonStaleSessions() {}

    override fun create(app: TransferApp): Int {
        val id = nextId.incrementAndGet()
        written[id] = ConcurrentHashMap()
        created[id] = app.packageName
        return id
    }

    override fun openApk(sessionId: Int, name: String, size: Long): OutputStream =
        ByteArrayOutputStream().also { written.getValue(sessionId)[name] = it }

    override fun commit(sessionId: Int) {
        committed += sessionId
    }

    override fun abandon(sessionId: Int) {
        abandoned += sessionId
    }

    fun sessionFor(pkg: String): Int? = created.entries.firstOrNull { it.value == pkg }?.key

    fun bytes(sessionId: Int, name: String): ByteArray = written.getValue(sessionId).getValue(name).toByteArray()
}

fun randomFile(dir: File, path: String, size: Int): File {
    val file = File(dir, path)
    file.parentFile!!.mkdirs()
    file.writeBytes(Random.nextBytes(size))
    return file
}

/** Registers an "installed" app whose APKs are the given files. */
fun installFakeApp(app: Application, pkg: String, label: String, versionCode: Long, apks: List<File>) {
    val appInfo = ApplicationInfo().apply {
        packageName = pkg
        sourceDir = apks.first().path
        publicSourceDir = sourceDir
        if (apks.size > 1) splitSourceDirs = apks.drop(1).map { it.path }.toTypedArray()
        nonLocalizedLabel = label
        minSdkVersion = 24
    }
    val info = PackageInfo().apply {
        packageName = pkg
        versionName = "1.$versionCode"
        longVersionCode = versionCode
        applicationInfo = appInfo
    }
    shadowOf(app.packageManager).installPackage(info)
}
