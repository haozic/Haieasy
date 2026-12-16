package com.haieasy.r1note.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.haieasy.r1note.protocol.R1Formatters
import com.haieasy.r1note.service.AudioPlayerManager
import com.haieasy.r1note.service.LocalRecordingItem
import com.haieasy.r1note.service.SpeechTranscriptionManager
import com.haieasy.r1note.service.TranscriptLanguage

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    audio: AudioPlayerManager,
    speech: SpeechTranscriptionManager,
) {
    val audioState by audio.state.collectAsState()
    val speechState by speech.state.collectAsState()

    var searchQuery by remember { mutableStateOf("") }
    var isSelectionMode by remember { mutableStateOf(false) }
    var selectedPaths by remember { mutableStateOf(setOf<String>()) }
    var showBatchDeleteAlert by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<LocalRecordingItem?>(null) }
    var renameInput by remember { mutableStateOf("") }
    var transcriptItem by remember { mutableStateOf<LocalRecordingItem?>(null) }

    val filtered = remember(audioState.recordings, searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty()) audioState.recordings
        else audioState.recordings.filter {
            it.name.contains(q, ignoreCase = true) ||
                R1Formatters.friendlyLocalTitle(it.name).contains(q, ignoreCase = true)
        }
    }
    val selectedItems = filtered.filter { it.id in selectedPaths }

    LaunchedEffect(audioState.recordings) {
        val valid = audioState.recordings.map { it.id }.toSet()
        selectedPaths = selectedPaths.intersect(valid)
        if (audioState.recordings.isEmpty()) isSelectionMode = false
    }

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("本地录音", fontWeight = FontWeight.Bold) },
            navigationIcon = {
                if (isSelectionMode && filtered.isNotEmpty()) {
                    val allSel = selectedItems.size == filtered.size
                    TextButton(onClick = {
                        selectedPaths = if (allSel) emptySet() else filtered.map { it.id }.toSet()
                    }) {
                        Text(if (allSel) "取消全选" else "全选")
                    }
                }
            },
            actions = {
                if (audioState.recordings.isNotEmpty()) {
                    TextButton(onClick = {
                        if (isSelectionMode) {
                            isSelectionMode = false
                            selectedPaths = emptySet()
                        } else {
                            selectedPaths = emptySet()
                            isSelectionMode = true
                        }
                    }) {
                        Text(if (isSelectionMode) "完成" else "选择", fontWeight = FontWeight.SemiBold)
                    }
                }
                if (!isSelectionMode) {
                    IconButton(onClick = { audio.reloadRecordings() }) {
                        Icon(Icons.Default.Refresh, contentDescription = "刷新")
                    }
                }
            },
        )

        if (audioState.recordings.isNotEmpty()) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("搜索本地录音") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
            )
        }

        if (audioState.recordings.isEmpty()) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("暂无本地录音", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        "在「录音卡」页面导出录音后，即可离线播放、分享或云端转写。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            val totalSize = audioState.recordings.sumOf { it.sizeBytes }
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item {
                    Text(
                        "共 ${audioState.recordings.size} 条 · ${R1Formatters.formatBytes(totalSize)}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }

                items(filtered, key = { it.id }) { item ->
                    val _ver = speechState.transcriptVersion
                    val hasTxt = speech.hasTranscript(item.file)
                    val isCurrent = audioState.currentPath == item.file.absolutePath
                    val isPlayingThis = isCurrent && audioState.isPlaying
                    val isTranscribingThis = speechState.isTranscribing && speechState.activeFilePath == item.file.absolutePath
                    val isSelected = item.id in selectedPaths
                    var menuOpen by remember { mutableStateOf(false) }

                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (isSelectionMode && isSelected) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.08f)
                        } else {
                            MaterialTheme.colorScheme.surface
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = isSelectionMode) {
                                selectedPaths = if (isSelected) selectedPaths - item.id else selectedPaths + item.id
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
                                    onClick = { audio.togglePlay(item.file) },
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
                                    text = R1Formatters.friendlyLocalTitle(item.name),
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    if (item.durationSeconds > 0) {
                                        Text(
                                            R1Formatters.formatDuration(item.durationSeconds),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        Text("·", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Text(
                                        R1Formatters.formatBytes(item.sizeBytes),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    if (hasTxt) {
                                        Text("· 已转写", style = MaterialTheme.typography.bodySmall, color = Color(0xFF0E9F8B))
                                    }
                                }
                            }

                            if (!isSelectionMode) {
                                IconButton(
                                    onClick = { transcriptItem = item },
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .background((if (hasTxt) Color(0xFF0E9F8B) else Color(0xFF6366F1)).copy(alpha = 0.12f)),
                                ) {
                                    if (isTranscribingThis) {
                                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                    } else {
                                        Icon(
                                            imageVector = if (hasTxt) Icons.Default.Description else Icons.Default.Translate,
                                            contentDescription = "转文字",
                                            tint = if (hasTxt) Color(0xFF0E9F8B) else Color(0xFF6366F1),
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }

                                IconButton(
                                    onClick = { audio.shareRecording(item.file) },
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
                                ) {
                                    Icon(
                                        Icons.Default.Share,
                                        contentDescription = "分享",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }

                                Box {
                                    IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(30.dp)) {
                                        Icon(Icons.Default.MoreVert, contentDescription = "更多", modifier = Modifier.size(18.dp))
                                    }
                                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                        DropdownMenuItem(
                                            text = { Text("重命名") },
                                            onClick = {
                                                menuOpen = false
                                                renameInput = item.file.nameWithoutExtension
                                                renameTarget = item
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = { Text("删除", color = MaterialTheme.colorScheme.error) },
                                            onClick = {
                                                menuOpen = false
                                                audio.deleteRecording(item)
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

        if (isSelectionMode && audioState.recordings.isNotEmpty()) {
            Surface(tonalElevation = 4.dp, shadowElevation = 4.dp) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        if (selectedItems.isEmpty()) "请选择要删除的录音" else "已选择 ${selectedItems.size} 条录音",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.weight(1f))
                    Button(
                        onClick = { showBatchDeleteAlert = true },
                        enabled = selectedItems.isNotEmpty(),
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    ) {
                        Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("删除 (${selectedItems.size})")
                    }
                }
            }
        } else if (audioState.currentPath != null) {
            MiniPlayerBar(audio = audio)
        }
    }

    // 重命名弹窗
    renameTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("重命名录音") },
            text = {
                OutlinedTextField(
                    value = renameInput,
                    onValueChange = { renameInput = it },
                    singleLine = true,
                    label = { Text("新文件名") },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    audio.renameRecording(target, renameInput)
                    renameTarget = null
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text("取消") }
            },
        )
    }

    // 批量删除确认
    if (showBatchDeleteAlert) {
        val targets = selectedItems
        val bytes = targets.sumOf { it.sizeBytes }
        AlertDialog(
            onDismissRequest = { showBatchDeleteAlert = false },
            title = { Text("批量删除本地录音？") },
            text = { Text("将从手机永久删除选中的 ${targets.size} 条录音（共 ${R1Formatters.formatBytes(bytes)}）及其转写文稿。") },
            confirmButton = {
                TextButton(onClick = {
                    audio.deleteRecordings(targets)
                    selectedPaths = emptySet()
                    isSelectionMode = false
                    showBatchDeleteAlert = false
                }) { Text("删除 ${targets.size} 条", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showBatchDeleteAlert = false }) { Text("取消") }
            },
        )
    }

    // 转写详情弹窗
    transcriptItem?.let { target ->
        TranscriptBottomSheet(
            item = target,
            audio = audio,
            speech = speech,
            onDismiss = { transcriptItem = null },
        )
    }
}

private data class TimelineLine(
    val id: Int,
    val seconds: Double?,
    val timeLabel: String?,
    val speaker: String?,
    val speakerColorIdx: Int,
    val text: String,
)

private fun parseTimelineLines(text: String): List<TimelineLine> {
    val result = mutableListOf<TimelineLine>()
    val spkColorMap = linkedMapOf<String, Int>()
    val forbidden = charArrayOf('，', '。', '！', '？', '；', '、', ',', '.', '!', '?', ';')

    text.lines().filter { it.isNotBlank() }.forEachIndexed { idx, raw ->
        val trimmed = raw.trim()
        val closeIdx = if (trimmed.startsWith("[")) trimmed.indexOf(']') else -1
        if (closeIdx < 0) return@forEachIndexed
        val tsStr = trimmed.substring(1, closeIdx)
        val parts = tsStr.split(":").mapNotNull { it.toIntOrNull() }
        val secs = when (parts.size) {
            2 -> parts[0] * 60.0 + parts[1]
            3 -> parts[0] * 3600.0 + parts[1] * 60.0 + parts[2]
            else -> null
        } ?: return@forEachIndexed

        var rest = trimmed.substring(closeIdx + 1).trim()
        var spk: String? = null
        var colorIdx = 0
        val colonIdx = rest.indexOf('：').takeIf { it >= 0 } ?: rest.indexOf(':')
        if (colonIdx > 0) {
            val cand = rest.substring(0, colonIdx).trim()
            if (cand.isNotEmpty() && cand.length <= 20 && cand.none { it in forbidden }) {
                spk = cand
                colorIdx = spkColorMap.getOrPut(cand) {
                    if (cand.startsWith("说话人") || cand.lowercase().startsWith("speaker")) {
                        val d = cand.filter { it.isDigit() }.toIntOrNull()
                        maxOf(0, (d ?: (spkColorMap.size + 1)) - 1)
                    } else {
                        spkColorMap.size
                    }
                }
                rest = rest.substring(colonIdx + 1).trim()
            }
        }
        result.add(TimelineLine(idx, secs, tsStr, spk, colorIdx, rest))
    }
    return result
}

private val SpeakerPalette = listOf(
    Color(0xFF2563EB),
    Color(0xFF0D9488),
    Color(0xFF9333EA),
    Color(0xFFEA580C),
    Color(0xFFDB2777),
    Color(0xFF4F46E5),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TranscriptBottomSheet(
    item: LocalRecordingItem,
    audio: AudioPlayerManager,
    speech: SpeechTranscriptionManager,
    onDismiss: () -> Unit,
) {
    val speechState by speech.state.collectAsState()
    val audioState by audio.state.collectAsState()
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var showEngineMenu by remember { mutableStateOf(false) }
    var showLangMenu by remember { mutableStateOf(false) }
    var forcePlainText by remember { mutableStateOf(false) }
    var renamingSpeaker by remember { mutableStateOf<String?>(null) }
    var speakerNewName by remember { mutableStateOf("") }

    val isTranscribingThis = speechState.isTranscribing && speechState.activeFilePath == item.file.absolutePath
    val savedText = remember(speechState.transcriptVersion, item.id) { speech.loadTranscript(item.file) }
    val displayedText = if (isTranscribingThis) speechState.liveText else (savedText ?: "")

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.86f)
                .padding(horizontal = 16.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 顶部录音信息 + 播放键
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val isPlaying = audioState.currentPath == item.file.absolutePath && audioState.isPlaying
                IconButton(
                    onClick = { audio.togglePlay(item.file) },
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
                ) {
                    Icon(if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, contentDescription = "播放", tint = MaterialTheme.colorScheme.primary)
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(R1Formatters.friendlyLocalTitle(item.name), fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "${R1Formatters.formatDuration(item.durationSeconds)} · ${R1Formatters.formatBytes(item.sizeBytes)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = onDismiss) { Text("完成") }
            }

            // 引擎选择 + 语言选择
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(modifier = Modifier.weight(1f)) {
                    OutlinedButton(
                        onClick = { showEngineMenu = true },
                        enabled = !isTranscribingThis,
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Text(speechState.selectedProfile.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium)
                    }
                    DropdownMenu(expanded = showEngineMenu, onDismissRequest = { showEngineMenu = false }) {
                        speechState.profiles.forEach { p ->
                            DropdownMenuItem(
                                text = { Text(if (p.isConfigured) p.displayName else "${p.displayName}（未配置）") },
                                onClick = {
                                    showEngineMenu = false
                                    speech.selectProfile(p.id)
                                },
                            )
                        }
                    }
                }

                Box {
                    OutlinedButton(
                        onClick = { showLangMenu = true },
                        enabled = !isTranscribingThis,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Text(speechState.selectedLanguage.label, style = MaterialTheme.typography.labelMedium)
                    }
                    DropdownMenu(expanded = showLangMenu, onDismissRequest = { showLangMenu = false }) {
                        TranscriptLanguage.entries.forEach { lang ->
                            DropdownMenuItem(
                                text = { Text(lang.label) },
                                onClick = {
                                    showLangMenu = false
                                    speech.selectLanguage(lang)
                                },
                            )
                        }
                    }
                }
            }

            if (speechState.errorMessage != null && speechState.activeFilePath == item.file.absolutePath) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Color(0xFFFF9800).copy(alpha = 0.14f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(speechState.errorMessage!!, style = MaterialTheme.typography.bodySmall)
                        if (speechState.vadBlockedEmptyPath == item.file.absolutePath) {
                            TextButton(
                                onClick = { speech.transcribe(item.file, bypassVad = true) },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            ) {
                                Text("忽略检测，仍强制上传", color = Color(0xFFE65100), fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }

            if (speechState.lastVadNotice != null && speechState.activeFilePath == item.file.absolutePath) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Color(0xFF10B981).copy(alpha = 0.12f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        speechState.lastVadNotice!!,
                        style = MaterialTheme.typography.labelMedium,
                        color = Color(0xFF047857),
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }

            if (isTranscribingThis) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.1f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text(speechState.statusText.ifEmpty { "正在转写..." }, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        TextButton(onClick = { speech.cancel() }) { Text("取消", color = MaterialTheme.colorScheme.error) }
                    }
                }
            }

            // 文稿内容区
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                modifier = Modifier.weight(1f).fillMaxWidth(),
            ) {
                if (displayedText.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("云端高精度语音转文字", fontWeight = FontWeight.SemiBold)
                            Text(
                                if (speechState.selectedProfile.isConfigured) {
                                    "点击下方按钮使用「${speechState.selectedProfile.displayName}」开始转写；长录音会自动分片或整段上传。"
                                } else {
                                    "请先前往「设置 → 转写引擎与云端点」填写你的阿里云百炼或 Whisper API Key。"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                } else {
                    val timeline = remember(displayedText) { parseTimelineLines(displayedText) }
                    val hasTimeline = timeline.isNotEmpty()
                    Column(modifier = Modifier.fillMaxSize().padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                speechState.lastEngineLabel.ifEmpty { "转写文稿" },
                                style = MaterialTheme.typography.labelMedium,
                                color = Color(0xFF0E9F8B),
                                fontWeight = FontWeight.SemiBold,
                            )
                            Spacer(Modifier.weight(1f))
                            if (hasTimeline) {
                                TextButton(
                                    onClick = { forcePlainText = !forcePlainText },
                                    contentPadding = PaddingValues(horizontal = 8.dp),
                                ) { Text(if (forcePlainText) "时间轴" else "纯文本", style = MaterialTheme.typography.labelMedium) }
                            }
                            Text("${displayedText.length} 字", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (hasTimeline && !forcePlainText) {
                            Text(
                                "点击说话人标签可整篇批量改名，点击正文或时间戳跳播",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))

                        if (hasTimeline && !forcePlainText) {
                            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.weight(1f)) {
                                items(timeline, key = { it.id }) { line ->
                                    val spkColor = SpeakerPalette[line.speakerColorIdx % SpeakerPalette.size]
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = MaterialTheme.colorScheme.surface,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                                if (line.speaker != null) {
                                                    // 整块说话人 + 小笔高灵敏热区
                                                    Row(
                                                        modifier = Modifier
                                                            .clip(CircleShape)
                                                            .background(spkColor.copy(alpha = 0.15f))
                                                            .clickable {
                                                                renamingSpeaker = line.speaker
                                                                speakerNewName = if (line.speaker.startsWith("说话人")) "" else line.speaker
                                                            }
                                                            .padding(horizontal = 11.dp, vertical = 6.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                                    ) {
                                                        Text(line.speaker, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = spkColor)
                                                        Icon(Icons.Default.Edit, contentDescription = "改名", tint = spkColor, modifier = Modifier.size(12.dp))
                                                    }
                                                }
                                                if (line.timeLabel != null && line.seconds != null) {
                                                    Row(
                                                        modifier = Modifier
                                                            .clip(CircleShape)
                                                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f))
                                                            .clickable {
                                                                if (!audio.isCurrentFile(item.file)) audio.startPlayback(item.file)
                                                                audio.seekTo(line.seconds)
                                                            }
                                                            .padding(horizontal = 9.dp, vertical = 6.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                                                    ) {
                                                        Icon(Icons.Default.PlayArrow, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(12.dp))
                                                        Text(line.timeLabel, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                                    }
                                                }
                                            }
                                            Text(
                                                text = line.text,
                                                style = MaterialTheme.typography.bodyMedium,
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clickable(enabled = line.seconds != null) {
                                                        line.seconds?.let { sec ->
                                                            if (!audio.isCurrentFile(item.file)) audio.startPlayback(item.file)
                                                            audio.seekTo(sec)
                                                        }
                                                    },
                                            )
                                        }
                                    }
                                }
                            }
                        } else {
                            LazyColumn(modifier = Modifier.weight(1f)) {
                                item {
                                    Text(displayedText, style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                    }
                }
            }

            // 底部按钮
            if (!isTranscribingThis) {
                if (displayedText.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("Transcript", displayedText))
                                Toast.makeText(context, "已复制全文", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("复制全文")
                        }
                        OutlinedButton(onClick = { audio.shareText(displayedText) }) {
                            Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("分享")
                        }
                        OutlinedButton(onClick = { speech.transcribe(item.file) }) {
                            Icon(Icons.Default.Refresh, contentDescription = "重新转写", modifier = Modifier.size(18.dp))
                        }
                    }
                } else {
                    Button(
                        onClick = { speech.transcribe(item.file) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("使用「${speechState.selectedProfile.displayName}」开始转写")
                    }
                }
            }
        }
    }

    // 点击说话人批量改名对话框
    renamingSpeaker?.let { oldLabel ->
        AlertDialog(
            onDismissRequest = { renamingSpeaker = null },
            title = { Text("批量重命名「$oldLabel」") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = speakerNewName,
                        onValueChange = { speakerNewName = it },
                        singleLine = true,
                        label = { Text("输入姓名（如：我、张总、李经理）") },
                    )
                    if (speechState.frequentSpeakerNames.isNotEmpty()) {
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            speechState.frequentSpeakerNames.forEach { quick ->
                                FilterChip(
                                    selected = speakerNewName == quick,
                                    onClick = { speakerNewName = quick },
                                    label = { Text(quick) },
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = speakerNewName.trim().isNotEmpty(),
                    onClick = {
                        val clean = speakerNewName.trim()
                        val updated = SpeechTranscriptionManager.replaceSpeakerLabels(displayedText, oldLabel, clean)
                        speech.saveTranscript(updated, item.file)
                        speech.rememberSpeakerName(clean)
                        renamingSpeaker = null
                    },
                ) { Text("替换全篇") }
            },
            dismissButton = {
                TextButton(onClick = { renamingSpeaker = null }) { Text("取消") }
            },
        )
    }
}
