package com.easyshare.install

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import com.easyshare.net.TransferApp
import java.io.FilterOutputStream
import java.io.OutputStream

/** Android install sessions, behind an interface so tests can stand in for the system installer. */
interface InstallSessions {
    /** Drops sessions left over from an interrupted earlier run. */
    fun abandonStaleSessions()

    /** Creates an install session for [app] and returns its id. */
    fun create(app: TransferApp): Int

    /** A stream that writes one APK into the session. Closing it flushes the data to disk. */
    fun openApk(sessionId: Int, name: String, size: Long): OutputStream

    /** Starts the install; the outcome arrives through [InstallEvents]. */
    fun commit(sessionId: Int)

    fun abandon(sessionId: Int)
}

/**
 * Installs apps through Android's PackageInstaller sessions. The received APK bytes are streamed
 * straight into the session, so they never exist as files in the user's storage.
 */
class AppInstaller(context: Context) : InstallSessions {
    private val context = context.applicationContext
    private val installer: PackageInstaller = this.context.packageManager.packageInstaller

    override fun abandonStaleSessions() {
        runCatching { installer.mySessions }.getOrDefault(emptyList()).forEach {
            runCatching { installer.abandonSession(it.sessionId) }
        }
    }

    override fun create(app: TransferApp): Int {
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(app.packageName)
            setSize(app.totalSize)
            if (Build.VERSION.SDK_INT >= 26) setInstallReason(PackageManager.INSTALL_REASON_USER)
            // Lets Android skip the prompt for updates of apps this app installed before.
            if (Build.VERSION.SDK_INT >= 31) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
            if (Build.VERSION.SDK_INT >= 33) setPackageSource(PackageInstaller.PACKAGE_SOURCE_OTHER)
        }
        return installer.createSession(params)
    }

    override fun openApk(sessionId: Int, name: String, size: Long): OutputStream {
        val session = installer.openSession(sessionId)
        val out = try {
            session.openWrite(name, 0, size)
        } catch (e: Exception) {
            session.close()
            throw e
        }
        return object : FilterOutputStream(out) {
            override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)

            override fun close() {
                try {
                    session.fsync(out)
                } finally {
                    out.close()
                    session.close()
                }
            }
        }
    }

    override fun commit(sessionId: Int) {
        val intent = Intent(context, InstallResultReceiver::class.java)
            .setAction(InstallResultReceiver.ACTION)
            .putExtra(InstallResultReceiver.EXTRA_SESSION, sessionId)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
        val pending = PendingIntent.getBroadcast(context, sessionId, intent, flags)
        installer.openSession(sessionId).use { it.commit(pending.intentSender) }
    }

    override fun abandon(sessionId: Int) {
        if (sessionId < 0) return
        runCatching { installer.abandonSession(sessionId) }
    }
}

/** Human-readable reason for a failed install. */
fun describeInstallFailure(status: Int, message: String?): String {
    val base = when (status) {
        PackageInstaller.STATUS_FAILURE_ABORTED -> "Установка отменена"
        PackageInstaller.STATUS_FAILURE_BLOCKED -> "Установка заблокирована системой"
        PackageInstaller.STATUS_FAILURE_CONFLICT -> "Конфликт с уже установленной версией"
        PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "Несовместимо с этим устройством"
        PackageInstaller.STATUS_FAILURE_INVALID -> "Повреждённый или некорректный APK"
        PackageInstaller.STATUS_FAILURE_STORAGE -> "Недостаточно памяти"
        else -> "Ошибка установки"
    }
    val text = message.orEmpty()
    val hint = when {
        "NO_MATCHING_ABIS" in text -> "сборка не подходит к процессору этого устройства"
        "UPDATE_INCOMPATIBLE" in text -> "установлена версия с другой подписью — удалите её и повторите"
        "VERSION_DOWNGRADE" in text -> "здесь уже установлена более новая версия"
        "OLDER_SDK" in text -> "нужна более новая версия Android"
        "MISSING_SHARED_LIBRARY" in text -> "на устройстве нет нужной системной библиотеки"
        "INSUFFICIENT_STORAGE" in text -> "недостаточно памяти"
        "MISSING_SPLIT" in text -> "не хватает частей приложения"
        else -> null
    }
    return if (hint != null) "$base: $hint" else base
}
