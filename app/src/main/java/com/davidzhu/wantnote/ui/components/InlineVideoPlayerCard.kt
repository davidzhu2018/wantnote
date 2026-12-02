package com.davidzhu.wantnote.ui.components

import android.graphics.Bitmap
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.davidzhu.wantnote.ui.LocalMedia
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text

/**
 * 0.25.3：笔记内嵌视频播放器卡片。
 *
 * - 未播放时展示视频首帧缩略图与播放按钮，滚动流畅不占解码器资源；
 * - 点击直接在笔记内切换为内嵌 VideoView + MediaController 播放，不跳转系统播放器；
 * - 底部提供「视频转录」按钮，支持一键提取视频音轨进行语音转文字。
 */
@Composable
fun InlineVideoPlayerCard(
    path: String,
    onTranscribe: (() -> Unit)? = null,
    isTranscribing: Boolean = false,
) {
    val media = LocalMedia.current
    val file = remember(path) { media.fileFor(path) }
    var playingInline by remember(path) { mutableStateOf(false) }
    var videoViewRef by remember(path) { mutableStateOf<VideoView?>(null) }
    var playError by remember(path) { mutableStateOf<String?>(null) }
    var fullscreenOpen by remember(path) { mutableStateOf(false) }
    var resumePositionMs by remember(path) { mutableStateOf(0) }

    val thumb by produceState<Bitmap?>(initialValue = null, key1 = path) {
        value = withContext(Dispatchers.IO) { media.decodeVideoThumbnail(path, maxSide = 720) }
    }

    DisposableEffect(path) {
        onDispose {
            runCatching { videoViewRef?.stopPlayback() }
            videoViewRef = null
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
            .border(0.8.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(10.dp))
                .background(Color.Black),
            contentAlignment = Alignment.Center,
        ) {
            val isRemoteUrl = media.isRemote(path)
            if (playingInline && (isRemoteUrl || file.exists())) {
                AndroidView(
                    factory = { ctx ->
                        VideoView(ctx).apply {
                            val controller = MediaController(ctx)
                            controller.setAnchorView(this)
                            setMediaController(controller)
                            if (isRemoteUrl) setVideoURI(android.net.Uri.parse(path.trim())) else setVideoPath(file.absolutePath)
                            setOnPreparedListener { mp ->
                                mp.isLooping = false
                                if (resumePositionMs > 0) {
                                    seekTo(resumePositionMs)
                                }
                                start()
                            }
                            setOnCompletionListener {
                                playingInline = false
                            }
                            setOnErrorListener { _, _, _ ->
                                playError = "无法内嵌播放此视频，请确认视频文件完整"
                                playingInline = false
                                true
                            }
                            videoViewRef = this
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clickable {
                            playError = null
                            if (!file.exists()) {
                                playError = "视频文件不存在"
                            } else {
                                playingInline = true
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    val bmp = thumb
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "视频缩略图",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Outlined.Videocam,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.65f),
                            modifier = Modifier.size(40.dp),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(54.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.58f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.PlayArrow,
                            contentDescription = "在笔记内播放视频",
                            tint = Color.White,
                            modifier = Modifier.size(34.dp),
                        )
                    }
                }
            }
        }

        if (playError != null) {
            Text(
                text = playError.orEmpty(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = file.name.ifBlank { path.substringAfterLast('/') },
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (playingInline) {
                WantTextButton(
                    onClick = {
                        runCatching { videoViewRef?.stopPlayback() }
                        playingInline = false
                    },
                ) {
                    Icon(Icons.Outlined.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text("停止", modifier = Modifier.padding(start = 4.dp))
                }
            }
            WantTextButton(
                onClick = {
                    if (!file.exists()) {
                        playError = "视频文件不存在"
                    } else {
                        resumePositionMs = runCatching { videoViewRef?.currentPosition ?: 0 }.getOrDefault(0)
                        runCatching { videoViewRef?.stopPlayback() }
                        playingInline = false
                        fullscreenOpen = true
                    }
                },
            ) {
                Icon(Icons.Outlined.Fullscreen, contentDescription = null, modifier = Modifier.size(16.dp))
                Text("全屏", modifier = Modifier.padding(start = 4.dp))
            }
            if (onTranscribe != null) {
                WantButton(
                    onClick = onTranscribe,
                    enabled = !isTranscribing,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.RecordVoiceOver,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = if (isTranscribing) "转录中…" else "视频转录",
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
            }
        }
    }

    if (fullscreenOpen && file.exists()) {
        FullscreenVideoPlayerDialog(
            file = file,
            initialPositionMs = resumePositionMs,
            onDismiss = { lastPos ->
                resumePositionMs = lastPos
                fullscreenOpen = false
            },
        )
    }
}
