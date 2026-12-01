package com.davidzhu.wantnote.ui.components

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Upload
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.davidzhu.wantnote.ui.LocalMedia
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Text
import kotlin.math.roundToInt

enum class BoxTextureKind {
    WASH_SOFT,
    EMBOSSED,
    PARCHMENT,
    WOODGRAIN,
}

data class BuiltinBoxPattern(
    val id: String,
    val name: String,
    val baseColor: Color,
    val accentColor: Color,
    val borderColor: Color,
    val texture: BoxTextureKind = BoxTextureKind.WASH_SOFT,
) {
    val storageKey: String get() = "builtin:$id"
}

/**
 * 0.27.2：内置 23 款淡色调底纹（前 20 款保留四周双层轮廓并去除中间点线改为极淡单色微纹理，
 * 新增 21 压纹纸、22 羊皮纸、23 木纹纸）。
 */
object BoxPatternCatalog {
    const val NOTE_FORCE_NONE = "none"

    val PRESETS: List<BuiltinBoxPattern> = listOf(
        BuiltinBoxPattern("01", "晨雾微蓝", Color(0xFFF1F6FC), Color(0xFFDCE9F8), Color(0xFFADC8EB)),
        BuiltinBoxPattern("02", "暖杏素笺", Color(0xFFFAF5EC), Color(0xFFF0E4D0), Color(0xFFD9C3A3)),
        BuiltinBoxPattern("03", "樱雪粉雾", Color(0xFFFDF3F6), Color(0xFFF7DDE5), Color(0xFFE3B7C5)),
        BuiltinBoxPattern("04", "浅苔青瓷", Color(0xFFF1F8F4), Color(0xFFD9ECE1), Color(0xFFACCDB9)),
        BuiltinBoxPattern("05", "淡紫薰衣", Color(0xFFF6F3FC), Color(0xFFE6DDF6), Color(0xFFC5B4E3)),
        BuiltinBoxPattern("06", "海盐薄荷", Color(0xFFEFF9F8), Color(0xFFD6EEEC), Color(0xFFA7D3CF)),
        BuiltinBoxPattern("07", "燕麦浅棕", Color(0xFFF8F4EE), Color(0xFFEAE0D2), Color(0xFFCBBBA4)),
        BuiltinBoxPattern("08", "月光银灰", Color(0xFFF4F6F9), Color(0xFFE2E7EE), Color(0xFFBFC8D4)),
        BuiltinBoxPattern("09", "蜜桃浅粉", Color(0xFFFEF4F0), Color(0xFFF9E0D6), Color(0xFFE5BCA9)),
        BuiltinBoxPattern("10", "青柚微绿", Color(0xFFF5FAEE), Color(0xFFE2EFD2), Color(0xFFBDD6A2)),
        BuiltinBoxPattern("11", "星砂米金", Color(0xFFFCF8EE), Color(0xFFF3E9CD), Color(0xFFDACA9A)),
        BuiltinBoxPattern("12", "晴空微靛", Color(0xFFF2F5FD), Color(0xFFDDE5F9), Color(0xFFB2C3EB)),
        BuiltinBoxPattern("13", "豆沙浅粉", Color(0xFFFAF2F3), Color(0xFFEDE0E2), Color(0xFFD0B6BA)),
        BuiltinBoxPattern("14", "竹影浅青", Color(0xFFF1F9F5), Color(0xFFD9EEE4), Color(0xFFA9D1BE)),
        BuiltinBoxPattern("15", "奶油鹅黄", Color(0xFFFEFAEE), Color(0xFFF8EECC), Color(0xFFE2CE8E)),
        BuiltinBoxPattern("16", "莫兰迪蓝", Color(0xFFF2F5F8), Color(0xFFDFE6EE), Color(0xFFB6C3D1)),
        BuiltinBoxPattern("17", "藕荷浅紫", Color(0xFFF9F3F8), Color(0xFFEDE0EC), Color(0xFFCFAEC9)),
        BuiltinBoxPattern("18", "浅茶琥珀", Color(0xFFFAF5EF), Color(0xFFEDE1D2), Color(0xFFD1BA9E)),
        BuiltinBoxPattern("19", "初雪微蓝", Color(0xFFF3F8FD), Color(0xFFE1EEF9), Color(0xFFB7D2EA)),
        BuiltinBoxPattern("20", "暮云淡粉", Color(0xFFFBF3F7), Color(0xFFF2DFEA), Color(0xFFD8B4C9)),
        BuiltinBoxPattern("21", "压纹纸", Color(0xFFF8F7F4), Color(0xFFEBE8E1), Color(0xFFCFCAC0), BoxTextureKind.EMBOSSED),
        BuiltinBoxPattern("22", "羊皮纸", Color(0xFFF9F2E2), Color(0xFFEDE0C4), Color(0xFFCBB68D), BoxTextureKind.PARCHMENT),
        BuiltinBoxPattern("23", "木纹纸", Color(0xFFF7F1E8), Color(0xFFEBDFCE), Color(0xFFC9B296), BoxTextureKind.WOODGRAIN),
    )

    fun findBuiltin(pattern: String): BuiltinBoxPattern? {
        val clean = pattern.trim()
        if (!clean.startsWith("builtin:")) return null
        val id = clean.removePrefix("builtin:")
        return PRESETS.firstOrNull { it.id == id }
    }

    fun isCustomImage(pattern: String): Boolean {
        val clean = pattern.trim()
        return clean.isNotEmpty() && clean != NOTE_FORCE_NONE && !clean.startsWith("builtin:")
    }

    /** 解析笔记最终生效底纹：笔记专属设置优先于卡片盒设置；"none" 强制无底纹。 */
    fun resolveEffectivePattern(notePattern: String, boxPattern: String): String {
        val cleanNote = notePattern.trim()
        return when {
            cleanNote == NOTE_FORCE_NONE -> ""
            cleanNote.isNotEmpty() -> cleanNote
            else -> boxPattern.trim()
        }
    }
}

@Composable
fun BoxPatternBackground(
    pattern: String,
    modifier: Modifier = Modifier,
    shape: Shape = RectangleShape,
    isFullPage: Boolean = false,
) {
    val clean = pattern.trim()
    if (clean.isEmpty() || clean == BoxPatternCatalog.NOTE_FORCE_NONE) return

    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val surfaceColor = MaterialTheme.colorScheme.surface
    val builtin = BoxPatternCatalog.findBuiltin(clean)

    if (builtin != null) {
        Canvas(
            modifier = modifier
                .fillMaxSize()
                .clip(shape),
        ) {
            drawBuiltinPattern(
                preset = builtin,
                isDark = isDark,
                darkSurface = surfaceColor,
                isFullPage = isFullPage,
            )
        }
        return
    }

    val media = LocalMedia.current
    val bitmap by produceState<Bitmap?>(initialValue = null, clean) {
        value = withContext(Dispatchers.IO) { media.loadPreview(clean, maxSide = 1080) }
    }
    val bmp = bitmap
    if (bmp != null) {
        Canvas(
            modifier = modifier
                .fillMaxSize()
                .clip(shape),
        ) {
            drawNineSlicePreservingEdges(
                bitmap = bmp,
                isDark = isDark,
                overlayBase = surfaceColor,
                isFullPage = isFullPage,
            )
        }
    } else {
        Box(modifier = modifier.fillMaxSize().clip(shape))
    }
}

private fun DrawScope.drawBuiltinPattern(
    preset: BuiltinBoxPattern,
    isDark: Boolean,
    darkSurface: Color,
    isFullPage: Boolean,
) {
    val bgTop = if (isDark) darkSurface else preset.baseColor
    val bgBottom = if (isDark) {
        Color(
            red = (darkSurface.red * 0.85f + preset.accentColor.red * 0.15f).coerceIn(0f, 1f),
            green = (darkSurface.green * 0.85f + preset.accentColor.green * 0.15f).coerceIn(0f, 1f),
            blue = (darkSurface.blue * 0.85f + preset.accentColor.blue * 0.15f).coerceIn(0f, 1f),
            alpha = 1f,
        )
    } else {
        preset.accentColor.copy(alpha = 0.45f)
    }
    drawRect(brush = Brush.verticalGradient(listOf(bgTop, bgBottom)))

    when (preset.texture) {
        BoxTextureKind.WASH_SOFT -> {
            // 极淡单色云雾晕染质感（无干扰阅读的中间点/线）
            val washColor = if (isDark) preset.borderColor.copy(alpha = 0.05f) else preset.accentColor.copy(alpha = 0.22f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(washColor, Color.Transparent),
                    center = Offset(size.width * 0.25f, size.height * 0.28f),
                    radius = maxOf(size.width, size.height) * 0.55f,
                ),
                radius = maxOf(size.width, size.height) * 0.55f,
                center = Offset(size.width * 0.25f, size.height * 0.28f),
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(washColor, Color.Transparent),
                    center = Offset(size.width * 0.80f, size.height * 0.78f),
                    radius = maxOf(size.width, size.height) * 0.50f,
                ),
                radius = maxOf(size.width, size.height) * 0.50f,
                center = Offset(size.width * 0.80f, size.height * 0.78f),
            )
        }
        BoxTextureKind.EMBOSSED -> {
            // 压纹纸：柔和斜向压花凹凸微肌理（高光与极浅阴影交错）
            val step = if (isFullPage) 14.dp.toPx() else 11.dp.toPx()
            val highlight = if (isDark) Color.White.copy(alpha = 0.03f) else Color.White.copy(alpha = 0.45f)
            val shadow = if (isDark) preset.borderColor.copy(alpha = 0.06f) else preset.borderColor.copy(alpha = 0.14f)
            var y = step * 0.5f
            while (y < size.height) {
                var x = step * 0.5f
                while (x < size.width) {
                    drawRect(color = highlight, topLeft = Offset(x, y), size = Size(step * 0.42f, step * 0.42f))
                    drawRect(color = shadow, topLeft = Offset(x + step * 0.1f, y + step * 0.1f), size = Size(step * 0.36f, step * 0.36f))
                    x += step
                }
                y += step
            }
        }
        BoxTextureKind.PARCHMENT -> {
            // 羊皮纸：边缘复古微晕染 + 纸张柔和水渍云斑
            val stain = if (isDark) preset.borderColor.copy(alpha = 0.07f) else preset.accentColor.copy(alpha = 0.36f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(stain, Color.Transparent),
                    center = Offset(size.width * 0.18f, size.height * 0.22f),
                    radius = maxOf(size.width, size.height) * 0.45f,
                ),
                radius = maxOf(size.width, size.height) * 0.45f,
                center = Offset(size.width * 0.18f, size.height * 0.22f),
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(stain, Color.Transparent),
                    center = Offset(size.width * 0.82f, size.height * 0.72f),
                    radius = maxOf(size.width, size.height) * 0.48f,
                ),
                radius = maxOf(size.width, size.height) * 0.48f,
                center = Offset(size.width * 0.82f, size.height * 0.72f),
            )
        }
        BoxTextureKind.WOODGRAIN -> {
            // 木纹纸：极浅温润纵向/波浪木质年轮纹理
            val grain = if (isDark) preset.borderColor.copy(alpha = 0.08f) else preset.borderColor.copy(alpha = 0.16f)
            val cols = if (isFullPage) 10 else 7
            val spacing = (size.width / cols).coerceAtLeast(14.dp.toPx())
            var x = spacing * 0.5f
            var idx = 0
            while (x < size.width) {
                val path = Path().apply {
                    moveTo(x, 0f)
                    val amp = (if (idx % 2 == 0) 4.dp else 7.dp).toPx()
                    quadraticTo(x + amp, size.height * 0.33f, x - amp * 0.5f, size.height * 0.66f)
                    quadraticTo(x + amp * 0.4f, size.height * 0.85f, x, size.height)
                }
                drawPath(path = path, color = grain, style = Stroke(width = 0.9.dp.toPx()))
                x += spacing
                idx += 1
            }
        }
    }

    // 保留四周双层轮廓边框
    val edgeColor = if (isDark) preset.borderColor.copy(alpha = 0.38f) else preset.borderColor.copy(alpha = 0.72f)
    val inset = if (isFullPage) 10.dp.toPx() else 6.dp.toPx()
    val cornerR = if (isFullPage) 14.dp.toPx() else 10.dp.toPx()
    if (size.width > inset * 3f && size.height > inset * 3f) {
        drawRoundRect(
            color = edgeColor,
            topLeft = Offset(inset, inset),
            size = Size(size.width - inset * 2f, size.height - inset * 2f),
            cornerRadius = CornerRadius(cornerR, cornerR),
            style = Stroke(width = 1.2.dp.toPx()),
        )
        val innerInset = inset + 3.5.dp.toPx()
        if (size.width > innerInset * 3f && size.height > innerInset * 3f) {
            drawRoundRect(
                color = edgeColor.copy(alpha = edgeColor.alpha * 0.55f),
                topLeft = Offset(innerInset, innerInset),
                size = Size(size.width - innerInset * 2f, size.height - innerInset * 2f),
                cornerRadius = CornerRadius((cornerR - 2.dp.toPx()).coerceAtLeast(2f), (cornerR - 2.dp.toPx()).coerceAtLeast(2f)),
                style = Stroke(width = 0.7.dp.toPx()),
            )
        }
    }
}

private fun DrawScope.drawNineSlicePreservingEdges(
    bitmap: Bitmap,
    isDark: Boolean,
    overlayBase: Color,
    isFullPage: Boolean,
) {
    val img = bitmap.asImageBitmap()
    val sw = img.width
    val sh = img.height
    val dw = size.width.roundToInt().coerceAtLeast(1)
    val dh = size.height.roundToInt().coerceAtLeast(1)
    if (sw < 16 || sh < 16) return

    val sx1 = (sw * 0.16f).roundToInt().coerceIn(2, sw / 3)
    val sx2 = (sw - sx1).coerceAtLeast(sx1 + 1)
    val sy1 = (sh * 0.16f).roundToInt().coerceIn(2, sh / 3)
    val sy2 = (sh - sy1).coerceAtLeast(sy1 + 1)

    val dx1 = minOf(sx1, (dw * 0.20f).roundToInt()).coerceAtLeast(1)
    val dx2 = (dw - dx1).coerceAtLeast(dx1)
    val dy1 = minOf(sy1, (dh * 0.20f).roundToInt()).coerceAtLeast(1)
    val dy2 = (dh - dy1).coerceAtLeast(dy1)

    val srcCols = intArrayOf(0, sx1, sx2, sw)
    val srcRows = intArrayOf(0, sy1, sy2, sh)
    val dstCols = intArrayOf(0, dx1, dx2, dw)
    val dstRows = intArrayOf(0, dy1, dy2, dh)

    val imgAlpha = if (isDark) 0.28f else if (isFullPage) 0.34f else 0.44f
    for (r in 0 until 3) {
        val sH = srcRows[r + 1] - srcRows[r]
        val dH = dstRows[r + 1] - dstRows[r]
        if (sH <= 0 || dH <= 0) continue
        for (c in 0 until 3) {
            val sW = srcCols[c + 1] - srcCols[c]
            val dW = dstCols[c + 1] - dstCols[c]
            if (sW <= 0 || dW <= 0) continue
            drawImage(
                image = img,
                srcOffset = IntOffset(srcCols[c], srcRows[r]),
                srcSize = IntSize(sW, sH),
                dstOffset = IntOffset(dstCols[c], dstRows[r]),
                dstSize = IntSize(dW, dH),
                alpha = imgAlpha,
            )
        }
    }
    drawRect(color = overlayBase.copy(alpha = if (isDark) 0.42f else 0.22f))
}

/**
 * 0.27.2：可复用底纹选择器弹窗（支持卡片盒管理与单篇笔记长按设置底纹）。
 */
@Composable
fun BoxPatternPickerDialog(
    title: String,
    currentPattern: String,
    allowFollowBox: Boolean,
    onSelectPattern: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val media = LocalMedia.current
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val path = runCatching {
                withContext(Dispatchers.IO) { media.importImage(uri, compress = false) }
            }.getOrNull()
            if (!path.isNullOrBlank()) {
                onSelectPattern(path)
            }
        }
    }

    WantAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (allowFollowBox) {
                            Text(
                                text = "跟随卡片盒",
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f))
                                    .clickable { onSelectPattern("") }
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                            Text(
                                text = "无底纹",
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f))
                                    .clickable { onSelectPattern(BoxPatternCatalog.NOTE_FORCE_NONE) }
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        } else {
                            Text(
                                text = "恢复无底纹",
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f))
                                    .clickable { onSelectPattern("") }
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f))
                            .clickable {
                                picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Icon(
                            Icons.Outlined.Upload,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(13.dp),
                        )
                        Text(
                            text = "上传图片",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                if (BoxPatternCatalog.isCustomImage(currentPattern)) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(60.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .border(1.5.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(10.dp)),
                    ) {
                        BoxPatternBackground(
                            pattern = currentPattern,
                            shape = RoundedCornerShape(10.dp),
                        )
                        Text(
                            "当前：已上传自定义底纹",
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier
                                .align(Alignment.Center)
                                .clip(RoundedCornerShape(50))
                                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.8f))
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
                Text(
                    "内置 ${BoxPatternCatalog.PRESETS.size} 款淡色调底纹（点击即应用）",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    BoxPatternCatalog.PRESETS.chunked(4).forEach { rowItems ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            rowItems.forEach { preset ->
                                val isSelected = currentPattern == preset.storageKey
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable { onSelectPattern(preset.storageKey) },
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .aspectRatio(1f)
                                            .clip(RoundedCornerShape(10.dp))
                                            .border(
                                                width = if (isSelected) 2.dp else 0.8.dp,
                                                color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.4f),
                                                shape = RoundedCornerShape(10.dp),
                                            ),
                                    ) {
                                        BoxPatternBackground(
                                            pattern = preset.storageKey,
                                            shape = RoundedCornerShape(10.dp),
                                        )
                                        if (isSelected) {
                                            Icon(
                                                imageVector = Icons.Outlined.CheckCircle,
                                                contentDescription = "已选中",
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier
                                                    .align(Alignment.TopEnd)
                                                    .padding(3.dp)
                                                    .size(16.dp),
                                            )
                                        }
                                    }
                                    Text(
                                        text = preset.name,
                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(top = 2.dp),
                                    )
                                }
                            }
                            repeat(4 - rowItems.size) {
                                Box(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            WantTextButton(onClick = onDismiss) { Text("关闭") }
        },
    )
}
