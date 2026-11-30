package com.davidzhu.wantnote.ui.components

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.davidzhu.wantnote.audio.AudioRecorderManager
import com.davidzhu.wantnote.audio.RecordingState
import com.davidzhu.wantnote.ui.LocalMedia
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text

/**
 * 0.24.0：录音弹窗界面（开始 / 暂停 / 继续 / 停止 / 取消）。
 *
 * 录音完成后通过 [onRecorded] 返回保存好的音频相对路径（`media/<uuid>.aac`），
 * 由调用方自动创建笔记并打开详情页。
 */
@Composable
fun AudioRecorderDialog(
    onDismiss: () -> Unit,
    onRecorded: (relativePath: String) -> Unit,
) {
    val context = LocalContext.current
    val media = LocalMedia.current
    val recorder = remember { AudioRecorderManager(context) }

    var state by remember { mutableStateOf(RecordingState.IDLE) }
    var elapsedSeconds by remember { mutableIntStateOf(0) }
    var currentRelPath by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    fun beginRecording() {
        errorMessage = null
        runCatching {
            val (relPath, file) = media.createNewMediaFile("wav")
            recorder.start(file)
            currentRelPath = relPath
            elapsedSeconds = 0
            state = RecordingState.RECORDING
        }.onFailure {
            errorMessage = "启动录音失败：${it.message ?: it.javaClass.simpleName}"
            state = RecordingState.IDLE
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            beginRecording()
        } else {
            errorMessage = "未获得麦克风权限，请在系统设置中开启录音权限后重试。"
        }
    }

    fun startWithPermissionCheck() {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            beginRecording()
        } else {
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    LaunchedEffect(state) {
        while (state == RecordingState.RECORDING) {
            delay(1000)
            elapsedSeconds += 1
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            if (recorder.state != RecordingState.IDLE) {
                recorder.cancel()
            }
        }
    }

    val statusText = when (state) {
        RecordingState.IDLE -> "点击「开始」开始录音"
        RecordingState.RECORDING -> "正在录音…"
        RecordingState.PAUSED -> "录音已暂停"
    }
    val timeText = "%02d:%02d".format(elapsedSeconds / 60, elapsedSeconds % 60)

    WantAlertDialog(
        onDismissRequest = {
            recorder.cancel()
            onDismiss()
        },
        title = { Text("语音录音") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .clip(CircleShape)
                        .background(
                            when (state) {
                                RecordingState.RECORDING -> Color(0xFFE53935).copy(alpha = 0.16f)
                                RecordingState.PAUSED -> MaterialTheme.colorScheme.secondaryContainer
                                RecordingState.IDLE -> MaterialTheme.colorScheme.primaryContainer
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Mic,
                        contentDescription = null,
                        tint = if (state == RecordingState.RECORDING) {
                            Color(0xFFE53935)
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                        modifier = Modifier.size(32.dp),
                    )
                }
                Text(
                    text = timeText,
                    style = MaterialTheme.typography.headlineMedium.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 30.sp,
                    ),
                )
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (errorMessage != null) {
                    Text(
                        text = errorMessage.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                ) {
                    when (state) {
                        RecordingState.IDLE -> {
                            WantButton(onClick = ::startWithPermissionCheck) {
                                Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                Text("开始", modifier = Modifier.padding(start = 4.dp))
                            }
                        }
                        RecordingState.RECORDING -> {
                            WantTextButton(onClick = {
                                runCatching {
                                    recorder.pause()
                                    state = RecordingState.PAUSED
                                }.onFailure { errorMessage = "暂停失败：${it.message}" }
                            }) {
                                Icon(Icons.Outlined.Pause, contentDescription = null, modifier = Modifier.size(18.dp))
                                Text("暂停", modifier = Modifier.padding(start = 4.dp))
                            }
                            WantButton(onClick = {
                                val file = recorder.stop()
                                val rel = currentRelPath
                                state = RecordingState.IDLE
                                if (file != null && rel != null) {
                                    onRecorded(rel)
                                } else {
                                    errorMessage = "录音时长过短或保存失败，请重试。"
                                }
                            }) {
                                Icon(Icons.Outlined.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                                Text("停止", modifier = Modifier.padding(start = 4.dp))
                            }
                        }
                        RecordingState.PAUSED -> {
                            WantButton(onClick = {
                                runCatching {
                                    recorder.resume()
                                    state = RecordingState.RECORDING
                                }.onFailure { errorMessage = "继续录音失败：${it.message}" }
                            }) {
                                Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                Text("继续", modifier = Modifier.padding(start = 4.dp))
                            }
                            WantButton(onClick = {
                                val file = recorder.stop()
                                val rel = currentRelPath
                                state = RecordingState.IDLE
                                if (file != null && rel != null) {
                                    onRecorded(rel)
                                } else {
                                    errorMessage = "录音保存失败，请重试。"
                                }
                            }) {
                                Icon(Icons.Outlined.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                                Text("停止", modifier = Modifier.padding(start = 4.dp))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            WantTextButton(
                onClick = {
                    recorder.cancel()
                    onDismiss()
                },
            ) {
                Text("取消")
            }
        },
    )
}
