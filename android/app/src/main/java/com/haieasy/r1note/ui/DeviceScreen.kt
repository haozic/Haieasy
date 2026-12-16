package com.haieasy.r1note.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.haieasy.r1note.protocol.R1Formatters
import com.haieasy.r1note.protocol.R1RemoteFile
import com.haieasy.r1note.protocol.R1WifiCredentials
import com.haieasy.r1note.service.AudioPlayerManager
import com.haieasy.r1note.service.R1BluetoothManager
import com.haieasy.r1note.service.R1ConnectionPhase
import com.haieasy.r1note.service.R1WifiServerManager
import kotlinx.coroutines.launch
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeviceScreen(
    ble: R1BluetoothManager,
    wifi: R1WifiServerManager,
    audio: AudioPlayerManager,
    onRequestPermissions: () -> Unit,
    hasBlePermissions: () -> Boolean,
) {
    val bleState by ble.state.collectAsState()
    val wifiState by wifi.state.collectAsState()
    val audioState by audio.state.collectAsState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    var showTopMenu by remember { mutableStateOf(false) }
    var showWifiSheet by remember { mutableStateOf(false) }
    var lastCreds by remember { mutableStateOf<R1WifiCredentials?>(null) }
    var pendingDeleteFile by remember { mutableStateOf<R1RemoteFile?>(null) }
    var isDownloadingAll by remember { mutableStateOf(false) }

    // 批量选择与删除状态
    var isSelectionMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf(setOf<Int>()) }
    var showBatchDeleteDialog by remember { mutableStateOf(false) }
    var isBatchDeleting by remember { mutableStateOf(false) }
    var batchDeleteProgress by remember { mutableStateOf("") }

    val activeFiles = if (wifiState.isAuthenticated) wifiState.remoteFiles else bleState.remoteFiles
    val activeDlSid = wifiState.downloadingSessionId ?: bleState.downloadingSessionId
    val isConnectedAny = bleState.isReady || wifiState.isAuthenticated
    val selectedFiles = activeFiles.filter { it.sessionId in selectedIds }

    LaunchedEffect(bleState.wifiCredentials) {
        if (bleState.wifiCredentials != null) lastCreds = bleState.wifiCredentials
    }

    LaunchedEffect(activeFiles) {
        val valid = activeFiles.map { it.sessionId }.toSet()
        selectedIds = selectedIds.intersect(valid)
        if (activeFiles.isEmpty()) isSelectionMode = false
    }

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("R1 录音卡", fontWeight = FontWeight.Bold) },
            actions = {
                if (isConnectedAny) {
                    IconButton(
                        onClick = {
                            scope.launch {
                                if (wifiState.isAuthenticated) {
                                    wifi.refreshFileList()
                                } else {
                                    ble.refreshDeviceStatus()
                                    if (ble.state.value.statusConfirmed && !ble.state.value.isDeviceRecording) {
                                        ble.refreshFileList()
                                    }
                                }
                            }
                        },
                        enabled = activeDlSid == null && !bleState.isLoadingFiles && !wifiState.isLoadingFiles,
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = "刷新")
                    }
                }
                Box {
                    IconButton(onClick = { showTopMenu = true }) {
                        Icon(Icons.Default.MoreVert, contentDescription = "更多")
                    }
                    DropdownMenu(expanded = showTopMenu, onDismissRequest = { showTopMenu = false }) {
                        DropdownMenuItem(
                            text = { Text(if (wifiState.isListening) "Wi-Fi 高速通道状态" else "Wi-Fi 极速传输") },
                            onClick = {
                                showTopMenu = false
                                showWifiSheet = true
                            },
                        )
                        if (bleState.isReady) {
                            val usbOn = bleState.usbStatus?.isEnabled == true
                            DropdownMenuItem(
                                text = { Text(if (usbOn) "关闭 U 盘模式" else "开启 U 盘模式") },
                                onClick = {
                                    showTopMenu = false
                                    scope.launch { ble.setUSBMode(!usbOn) }
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("断开蓝牙连接", color = MaterialTheme.colorScheme.error) },
                                onClick = {
                                    showTopMenu = false
                                    ble.disconnect()
                                },
                            )
                        } else {
                            DropdownMenuItem(
                                text = { Text("重新扫描附近设备") },
                                onClick = {
                                    showTopMenu = false
                                    if (!hasBlePermissions()) onRequestPermissions() else ble.startScan(false)
                                },
                            )
                        }
                    }
                }
            },
        )

        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // 顶部暗钛金硬件卡片
            item {
                HeroDeviceCard(
                    bleState = bleState,
                    wifiState = wifiState,
                    lastCreds = lastCreds,
                    isConnectedAny = isConnectedAny,
                    activeDlSid = activeDlSid,
                    onConnectClick = {
                        if (!hasBlePermissions()) {
                            onRequestPermissions()
                        } else {
                            ble.connectToSavedOrAutoScan()
                        }
                    },
                    onDisconnectClick = { ble.disconnect() },
                    onToggleRecording = {
                        scope.launch {
                            if (bleState.isDeviceRecording) ble.stopRemoteRecording()
                            else ble.startRemoteRecording()
                        }
                    },
                    onOpenWifi = { showWifiSheet = true },
                )
            }

            // 异常或提示条
            val banner = bleState.statusBanner ?: wifiState.statusBanner.takeIf { wifiState.isListening && !wifiState.isAuthenticated }
            if (!banner.isNullOrBlank()) {
                item {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = banner,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(14.dp),
                        )
                    }
                }
            }

            // 下载进度卡片
            if (activeDlSid != null) {
                item {
                    val isWifiDl = wifiState.downloadingSessionId != null
                    val rx = if (isWifiDl) wifiState.downloadReceived else bleState.downloadReceived
                    val tot = if (isWifiDl) wifiState.downloadTotal else bleState.downloadTotal
                    val kbps = if (isWifiDl) wifiState.downloadSpeedKBps else bleState.downloadSpeedKBps
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = if (isWifiDl) "Wi-Fi 高速导出中" else "BLE 导出中",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Spacer(Modifier.weight(1f))
                                Text(
                                    text = String.format(Locale.US, "%.0f KB/s", kbps),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                TextButton(
                                    onClick = { if (isWifiDl) wifi.cancelDownload() else ble.cancelDownload() },
                                    contentPadding = PaddingValues(horizontal = 8.dp),
                                ) {
                                    Text("取消", color = MaterialTheme.colorScheme.error)
                                }
                            }
                            if (tot > 0) {
                                LinearProgressIndicator(
                                    progress = { (rx.toFloat() / tot.toFloat()).coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
                                )
                                Row(modifier = Modifier.fillMaxWidth()) {
                                    Text(
                                        "${R1Formatters.formatBytes(rx.toLong())} / ${R1Formatters.formatBytes(tot.toLong())}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Spacer(Modifier.weight(1f))
                                    Text(
                                        "${(rx * 100L / tot)}%",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 批量删除进度
            if (isBatchDeleting) {
                item {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.error.copy(alpha = 0.1f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Text(batchDeleteProgress.ifEmpty { "正在批量删除..." }, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }

            if (!isConnectedAny) {
                // 未连接态：附近设备列表
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("附近设备", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.weight(1f))
                        TextButton(
                            onClick = {
                                if (!hasBlePermissions()) onRequestPermissions() else ble.startScan(false)
                            },
                            enabled = bleState.phase != R1ConnectionPhase.SCANNING,
                        ) {
                            Text(if (bleState.phase == R1ConnectionPhase.SCANNING) "扫描中..." else "重新扫描")
                        }
                    }
                }

                if (bleState.discoveredDevices.isEmpty()) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surface,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(Icons.Default.Bluetooth, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text("点击上方「连接录音卡」搜索附近的 R1", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                } else {
                    item {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surface,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column {
                                bleState.discoveredDevices.forEachIndexed { idx, dev ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { ble.connectDevice(dev.device) }
                                            .padding(horizontal = 14.dp, vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(36.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(Icons.Default.Bluetooth, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                        }
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(dev.name, fontWeight = FontWeight.Medium)
                                            Text(
                                                "${dev.address} · ${dev.rssi} dBm",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        Icon(Icons.Default.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    if (idx < bleState.discoveredDevices.lastIndex) {
                                        HorizontalDivider(modifier = Modifier.padding(start = 62.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                // 已连接态：卡内录音列表头
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("卡内录音", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.width(6.dp))
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surfaceVariant,
                        ) {
                            Text(
                                "${activeFiles.size}",
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        if (activeFiles.isNotEmpty()) {
                            if (isSelectionMode) {
                                val allSelected = selectedIds.size == activeFiles.size
                                TextButton(
                                    onClick = {
                                        selectedIds = if (allSelected) emptySet() else activeFiles.map { it.sessionId }.toSet()
                                    },
                                    enabled = !isBatchDeleting && !isDownloadingAll,
                                ) {
                                    Text(if (allSelected) "取消全选" else "全选")
                                }
                                TextButton(
                                    onClick = {
                                        isSelectionMode = false
                                        selectedIds = emptySet()
                                    },
                                    enabled = !isBatchDeleting && !isDownloadingAll,
                                ) {
                                    Text("完成", fontWeight = FontWeight.SemiBold)
                                }
                            } else {
                                TextButton(
                                    onClick = {
                                        selectedIds = emptySet()
                                        isSelectionMode = true
                                    },
                                    enabled = activeDlSid == null && !isDownloadingAll && !isBatchDeleting,
                                ) {
                                    Text("选择")
                                }
                                TextButton(
                                    onClick = {
                                        scope.launch {
                                            isDownloadingAll = true
                                            try {
                                                for (f in activeFiles) {
                                                    if (wifiState.isAuthenticated) {
                                                        if (wifi.lastDownloadCancelled) break
                                                        wifi.downloadFile(f)
                                                    } else {
                                                        if (!ble.state.value.isReady || ble.lastDownloadCancelled) break
                                                        ble.downloadFile(f)
                                                    }
                                                }
                                                audio.reloadRecordings()
                                            } finally {
                                                isDownloadingAll = false
                                            }
                                        }
                                    },
                                    enabled = activeDlSid == null && !isDownloadingAll && !isBatchDeleting,
                                ) {
                                    Text(if (isDownloadingAll) "导出中..." else "全部导出")
                                }
                            }
                        }
                    }
                }

                if (bleState.isLoadingFiles || wifiState.isLoadingFiles) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surface,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(24.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(10.dp))
                                Text("正在读取录音列表...", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                } else if (activeFiles.isEmpty()) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surface,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp, horizontal = 16.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    when {
                                        bleState.isDeviceRecording -> "录音卡正在录制中"
                                        bleState.isReady && !bleState.statusConfirmed && !wifiState.isAuthenticated -> "暂未获取到设备状态"
                                        else -> "录音卡内暂无录音"
                                    },
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    when {
                                        bleState.isDeviceRecording -> "录制期间设备暂不返回列表，停止录音后将自动刷新"
                                        bleState.isReady && !bleState.statusConfirmed && !wifiState.isAuthenticated -> "握手后设备未返回状态（若正在长时间录音或刚重连，请点击下方重试）"
                                        else -> "按卡上实体键或点击上方「开始录音」即可录制"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (bleState.isReady && !bleState.statusConfirmed && !wifiState.isAuthenticated) {
                                    OutlinedButton(
                                        onClick = {
                                            scope.launch {
                                                ble.refreshDeviceStatus()
                                                if (ble.state.value.statusConfirmed && !ble.state.value.isDeviceRecording) {
                                                    ble.refreshFileList()
                                                }
                                            }
                                        },
                                    ) {
                                        Text("重新读取设备状态")
                                    }
                                }
                            }
                        }
                    }
                } else {
                    itemsIndexed(activeFiles, key = { _, it -> it.sessionId }) { _, file ->
                        val local = audio.localRecordingFor(file)
                        val isPlayingThis = local != null && audioState.currentPath == local.file.absolutePath && audioState.isPlaying
                        val isSelected = file.sessionId in selectedIds
                        var rowMenuOpen by remember { mutableStateOf(false) }

                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = if (isSelectionMode && isSelected) {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.08f)
                            } else {
                                MaterialTheme.colorScheme.surface
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = isSelectionMode && !isBatchDeleting && !isDownloadingAll) {
                                    selectedIds = if (isSelected) selectedIds - file.sessionId else selectedIds + file.sessionId
                                },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                if (isSelectionMode) {
                                    Icon(
                                        imageVector = if (isSelected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                                        contentDescription = null,
                                        tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                } else {
                                    IconButton(
                                        onClick = {
                                            if (local != null) {
                                                audio.togglePlay(local.file)
                                            } else {
                                                scope.launch {
                                                    val saved = if (wifiState.isAuthenticated) wifi.downloadFile(file) else ble.downloadFile(file)
                                                    if (saved != null) {
                                                        audio.reloadRecordings()
                                                        audio.startPlayback(saved)
                                                    }
                                                }
                                            }
                                        },
                                        enabled = local != null || activeDlSid == null,
                                        modifier = Modifier
                                            .size(38.dp)
                                            .clip(CircleShape)
                                            .background(
                                                if (isPlayingThis) Color(0xFFFF9800).copy(alpha = 0.16f)
                                                else MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                                            ),
                                    ) {
                                        Icon(
                                            imageVector = if (isPlayingThis) Icons.Default.Pause else Icons.Default.PlayArrow,
                                            contentDescription = "播放",
                                            tint = if (isPlayingThis) Color(0xFFFF9800) else MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                }

                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = file.shortTitle,
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            R1Formatters.formatBytes(file.fileSize),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        if (local != null) {
                                            Text(
                                                "· 已导出",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = Color(0xFF10B981),
                                            )
                                        }
                                    }
                                }

                                if (!isSelectionMode) {
                                    Surface(
                                        shape = CircleShape,
                                        color = (if (wifiState.isAuthenticated) Color(0xFF0E9F8B) else MaterialTheme.colorScheme.primary).copy(alpha = 0.12f),
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .clickable(enabled = activeDlSid == null) {
                                                scope.launch {
                                                    val saved = if (wifiState.isAuthenticated) wifi.downloadFile(file) else ble.downloadFile(file)
                                                    if (saved != null) audio.reloadRecordings()
                                                }
                                            },
                                    ) {
                                        Text(
                                            text = if (wifiState.isAuthenticated) "高速导出" else "导出",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (wifiState.isAuthenticated) Color(0xFF0E9F8B) else MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                        )
                                    }

                                    Box {
                                        IconButton(onClick = { rowMenuOpen = true }, modifier = Modifier.size(32.dp)) {
                                            Icon(Icons.Default.MoreVert, contentDescription = "操作", modifier = Modifier.size(18.dp))
                                        }
                                        DropdownMenu(expanded = rowMenuOpen, onDismissRequest = { rowMenuOpen = false }) {
                                            DropdownMenuItem(
                                                text = { Text("从录音卡删除", color = MaterialTheme.colorScheme.error) },
                                                enabled = activeDlSid == null,
                                                onClick = {
                                                    rowMenuOpen = false
                                                    pendingDeleteFile = file
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 底部栏：多选操作栏 或 悬浮播放器
        if (isSelectionMode && activeFiles.isNotEmpty()) {
            Surface(tonalElevation = 4.dp, shadowElevation = 4.dp) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    OutlinedButton(
                        onClick = {
                            val targets = selectedFiles
                            if (targets.isEmpty()) return@OutlinedButton
                            scope.launch {
                                isDownloadingAll = true
                                try {
                                    for (f in targets) {
                                        if (wifiState.isAuthenticated) wifi.downloadFile(f) else ble.downloadFile(f)
                                    }
                                    audio.reloadRecordings()
                                    isSelectionMode = false
                                    selectedIds = emptySet()
                                } finally {
                                    isDownloadingAll = false
                                }
                            }
                        },
                        enabled = selectedFiles.isNotEmpty() && activeDlSid == null && !isDownloadingAll && !isBatchDeleting,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("导出 (${selectedFiles.size})")
                    }

                    Button(
                        onClick = { showBatchDeleteDialog = true },
                        enabled = selectedFiles.isNotEmpty() && activeDlSid == null && !isDownloadingAll && !isBatchDeleting,
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (isBatchDeleting) "删除中..." else "删除 (${selectedFiles.size})")
                    }
                }
            }
        } else if (audioState.currentPath != null) {
            MiniPlayerBar(audio = audio)
        }
    }

    // 单条删除确认
    pendingDeleteFile?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDeleteFile = null },
            title = { Text("删除卡内录音？") },
            text = { Text("将从录音卡永久删除「${target.shortTitle}」（${R1Formatters.formatBytes(target.fileSize)}）。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDeleteFile = null
                        scope.launch {
                            if (wifiState.isAuthenticated) {
                                wifi.deleteRemoteFile(target)
                                ble.removeCachedRemoteFiles(setOf(target.sessionId))
                            } else {
                                ble.deleteRemoteFile(target)
                            }
                        }
                    }
                ) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteFile = null }) { Text("取消") }
            },
        )
    }

    // 批量删除确认
    if (showBatchDeleteDialog) {
        val targets = selectedFiles
        val totalSize = targets.sumOf { it.fileSize }
        AlertDialog(
            onDismissRequest = { showBatchDeleteDialog = false },
            title = { Text("批量删除卡内录音？") },
            text = { Text("将从录音卡永久删除选中的 ${targets.size} 条录音（共 ${R1Formatters.formatBytes(totalSize)}），不可恢复。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showBatchDeleteDialog = false
                        scope.launch {
                            isBatchDeleting = true
                            batchDeleteProgress = "正在删除 1 / ${targets.size}..."
                            try {
                                if (wifiState.isAuthenticated) {
                                    wifi.deleteRemoteFiles(targets) { d, t -> batchDeleteProgress = "正在删除 $d / $t..." }
                                    ble.removeCachedRemoteFiles(targets.map { it.sessionId }.toSet())
                                } else {
                                    ble.deleteRemoteFiles(targets) { d, t -> batchDeleteProgress = "正在删除 $d / $t..." }
                                }
                                selectedIds = emptySet()
                                isSelectionMode = false
                            } finally {
                                isBatchDeleting = false
                                batchDeleteProgress = ""
                            }
                        }
                    }
                ) { Text("删除 ${targets.size} 条", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showBatchDeleteDialog = false }) { Text("取消") }
            },
        )
    }

    // Wi-Fi 高速传输底部弹窗（安卓支持一键自动加入热点！）
    if (showWifiSheet) {
        ModalBottomSheet(onDismissRequest = { showWifiSheet = false }) {
            val creds = bleState.wifiCredentials ?: lastCreds
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(
                    Icons.Default.Wifi,
                    contentDescription = null,
                    modifier = Modifier.size(44.dp),
                    tint = if (wifiState.isAuthenticated) Color(0xFF10B981) else MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = when {
                        wifiState.isAuthenticated -> "Wi-Fi 高速通道已就绪"
                        wifiState.isJoiningHotspot -> "正在自动连入录音卡热点..."
                        wifiState.isClientConnected -> "录音卡已连入，正在握手..."
                        wifiState.isListening -> "等待录音卡接入 8081..."
                        else -> "Wi-Fi 极速导出（支持自动连热点）"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = if (wifiState.isAuthenticated) {
                        "返回主界面即可高速导出所有卡内 MP3 录音。"
                    } else {
                        "点击下方按钮开启录音卡热点，系统将自动弹窗请求加入热点并启动本地 8081 高速通道。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                if (creds != null) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(modifier = Modifier.fillMaxWidth()) {
                                Text("热点名称", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                                Spacer(Modifier.weight(1f))
                                Text(creds.ssid, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Medium)
                            }
                            HorizontalDivider()
                            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text("热点密码", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                                Spacer(Modifier.weight(1f))
                                Text(creds.password, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Medium)
                                Spacer(Modifier.width(8.dp))
                                TextButton(
                                    onClick = {
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        cm.setPrimaryClip(ClipData.newPlainText("R1 Wi-Fi", creds.password))
                                        Toast.makeText(context, "已复制热点密码", Toast.LENGTH_SHORT).show()
                                    },
                                    contentPadding = PaddingValues(horizontal = 8.dp),
                                ) { Text("复制") }
                            }
                        }
                    }
                }

                if (!wifiState.isListening) {
                    Button(
                        onClick = {
                            scope.launch {
                                val c = if (bleState.isReady) ble.openWifiHotspot() ?: creds else creds
                                if (c != null) {
                                    lastCreds = c
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    cm.setPrimaryClip(ClipData.newPlainText("R1 Wi-Fi", c.password))
                                    wifi.joinHotspotAndStartServer(c.ssid, c.password, bleState.rawToken, bleState.useDirectTokenBytes)
                                } else {
                                    wifi.startServer(bleState.rawToken, bleState.useDirectTokenBytes)
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(if (bleState.isReady) "一键开热点并自动连接" else "启动 8081 服务（已手动连热点）")
                    }
                } else {
                    if (creds != null && !wifiState.isAuthenticated && !wifiState.isJoiningHotspot) {
                        OutlinedButton(
                            onClick = {
                                wifi.joinHotspotAndStartServer(creds.ssid, creds.password, bleState.rawToken, bleState.useDirectTokenBytes)
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("重新触发系统自动连热点")
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                wifi.closeDeviceHotspotAndStop()
                                showWifiSheet = false
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("关闭热点并恢复常规连接", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}

@Composable
private fun HeroDeviceCard(
    bleState: com.haieasy.r1note.service.BleUiState,
    wifiState: com.haieasy.r1note.service.WifiUiState,
    lastCreds: R1WifiCredentials?,
    isConnectedAny: Boolean,
    activeDlSid: Int?,
    onConnectClick: () -> Unit,
    onDisconnectClick: () -> Unit,
    onToggleRecording: () -> Unit,
    onOpenWifi: () -> Unit,
) {
    val displayName = bleState.connectedName.ifEmpty { lastCreds?.ssid ?: "恒智易 R1" }
    val statusText = when {
        bleState.isDeviceRecording -> "正在录音"
        wifiState.isAuthenticated -> "Wi-Fi 高速通道已就绪"
        bleState.isReady -> "蓝牙已连接"
        !bleState.isBluetoothEnabled -> "请先开启系统蓝牙"
        else -> bleState.phase.label
    }
    val dotColor = when {
        bleState.isDeviceRecording -> Color(0xFFFF5252)
        wifiState.isAuthenticated -> Color(0xFF34D399)
        bleState.isReady -> Color(0xFF4ADE80)
        bleState.phase.isBusy -> Color(0xFFFBBF24)
        else -> Color(0xFF94A3B8)
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(
                Brush.linearGradient(
                    colors = listOf(Color(0xFF141C2E), Color(0xFF212B40))
                )
            )
            .padding(18.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // 迷你 R1 硬件卡片图标
                Box(
                    modifier = Modifier
                        .size(width = 48.dp, height = 66.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF2F3B52)),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    Box(
                        modifier = Modifier
                            .padding(top = 8.dp)
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(dotColor)
                    )
                }

                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(
                        text = displayName,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )

                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.12f))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(modifier = Modifier.size(7.dp).clip(CircleShape).background(dotColor))
                        Text(statusText, style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.9f))
                    }

                    if (bleState.batteryPercent != null && bleState.isReady) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Icon(
                                Icons.Default.BatteryChargingFull,
                                contentDescription = null,
                                tint = if (bleState.batteryPercent <= 20) Color(0xFFFF5252) else Color(0xFF4ADE80),
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                "${bleState.batteryPercent}%",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White.copy(alpha = 0.85f),
                            )
                        }
                    }
                }

                if (bleState.phase.isBusy) {
                    CircularProgressIndicator(modifier = Modifier.size(22.dp), color = Color.White, strokeWidth = 2.dp)
                }
            }

            if (bleState.storageSpace != null && bleState.isReady) {
                val space = bleState.storageSpace
                val ratio = if (space.totalBytes > 0) (space.usedBytes.toFloat() / space.totalBytes.toFloat()).coerceIn(0.015f, 1f) else 0f
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Row(modifier = Modifier.fillMaxWidth()) {
                        Text("卡内存储", style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.65f))
                        Spacer(Modifier.weight(1f))
                        Text(
                            "${R1Formatters.formatBytes(space.usedBytes)} / ${R1Formatters.formatBytes(space.totalBytes)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.9f),
                        )
                    }
                    LinearProgressIndicator(
                        progress = { ratio },
                        modifier = Modifier.fillMaxWidth().height(5.dp).clip(CircleShape),
                        color = Color(0xFF38BDF8),
                        trackColor = Color.White.copy(alpha = 0.14f),
                    )
                }
            }

            if (isConnectedAny) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (bleState.isReady) {
                        Button(
                            onClick = onToggleRecording,
                            enabled = activeDlSid == null,
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF4444)),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                if (bleState.isDeviceRecording) Icons.Default.Stop else Icons.Default.FiberManualRecord,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(if (bleState.isDeviceRecording) "结束录音" else "开始录音", fontWeight = FontWeight.SemiBold)
                        }
                    }
                    Button(
                        onClick = onOpenWifi,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (wifiState.isAuthenticated) Color(0xFF10B981) else Color.White.copy(alpha = 0.16f)
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Default.Wifi, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (wifiState.isAuthenticated) "Wi-Fi 高速中" else "Wi-Fi 极速传",
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = onConnectClick,
                        enabled = !bleState.phase.isBusy,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2563EB)),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Default.Bolt, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (bleState.phase.isBusy) "正在连接..." else "连接录音卡", fontWeight = FontWeight.SemiBold)
                    }
                    if (bleState.hasActiveLink) {
                        Button(
                            onClick = onDisconnectClick,
                            colors = ButtonDefaults.buttonColors(containerColor = Color.White.copy(alpha = 0.15f)),
                            shape = RoundedCornerShape(12.dp),
                        ) { Text("断开") }
                    }
                }
            }
        }
    }
}
