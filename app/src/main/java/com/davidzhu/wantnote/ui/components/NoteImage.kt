package com.davidzhu.wantnote.ui.components

import android.graphics.Bitmap
import android.net.Uri
import android.widget.VideoView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MotionPhotosOn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.davidzhu.wantnote.media.LivePhotoHelper
import com.davidzhu.wantnote.ui.LocalMedia
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import top.yukonga.miuix.kmp.basic.Text
import java.io.File

/**
 * 统一的笔记图片渲染组件：
 * - 普通图片直接渲染位图；
 * - 0.26.1：若检测到伴生实况视频（Live Photo），左上角显示 LIVE 标识，长按图片即可原地播放动态画面，松手恢复静图。
 */
@Composable
fun NoteImage(
    path: String,
    modifier: Modifier = Modifier,
    maxSide: Int = 1080,
    fallbackLabel: String = "图片无法显示",
    contentScale: ContentScale = ContentScale.FillWidth,
) {
    val media = LocalMedia.current
    val bitmap by produceState<Bitmap?>(initialValue = null, path, maxSide) {
        value = try {
            withContext(Dispatchers.IO) { media.loadPreview(path, maxSide) }
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            null
        }
    }
    val liveVideoFile by produceState<File?>(initialValue = null, path) {
        value = try {
            withContext(Dispatchers.IO) { LivePhotoHelper.resolveLiveVideoFile(media, path) }
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            null
        }
    }
    var playingLive by remember(path) { mutableStateOf(false) }

    val image = bitmap?.takeIf { !it.isRecycled }
    if (image != null) {
        val liveFile = liveVideoFile
        if (liveFile == null) {
            Image(
                bitmap = image.asImageBitmap(),
                contentDescription = "图片",
                modifier = modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp)),
                contentScale = contentScale,
            )
        } else {
            Box(
                modifier = modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .pointerInput(liveFile.absolutePath) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            val upBeforeLongPress = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                                waitForUpOrCancellation()
                            }
                            if (upBeforeLongPress == null) {
                                playingLive = true
                                try {
                                    waitForUpOrCancellation()
                                } finally {
                                    playingLive = false
                                }
                            }
                        }
                    },
            ) {
                Image(
                    bitmap = image.asImageBitmap(),
                    contentDescription = "实况照片",
                    modifier = Modifier.fillMaxWidth(),
                    contentScale = contentScale,
                )
                if (playingLive) {
                    AndroidView(
                        factory = { ctx ->
                            VideoView(ctx).apply {
                                setVideoURI(Uri.fromFile(liveFile))
                                setOnPreparedListener { mp ->
                                    mp.isLooping = true
                                    start()
                                }
                                setOnErrorListener { _, _, _ ->
                                    playingLive = false
                                    true
                                }
                            }
                        },
                        onRelease = { view ->
                            runCatching { view.stopPlayback() }
                        },
                        modifier = Modifier.matchParentSize(),
                    )
                }
                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Color.Black.copy(alpha = if (playingLive) 0.72f else 0.52f))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.MotionPhotosOn,
                        contentDescription = "实况照片",
                        tint = if (playingLive) Color(0xFFFFD54F) else Color.White,
                        modifier = Modifier.size(13.dp),
                    )
                    Text(
                        text = if (playingLive) "LIVE 播放中" else "LIVE · 长按播放",
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, fontWeight = FontWeight.SemiBold),
                        color = Color.White,
                    )
                }
            }
        }
    } else {
        Box(
            modifier = modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(vertical = 18.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "$fallbackLabel（$path）",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
