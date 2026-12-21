package com.easyshare

import android.app.Application
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.easyshare.install.InstallEvent
import com.easyshare.install.InstallEvents
import com.easyshare.net.Peer
import com.easyshare.receive.ItemPhase
import com.easyshare.receive.LocalStatus
import com.easyshare.receive.ReceiveItem
import com.easyshare.receive.ReceiveUiState
import com.easyshare.receive.ReceiveViewModel
import com.easyshare.send.SendItemPhase
import com.easyshare.send.SendPhase
import com.easyshare.send.SendViewModel
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * End-to-end: a real sender and a real receiver talk over a TCP connection on localhost.
 * Only the system installer is replaced, by a fake that records what was written into each session.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TransferTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private lateinit var installer: FakeInstallSessions
    private lateinit var receiver: ReceiveViewModel
    private lateinit var sender: SendViewModel

    @Before
    fun setUp() {
        installer = FakeInstallSessions()
        receiver = ReceiveViewModel(app, installer)
        sender = SendViewModel(app)
    }

    @After
    fun tearDown() {
        sender.cancelSend()
        receiver.stopServer()
        idleMainLooper()
    }

    @Test
    fun sendsSplitApksAndInstallsThemOneByOne() {
        val notesBase = randomFile(tmp.root, "notes/base.apk", 2_500_000)
        val notesSplit = randomFile(tmp.root, "notes/split_config.arm64_v8a.apk", 300_000)
        val calcBase = randomFile(tmp.root, "calc/base.apk", 700_000)
        val mapsBase = randomFile(tmp.root, "maps/base.apk", 1_200_000)
        installFakeApp(app, NOTES, "Notes", 7, listOf(notesBase, notesSplit))
        installFakeApp(app, CALC, "Calc", 3, listOf(calcBase))
        installFakeApp(app, MAPS, "Maps", 5, listOf(mapsBase))

        // On the phone: pick all three.
        sender.loadApps()
        waitUntil("app list") { sender.visibleApps.value.orEmpty().map { it.packageName }.containsAll(listOf(NOTES, CALC, MAPS)) }
        listOf(NOTES, CALC, MAPS).forEach(sender::toggle)

        // The tablet already has Calc in the same version, but not Notes and Maps.
        shadowOf(app.packageManager).removePackage(NOTES)
        shadowOf(app.packageManager).removePackage(MAPS)

        receiver.startServer()
        val listening = waitForState<ReceiveUiState.Listening>()
        sender.send(Peer("Tablet", "127.0.0.1", listening.port))

        val request = waitForState<ReceiveUiState.Request>()
        waitUntil("sender waits for the answer") { sender.transfer.value?.phase == SendPhase.WAITING_ACCEPT }
        assertEquals(sender.deviceName, request.senderName)
        val offered = request.apps.associateBy { it.app.packageName }
        assertEquals(LocalStatus.NEW, offered.getValue(NOTES).status)
        assertEquals(LocalStatus.SAME, offered.getValue(CALC).status)
        assertEquals(LocalStatus.NEW, offered.getValue(MAPS).status)
        assertEquals(
            listOf("base.apk", "split_config.arm64_v8a.apk"),
            offered.getValue(NOTES).app.parts.map { it.name },
        )
        assertEquals("Notes", offered.getValue(NOTES).app.label)

        // Accept what is selected by default: everything except the app that is already there.
        receiver.accept(request.apps.filter { it.selectedByDefault }.mapTo(HashSet()) { it.app.packageName })

        waitUntil("sender done") { sender.transfer.value?.phase == SendPhase.DONE }
        val sent = sender.transfer.value!!.items.associateBy { it.app.packageName }
        assertEquals(SendItemPhase.SENT, sent.getValue(NOTES).phase)
        assertEquals(SendItemPhase.SKIPPED, sent.getValue(CALC).phase)
        assertEquals(SendItemPhase.SENT, sent.getValue(MAPS).phase)
        assertNull("nothing is sent for an app the receiver already has", installer.sessionFor(CALC))

        // The bytes went straight into install sessions, unchanged.
        val notesSession = installer.sessionFor(NOTES)!!
        val mapsSession = installer.sessionFor(MAPS)!!
        assertArrayEquals(notesBase.readBytes(), installer.bytes(notesSession, "base.apk"))
        assertArrayEquals(notesSplit.readBytes(), installer.bytes(notesSession, "split_config.arm64_v8a.apk"))
        assertArrayEquals(mapsBase.readBytes(), installer.bytes(mapsSession, "base.apk"))

        // Installs follow the list order (Maps before Notes) and run one at a time:
        // Android asks the user to confirm Maps while Notes waits its turn.
        waitUntil("Maps committed") { mapsSession in installer.committed }
        InstallEvents.deliver(
            InstallEvent(mapsSession, PackageInstaller.STATUS_PENDING_USER_ACTION, null, Intent(CONFIRM_ACTION)),
        )
        waitUntil("confirmation requested") { transfer()?.confirmation?.sessionId == mapsSession }
        assertEquals(ItemPhase.NEEDS_CONFIRMATION, item(MAPS).phase)
        assertEquals(ItemPhase.QUEUED, item(NOTES).phase)
        assertFalse(notesSession in installer.committed)

        // The user confirms; Maps is installed and Notes goes next, but fails.
        InstallEvents.deliver(InstallEvent(mapsSession, PackageInstaller.STATUS_SUCCESS, null, null))
        waitUntil("Maps installed") { item(MAPS).phase == ItemPhase.INSTALLED }
        waitUntil("Notes committed") { notesSession in installer.committed }
        InstallEvents.deliver(
            InstallEvent(
                notesSession,
                PackageInstaller.STATUS_FAILURE_CONFLICT,
                "INSTALL_FAILED_UPDATE_INCOMPATIBLE: signatures do not match",
                null,
            ),
        )
        waitUntil("transfer finished") { transfer()?.finished == true }
        assertEquals(ItemPhase.FAILED, item(NOTES).phase)
        assertTrue(item(NOTES).error!!, item(NOTES).error!!.contains("другой подписью"))
        assertNull(transfer()!!.confirmation)
        assertNull(transfer()!!.connectionError)

        // Ready for the next transfer.
        receiver.dismissResult()
        waitForState<ReceiveUiState.Listening>()
    }

    @Test
    fun declineIsReportedToTheSender() {
        installFakeApp(app, NOTES, "Notes", 1, listOf(randomFile(tmp.root, "notes/base.apk", 50_000)))
        sender.loadApps()
        waitUntil("app list") { sender.visibleApps.value.orEmpty().any { it.packageName == NOTES } }
        sender.toggle(NOTES)
        shadowOf(app.packageManager).removePackage(NOTES)

        receiver.startServer()
        val listening = waitForState<ReceiveUiState.Listening>()
        sender.send(Peer("Tablet", "127.0.0.1", listening.port))
        waitForState<ReceiveUiState.Request>()
        receiver.decline()

        waitUntil("sender sees the refusal") { sender.transfer.value?.phase == SendPhase.REJECTED }
        waitForState<ReceiveUiState.Listening>()
        assertTrue(installer.created.isEmpty())
    }

    @Test
    fun requestDisappearsWhenTheSenderGivesUp() {
        installFakeApp(app, NOTES, "Notes", 1, listOf(randomFile(tmp.root, "notes/base.apk", 50_000)))
        sender.loadApps()
        waitUntil("app list") { sender.visibleApps.value.orEmpty().any { it.packageName == NOTES } }
        sender.toggle(NOTES)

        receiver.startServer()
        val listening = waitForState<ReceiveUiState.Listening>()
        sender.send(Peer("Tablet", "127.0.0.1", listening.port))
        waitForState<ReceiveUiState.Request>()

        sender.cancelSend()
        waitUntil("sender cancelled") { sender.transfer.value?.phase == SendPhase.CANCELLED }
        waitForState<ReceiveUiState.Listening>()
    }

    @Test
    fun skippingTheConfirmationAbandonsTheInstall() {
        val base = randomFile(tmp.root, "notes/base.apk", 400_000)
        installFakeApp(app, NOTES, "Notes", 2, listOf(base))
        sender.loadApps()
        waitUntil("app list") { sender.visibleApps.value.orEmpty().any { it.packageName == NOTES } }
        sender.toggle(NOTES)
        shadowOf(app.packageManager).removePackage(NOTES)

        receiver.startServer()
        val listening = waitForState<ReceiveUiState.Listening>()
        sender.send(Peer("Tablet", "127.0.0.1", listening.port))
        waitForState<ReceiveUiState.Request>()
        receiver.accept(setOf(NOTES))

        waitUntil("committed") { installer.sessionFor(NOTES)?.let { it in installer.committed } == true }
        val session = installer.sessionFor(NOTES)!!
        InstallEvents.deliver(
            InstallEvent(session, PackageInstaller.STATUS_PENDING_USER_ACTION, null, Intent(CONFIRM_ACTION)),
        )
        waitUntil("confirmation requested") { transfer()?.confirmation != null }
        receiver.skipConfirmation()

        waitUntil("finished") { transfer()?.finished == true }
        assertEquals(ItemPhase.FAILED, item(NOTES).phase)
        assertTrue(session in installer.abandoned)
        waitUntil("sender done") { sender.transfer.value?.phase == SendPhase.DONE }
    }

    // ---- helpers ---------------------------------------------------------------------------------

    private fun transfer() = receiver.state.value as? ReceiveUiState.Transfer

    private fun item(pkg: String): ReceiveItem = transfer()!!.items.first { it.packageName == pkg }

    private inline fun <reified T : ReceiveUiState> waitForState(): T {
        waitUntil("receiver state ${T::class.simpleName} (now ${receiver.state.value})") { receiver.state.value is T }
        return receiver.state.value as T
    }

    private fun waitUntil(what: String, timeoutMs: Long = 20_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            idleMainLooper()
            if (condition()) return
            if (System.currentTimeMillis() > deadline) {
                fail("Timed out waiting for: $what\nreceiver: ${receiver.state.value}\nsender: ${sender.transfer.value}")
            }
            Thread.sleep(10)
        }
    }

    private fun idleMainLooper() = shadowOf(Looper.getMainLooper()).idle()

    private companion object {
        const val NOTES = "com.example.notes"
        const val CALC = "com.example.calc"
        const val MAPS = "com.example.maps"
        const val CONFIRM_ACTION = "android.content.pm.action.CONFIRM_INSTALL"
    }
}
