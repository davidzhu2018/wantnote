package com.davidzhu.wantnote.ui.components

import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import top.yukonga.miuix.kmp.basic.Text
import kotlin.math.abs

private enum class CropAspect(val label: String, val ratio: Float?) {
    FREE("自由", null),
    SQUARE("1:1", 1f),
    FOUR_THREE("4:3", 4f / 3f),
    SIXTEEN_NINE("16:9", 16f / 9f),
    THREE_FOUR("3:4", 3f / 4f),
}

private enum class DragHandle {
    NONE, MOVE, TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT
}

/**
 * 0.36.9：纯 Jetpack Compose 交互式图片裁剪全屏弹窗。
 *
 * 支持自由/比例裁剪、拖拽四角缩放、拖拽框内平移、90° 旋转，以及可选的「使用原图」快捷跳过。
 */
@Composable
fun ImageCropDialog(
    sourceBitmap: Bitmap,
    title: String = "裁剪图片",
    squareByDefault: Boolean = false,
    onUseOriginal: (() -> Unit)? = null,
    onConfirm: (Bitmap) -> Unit,
    onDismiss: () -> Unit,
) {
    var rotationDeg by remember { mutableIntStateOf(0) }
    val displayBitmap = remember(sourceBitmap, rotationDeg) {
        if (rotationDeg % 360 == 0) {
            sourceBitmap
        } else {
            val m = Matrix().apply { postRotate(rotationDeg.toFloat()) }
            Bitmap.createBitmap(sourceBitmap, 0, 0, sourceBitmap.width, sourceBitmap.height, m, true)
        }
    }

    var selectedAspect by remember {
        mutableStateOf(if (squareByDefault) CropAspect.SQUARE else CropAspect.FREE)
    }

    // 归一化裁剪框坐标（相对显示图片区域 0f..1f）
    var left by remember(rotationDeg) { mutableFloatStateOf(0.08f) }
    var top by remember(rotationDeg) { mutableFloatStateOf(0.08f) }
    var right by remember(rotationDeg) { mutableFloatStateOf(0.92f) }
    var bottom by remember(rotationDeg) { mutableFloatStateOf(0.92f) }

    fun applyAspect(aspect: CropAspect) {
        selectedAspect = aspect
        val ratio = aspect.ratio ?: return
        val imgRatio = displayBitmap.width.toFloat() / displayBitmap.height.coerceAtLeast(1).toFloat()
        // 归一化坐标系下的宽高比 = targetRatio / imgRatio
        val normRatio = ratio / imgRatio
        var w = 0.84f
        var h = w / normRatio
        if (h > 0.84f) {
            h = 0.84f
            w = h * normRatio
        }
        left = ((1f - w) / 2f).coerceIn(0f, 0.9f)
        top = ((1f - h) / 2f).coerceIn(0f, 0.9f)
        right = (left + w).coerceIn(left + 0.1f, 1f)
        bottom = (top + h).coerceIn(top + 0.1f, 1f)
    }

    // 初始化默认 1:1 比例（头像裁剪）
    remember(squareByDefault, rotationDeg) {
        if (squareByDefault) applyAspect(CropAspect.SQUARE)
        true
    }

    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    var activeHandle by remember { mutableStateOf(DragHandle.NONE) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF0E0E10))
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            // 顶部操作栏
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                CropPillButton(label = "取消", onClick = onDismiss)
                Text(
                    text = title,
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (onUseOriginal != null) {
                        CropPillButton(label = "原图", onClick = onUseOriginal)
                    }
                    CropPillButton(
                        label = "完成",
                        primary = true,
                        onClick = {
                            val cropped = cropBitmapNormalized(displayBitmap, left, top, right, bottom)
                            onConfirm(cropped)
                        },
                    )
                }
            }

            // 中央画布 + 裁剪框
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(16.dp)
                    .onSizeChanged { boxSize = it },
                contentAlignment = Alignment.Center,
            ) {
                val imgRect = remember(boxSize, displayBitmap) {
                    computeFittedImageRect(boxSize, displayBitmap.width, displayBitmap.height)
                }

                Image(
                    bitmap = displayBitmap.asImageBitmap(),
                    contentDescription = title,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )

                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(imgRect, selectedAspect) {
                            detectDragGestures(
                                onDragStart = { pos ->
                                    if (imgRect.width <= 1f || imgRect.height <= 1f) return@detectDragGestures
                                    val lPx = imgRect.left + left * imgRect.width
                                    val tPx = imgRect.top + top * imgRect.height
                                    val rPx = imgRect.left + right * imgRect.width
                                    val bPx = imgRect.top + bottom * imgRect.height
                                    val hit = 56f
                                    activeHandle = when {
                                        abs(pos.x - lPx) <= hit && abs(pos.y - tPx) <= hit -> DragHandle.TOP_LEFT
                                        abs(pos.x - rPx) <= hit && abs(pos.y - tPx) <= hit -> DragHandle.TOP_RIGHT
                                        abs(pos.x - lPx) <= hit && abs(pos.y - bPx) <= hit -> DragHandle.BOTTOM_LEFT
                                        abs(pos.x - rPx) <= hit && abs(pos.y - bPx) <= hit -> DragHandle.BOTTOM_RIGHT
                                        pos.x in lPx..rPx && pos.y in tPx..bPx -> DragHandle.MOVE
                                        else -> DragHandle.NONE
                                    }
                                },
                                onDragEnd = { activeHandle = DragHandle.NONE },
                                onDragCancel = { activeHandle = DragHandle.NONE },
                                onDrag = { change, dragAmount ->
                                    if (activeHandle == DragHandle.NONE || imgRect.width <= 1f || imgRect.height <= 1f) {
                                        return@detectDragGestures
                                    }
                                    change.consume()
                                    val dx = dragAmount.x / imgRect.width
                                    val dy = dragAmount.y / imgRect.height
                                    val minSize = 0.12f
                                    when (activeHandle) {
                                        DragHandle.MOVE -> {
                                            val w = right - left
                                            val h = bottom - top
                                            val nl = (left + dx).coerceIn(0f, 1f - w)
                                            val nt = (top + dy).coerceIn(0f, 1f - h)
                                            left = nl
                                            right = nl + w
                                            top = nt
                                            bottom = nt + h
                                        }
                                        DragHandle.TOP_LEFT -> {
                                            left = (left + dx).coerceIn(0f, right - minSize)
                                            top = (top + dy).coerceIn(0f, bottom - minSize)
                                        }
                                        DragHandle.TOP_RIGHT -> {
                                            right = (right + dx).coerceIn(left + minSize, 1f)
                                            top = (top + dy).coerceIn(0f, bottom - minSize)
                                        }
                                        DragHandle.BOTTOM_LEFT -> {
                                            left = (left + dx).coerceIn(0f, right - minSize)
                                            bottom = (bottom + dy).coerceIn(top + minSize, 1f)
                                        }
                                        DragHandle.BOTTOM_RIGHT -> {
                                            right = (right + dx).coerceIn(left + minSize, 1f)
                                            bottom = (bottom + dy).coerceIn(top + minSize, 1f)
                                        }
                                        DragHandle.NONE -> Unit
                                    }
                                },
                            )
                        },
                ) {
                    if (imgRect.width <= 1f || imgRect.height <= 1f) return@Canvas
                    val lPx = imgRect.left + left * imgRect.width
                    val tPx = imgRect.top + top * imgRect.height
                    val rPx = imgRect.left + right * imgRect.width
                    val bPx = imgRect.top + bottom * imgRect.height
                    val cropW = rPx - lPx
                    val cropH = bPx - tPx
                    val scrim = Color.Black.copy(alpha = 0.56f)

                    // 四周暗色遮罩
                    drawRect(scrim, topLeft = Offset(0f, 0f), size = Size(size.width, tPx))
                    drawRect(scrim, topLeft = Offset(0f, bPx), size = Size(size.width, (size.height - bPx).coerceAtLeast(0f)))
                    drawRect(scrim, topLeft = Offset(0f, tPx), size = Size(lPx, cropH))
                    drawRect(scrim, topLeft = Offset(rPx, tPx), size = Size((size.width - rPx).coerceAtLeast(0f), cropH))

                    // 裁剪框边框
                    drawRect(
                        color = Color.White,
                        topLeft = Offset(lPx, tPx),
                        size = Size(cropW, cropH),
                        style = Stroke(width = 2.dp.toPx()),
                    )
                    // 三分线
                    val gridColor = Color.White.copy(alpha = 0.4f)
                    val gridStroke = 1.dp.toPx()
                    for (k in 1..2) {
                        val gx = lPx + cropW * k / 3f
                        val gy = tPx + cropH * k / 3f
                        drawLine(gridColor, Offset(gx, tPx), Offset(gx, bPx), gridStroke)
                        drawLine(gridColor, Offset(lPx, gy), Offset(rPx, gy), gridStroke)
                    }
                    // 四角加粗指示柄
                    val cornerLen = 18.dp.toPx()
                    val cornerStroke = 3.5.dp.toPx()
                    val accent = Color(0xFF4DA3FF)
                    drawLine(accent, Offset(lPx, tPx), Offset(lPx + cornerLen, tPx), cornerStroke)
                    drawLine(accent, Offset(lPx, tPx), Offset(lPx, tPx + cornerLen), cornerStroke)
                    drawLine(accent, Offset(rPx, tPx), Offset(rPx - cornerLen, tPx), cornerStroke)
                    drawLine(accent, Offset(rPx, tPx), Offset(rPx, tPx + cornerLen), cornerStroke)
                    drawLine(accent, Offset(lPx, bPx), Offset(lPx + cornerLen, bPx), cornerStroke)
                    drawLine(accent, Offset(lPx, bPx), Offset(lPx, bPx - cornerLen), cornerStroke)
                    drawLine(accent, Offset(rPx, bPx), Offset(rPx - cornerLen, bPx), cornerStroke)
                    drawLine(accent, Offset(rPx, bPx), Offset(rPx, bPx - cornerLen), cornerStroke)
                }
            }

            // 底部比例与旋转工具条
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF17171B))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                ) {
                    CropAspect.entries.forEach { asp ->
                        CropPillButton(
                            label = asp.label,
                            primary = selectedAspect == asp,
                            onClick = { applyAspect(asp) },
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally),
                ) {
                    CropPillButton(
                        label = "旋转 90°",
                        onClick = { rotationDeg = (rotationDeg + 90) % 360 },
                    )
                    CropPillButton(
                        label = "重置",
                        onClick = {
                            rotationDeg = 0
                            selectedAspect = if (squareByDefault) CropAspect.SQUARE else CropAspect.FREE
                            left = 0.08f
                            top = 0.08f
                            right = 0.92f
                            bottom = 0.92f
                            if (squareByDefault) applyAspect(CropAspect.SQUARE)
                        },
                    )
                }
                Spacer(modifier = Modifier.height(2.dp))
            }
        }
    }
}

private data class FittedRect(val left: Float, val top: Float, val width: Float, val height: Float)

private fun computeFittedImageRect(container: IntSize, imgW: Int, imgH: Int): FittedRect {
    if (container.width <= 0 || container.height <= 0 || imgW <= 0 || imgH <= 0) {
        return FittedRect(0f, 0f, 0f, 0f)
    }
    val cw = container.width.toFloat()
    val ch = container.height.toFloat()
    val scale = minOf(cw / imgW, ch / imgH)
    val w = imgW * scale
    val h = imgH * scale
    return FittedRect((cw - w) / 2f, (ch - h) / 2f, w, h)
}

internal fun cropBitmapNormalized(
    source: Bitmap,
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
): Bitmap {
    val l = left.coerceIn(0f, 0.99f)
    val t = top.coerceIn(0f, 0.99f)
    val r = right.coerceIn(l + 0.01f, 1f)
    val b = bottom.coerceIn(t + 0.01f, 1f)
    val x = (l * source.width).toInt().coerceIn(0, source.width - 1)
    val y = (t * source.height).toInt().coerceIn(0, source.height - 1)
    val w = ((r - l) * source.width).toInt().coerceIn(1, source.width - x)
    val h = ((b - t) * source.height).toInt().coerceIn(1, source.height - y)
    return Bitmap.createBitmap(source, x, y, w, h)
}

@Composable
private fun CropPillButton(
    label: String,
    primary: Boolean = false,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (primary) Color(0xFF2563EB) else Color(0xFF2C2C34))
            .border(
                width = 0.8.dp,
                color = if (primary) Color(0xFF60A5FA) else Color(0xFF4B4B57),
                shape = RoundedCornerShape(10.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = Color.White,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (primary) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
        )
    }
}
