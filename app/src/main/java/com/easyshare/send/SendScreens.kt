package com.easyshare.send

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.easyshare.data.LocalApp
import com.easyshare.net.Peer
import com.easyshare.net.Protocol
import com.easyshare.ui.EasyTopBar
import com.easyshare.ui.InstalledAppIcon
import com.easyshare.ui.KeepScreenOn
import com.easyshare.ui.StatusChip
import com.easyshare.util.appsCount
import com.easyshare.util.formatBytes
import com.easyshare.util.formatDuration
import com.easyshare.util.formatSpeed
import kotlinx.coroutines.delay

// ---- Step 1: choose apps ----------------------------------------------------------------------

@Composable
fun AppPickerScreen(vm: SendViewModel, onBack: () -> Unit, onNext: () -> Unit) {
    LaunchedEffect(Unit) { vm.loadApps() }
    BackHandler(onBack = onBack)
    val apps by vm.visibleApps.collectAsStateWithLifecycle()
    val selected by vm.selected.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()
    val showSystem by vm.showSystemApps.collectAsStateWithLifecycle()
    var menuOpen by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            EasyTopBar(title = "Что отправить?", onBack = onBack) {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(Icons.Filled.MoreVert, contentDescription = "Меню")
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("Выбрать все в списке") },
                        onClick = {
                            vm.selectAll(apps.orEmpty())
                            menuOpen = false
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Снять выбор") },
                        onClick = {
                            vm.clearSelection()
                            menuOpen = false
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Показывать системные") },
                        trailingIcon = { Checkbox(checked = showSystem, onCheckedChange = null) },
                        onClick = { vm.showSystemApps.value = !showSystem },
                    )
                    DropdownMenuItem(
                        text = { Text("Обновить список") },
                        onClick = {
                            vm.loadApps(force = true)
                            menuOpen = false
                        },
                    )
                }
            }
        },
        bottomBar = {
            val chosen = remember(selected, apps) { vm.selectedApps }
            Surface(tonalElevation = 3.dp) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (chosen.isEmpty()) "Ничего не выбрано" else "Выбрано: ${appsCount(chosen.size)}",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        if (chosen.isNotEmpty()) {
                            Text(
                                formatBytes(chosen.sumOf { it.totalSize }),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Button(onClick = onNext, enabled = chosen.isNotEmpty()) { Text("Далее") }
                }
            }
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize(),
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { vm.query.value = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                placeholder = { Text("Поиск приложений") },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { vm.query.value = "" }) {
                            Icon(Icons.Filled.Clear, contentDescription = "Очистить")
                        }
                    }
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            )
            val list = apps
            when {
                list == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                list.isEmpty() -> Box(
                    Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (query.isBlank()) "Нет приложений для отправки" else "Ничего не найдено",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                else -> LazyColumn(contentPadding = PaddingValues(bottom = 8.dp)) {
                    items(list, key = { it.packageName }) { app ->
                        AppRow(app, checked = app.packageName in selected, onToggle = { vm.toggle(app.packageName) })
                    }
                }
            }
        }
    }
}

@Composable
private fun AppRow(app: LocalApp, checked: Boolean, onToggle: () -> Unit) {
    ListItem(
        modifier = Modifier.clickable(onClick = onToggle),
        leadingContent = { InstalledAppIcon(app.packageName) },
        headlineContent = { Text(app.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            val parts = buildList {
                if (app.versionName.isNotBlank()) add(app.versionName)
                add(formatBytes(app.totalSize))
                if (app.apkFiles.size > 1) add("${app.apkFiles.size} APK")
                if (app.isSystem) add("системное")
            }
            Text(parts.joinToString(" · "), maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        trailingContent = { Checkbox(checked = checked, onCheckedChange = { onToggle() }) },
    )
}

// ---- Step 2: choose the receiving device --------------------------------------------------------

@Composable
fun DevicePickerScreen(vm: SendViewModel, onBack: () -> Unit, onPeerChosen: (Peer) -> Unit) {
    DisposableEffect(Unit) {
        vm.startDiscovery()
        onDispose { vm.stopDiscovery() }
    }
    BackHandler(onBack = onBack)
    val peers by vm.peers.collectAsStateWithLifecycle()
    val failed by vm.discoveryFailed.collectAsStateWithLifecycle()
    var manualOpen by rememberSaveable { mutableStateOf(false) }
    var waitedLong by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(8_000)
        waitedLong = true
    }
    val count = vm.selected.collectAsStateWithLifecycle().value.size

    Scaffold(
        topBar = {
            EasyTopBar(title = "Куда отправить?", onBack = onBack) {
                IconButton(onClick = { vm.restartDiscovery() }) {
                    Icon(Icons.Filled.Refresh, contentDescription = "Искать снова")
                }
            }
        },
    ) { padding ->
        LazyColumn(
            Modifier
                .padding(padding)
                .fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text(
                    "Будет отправлено: ${appsCount(count)}. На другом устройстве откройте Easy Share и нажмите «Получить».",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (!failed) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(12.dp))
                        Text("Поиск устройств в сети…", style = MaterialTheme.typography.titleSmall)
                    }
                }
            } else {
                item {
                    Text(
                        "Автопоиск не работает в этой сети. Введите IP-адрес вручную.",
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            items(peers, key = { it.name }) { peer ->
                ElevatedCard(onClick = { onPeerChosen(peer) }, modifier = Modifier.fillMaxWidth()) {
                    ListItem(
                        leadingContent = { Icon(Icons.Filled.Phone, contentDescription = null) },
                        headlineContent = { Text(peer.name) },
                        supportingContent = { Text(peer.host) },
                    )
                }
            }
            if (peers.isEmpty() && waitedLong) {
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                        Text(
                            "Устройство не находится? Проверьте, что на нём открыт экран «Получить» и оба " +
                                "устройства подключены к одной Wi‑Fi сети. Некоторые роутеры (гостевые сети) " +
                                "изолируют устройства — тогда включите точку доступа на телефоне и подключите " +
                                "к ней планшет, или введите IP-адрес, который показан на экране получения.",
                            modifier = Modifier.padding(16.dp),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
            item {
                OutlinedButton(onClick = { manualOpen = true }, modifier = Modifier.fillMaxWidth()) {
                    Text("Ввести IP-адрес вручную")
                }
            }
        }
    }

    if (manualOpen) {
        ManualAddressDialog(
            onDismiss = { manualOpen = false },
            onConfirm = { peer ->
                manualOpen = false
                onPeerChosen(peer)
            },
        )
    }
}

@Composable
private fun ManualAddressDialog(onDismiss: () -> Unit, onConfirm: (Peer) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    val peer = parseAddress(text)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("IP-адрес получателя") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Он показан на экране «Получить» на другом устройстве.")
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.trim() },
                    placeholder = { Text("192.168.1.23") },
                    singleLine = true,
                    isError = text.isNotEmpty() && peer == null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { peer?.let(onConfirm) }, enabled = peer != null) { Text("Подключиться") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

/** Accepts "192.168.1.23" or "192.168.1.23:47321". */
private fun parseAddress(text: String): Peer? {
    if (text.isBlank()) return null
    val host: String
    var port = Protocol.DEFAULT_PORT
    val colon = text.lastIndexOf(':')
    if (colon > 0 && text.count { it == ':' } == 1) {
        host = text.substring(0, colon)
        port = text.substring(colon + 1).toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
    } else {
        host = text
    }
    val valid = Regex("^[A-Za-z0-9.\\-]+$").matches(host) || host.contains(':')
    return if (valid) Peer(name = host, host = host, port = port) else null
}

// ---- Step 3: transfer progress ------------------------------------------------------------------

@Composable
fun SendProgressScreen(vm: SendViewModel, onClose: () -> Unit, onRetry: (Peer) -> Unit) {
    val state = vm.transfer.collectAsStateWithLifecycle().value
    if (state == null) {
        LaunchedEffect(Unit) { onClose() }
        return
    }
    var confirmCancel by remember { mutableStateOf(false) }
    KeepScreenOn(state.isActive)
    BackHandler {
        if (state.isActive) confirmCancel = true else onClose()
    }

    Scaffold(
        topBar = {
            EasyTopBar(
                title = "Отправка на «${state.peer.name}»",
                onBack = { if (state.isActive) confirmCancel = true else onClose() },
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
                ) {
                    when {
                        state.isActive -> OutlinedButton(onClick = { confirmCancel = true }) { Text("Отменить") }
                        state.phase == SendPhase.DONE -> Button(onClick = onClose) { Text("Готово") }
                        else -> {
                            OutlinedButton(onClick = onClose) { Text("Закрыть") }
                            Button(onClick = { onRetry(state.peer) }) { Text("Повторить") }
                        }
                    }
                }
            }
        },
    ) { padding ->
        LazyColumn(
            Modifier
                .padding(padding)
                .fillMaxSize(),
            contentPadding = PaddingValues(vertical = 8.dp),
        ) {
            item { SendHeader(state) }
            item { HorizontalDivider(Modifier.padding(vertical = 8.dp)) }
            items(state.items, key = { it.app.packageName }) { item -> SendItemRow(item) }
        }
    }

    if (confirmCancel) {
        AlertDialog(
            onDismissRequest = { confirmCancel = false },
            title = { Text("Отменить отправку?") },
            confirmButton = {
                TextButton(onClick = {
                    confirmCancel = false
                    vm.cancelSend()
                }) { Text("Отменить отправку") }
            },
            dismissButton = { TextButton(onClick = { confirmCancel = false }) { Text("Продолжить") } },
        )
    }
}

@Composable
private fun SendHeader(state: SendState) {
    Column(
        Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val (title, subtitle) = when (state.phase) {
            SendPhase.CONNECTING -> "Подключение…" to state.peer.host
            SendPhase.WAITING_ACCEPT -> "Ждём подтверждения" to "Нажмите «Принять» на «${state.peer.name}»"
            SendPhase.SENDING -> "Отправка…" to null
            SendPhase.FINISHING -> "Завершение…" to null
            SendPhase.DONE -> "Отправлено" to "Подтвердите установку приложений на «${state.peer.name}»"
            SendPhase.REJECTED -> "Отклонено" to state.message
            SendPhase.CANCELLED -> "Отменено" to null
            SendPhase.FAILED -> "Не получилось" to state.message
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            when (state.phase) {
                SendPhase.DONE -> Icon(Icons.Filled.CheckCircle, null, tint = MaterialTheme.colorScheme.tertiary)
                SendPhase.FAILED, SendPhase.REJECTED -> Icon(Icons.Filled.Warning, null, tint = MaterialTheme.colorScheme.error)
                SendPhase.CANCELLED -> Icon(Icons.Filled.Close, null)
                else -> CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp)
            }
            Spacer(Modifier.width(12.dp))
            Text(title, style = MaterialTheme.typography.titleLarge)
        }
        if (subtitle != null) {
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (state.totalBytes > 0) {
            val fraction = (state.sentBytes.toFloat() / state.totalBytes).coerceIn(0f, 1f)
            LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
            val details = buildList {
                add("${formatBytes(state.sentBytes)} из ${formatBytes(state.totalBytes)}")
                if (state.phase == SendPhase.SENDING && state.bytesPerSecond > 0) add(formatSpeed(state.bytesPerSecond))
                if (state.phase == SendPhase.SENDING) state.etaSeconds?.let { add("осталось ~${formatDuration(it)}") }
            }
            Text(details.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
        } else if (state.phase == SendPhase.WAITING_ACCEPT || state.phase == SendPhase.CONNECTING) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun SendItemRow(item: SendItem) {
    ListItem(
        leadingContent = { InstalledAppIcon(item.app.packageName) },
        headlineContent = { Text(item.app.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            when (item.phase) {
                SendItemPhase.SENDING -> Column {
                    Spacer(Modifier.height(4.dp))
                    LinearProgressIndicator(
                        progress = { (item.sentBytes.toFloat() / item.app.totalSize.coerceAtLeast(1)).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                else -> Text(formatBytes(item.app.totalSize))
            }
        },
        trailingContent = {
            when (item.phase) {
                SendItemPhase.PENDING -> StatusChip(
                    "в очереди",
                    MaterialTheme.colorScheme.surfaceVariant,
                    MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SendItemPhase.SENDING -> Text("${(100 * item.sentBytes / item.app.totalSize.coerceAtLeast(1))}%")
                SendItemPhase.SENT -> Icon(Icons.Filled.CheckCircle, contentDescription = "Отправлено", tint = MaterialTheme.colorScheme.tertiary)
                SendItemPhase.SKIPPED -> StatusChip(
                    "не нужно",
                    MaterialTheme.colorScheme.surfaceVariant,
                    MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    )
}
