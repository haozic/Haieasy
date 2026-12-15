package com.haieasy.r1note

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.haieasy.r1note.service.AudioPlayerManager
import com.haieasy.r1note.service.R1BluetoothManager
import com.haieasy.r1note.service.R1WifiServerManager
import com.haieasy.r1note.service.SpeechTranscriptionManager
import com.haieasy.r1note.ui.R1NoteRootApp

class MainActivity : ComponentActivity() {
    private lateinit var audioManager: AudioPlayerManager
    private lateinit var bleManager: R1BluetoothManager
    private lateinit var wifiManager: R1WifiServerManager
    private lateinit var speechManager: SpeechTranscriptionManager

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val allGranted = results.values.all { it }
        if (allGranted) {
            bleManager.log("蓝牙权限已授予")
        } else {
            bleManager.log("部分蓝牙权限未授予，请前往系统设置开启", com.haieasy.r1note.service.R1LogEntry.Level.WARNING)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        audioManager = AudioPlayerManager(applicationContext)
        bleManager = R1BluetoothManager(applicationContext, audioManager)
        wifiManager = R1WifiServerManager(applicationContext, audioManager)
        speechManager = SpeechTranscriptionManager(applicationContext)

        bleManager.onFileSaved = { audioManager.reloadRecordings() }
        wifiManager.onFileSaved = { audioManager.reloadRecordings() }
        wifiManager.onLog = { msg, level -> bleManager.log(msg, level) }

        requestBlePermissionsIfNeeded()

        setContent {
            R1NoteRootApp(
                ble = bleManager,
                wifi = wifiManager,
                audio = audioManager,
                speech = speechManager,
                onRequestPermissions = { requestBlePermissionsIfNeeded() },
                hasBlePermissions = { hasRequiredBlePermissions() },
            )
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing) {
            audioManager.stopPlayback()
            wifiManager.stopServer()
            bleManager.disconnect()
        }
    }

    private fun requiredBlePermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
            )
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    private fun hasRequiredBlePermissions(): Boolean =
        requiredBlePermissions().all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }

    private fun requestBlePermissionsIfNeeded() {
        val missing = requiredBlePermissions().filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }
}
