package com.local.island

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

class MainActivity : ComponentActivity() {
    private val bluetooth = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val guard = ComponentName(this, GuardService::class.java)
        setContent {
            MaterialExpressiveTheme(motionScheme = MotionScheme.expressive()) {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
                        Arrangement.spacedBy(12.dp)) {
                        Button({ open(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:$packageName"))) }) { Text("Allow overlay") }
                        Button({ open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }) {
                            Text("Notification access")
                        }
                        if (Build.VERSION.SDK_INT >= 31) {
                            Button({ bluetooth.launch(android.Manifest.permission.BLUETOOTH_CONNECT) }) {
                                Text("Bluetooth status")
                            }
                        }

                        // WARNING: an enabled AccessibilityService can trip banking/UPI anti-tamper
                        // checks even while Island.hidden is true. Hiding the overlay does not hide
                        // the service. Turning this off disables GuardService (and auto-hide).
                        var guardOn by remember {
                            mutableStateOf(packageManager.getComponentEnabledSetting(guard) !=
                                PackageManager.COMPONENT_ENABLED_STATE_DISABLED)
                        }
                        Text("Banking auto-hide (optional). UPI apps may block payments while its " +
                            "accessibility service is on. If that happens, switch this off.")
                        Switch(guardOn, { on ->
                            guardOn = on
                            packageManager.setComponentEnabledSetting(guard,
                                if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                                else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                                PackageManager.DONT_KILL_APP)
                        })
                        if (guardOn) Button({ open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }) {
                            Text("Accessibility settings")
                        }

                        listOf(1, 5, 10).forEach { m ->
                            OutlinedButton({ Island.startTimer(m) }) { Text("Start $m min timer") }
                        }
                    }
                }
            }
        }
    }

    private fun open(i: Intent) = startActivity(i)
}
