package com.easyshare.send

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.easyshare.data.AppIcons
import com.easyshare.data.InstalledApps
import com.easyshare.data.LocalApp
import com.easyshare.net.ApkChangedException
import com.easyshare.net.ApkPart
import com.easyshare.net.Peer
import com.easyshare.net.PeerDiscovery
import com.easyshare.net.Protocol
import com.easyshare.net.TransferApp
import com.easyshare.net.copyExactly
import com.easyshare.util.DeviceInfo
import com.easyshare.util.TransferLocks
import com.easyshare.util.TransferMeter
import com.easyshare.util.closeQuietly
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.Socket
import java.net.SocketTimeoutException

enum class SendPhase { CONNECTING, WAITING_ACCEPT, SENDING, FINISHING, DONE, REJECTED, FAILED, CANCELLED }

enum class SendItemPhase { PENDING, SENDING, SENT, SKIPPED }

data class SendItem(
    val app: LocalApp,
    val phase: SendItemPhase = SendItemPhase.PENDING,
    val sentBytes: Long = 0,
)

data class SendState(
    val peer: Peer,
    val phase: SendPhase,
    val items: List<SendItem>,
    val totalBytes: Long = 0,
    val sentBytes: Long = 0,
    val bytesPerSecond: Double = 0.0,
    val etaSeconds: Long? = null,
    val message: String? = null,
) {
    val isActive: Boolean
        get() = phase == SendPhase.CONNECTING || phase == SendPhase.WAITING_ACCEPT ||
            phase == SendPhase.SENDING || phase == SendPhase.FINISHING
}

class SendViewModel(application: Application) : AndroidViewModel(application) {
    private val context = application
    val deviceName: String = DeviceInfo.name(application)

    // ---- App list -------------------------------------------------------------------------

    private val allApps = MutableStateFlow<List<LocalApp>?>(null)
    val showSystemApps = MutableStateFlow(false)
    val query = MutableStateFlow("")
    private val _selected = MutableStateFlow<Set<String>>(emptySet())
    val selected: StateFlow<Set<String>> = _selected.asStateFlow()

    /** Apps matching the filters, or null while the list is loading. */
    val visibleApps: StateFlow<List<LocalApp>?> =
        combine(allApps, showSystemApps, query) { apps, showSystem, q ->
            val text = q.trim()
            apps?.filter { app ->
                (showSystem || !app.isSystem || app.packageName in _selected.value) &&
                    (text.isEmpty() || app.label.contains(text, ignoreCase = true) ||
                        app.packageName.contains(text, ignoreCase = true))
            }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val selectedApps: List<LocalApp>
        get() = allApps.value.orEmpty().filter { it.packageName in _selected.value }

    fun loadApps(force: Boolean = false) {
        if (allApps.value != null && !force) return
        viewModelScope.launch {
            val apps = withContext(Dispatchers.IO) { InstalledApps.load(context) }
            allApps.value = apps
            val installed = apps.mapTo(HashSet()) { it.packageName }
            _selected.update { it intersect installed }
        }
    }

    fun toggle(packageName: String) {
        _selected.update { if (packageName in it) it - packageName else it + packageName }
    }

    fun selectAll(apps: List<LocalApp>) {
        _selected.update { it + apps.map(LocalApp::packageName) }
    }

    fun clearSelection() {
        _selected.value = emptySet()
    }

    // ---- Finding the receiver -------------------------------------------------------------

    private val discovery = PeerDiscovery(application)
    val peers: StateFlow<List<Peer>> = discovery.peers
    val discoveryFailed: StateFlow<Boolean> = discovery.failed

    fun startDiscovery() = discovery.start()
    fun stopDiscovery() = discovery.stop()
    fun restartDiscovery() = discovery.restart()

    // ---- Sending ----------------------------------------------------------------------------

    private val locks = TransferLocks(application)
    private val _transfer = MutableStateFlow<SendState?>(null)
    val transfer: StateFlow<SendState?> = _transfer.asStateFlow()

    private var sendJob: Job? = null
    @Volatile private var socket: Socket? = null
    @Volatile private var userCancelled = false

    fun send(peer: Peer) {
        if (sendJob?.isActive == true) return
        val apps = selectedApps
        if (apps.isEmpty()) return
        userCancelled = false
        _transfer.value = SendState(peer, SendPhase.CONNECTING, apps.map { SendItem(it) })
        sendJob = viewModelScope.launch(Dispatchers.IO) {
            val s = Socket()
            socket = s
            try {
                runTransfer(s, peer, apps)
            } catch (e: Exception) {
                val connecting = _transfer.value?.phase == SendPhase.CONNECTING
                val (phase, message) = when {
                    userCancelled -> SendPhase.CANCELLED to "Отправка отменена"
                    connecting && (e is ConnectException || e is SocketTimeoutException ||
                        e is NoRouteToHostException) ->
                        SendPhase.FAILED to "Не удалось подключиться к «${peer.name}». " +
                            "Проверьте, что там открыт экран «Получить» и оба устройства в одной Wi‑Fi сети."
                    e is ApkChangedException || e is FileNotFoundException ->
                        SendPhase.FAILED to "Не удалось прочитать файлы приложения: похоже, его обновили " +
                            "или удалили. Обновите список приложений и попробуйте снова."
                    else -> SendPhase.FAILED to "Соединение с «${peer.name}» прервано. " +
                        "Проверьте Wi‑Fi и попробуйте снова."
                }
                updateState { it.copy(phase = phase, message = message) }
            } finally {
                s.closeQuietly()
                socket = null
                locks.release()
            }
        }
    }

    fun cancelSend() {
        userCancelled = true
        socket.closeQuietly()
        sendJob?.cancel()
    }

    /** Leaves the progress screen; after a successful transfer the selection is cleared. */
    fun closeTransfer() {
        if (_transfer.value?.phase == SendPhase.DONE) clearSelection()
        _transfer.value = null
    }

    private fun runTransfer(s: Socket, peer: Peer, apps: List<LocalApp>) {
        s.tcpNoDelay = true
        s.keepAlive = true
        runCatching { s.sendBufferSize = Protocol.SOCKET_BUFFER }
        s.connect(InetSocketAddress(peer.host, peer.port), CONNECT_TIMEOUT_MS)
        val output = DataOutputStream(BufferedOutputStream(s.getOutputStream(), 64 * 1024))
        val input = DataInputStream(BufferedInputStream(s.getInputStream()))

        // 1. Describe what we are about to send.
        val manifestApps = apps.map { app ->
            TransferApp(
                packageName = app.packageName,
                label = app.label,
                versionName = app.versionName,
                versionCode = app.versionCode,
                minSdk = app.minSdk,
                parts = app.apkFiles.map { ApkPart(it.name, it.length()) },
                iconPng = AppIcons.png(context, app.packageName),
            )
        }
        val manifest = Protocol.encodeManifest(manifestApps)
        output.writeInt(Protocol.MAGIC)
        output.writeInt(Protocol.VERSION)
        output.writeUTF(deviceName.take(64))
        output.writeInt(manifest.size)
        output.write(manifest)
        output.flush()
        updateState { it.copy(phase = SendPhase.WAITING_ACCEPT) }

        // 2. Wait as long as the other person needs to accept.
        s.soTimeout = 0
        when (val response = input.readUnsignedByte()) {
            Protocol.RESPONSE_ACCEPT -> Unit
            Protocol.RESPONSE_REJECT -> {
                updateState { it.copy(phase = SendPhase.REJECTED, message = "«${peer.name}» отклонил передачу") }
                return
            }
            Protocol.RESPONSE_BUSY -> {
                updateState { it.copy(phase = SendPhase.FAILED, message = "«${peer.name}» сейчас принимает другую передачу") }
                return
            }
            Protocol.RESPONSE_BAD_VERSION -> {
                updateState {
                    it.copy(
                        phase = SendPhase.FAILED,
                        message = "Версии Easy Share на устройствах отличаются. Установите одну и ту же версию на оба.",
                    )
                }
                return
            }
            else -> throw IOException("Неизвестный ответ получателя ($response)")
        }
        val count = input.readInt()
        if (count != apps.size) throw IOException("Ошибка протокола")
        val wanted = BooleanArray(count) { input.readUnsignedByte() == 1 }
        val total = manifestApps.filterIndexed { i, _ -> wanted[i] }.sumOf { it.totalSize }
        updateState { state ->
            state.copy(
                phase = SendPhase.SENDING,
                totalBytes = total,
                items = state.items.mapIndexed { i, item ->
                    if (wanted[i]) item else item.copy(phase = SendItemPhase.SKIPPED)
                },
            )
        }

        // 3. Stream the APK bytes.
        locks.acquire()
        s.soTimeout = DATA_TIMEOUT_MS
        val meter = TransferMeter(total)
        val buffer = ByteArray(Protocol.BUFFER_SIZE)
        for ((index, app) in apps.withIndex()) {
            if (!wanted[index]) continue
            updateItem(index) { it.copy(phase = SendItemPhase.SENDING) }
            var sent = 0L
            app.apkFiles.zip(manifestApps[index].parts).forEach { (file, part) ->
                FileInputStream(file).use { fileInput ->
                    copyExactly(fileInput, output, part.size, buffer) { n ->
                        sent += n
                        if (meter.add(n)) publishProgress(index, sent, meter)
                    }
                }
            }
            publishProgress(index, sent, meter)
            updateItem(index) { it.copy(phase = SendItemPhase.SENT, sentBytes = sent) }
        }
        output.flush()
        updateState { it.copy(phase = SendPhase.FINISHING, sentBytes = total) }

        // 4. The receiver confirms that every byte arrived.
        if (input.readUnsignedByte() != Protocol.RECEIVED_ALL) throw IOException("Получатель не подтвердил приём")
        updateState { it.copy(phase = SendPhase.DONE, bytesPerSecond = 0.0, etaSeconds = null) }
    }

    private fun publishProgress(index: Int, sent: Long, meter: TransferMeter) {
        updateState { state ->
            state.copy(
                sentBytes = meter.doneBytes,
                bytesPerSecond = meter.bytesPerSecond(),
                etaSeconds = meter.etaSeconds(),
                items = state.items.mapIndexed { i, item -> if (i == index) item.copy(sentBytes = sent) else item },
            )
        }
    }

    private fun updateState(change: (SendState) -> SendState) {
        _transfer.update { it?.let(change) }
    }

    private fun updateItem(index: Int, change: (SendItem) -> SendItem) {
        updateState { state ->
            state.copy(items = state.items.mapIndexed { i, item -> if (i == index) change(item) else item })
        }
    }

    override fun onCleared() {
        cancelSend()
        discovery.stop()
        locks.release()
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 10_000
        const val DATA_TIMEOUT_MS = 60_000
    }
}
