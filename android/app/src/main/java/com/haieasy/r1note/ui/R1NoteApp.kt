package com.haieasy.r1note.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SpatialAudioOff
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.haieasy.r1note.protocol.R1Formatters
import com.haieasy.r1note.service.AudioPlayerManager
import com.haieasy.r1note.service.R1BluetoothManager
import com.haieasy.r1note.service.R1WifiServerManager
import com.haieasy.r1note.service.SpeechTranscriptionManager
import java.io.File
import java.util.Locale

private val LightColors = lightColorScheme(
    primary = Color(0xFF1D6FE2),
    secondary = Color(0xFF0E9F8B),
    background = Color(0xFFF3F5F8),
    surface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFFE9EDF3),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF5FA3FF),
    secondary = Color(0xFF2DD4BF),
    background = Color(0xFF0E1117),
    surface = Color(0xFF161B24),
    surfaceVariant = Color(0xFF222936),
)

@Composable
fun R1NoteRootApp(
    ble: R1BluetoothManager,
    wifi: R1WifiServerManager,
    audio: AudioPlayerManager,
    speech: SpeechTranscriptionManager,
    onRequestPermissions: () -> Unit,
    hasBlePermissions: () -> Boolean,
) {
    val colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    val audioState by audio.state.collectAsState()

    MaterialTheme(colorScheme = colorScheme) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            bottomBar = {
                NavigationBar {
                    NavigationBarItem(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        icon = { Icon(Icons.Default.SpatialAudioOff, contentDescription = "录音卡") },
                        label = { Text("录音卡") },
                    )
                    NavigationBarItem(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        icon = {
                            if (audioState.recordings.isNotEmpty()) {
                                BadgedBox(badge = { Badge { Text("${audioState.recordings.size}") } }) {
                                    Icon(Icons.Default.Folder, contentDescription = "本地录音")
                                }
                            } else {
                                Icon(Icons.Default.Folder, contentDescription = "本地录音")
                            }
                        },
                        label = { Text("本地录音") },
                    )
                    NavigationBarItem(
                        selected = selectedTab == 2,
                        onClick = { selectedTab = 2 },
                        icon = { Icon(Icons.Default.Settings, contentDescription = "设置") },
                        label = { Text("设置") },
                    )
                }
            },
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                when (selectedTab) {
                    0 -> DeviceScreen(
                        ble = ble,
                        wifi = wifi,
                        audio = audio,
                        onRequestPermissions = onRequestPermissions,
                        hasBlePermissions = hasBlePermissions,
                    )
                    1 -> LibraryScreen(audio = audio, speech = speech)
                    else -> SettingsScreen(ble = ble, speech = speech)
                }
            }
        }
    }
}

@Composable
fun MiniPlayerBar(audio: AudioPlayerManager, modifier: Modifier = Modifier) {
    val state by audio.state.collectAsState()
    val path = state.currentPath ?: return
    val title = R1Formatters.friendlyLocalTitle(File(path).name)

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        shape = RoundedCornerShape(20.dp),
        tonalElevation = 6.dp,
        shadowElevation = 6.dp,
        color = MaterialTheme.colorScheme.surface,
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                IconButton(
                    onClick = { audio.toggleCurrentPlayback() },
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
                ) {
                    Icon(
                        imageVector = if (state.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = if (state.isPlaying) "暂停" else "播放",
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${R1Formatters.formatDuration(state.currentTimeSeconds)} / ${R1Formatters.formatDuration(state.durationSeconds)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                IconButton(
                    onClick = { audio.seekTo(state.currentTimeSeconds - 10.0) },
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(Icons.Default.Replay10, contentDescription = "后退10秒", modifier = Modifier.size(20.dp))
                }

                IconButton(
                    onClick = { audio.seekTo(state.currentTimeSeconds + 10.0) },
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(Icons.Default.Forward10, contentDescription = "快进10秒", modifier = Modifier.size(20.dp))
                }

                TextButton(
                    onClick = { audio.cyclePlaybackRate() },
                    modifier = Modifier.height(32.dp),
                ) {
                    Text(
                        text = String.format(Locale.US, "%.2gx", state.playbackRate),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }

                IconButton(
                    onClick = { audio.stopPlayback() },
                    modifier = Modifier.size(30.dp),
                ) {
                    Icon(Icons.Default.Close, contentDescription = "关闭播放器", modifier = Modifier.size(18.dp))
                }
            }

            if (state.durationSeconds > 0.0) {
                Slider(
                    value = state.currentTimeSeconds.toFloat().coerceIn(0f, state.durationSeconds.toFloat()),
                    onValueChange = { audio.seekTo(it.toDouble()) },
                    valueRange = 0f..state.durationSeconds.toFloat().coerceAtLeast(1f),
                    modifier = Modifier.height(24.dp),
                )
            }
        }
    }
}
