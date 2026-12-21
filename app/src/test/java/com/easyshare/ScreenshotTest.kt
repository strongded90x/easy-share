package com.easyshare

import android.app.Application
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import android.content.Intent
import android.content.pm.PackageInstaller
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import com.easyshare.install.InstallEvent
import com.easyshare.install.InstallEvents
import com.easyshare.net.Peer
import com.easyshare.receive.ReceiveScreen
import com.easyshare.receive.ReceiveUiState
import com.easyshare.receive.ReceiveViewModel
import com.easyshare.send.AppPickerScreen
import com.easyshare.send.SendPhase
import com.easyshare.send.SendProgressScreen
import com.easyshare.send.SendViewModel
import com.easyshare.ui.HomeScreen
import com.easyshare.ui.theme.EasyShareTheme
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Drives the real screens through a whole transfer and saves what they look like
 * to app/build/screenshots. Fails if any screen crashes while rendering.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w400dp-h860dp-xhdpi")
class ScreenshotTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val tmp = TemporaryFolder()

    private val app: Application = ApplicationProvider.getApplicationContext()

    private enum class Shown { Home, Pick, Receive, Sending }

    @Test
    fun wholeTransferRendersOnEveryScreen() {
        val apps = listOf(
            Triple("org.example.notes", "Заметки", 0xFFF4B400.toInt()),
            Triple("org.example.maps", "Карты", 0xFF0F9D58.toInt()),
            Triple("org.example.music", "Музыка", 0xFFDB4437.toInt()),
            Triple("org.example.weather", "Погода", 0xFF4285F4.toInt()),
            Triple("org.example.reader", "Читалка", 0xFF7E57C2.toInt()),
        )
        apps.forEachIndexed { i, (pkg, label, color) ->
            val apks = buildList {
                add(randomFile(tmp.root, "$pkg/base.apk", 600_000 + i * 900_000))
                if (i % 2 == 0) add(randomFile(tmp.root, "$pkg/split_config.arm64_v8a.apk", 250_000))
            }
            installFakeApp(app, pkg, label, 10L + i, apks)
            shadowOf(app.packageManager).setApplicationIcon(pkg, iconDrawable(color))
        }
        shadowOf(app.packageManager).setCanRequestPackageInstalls(true)

        Settings.Global.putString(app.contentResolver, Settings.Global.DEVICE_NAME, "Galaxy Tab S9")
        val installer = FakeInstallSessions()
        val receiver = ReceiveViewModel(app, installer)
        Settings.Global.putString(app.contentResolver, Settings.Global.DEVICE_NAME, "Pixel 8")
        val sender = SendViewModel(app)

        var shown by mutableStateOf(Shown.Home)
        compose.setContent {
            EasyShareTheme {
                Surface(color = MaterialTheme.colorScheme.background) {
                    when (shown) {
                        Shown.Home -> HomeScreen("Pixel 8", onSend = {}, onReceive = {})
                        Shown.Pick -> AppPickerScreen(sender, onBack = {}, onNext = {})
                        Shown.Receive -> ReceiveScreen(receiver, onBack = {})
                        Shown.Sending -> SendProgressScreen(sender, onClose = {}, onRetry = {})
                    }
                }
            }
        }
        screenshot("1-home")

        // Phone: choose apps.
        shown = Shown.Pick
        waitUntil("app list") { sender.visibleApps.value.orEmpty().size >= apps.size }
        listOf("org.example.maps", "org.example.notes", "org.example.reader", "org.example.weather")
            .forEach(sender::toggle)
        screenshot("2-pick-apps")

        // Tablet: has Weather already in the same version, the rest is new.
        listOf("org.example.maps", "org.example.notes", "org.example.reader")
            .forEach { shadowOf(app.packageManager).removePackage(it) }
        shown = Shown.Receive
        waitUntil("listening") { receiver.state.value is ReceiveUiState.Listening }
        screenshot("3-receive-waiting")

        val port = (receiver.state.value as ReceiveUiState.Listening).port
        sender.send(Peer("Galaxy Tab S9", "127.0.0.1", port))
        waitUntil("request") { receiver.state.value is ReceiveUiState.Request }
        screenshot("4-receive-request")

        val request = receiver.state.value as ReceiveUiState.Request
        receiver.accept(request.apps.filter { it.selectedByDefault }.mapTo(HashSet()) { it.app.packageName })
        waitUntil("everything received") { sender.transfer.value?.phase == SendPhase.DONE }
        // Sent and installed in list order: "Заметки" (Notes) comes first.
        val first = installer.sessionFor("org.example.notes")!!
        waitUntil("first install started") { first in installer.committed }
        InstallEvents.deliver(
            InstallEvent(first, PackageInstaller.STATUS_PENDING_USER_ACTION, null, Intent("android.content.pm.action.CONFIRM_INSTALL")),
        )
        waitUntil("confirmation") { (receiver.state.value as? ReceiveUiState.Transfer)?.confirmation != null }
        screenshot("5-receive-confirm")

        InstallEvents.deliver(InstallEvent(first, PackageInstaller.STATUS_SUCCESS, null, null))
        for (pkg in listOf("org.example.maps", "org.example.reader")) {
            val session = installer.sessionFor(pkg)!!
            waitUntil("$pkg committed") { session in installer.committed }
            InstallEvents.deliver(InstallEvent(session, PackageInstaller.STATUS_SUCCESS, null, null))
        }
        waitUntil("finished") { (receiver.state.value as? ReceiveUiState.Transfer)?.finished == true }
        screenshot("6-receive-done")

        shown = Shown.Sending
        screenshot("7-send-done")

        receiver.stopServer()
    }

    private fun iconDrawable(color: Int) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = 28f
        setColor(color)
        setStroke(10, Color.WHITE)
        setSize(96, 96)
    }

    private fun waitUntil(what: String, timeoutMs: Long = 20_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            compose.waitForIdle()
            if (condition()) return
            if (System.currentTimeMillis() > deadline) fail("Timed out waiting for: $what")
            Thread.sleep(10)
        }
    }

    private fun screenshot(name: String) {
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        val dir = File("build/screenshots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
