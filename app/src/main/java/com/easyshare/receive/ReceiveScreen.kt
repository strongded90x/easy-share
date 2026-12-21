package com.easyshare.receive

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.withResumed
import com.easyshare.net.Protocol
import com.easyshare.ui.AppIcon
import com.easyshare.ui.EasyTopBar
import com.easyshare.ui.KeepScreenOn
import com.easyshare.ui.StatusChip
import com.easyshare.util.appsCount
import com.easyshare.util.formatBytes
import com.easyshare.util.formatDuration
import com.easyshare.util.formatSpeed

@Composable
fun ReceiveScreen(vm: ReceiveViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    var canInstall by remember { mutableStateOf(canInstallApps(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { canInstall = canInstallApps(context) }

    if (!canInstall) {
        BackHandler(onBack = onBack)
        Scaffold(topBar = { EasyTopBar("Получение", onBack) }) { padding ->
            InstallPermissionContent(Modifier.padding(padding)) { openInstallSettings(context) }
        }
        return
    }

    DisposableEffect(Unit) {
        vm.startServer()
        onDispose { vm.stopServer() }
    }
    val state by vm.state.collectAsStateWithLifecycle()
    var confirmLeave by remember { mutableStateOf(false) }
    val current = state
    val busy = current is ReceiveUiState.Transfer && !current.finished
    KeepScreenOn(busy)

    val back: () -> Unit = {
        when {
            busy -> confirmLeave = true
            current is ReceiveUiState.Request -> {
                vm.decline()
                onBack()
            }
            else -> onBack()
        }
    }
    BackHandler(onBack = back)

    Scaffold(topBar = { EasyTopBar("Получение", back) }) { padding ->
        Box(
            Modifier
                .padding(padding)
                .fillMaxSize(),
        ) {
            when (current) {
                ReceiveUiState.Starting -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                is ReceiveUiState.ServerError -> MessageContent(current.message)
                is ReceiveUiState.Listening -> ListeningContent(current, vm.deviceName)
                is ReceiveUiState.Request -> RequestContent(
                    state = current,
                    onAccept = vm::accept,
                    onDecline = vm::decline,
                )
                is ReceiveUiState.Transfer -> TransferContent(
                    state = current,
                    onCancel = { confirmLeave = true },
                    onDone = vm::dismissResult,
                    onShowConfirmation = vm::retryConfirmation,
                    onSkipConfirmation = vm::skipConfirmation,
                )
            }
        }
    }

    if (confirmLeave) {
        AlertDialog(
            onDismissRequest = { confirmLeave = false },
            title = { Text("Прервать приём?") },
            text = { Text("Приложения, которые ещё не установлены, будут пропущены.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmLeave = false
                    vm.cancelTransfer()
                }) { Text("Прервать") }
            },
            dismissButton = { TextButton(onClick = { confirmLeave = false }) { Text("Продолжить") } },
        )
    }
}

private fun canInstallApps(context: Context): Boolean =
    Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls()

private fun openInstallSettings(context: Context) {
    if (Build.VERSION.SDK_INT < 26) return
    val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${context.packageName}".toUri())
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        runCatching { context.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS)) }
    }
}

@Composable
private fun InstallPermissionContent(modifier: Modifier, onOpenSettings: () -> Unit) {
    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(Icons.Filled.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(40.dp))
        Text("Разрешите установку приложений", style = MaterialTheme.typography.headlineSmall)
        Text(
            "Чтобы устанавливать полученные приложения, Easy Share нужно разрешение " +
                "«Установка неизвестных приложений». Включите его на следующем экране и вернитесь назад.",
            style = MaterialTheme.typography.bodyLarge,
        )
        Button(onClick = onOpenSettings) { Text("Открыть настройки") }
    }
}

@Composable
private fun MessageContent(message: String) {
    Box(
        Modifier
            .fillMaxSize()
            .padding(32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(message, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.error)
    }
}

// ---- Waiting for a sender ------------------------------------------------------------------------

@Composable
private fun ListeningContent(state: ReceiveUiState.Listening, deviceName: String) {
    val pulse = rememberInfiniteTransition(label = "pulse")
    val scale by pulse.animateFloat(
        initialValue = 0.92f,
        targetValue = 1.08f,
        animationSpec = infiniteRepeatable(tween(1100, easing = LinearEasing), RepeatMode.Reverse),
        label = "scale",
    )
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Spacer(Modifier.height(24.dp))
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier
                .size(120.dp)
                .scale(scale),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    Icons.AutoMirrored.Filled.Send,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier
                        .size(52.dp)
                        .rotate(150f),
                )
            }
        }
        Text("Ожидание отправителя…", style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Text(
            "На другом устройстве нажмите «Отправить» и выберите «$deviceName».",
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            modifier = Modifier
                .widthIn(max = 480.dp)
                .fillMaxWidth(),
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Если устройство не находится, введите на отправителе адрес:", style = MaterialTheme.typography.bodyMedium)
                if (state.addresses.isEmpty()) {
                    Text(
                        "Нет подключения к Wi‑Fi. Подключитесь к той же сети, что и отправитель, или к его точке доступа.",
                        color = MaterialTheme.colorScheme.error,
                    )
                } else {
                    state.addresses.forEach { address ->
                        val text = if (state.port == Protocol.DEFAULT_PORT) address else "$address:${state.port}"
                        Text(
                            text,
                            style = MaterialTheme.typography.headlineSmall,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }
}

// ---- Incoming request ----------------------------------------------------------------------------

@Composable
private fun RequestContent(
    state: ReceiveUiState.Request,
    onAccept: (Set<String>) -> Unit,
    onDecline: () -> Unit,
) {
    val selection = remember(state) {
        mutableStateMapOf<String, Boolean>().apply {
            state.apps.forEach { put(it.app.packageName, it.selectedByDefault) }
        }
    }
    val chosen = state.apps.filter { selection[it.app.packageName] == true }
    val chosenBytes = chosen.sumOf { it.app.totalSize }

    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("«${state.senderName}» хочет отправить ${appsCount(state.apps.size)}", style = MaterialTheme.typography.titleLarge)
            Text(
                "Отметьте, что установить. После приёма Android попросит подтвердить установку каждого приложения.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        HorizontalDivider()
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(vertical = 4.dp)) {
            items(state.apps, key = { it.app.packageName }) { incoming ->
                val checked = selection[incoming.app.packageName] == true
                val toggle = { selection[incoming.app.packageName] = !checked }
                ListItem(
                    modifier = if (incoming.selectable) Modifier.clickable(onClick = toggle) else Modifier,
                    leadingContent = { AppIcon(incoming.icon) },
                    headlineContent = { Text(incoming.app.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            val version = incoming.app.versionName.ifBlank { null }
                            Text(listOfNotNull(version, formatBytes(incoming.app.totalSize)).joinToString(" · "))
                            LocalStatusChip(incoming)
                        }
                    },
                    trailingContent = {
                        Checkbox(
                            checked = checked,
                            onCheckedChange = { toggle() },
                            enabled = incoming.selectable,
                        )
                    },
                )
            }
        }
        Surface(tonalElevation = 3.dp) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val free = state.freeBytes
                val spaceText = buildString {
                    append("Будет получено: ${formatBytes(chosenBytes)}")
                    if (free > 0) append(" · свободно: ${formatBytes(free)}")
                }
                Text(spaceText, style = MaterialTheme.typography.bodyMedium)
                if (free > 0 && chosenBytes * 2 > free) {
                    Text(
                        "Может не хватить памяти для установки.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(onClick = onDecline) { Text("Отклонить") }
                    Button(
                        onClick = { onAccept(chosen.mapTo(HashSet()) { it.app.packageName }) },
                        enabled = chosen.isNotEmpty(),
                    ) { Text(if (chosen.isEmpty()) "Принять" else "Принять (${chosen.size})") }
                }
            }
        }
    }
}

@Composable
private fun LocalStatusChip(incoming: IncomingApp) {
    val colors = MaterialTheme.colorScheme
    when (incoming.status) {
        LocalStatus.NEW -> StatusChip("новое", colors.primaryContainer, colors.onPrimaryContainer)
        LocalStatus.UPDATE -> StatusChip(
            "обновление" + (incoming.installedVersion?.let { " (сейчас $it)" } ?: ""),
            colors.tertiaryContainer,
            colors.onTertiaryContainer,
        )
        LocalStatus.SAME -> StatusChip("уже установлено", colors.surfaceVariant, colors.onSurfaceVariant)
        LocalStatus.NEWER_INSTALLED -> StatusChip(
            "здесь уже новее" + (incoming.installedVersion?.let { " ($it)" } ?: ""),
            colors.surfaceVariant,
            colors.onSurfaceVariant,
        )
        LocalStatus.INCOMPATIBLE -> StatusChip(
            "нужен Android новее",
            colors.errorContainer,
            colors.onErrorContainer,
        )
    }
}

// ---- Receiving and installing --------------------------------------------------------------------

@Composable
private fun TransferContent(
    state: ReceiveUiState.Transfer,
    onCancel: () -> Unit,
    onDone: () -> Unit,
    onShowConfirmation: () -> Unit,
    onSkipConfirmation: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val confirmation = state.confirmation
    // Opens Android's "Install this app?" screen, once per request (and again on "Show again").
    LaunchedEffect(confirmation?.sessionId, confirmation?.attempt) {
        val request = confirmation ?: return@LaunchedEffect
        lifecycleOwner.lifecycle.withResumed {
            try {
                context.startActivity(request.intent)
            } catch (_: Exception) {
                // The banner below still offers to retry or skip.
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(vertical = 8.dp)) {
            item { TransferHeader(state) }
            if (confirmation != null) {
                item {
                    val label = state.items.firstOrNull { it.packageName == confirmation.packageName }
                        ?.incoming?.app?.label ?: confirmation.packageName
                    ConfirmationBanner(label, onShowConfirmation, onSkipConfirmation)
                }
            }
            item { HorizontalDivider(Modifier.padding(vertical = 8.dp)) }
            items(state.items, key = { it.packageName }) { ReceiveItemRow(it) }
        }
        Surface(tonalElevation = 3.dp) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.End,
            ) {
                if (state.finished) {
                    Button(onClick = onDone) { Text("Готово") }
                } else {
                    OutlinedButton(onClick = onCancel) { Text("Прервать") }
                }
            }
        }
    }
}

@Composable
private fun TransferHeader(state: ReceiveUiState.Transfer) {
    val installed = state.items.count { it.phase == ItemPhase.INSTALLED }
    Column(
        Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            when {
                state.finished && installed == state.items.size ->
                    Icon(Icons.Filled.CheckCircle, null, tint = MaterialTheme.colorScheme.tertiary)
                state.finished -> Icon(Icons.Filled.Warning, null, tint = MaterialTheme.colorScheme.error)
                else -> CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp)
            }
            Spacer(Modifier.width(12.dp))
            val title = when {
                state.finished -> "Готово: установлено $installed из ${state.items.size}"
                !state.receivingFinished -> "Получение от «${state.senderName}»"
                else -> "Установка…"
            }
            Text(title, style = MaterialTheme.typography.titleLarge)
        }
        state.connectionError?.let {
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        }
        if (!state.receivingFinished) {
            val fraction = if (state.totalBytes > 0) (state.receivedBytes.toFloat() / state.totalBytes).coerceIn(0f, 1f) else 0f
            LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
            val details = buildList {
                add("${formatBytes(state.receivedBytes)} из ${formatBytes(state.totalBytes)}")
                if (state.bytesPerSecond > 0) add(formatSpeed(state.bytesPerSecond))
                state.etaSeconds?.let { add("осталось ~${formatDuration(it)}") }
            }
            Text(details.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun ConfirmationBanner(label: String, onShowAgain: () -> Unit, onSkip: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
        modifier = Modifier
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Подтвердите установку «$label»", style = MaterialTheme.typography.titleMedium)
            Text(
                "Android показывает окно установки для каждого приложения. Если оно закрылось — откройте его снова.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onShowAgain) { Text("Показать снова") }
                TextButton(
                    onClick = onSkip,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onPrimaryContainer),
                ) { Text("Пропустить") }
            }
        }
    }
}

@Composable
private fun ReceiveItemRow(item: ReceiveItem) {
    val app = item.incoming.app
    val colors = MaterialTheme.colorScheme
    ListItem(
        leadingContent = { AppIcon(item.incoming.icon) },
        headlineContent = { Text(app.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            when {
                item.phase == ItemPhase.RECEIVING -> Column {
                    Spacer(Modifier.height(4.dp))
                    LinearProgressIndicator(
                        progress = { (item.receivedBytes.toFloat() / app.totalSize.coerceAtLeast(1)).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                item.phase == ItemPhase.FAILED && item.error != null ->
                    Text(item.error, color = colors.error)
                else -> Text(formatBytes(app.totalSize))
            }
        },
        trailingContent = {
            when (item.phase) {
                ItemPhase.WAITING -> StatusChip("в очереди", colors.surfaceVariant, colors.onSurfaceVariant)
                ItemPhase.RECEIVING -> Text("${100 * item.receivedBytes / app.totalSize.coerceAtLeast(1)}%")
                ItemPhase.QUEUED -> StatusChip("ждёт установки", colors.surfaceVariant, colors.onSurfaceVariant)
                ItemPhase.INSTALLING -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                ItemPhase.NEEDS_CONFIRMATION -> StatusChip("подтвердите", colors.primary, colors.onPrimary)
                ItemPhase.INSTALLED -> Icon(Icons.Filled.CheckCircle, contentDescription = "Установлено", tint = colors.tertiary)
                ItemPhase.FAILED -> Icon(Icons.Filled.Warning, contentDescription = "Ошибка", tint = colors.error)
            }
        },
    )
}
