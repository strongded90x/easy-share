package com.easyshare

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewmodel.compose.viewModel
import com.easyshare.receive.ReceiveScreen
import com.easyshare.receive.ReceiveViewModel
import com.easyshare.send.AppPickerScreen
import com.easyshare.send.DevicePickerScreen
import com.easyshare.send.SendProgressScreen
import com.easyshare.send.SendViewModel
import com.easyshare.ui.HomeScreen
import com.easyshare.ui.theme.EasyShareTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            EasyShareTheme {
                Surface(color = MaterialTheme.colorScheme.background) {
                    EasyShareApp()
                }
            }
        }
    }
}

private enum class Screen { Home, PickApps, PickDevice, Sending, Receive }

@Composable
private fun EasyShareApp() {
    val sendVm: SendViewModel = viewModel()
    val receiveVm: ReceiveViewModel = viewModel()
    var screen by rememberSaveable { mutableStateOf(Screen.Home) }

    when (screen) {
        Screen.Home -> HomeScreen(
            deviceName = sendVm.deviceName,
            onSend = { screen = Screen.PickApps },
            onReceive = { screen = Screen.Receive },
        )
        Screen.PickApps -> AppPickerScreen(
            vm = sendVm,
            onBack = { screen = Screen.Home },
            onNext = { screen = Screen.PickDevice },
        )
        Screen.PickDevice -> DevicePickerScreen(
            vm = sendVm,
            onBack = { screen = Screen.PickApps },
            onPeerChosen = { peer ->
                sendVm.send(peer)
                screen = Screen.Sending
            },
        )
        Screen.Sending -> SendProgressScreen(
            vm = sendVm,
            onClose = {
                sendVm.closeTransfer()
                screen = if (sendVm.selected.value.isEmpty()) Screen.Home else Screen.PickApps
            },
            onRetry = { peer -> sendVm.send(peer) },
        )
        Screen.Receive -> ReceiveScreen(
            vm = receiveVm,
            onBack = { screen = Screen.Home },
        )
    }
}
