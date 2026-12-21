package com.easyshare.receive

import android.app.Application
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.os.Build
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.pm.PackageInfoCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.easyshare.install.AppInstaller
import com.easyshare.install.InstallEvent
import com.easyshare.install.InstallEvents
import com.easyshare.install.InstallSessions
import com.easyshare.install.describeInstallFailure
import com.easyshare.net.Protocol
import com.easyshare.net.ServiceAdvertiser
import com.easyshare.net.TransferApp
import com.easyshare.net.receiveExactly
import com.easyshare.util.DeviceInfo
import com.easyshare.util.TransferLocks
import com.easyshare.util.TransferMeter
import com.easyshare.util.closeQuietly
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException

/** How an incoming app relates to what is installed here. */
enum class LocalStatus { NEW, UPDATE, SAME, NEWER_INSTALLED, INCOMPATIBLE }

data class IncomingApp(
    val app: TransferApp,
    val icon: ImageBitmap?,
    val status: LocalStatus,
    val installedVersion: String?,
) {
    val selectable: Boolean get() = status != LocalStatus.NEWER_INSTALLED && status != LocalStatus.INCOMPATIBLE
    val selectedByDefault: Boolean get() = status == LocalStatus.NEW || status == LocalStatus.UPDATE
}

enum class ItemPhase { WAITING, RECEIVING, QUEUED, INSTALLING, NEEDS_CONFIRMATION, INSTALLED, FAILED }

data class ReceiveItem(
    val incoming: IncomingApp,
    val phase: ItemPhase = ItemPhase.WAITING,
    val receivedBytes: Long = 0,
    val error: String? = null,
) {
    val packageName: String get() = incoming.app.packageName
}

/** The system "Install this app?" screen that the user has to confirm. */
data class Confirmation(val packageName: String, val sessionId: Int, val intent: Intent, val attempt: Int = 0)

sealed interface ReceiveUiState {
    data object Starting : ReceiveUiState

    data class Listening(val addresses: List<String>, val port: Int) : ReceiveUiState

    data class ServerError(val message: String) : ReceiveUiState

    data class Request(val senderName: String, val apps: List<IncomingApp>, val freeBytes: Long) : ReceiveUiState

    data class Transfer(
        val senderName: String,
        val items: List<ReceiveItem>,
        val totalBytes: Long,
        val receivedBytes: Long = 0,
        val bytesPerSecond: Double = 0.0,
        val etaSeconds: Long? = null,
        val receivingFinished: Boolean = false,
        val connectionError: String? = null,
        val confirmation: Confirmation? = null,
        val finished: Boolean = false,
    ) : ReceiveUiState
}

class ReceiveViewModel internal constructor(
    application: Application,
    private val installer: InstallSessions,
) : AndroidViewModel(application) {

    constructor(application: Application) : this(application, AppInstaller(application))

    private val context = application
    val deviceName: String = DeviceInfo.name(application)
    private val locks = TransferLocks(application)

    private val _state = MutableStateFlow<ReceiveUiState>(ReceiveUiState.Starting)
    val state: StateFlow<ReceiveUiState> = _state.asStateFlow()

    private var currentRun: ServerRun? = null

    /** Opens the port and announces the device. Called when the "Receive" screen opens. */
    fun startServer() {
        if (currentRun?.alive == true) return
        _state.value = ReceiveUiState.Starting
        currentRun = ServerRun(previous = currentRun).also { it.start() }
    }

    /** Closes everything. Called when the user leaves the "Receive" screen. */
    fun stopServer() {
        currentRun?.stop()
        _state.value = ReceiveUiState.Starting
    }

    fun accept(packages: Set<String>) {
        currentRun?.decide(packages)
    }

    fun decline() {
        currentRun?.decide(emptySet())
    }

    fun cancelTransfer() {
        currentRun?.cancelTransfer()
    }

    fun skipConfirmation() {
        currentRun?.skipConfirmation()
    }

    fun retryConfirmation() {
        _state.update { s ->
            if (s is ReceiveUiState.Transfer && s.confirmation != null) {
                s.copy(confirmation = s.confirmation.copy(attempt = s.confirmation.attempt + 1))
            } else {
                s
            }
        }
    }

    /** After a finished transfer: back to waiting for the next one. */
    fun dismissResult() {
        currentRun?.showListening()
    }

    override fun onCleared() {
        currentRun?.stop()
    }

    /** One life of the server, from opening the "Receive" screen until leaving it. */
    private inner class ServerRun(private var previous: ServerRun?) {
        @Volatile var alive = true
            private set

        private var job: Job? = null
        @Volatile private var serverSocket: ServerSocket? = null
        @Volatile private var clientSocket: Socket? = null
        @Volatile private var decision: CompletableDeferred<Set<String>>? = null
        @Volatile private var cancelled = false
        private var port = 0

        fun start() {
            job = viewModelScope.launch(Dispatchers.IO) {
                previous?.job?.cancelAndJoin()
                previous = null
                serve()
            }
        }

        fun stop() {
            alive = false
            cancelled = true
            decision?.complete(emptySet())
            clientSocket.closeQuietly()
            serverSocket.closeQuietly()
            job?.cancel()
        }

        fun decide(packages: Set<String>) {
            decision?.complete(packages)
        }

        fun cancelTransfer() {
            cancelled = true
            skipConfirmation()
            clientSocket.closeQuietly()
        }

        fun skipConfirmation() {
            val confirmation = (_state.value as? ReceiveUiState.Transfer)?.confirmation ?: return
            installer.abandon(confirmation.sessionId)
            InstallEvents.deliver(
                InstallEvent(
                    sessionId = confirmation.sessionId,
                    status = PackageInstaller.STATUS_FAILURE_ABORTED,
                    message = null,
                    confirmIntent = null,
                ),
            )
        }

        fun showListening() {
            setState { ReceiveUiState.Listening(DeviceInfo.localAddresses(), port) }
        }

        private fun setState(change: (ReceiveUiState) -> ReceiveUiState) {
            _state.update { if (alive) change(it) else it }
        }

        private fun updateTransfer(change: (ReceiveUiState.Transfer) -> ReceiveUiState.Transfer) {
            setState { if (it is ReceiveUiState.Transfer) change(it) else it }
        }

        private fun updateItem(packageName: String, change: (ReceiveItem) -> ReceiveItem) {
            updateTransfer { t ->
                t.copy(items = t.items.map { if (it.packageName == packageName) change(it) else it })
            }
        }

        // ---- Server ---------------------------------------------------------------------------

        private suspend fun serve() = coroutineScope {
            installer.abandonStaleSessions()
            val server = try {
                openServerSocket()
            } catch (e: IOException) {
                setState { ReceiveUiState.ServerError("Не удалось открыть сетевой порт: ${e.message}") }
                return@coroutineScope
            }
            serverSocket = server
            port = server.localPort
            val advertiser = ServiceAdvertiser(context)
            advertiser.register(deviceName, port)
            showListening()
            try {
                while (isActive && alive) {
                    val socket = server.accept()
                    if (clientSocket != null) {
                        launch { replyBusy(socket) }
                        continue
                    }
                    clientSocket = socket
                    launch {
                        try {
                            handleClient(socket)
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e
                            onUnexpectedError(e)
                        } finally {
                            socket.closeQuietly()
                            clientSocket = null
                            locks.release()
                        }
                    }
                }
            } catch (_: IOException) {
                // The server socket was closed: the user left the screen.
            } finally {
                advertiser.unregister()
                server.closeQuietly()
            }
        }

        private fun onUnexpectedError(e: Exception) {
            if (_state.value is ReceiveUiState.Transfer) {
                updateTransfer {
                    it.copy(
                        finished = true,
                        receivingFinished = true,
                        confirmation = null,
                        connectionError = it.connectionError ?: "Ошибка: ${e.message ?: e.javaClass.simpleName}",
                    )
                }
            } else {
                showListening()
            }
        }

        private fun openServerSocket(): ServerSocket {
            fun bind(port: Int): ServerSocket {
                val server = ServerSocket()
                try {
                    server.reuseAddress = true
                    runCatching { server.receiveBufferSize = Protocol.SOCKET_BUFFER }
                    server.bind(InetSocketAddress(port))
                    return server
                } catch (e: IOException) {
                    server.closeQuietly()
                    throw e
                }
            }
            return try {
                bind(Protocol.DEFAULT_PORT)
            } catch (_: IOException) {
                bind(0)
            }
        }

        private fun replyBusy(socket: Socket) {
            try {
                socket.soTimeout = 5_000
                val output = socket.getOutputStream()
                output.write(Protocol.RESPONSE_BUSY)
                output.flush()
                // Read what the sender already sent so closing doesn't reset the connection.
                val input = socket.getInputStream()
                val sink = ByteArray(16 * 1024)
                var total = 0
                while (total < Protocol.MAX_MANIFEST_BYTES) {
                    val n = input.read(sink)
                    if (n < 0) break
                    total += n
                }
            } catch (_: Exception) {
            } finally {
                socket.closeQuietly()
            }
        }

        // ---- One sender -----------------------------------------------------------------------

        private suspend fun handleClient(socket: Socket) {
            cancelled = false
            socket.tcpNoDelay = true
            socket.keepAlive = true
            socket.soTimeout = HANDSHAKE_TIMEOUT_MS
            val input = DataInputStream(BufferedInputStream(socket.getInputStream(), 64 * 1024))
            val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))

            // 1. Handshake and the list of apps.
            val senderName: String
            val apps: List<TransferApp>
            try {
                if (input.readInt() != Protocol.MAGIC) return
                if (input.readInt() != Protocol.VERSION) {
                    output.writeByte(Protocol.RESPONSE_BAD_VERSION)
                    output.flush()
                    return
                }
                senderName = input.readUTF().take(64).ifBlank { "Другое устройство" }
                val size = input.readInt()
                if (size !in 1..Protocol.MAX_MANIFEST_BYTES) return
                val manifest = ByteArray(size).also { input.readFully(it) }
                apps = Protocol.decodeManifest(manifest)
            } catch (_: Exception) {
                return
            }
            if (apps.isEmpty()) return

            // 2. Ask the user.
            val incoming = apps.map { classify(it) }
            val pending = CompletableDeferred<Set<String>>()
            decision = pending
            setState { ReceiveUiState.Request(senderName, incoming, DeviceInfo.freeInternalBytes()) }
            if (!awaitDecision(socket, input, pending)) {
                showListening()
                return
            }
            val selected = pending.await().filterTo(HashSet()) { pkg ->
                incoming.any { it.app.packageName == pkg && it.selectable }
            }
            if (selected.isEmpty()) {
                runCatching {
                    output.writeByte(Protocol.RESPONSE_REJECT)
                    output.flush()
                }
                showListening()
                return
            }
            try {
                output.writeByte(Protocol.RESPONSE_ACCEPT)
                output.writeInt(apps.size)
                apps.forEach { output.writeByte(if (it.packageName in selected) 1 else 0) }
                output.flush()
            } catch (_: IOException) {
                showListening()
                return
            }

            // 3. Receive and install.
            val wanted = incoming.filter { it.app.packageName in selected }
            val total = wanted.sumOf { it.app.totalSize }
            setState { ReceiveUiState.Transfer(senderName, wanted.map { ReceiveItem(it) }, total) }
            locks.acquire()
            receiveAndInstall(socket, input, output, wanted.map { it.app }, total)
            updateTransfer { it.copy(finished = true, confirmation = null, bytesPerSecond = 0.0, etaSeconds = null) }
        }

        /**
         * Waits for the user's answer while checking that the sender is still connected.
         * Returns false if the sender went away.
         */
        private suspend fun awaitDecision(
            socket: Socket,
            input: InputStream,
            pending: CompletableDeferred<Set<String>>,
        ): Boolean {
            socket.soTimeout = 500
            while (!pending.isCompleted) {
                currentCoroutineContext().ensureActive()
                try {
                    // The sender sends nothing until we answer, so this only returns when it disconnects.
                    input.read()
                    return false
                } catch (_: SocketTimeoutException) {
                    // Still connected, still waiting.
                } catch (_: IOException) {
                    return false
                }
            }
            return alive
        }

        private suspend fun receiveAndInstall(
            socket: Socket,
            input: DataInputStream,
            output: DataOutputStream,
            apps: List<TransferApp>,
            total: Long,
        ) = coroutineScope {
            val installQueue = Channel<Pair<TransferApp, Int>>(Channel.UNLIMITED)
            // Installs run one by one while the next apps are still arriving.
            launch {
                for ((app, sessionId) in installQueue) install(app, sessionId)
            }
            try {
                socket.soTimeout = DATA_TIMEOUT_MS
                val meter = TransferMeter(total)
                val buffer = ByteArray(Protocol.BUFFER_SIZE)
                for (app in apps) {
                    val sessionId = receiveApp(app, input, buffer, meter)
                    if (sessionId != null) installQueue.send(app to sessionId)
                }
                output.writeByte(Protocol.RECEIVED_ALL)
                output.flush()
                updateTransfer { it.copy(receivingFinished = true, receivedBytes = total) }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                val message = if (cancelled) "Передача отменена" else "Связь с отправителем потеряна"
                updateTransfer { t ->
                    t.copy(
                        receivingFinished = true,
                        connectionError = message,
                        items = t.items.map {
                            if (it.phase == ItemPhase.WAITING || it.phase == ItemPhase.RECEIVING) {
                                it.copy(phase = ItemPhase.FAILED, error = "Не получено")
                            } else {
                                it
                            }
                        },
                    )
                }
            } finally {
                installQueue.close()
                socket.closeQuietly()
            }
        }

        /** Streams one app's APKs into a new install session. Returns the session id if all went well. */
        private fun receiveApp(app: TransferApp, input: InputStream, buffer: ByteArray, meter: TransferMeter): Int? {
            val pkg = app.packageName
            updateItem(pkg) { it.copy(phase = ItemPhase.RECEIVING) }
            var error: String? = null
            val sessionId = try {
                installer.create(app)
            } catch (e: Exception) {
                error = "Не удалось начать установку: ${e.message}"
                -1
            }

            var received = 0L
            for (part in app.parts) {
                val out = if (error == null) {
                    try {
                        installer.openApk(sessionId, part.name, part.size)
                    } catch (e: Exception) {
                        error = "Не удалось записать APK: ${e.message}"
                        null
                    }
                } else {
                    null
                }
                // If writing fails, the bytes are still read so the next app starts in the right place.
                val writeError = try {
                    receiveExactly(input, out, part.size, buffer) { n ->
                        received += n
                        if (meter.add(n)) publishProgress(pkg, received, meter)
                    }
                } catch (e: Exception) {
                    // The connection broke.
                    out.closeQuietly()
                    installer.abandon(sessionId)
                    updateItem(pkg) { it.copy(phase = ItemPhase.FAILED, error = "Не получено") }
                    throw e
                }
                try {
                    out?.close()
                } catch (e: IOException) {
                    if (error == null) error = "Ошибка записи: ${e.message}"
                }
                if (writeError != null && error == null) error = "Ошибка записи: ${writeError.message}"
            }
            publishProgress(pkg, received, meter)
            if (error != null) {
                installer.abandon(sessionId)
                updateItem(pkg) { it.copy(phase = ItemPhase.FAILED, error = error) }
                return null
            }
            updateItem(pkg) { it.copy(phase = ItemPhase.QUEUED, receivedBytes = app.totalSize) }
            return sessionId
        }

        private fun publishProgress(pkg: String, received: Long, meter: TransferMeter) {
            updateTransfer { t ->
                t.copy(
                    receivedBytes = meter.doneBytes,
                    bytesPerSecond = meter.bytesPerSecond(),
                    etaSeconds = meter.etaSeconds(),
                    items = t.items.map { if (it.packageName == pkg) it.copy(receivedBytes = received) else it },
                )
            }
        }

        private suspend fun install(app: TransferApp, sessionId: Int) {
            val pkg = app.packageName
            if (cancelled) {
                installer.abandon(sessionId)
                updateItem(pkg) { it.copy(phase = ItemPhase.FAILED, error = "Отменено") }
                return
            }
            updateItem(pkg) { it.copy(phase = ItemPhase.INSTALLING) }
            val events = InstallEvents.register(sessionId)
            try {
                installer.commit(sessionId)
                while (true) {
                    val event = events.receive()
                    when (event.status) {
                        PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                            val intent = event.confirmIntent
                            if (intent == null) {
                                installer.abandon(sessionId)
                                updateItem(pkg) { it.copy(phase = ItemPhase.FAILED, error = "Система не показала запрос установки") }
                                break
                            }
                            updateItem(pkg) { it.copy(phase = ItemPhase.NEEDS_CONFIRMATION) }
                            updateTransfer { it.copy(confirmation = Confirmation(pkg, sessionId, intent)) }
                        }
                        PackageInstaller.STATUS_SUCCESS -> {
                            updateItem(pkg) { it.copy(phase = ItemPhase.INSTALLED, error = null) }
                            break
                        }
                        else -> {
                            val reason = describeInstallFailure(event.status, event.message)
                            updateItem(pkg) { it.copy(phase = ItemPhase.FAILED, error = reason) }
                            break
                        }
                    }
                }
            } catch (e: CancellationException) {
                installer.abandon(sessionId)
                throw e
            } catch (e: Exception) {
                installer.abandon(sessionId)
                updateItem(pkg) { it.copy(phase = ItemPhase.FAILED, error = "Ошибка установки: ${e.message}") }
            } finally {
                InstallEvents.unregister(sessionId)
                updateTransfer { t -> if (t.confirmation?.sessionId == sessionId) t.copy(confirmation = null) else t }
            }
        }
    }

    private fun classify(app: TransferApp): IncomingApp {
        val icon = app.iconPng?.let { bytes ->
            runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull()
        }
        if (app.minSdk > Build.VERSION.SDK_INT) {
            return IncomingApp(app, icon, LocalStatus.INCOMPATIBLE, null)
        }
        val installed = try {
            context.packageManager.getPackageInfo(app.packageName, 0)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
        val status = when {
            installed == null -> LocalStatus.NEW
            PackageInfoCompat.getLongVersionCode(installed) < app.versionCode -> LocalStatus.UPDATE
            PackageInfoCompat.getLongVersionCode(installed) == app.versionCode -> LocalStatus.SAME
            else -> LocalStatus.NEWER_INSTALLED
        }
        return IncomingApp(app, icon, status, installed?.versionName)
    }

    private companion object {
        const val HANDSHAKE_TIMEOUT_MS = 20_000
        const val DATA_TIMEOUT_MS = 60_000
    }
}
