package com.davidzhu.wantnote.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DocumentScanner
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.davidzhu.wantnote.ui.LocalMedia
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text

/**
 * 0.36.9：笔记详情页全屏图片查看器。
 *
 * 支持双指缩放与拖拽浏览，右上角提供「裁剪」「OCR识别」「删除」「取消全屏」四个操作按钮。
 */
@Composable
fun FullscreenImageViewerDialog(
    imagePath: String,
    ocrBusy: Boolean = false,
    ocrProgress: Float = 0f,
    ocrStage: String = "",
    onCrop: (Bitmap) -> Unit,
    onOcr: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    val media = LocalMedia.current
    val bitmap by produceState<Bitmap?>(initialValue = null, imagePath) {
        value = withContext(Dispatchers.IO) { media.loadPreview(imagePath, maxSide = 2048) }
    }

    var scale by remember(imagePath) { mutableFloatStateOf(1f) }
    var offset by remember(imagePath) { mutableStateOf(Offset.Zero) }

    Dialog(
        onDismissRequest = { if (!ocrBusy) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            val bmp = bitmap
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "全屏图片预览",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(imagePath) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                val nextScale = (scale * zoom).coerceIn(1f, 5f)
                                scale = nextScale
                                offset = if (nextScale > 1f) offset + pan else Offset.Zero
                            }
                        }
                        .graphicsLayer(
                            scaleX = scale,
                            scaleY = scale,
                            translationX = offset.x,
                            translationY = offset.y,
                        ),
                )
            } else {
                WantCircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center),
                )
            }

            // 右上角四个操作按钮：裁剪 / OCR识别 / 删除 / 取消全屏
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(horizontal = 12.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ViewerTopAction(
                    icon = Icons.Outlined.Crop,
                    label = "裁剪",
                    enabled = bmp != null && !ocrBusy,
                    onClick = { bmp?.let(onCrop) },
                )
                ViewerTopAction(
                    icon = Icons.Outlined.DocumentScanner,
                    label = if (ocrBusy) "识别中" else "OCR识别",
                    enabled = !ocrBusy,
                    onClick = onOcr,
                )
                ViewerTopAction(
                    icon = Icons.Outlined.DeleteOutline,
                    label = "删除",
                    enabled = !ocrBusy,
                    tint = Color(0xFFFF7A7A),
                    onClick = onDelete,
                )
                ViewerTopAction(
                    icon = Icons.Outlined.Close,
                    label = "取消全屏",
                    enabled = !ocrBusy,
                    onClick = onDismiss,
                )
            }

            if (ocrBusy) {
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 28.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color(0xEE18181D))
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = ocrStage.ifBlank { "正在识别图片文字…" },
                            color = Color.White,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            text = "${(ocrProgress.coerceIn(0f, 1f) * 100).toInt()}%",
                            color = Color(0xFF60A5FA),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                    WantLinearProgressIndicator(
                        progress = { ocrProgress.coerceIn(0.05f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

@Composable
private fun ViewerTopAction(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    tint: Color = Color.White,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Color.Black.copy(alpha = 0.62f))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (enabled) tint else tint.copy(alpha = 0.4f),
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = label,
            color = if (enabled) tint else tint.copy(alpha = 0.4f),
            style = MaterialTheme.typography.labelSmall,
        )
    }
}
