package com.davidzhu.wantnote.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.davidzhu.wantnote.audio.SpeechToTextService
import com.davidzhu.wantnote.data.BlockType
import com.davidzhu.wantnote.data.NoteBlock
import com.davidzhu.wantnote.ui.LocalMedia
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text

@Composable
fun MediaThumb(
    path: String,
    isVideo: Boolean,
    modifier: Modifier = Modifier,
    corner: Dp = 8.dp,
    contentScale: ContentScale = ContentScale.Crop,
) {
    val media = LocalMedia.current
    val bitmap by produceState<Bitmap?>(initialValue = null, path, isVideo) {
        value = try {
            withContext(Dispatchers.IO) { media.decodeThumbnail(path, isVideo) }
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            null
        }
    }
    val image = bitmap?.takeIf { !it.isRecycled }
    Box(
        modifier = modifier.clip(RoundedCornerShape(corner)),
        contentAlignment = Alignment.Center,
    ) {
        if (image != null) {
            Image(
                bitmap = image.asImageBitmap(),
                contentDescription = if (isVideo) "视频缩略图" else "图片缩略图",
                modifier = Modifier.fillMaxSize(),
                contentScale = contentScale,
            )
            if (isVideo) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.56f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.PlayArrow,
                        contentDescription = "视频",
                        tint = Color.White,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(if (isVideo) Color.Black.copy(alpha = 0.82f) else MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (isVideo) Icons.Outlined.Videocam else Icons.Outlined.Image,
                    contentDescription = if (isVideo) "视频" else "图片",
                    tint = if (isVideo) Color.White.copy(alpha = 0.8f) else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** 0.25.5：音频缩略图卡片，用于在主页 5 种视图下展示含音频笔记的视觉缩略图。 */
@Composable
fun AudioThumb(
    modifier: Modifier = Modifier,
    corner: Dp = 8.dp,
    compact: Boolean = false,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(corner))
            .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f)),
        contentAlignment = Alignment.Center,
    ) {
        if (compact) {
            Icon(
                imageVector = Icons.Outlined.GraphicEq,
                contentDescription = "音频缩略图",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp),
            )
        } else {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.padding(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.GraphicEq,
                        contentDescription = "音频缩略图",
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Text(
                    text = "音频笔记",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
fun NoteMediaThumb(
    media: NoteBlock?,
    modifier: Modifier = Modifier,
    corner: Dp = 8.dp,
    compact: Boolean = false,
    onImageClick: (() -> Unit)? = null,
) {
    val block = media ?: return
    val isAudio = block.blockType == BlockType.FILE &&
        (SpeechToTextService.isAudioPath(block.mediaPath) || SpeechToTextService.isAudioPath(block.text))
    if (isAudio) {
        AudioThumb(modifier = modifier, corner = corner, compact = compact)
    } else {
        val isVideo = block.blockType == BlockType.VIDEO
        val clickMod = if (!isVideo && onImageClick != null) {
            modifier.clickable(onClick = onImageClick)
        } else {
            modifier
        }
        MediaThumb(
            path = block.mediaPath,
            isVideo = isVideo,
            modifier = clickMod,
            corner = corner,
        )
    }
}
