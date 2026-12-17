package com.haieasy.r1note.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.haieasy.r1note.protocol.R1Constants
import com.haieasy.r1note.protocol.R1Protocol
import com.haieasy.r1note.service.CloudProfile
import com.haieasy.r1note.service.CloudProviderType
import com.haieasy.r1note.service.ConfigBackupManager
import com.haieasy.r1note.service.R1BluetoothManager
import com.haieasy.r1note.service.R1LogEntry
import com.haieasy.r1note.service.SpeechTranscriptionManager
import kotlinx.coroutines.launch

private enum class SettingsSubPage { MAIN, LOGS, CLOUD_CONFIG }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    ble: R1BluetoothManager,
    speech: SpeechTranscriptionManager,
) {
    var subPage by remember { mutableStateOf(SettingsSubPage.MAIN) }
    var editingProfile by remember { mutableStateOf<CloudProfile?>(null) }

    when (subPage) {
        SettingsSubPage.MAIN -> SettingsMainPage(
            ble = ble,
            speech = speech,
            onOpenLogs = { subPage = SettingsSubPage.LOGS },
            onOpenCloudConfig = { subPage = SettingsSubPage.CLOUD_CONFIG },
        )
        SettingsSubPage.LOGS -> CommunicationLogsPage(
            ble = ble,
            onBack = { subPage = SettingsSubPage.MAIN },
        )
        SettingsSubPage.CLOUD_CONFIG -> CloudProfilesPage(
            speech = speech,
            onBack = { subPage = SettingsSubPage.MAIN },
            onEdit = { editingProfile = it },
        )
    }

    editingProfile?.let { target ->
        CloudProfileEditorDialog(
            initial = target,
            canDelete = speech.state.value.profiles.size > 1,
            onDismiss = { editingProfile = null },
            onSave = { updated, setDefault ->
                speech.saveProfile(updated)
                if (setDefault) speech.selectProfile(updated.id)
                editingProfile = null
            },
            onDelete = {
                speech.deleteProfile(target.id)
                editingProfile = null
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsMainPage(
    ble: R1BluetoothManager,
    speech: SpeechTranscriptionManager,
    onOpenLogs: () -> Unit,
    onOpenCloudConfig: () -> Unit,
) {
    val bleState by ble.state.collectAsState()
    val speechState by speech.state.collectAsState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var showUnbindAlert by remember { mutableStateOf(false) }
    var showRegenerateTokenAlert by remember { mutableStateOf(false) }
    var pendingImportBackup by remember { mutableStateOf<ConfigBackupManager.ParsedBackup?>(null) }

    val exportFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            val json = ConfigBackupManager.exportJson(ble, speech)
            context.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(json.toByteArray(Charsets.UTF_8))
            } ?: error("无法写入所选文件")
        }.onSuccess {
            Toast.makeText(context, "配置已导出为 JSON 文件", Toast.LENGTH_SHORT).show()
        }.onFailure { err ->
            Toast.makeText(context, "导出失败：${err.message}", Toast.LENGTH_LONG).show()
        }
    }

    val importFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            val text = context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                ?: error("无法读取所选文件")
            ConfigBackupManager.parseBackup(text)
        }.onSuccess { parsed ->
            pendingImportBackup = parsed
        }.onFailure { err ->
            Toast.makeText(context, "导入失败：${err.message}", Toast.LENGTH_LONG).show()
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(title = { Text("设置", fontWeight = FontWeight.Bold) })

        LazyColumn(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (bleState.isReady) {
                item {
                    SectionCard(title = "已连接设备") {
                        bleState.ssnInfo?.let { ssn ->
                            Row(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                                Text("固件版本")
                                Spacer(Modifier.weight(1f))
                                Text("${ssn.versionFlag}${ssn.firmwareVersion}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("U 盘模式")
                                Text("连接电脑拷贝文件用，开启时无法录音", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Switch(
                                checked = bleState.usbStatus?.isEnabled == true,
                                onCheckedChange = { enable -> scope.launch { ble.setUSBMode(enable) } },
                                enabled = bleState.downloadingSessionId == null,
                            )
                        }
                    }
                }
            }

            item {
                SectionCard(title = "设备鉴权（本机专属随机 Token）") {
                    OutlinedTextField(
                        value = bleState.rawToken,
                        onValueChange = { ble.updateRawToken(it) },
                        label = { Text("本地绑定凭证 (raw_token)") },
                        singleLine = true,
                        trailingIcon = {
                            TextButton(onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("R1 Token", bleState.rawToken))
                                Toast.makeText(context, "已复制当前凭证", Toast.LENGTH_SHORT).show()
                            }) { Text("复制") }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("直接使用 16 字节原始凭证", modifier = Modifier.weight(1f))
                        Switch(
                            checked = bleState.useDirectTokenBytes,
                            onCheckedChange = { ble.updateDirectToken(it) },
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { showRegenerateTokenAlert = true }) {
                            Text("重新生成随机凭证")
                        }
                        TextButton(onClick = {
                            ble.updateRawToken(R1Constants.DEFAULT_RAW_TOKEN)
                            ble.updateDirectToken(false)
                        }) {
                            Text("使用通用兼容凭证", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Text(
                        "首次打开已自动生成本机专属随机 Token，避免与他人设备串连。换机或与电脑端互通时，点「复制」填入另一端即可。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            item {
                SectionCard(title = "云端语音转写") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenCloudConfig() }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("转写引擎与 API Key 配置", fontWeight = FontWeight.Medium)
                            Text(
                                "当前：${speechState.selectedProfile.displayName}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Icon(Icons.Default.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

            item {
                SectionCard(title = "配置备份与恢复") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = { exportFileLauncher.launch(ConfigBackupManager.defaultExportFileName()) },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("导出文件 (.json)", maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = {
                                val json = ConfigBackupManager.exportJson(ble, speech)
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("R1Note Config", json))
                                Toast.makeText(context, "已复制配置 JSON 到剪贴板", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("复制配置文本", maxLines = 1)
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = { importFileLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("从文件导入", maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                val text = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
                                if (text.isEmpty()) {
                                    Toast.makeText(context, "剪贴板为空，请先复制导出的配置 JSON", Toast.LENGTH_SHORT).show()
                                } else {
                                    runCatching { ConfigBackupManager.parseBackup(text) }
                                        .onSuccess { pendingImportBackup = it }
                                        .onFailure { err ->
                                            Toast.makeText(context, "解析失败：${err.message}", Toast.LENGTH_LONG).show()
                                        }
                                }
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("剪贴板导入", maxLines = 1)
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "重装或换机前先导出备份，重装后一键导入即可恢复设备 Token、全部云端转写端点与 VAD 设置（iOS / Android 互通）。备份含敏感凭证，请妥善保管。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            item {
                SectionCard(title = "蓝牙与诊断") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("扫描附近全部蓝牙设备", modifier = Modifier.weight(1f))
                        Switch(
                            checked = bleState.scanAllDevices,
                            onCheckedChange = { ble.updateScanAll(it) },
                        )
                    }
                    if (bleState.savedAddress.isNotEmpty()) {
                        TextButton(onClick = { ble.forgetSavedDevice() }) {
                            Text("忘记上次连接的录音卡 (${bleState.savedAddress})")
                        }
                    }
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenLogs() }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("通信日志", modifier = Modifier.weight(1f))
                        Text("${bleState.logs.size}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Icon(Icons.Default.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showUnbindAlert = true }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                        Text("强制解绑设备 (UNBIND)", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }
    }

    if (showUnbindAlert) {
        AlertDialog(
            onDismissRequest = { showUnbindAlert = false },
            title = { Text("确定发送强制解绑 (UNBIND)？") },
            text = { Text("仅当设备被未知旧 Token 锁死时使用。发送后蓝牙会立即断开，且固件可能会清除卡内原有录音！") },
            confirmButton = {
                TextButton(onClick = {
                    showUnbindAlert = false
                    scope.launch { ble.manualForceUnbind() }
                }) { Text("确认解绑", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showUnbindAlert = false }) { Text("取消") }
            },
        )
    }

    if (showRegenerateTokenAlert) {
        AlertDialog(
            onDismissRequest = { showRegenerateTokenAlert = false },
            title = { Text("生成新的专属随机凭证？") },
            text = { Text("若录音卡已经绑定了当前 Token，更换新 Token 前请先导出重要录音并执行一次「强制解绑」，再使用新 Token 重新连接。") },
            confirmButton = {
                TextButton(onClick = {
                    showRegenerateTokenAlert = false
                    ble.updateRawToken(R1Protocol.generateRandomToken())
                    ble.updateDirectToken(false)
                    Toast.makeText(context, "已生成新的随机凭证", Toast.LENGTH_SHORT).show()
                }) { Text("生成新凭证", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showRegenerateTokenAlert = false }) { Text("取消") }
            },
        )
    }

    pendingImportBackup?.let { backup ->
        AlertDialog(
            onDismissRequest = { pendingImportBackup = null },
            title = { Text("确认导入配置？") },
            text = { Text(backup.previewSummary()) },
            confirmButton = {
                TextButton(onClick = {
                    ConfigBackupManager.applyBackup(backup, ble, speech)
                    pendingImportBackup = null
                    Toast.makeText(context, "配置已导入并生效", Toast.LENGTH_SHORT).show()
                }) { Text("确认覆盖导入", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingImportBackup = null }) { Text("取消") }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CommunicationLogsPage(
    ble: R1BluetoothManager,
    onBack: () -> Unit,
) {
    val bleState by ble.state.collectAsState()
    val context = LocalContext.current

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("通信日志") },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                }
            },
            actions = {
                if (bleState.logs.isNotEmpty()) {
                    TextButton(onClick = {
                        val txt = bleState.logs.joinToString("\n") { "${it.time} ${it.message}" }
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("R1Note Logs", txt))
                        Toast.makeText(context, "已复制全部日志", Toast.LENGTH_SHORT).show()
                    }) { Text("复制") }
                    TextButton(onClick = { ble.clearLogs() }) {
                        Text("清空", color = MaterialTheme.colorScheme.error)
                    }
                }
            },
        )

        if (bleState.logs.isEmpty()) {
            Column(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text("暂无通信日志", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(bleState.logs.reversed(), key = { it.id }) { entry ->
                    val color = when (entry.level) {
                        R1LogEntry.Level.INFO -> MaterialTheme.colorScheme.onSurface
                        R1LogEntry.Level.SUCCESS -> Color(0xFF10B981)
                        R1LogEntry.Level.WARNING -> Color(0xFFF59E0B)
                        R1LogEntry.Level.ERROR -> MaterialTheme.colorScheme.error
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(entry.time, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(entry.message, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = color)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CloudProfilesPage(
    speech: SpeechTranscriptionManager,
    onBack: () -> Unit,
    onEdit: (CloudProfile) -> Unit,
) {
    val state by speech.state.collectAsState()

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("云端转写端点") },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                }
            },
        )

        LazyColumn(
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                SectionCard(title = "端侧人声检测（Silero VAD 省费）") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("上传前自动跳过无效静音", fontWeight = FontWeight.Medium)
                            Text(
                                "拦截纯空白/底噪录音，并无损剔除长静音（自动还原原录音时间戳）",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = state.vadTrimEnabled,
                            onCheckedChange = { speech.setVadTrimEnabled(it) },
                            enabled = speech.isVadModelReady,
                        )
                    }
                    if (state.vadTrimEnabled && speech.isVadModelReady) {
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(2.0 to "2秒+", 3.0 to "3秒+(推荐)", 5.0 to "5秒+").forEach { (sec, label) ->
                                val selected = state.vadMinSilenceSeconds == sec
                                if (selected) {
                                    Button(
                                        onClick = { speech.setVadMinSilenceSeconds(sec) },
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                    ) { Text(label, style = MaterialTheme.typography.labelMedium) }
                                } else {
                                    OutlinedButton(
                                        onClick = { speech.setVadMinSilenceSeconds(sec) },
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                    ) { Text(label, style = MaterialTheme.typography.labelMedium) }
                                }
                            }
                        }
                    }
                }
            }

            items(state.profiles, key = { it.id }) { profile ->
                val isCurrent = state.selectedProfileId == profile.id
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onEdit(profile) },
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(profile.displayName, fontWeight = FontWeight.SemiBold)
                                if (isCurrent) {
                                    Text("当前", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                }
                            }
                            Text(
                                if (profile.isConfigured) {
                                    val advTag = if (profile.hasAdvancedOptions) " · 含自定义参数" else ""
                                    "${profile.effectiveProviderType.label} · ${profile.model}$advTag"
                                } else {
                                    "点击填写 API Key 与端点"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Icon(Icons.Default.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

            item {
                OutlinedButton(
                    onClick = { onEdit(speech.addNewProfile()) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Default.Add, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("添加自定义转写端点")
                }
            }
        }
    }
}

@Composable
private fun CloudProfileEditorDialog(
    initial: CloudProfile,
    canDelete: Boolean,
    onDismiss: () -> Unit,
    onSave: (CloudProfile, Boolean) -> Unit,
    onDelete: () -> Unit,
) {
    var name by remember { mutableStateOf(initial.name) }
    var provider by remember { mutableStateOf(initial.providerType) }
    var endpoint by remember { mutableStateOf(initial.endpoint) }
    var apiKey by remember { mutableStateOf(initial.apiKey) }
    var model by remember { mutableStateOf(initial.model) }
    var prompt by remember { mutableStateOf(initial.prompt) }
    var extraParamsJson by remember { mutableStateOf(initial.extraParamsJson) }
    var extraHeadersJson by remember { mutableStateOf(initial.extraHeadersJson) }
    var showKey by remember { mutableStateOf(false) }
    var providerMenu by remember { mutableStateOf(false) }
    var showAdvanced by remember { mutableStateOf(initial.hasAdvancedOptions) }

    val extraParamsError = CloudProfile.validateExtraParamsJson(extraParamsJson)
    val extraHeadersError = CloudProfile.validateExtraHeadersJson(extraHeadersJson)
    val hasValidationError = extraParamsError != null || extraHeadersError != null

    val extraParamsPlaceholder = when (provider) {
        CloudProviderType.DASHSCOPE_PARAFORMER -> """{"speaker_count": 2, "disfluency_removal_enabled": true}"""
        CloudProviderType.DASHSCOPE_QWEN_ASR -> """{"enable_itn": false}"""
        CloudProviderType.OPENAI_MULTIPART -> """{"temperature": 0, "beam_size": 5}"""
    }

    val draft = CloudProfile(
        id = initial.id,
        name = name.trim().ifEmpty { "未命名端点" },
        providerType = provider,
        endpoint = endpoint.trim(),
        apiKey = apiKey.trim(),
        model = model.trim(),
        prompt = prompt.trim(),
        extraParamsJson = extraParamsJson.trim(),
        extraHeadersJson = extraHeadersJson.trim(),
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("编辑云端转写端点") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("配置名称") }, singleLine = true)

                Column {
                    OutlinedButton(onClick = { providerMenu = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(provider.label, maxLines = 1)
                    }
                    DropdownMenu(expanded = providerMenu, onDismissRequest = { providerMenu = false }) {
                        CloudProviderType.entries.forEach { pt ->
                            DropdownMenuItem(
                                text = { Text(pt.label) },
                                onClick = {
                                    providerMenu = false
                                    provider = pt
                                    endpoint = pt.defaultEndpoint
                                    model = pt.defaultModel
                                },
                            )
                        }
                    }
                }

                OutlinedTextField(value = endpoint, onValueChange = { endpoint = it }, label = { Text("端点 URL") }, singleLine = true)
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text("API Key") },
                    singleLine = true,
                    visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        TextButton(onClick = { showKey = !showKey }) { Text(if (showKey) "隐藏" else "显示") }
                    },
                )
                OutlinedTextField(value = model, onValueChange = { model = it }, label = { Text("模型名称") }, singleLine = true)

                HorizontalDivider()

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showAdvanced = !showAdvanced }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        "高级参数与请求头（可选）",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Icon(
                        imageVector = if (showAdvanced) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }

                if (showAdvanced) {
                    OutlinedTextField(
                        value = prompt,
                        onValueChange = { prompt = it },
                        label = { Text("提示词 / 热词 (Prompt)") },
                        placeholder = { Text("人名、公司名或专业术语") },
                        supportingText = {
                            Text(
                                if (provider == CloudProviderType.DASHSCOPE_PARAFORMER)
                                    "Paraformer 请在下方 JSON 中填写 vocabulary_id"
                                else
                                    "OpenAI 作为 prompt 发送；千问 ASR 写入 system 语境提示",
                            )
                        },
                        minLines = 2,
                        maxLines = 4,
                    )

                    OutlinedTextField(
                        value = extraParamsJson,
                        onValueChange = { extraParamsJson = it },
                        label = { Text("自定义扩展参数 (JSON)") },
                        placeholder = { Text(extraParamsPlaceholder, fontFamily = FontFamily.Monospace) },
                        isError = extraParamsError != null,
                        supportingText = {
                            Text(extraParamsError ?: "合并进请求体并可覆盖默认值；设为 null 可移除默认项")
                        },
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        minLines = 2,
                        maxLines = 5,
                    )

                    OutlinedTextField(
                        value = extraHeadersJson,
                        onValueChange = { extraHeadersJson = it },
                        label = { Text("自定义请求头 (JSON)") },
                        placeholder = { Text("""{"X-API-Key": "your-key"}""", fontFamily = FontFamily.Monospace) },
                        isError = extraHeadersError != null,
                        supportingText = {
                            Text(extraHeadersError ?: "适用于自建反代、非标鉴权头或 Cloudflare Access")
                        },
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        minLines = 2,
                        maxLines = 4,
                    )
                }

                if (canDelete) {
                    TextButton(onClick = onDelete) {
                        Icon(Icons.Default.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                        Spacer(Modifier.width(4.dp))
                        Text("删除该配置", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(draft, true) },
                enabled = !hasValidationError,
            ) { Text("保存并设为当前") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
private fun SectionCard(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                content()
            }
        }
    }
}
