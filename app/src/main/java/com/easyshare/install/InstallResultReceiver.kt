package com.easyshare.install

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.core.content.IntentCompat
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import java.util.concurrent.ConcurrentHashMap

data class InstallEvent(
    val sessionId: Int,
    val status: Int,
    val message: String?,
    /** For [PackageInstaller.STATUS_PENDING_USER_ACTION]: the system confirmation screen. */
    val confirmIntent: Intent?,
)

/** Routes install results from [InstallResultReceiver] to whoever waits for that session. */
object InstallEvents {
    private val channels = ConcurrentHashMap<Int, Channel<InstallEvent>>()

    fun register(sessionId: Int): ReceiveChannel<InstallEvent> =
        Channel<InstallEvent>(Channel.UNLIMITED).also { channels[sessionId] = it }

    fun unregister(sessionId: Int) {
        channels.remove(sessionId)?.close()
    }

    fun deliver(event: InstallEvent) {
        channels[event.sessionId]?.trySend(event)
    }
}

class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val sessionId = intent.getIntExtra(
            PackageInstaller.EXTRA_SESSION_ID,
            intent.getIntExtra(EXTRA_SESSION, -1),
        )
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        val confirm = if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
        } else {
            null
        }
        InstallEvents.deliver(InstallEvent(sessionId, status, message, confirm))
    }

    companion object {
        const val ACTION = "com.easyshare.INSTALL_RESULT"
        const val EXTRA_SESSION = "com.easyshare.SESSION_ID"
    }
}
