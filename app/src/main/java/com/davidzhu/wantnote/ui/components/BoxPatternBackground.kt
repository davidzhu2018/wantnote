package com.davidzhu.wantnote.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.davidzhu.wantnote.ui.LocalMedia
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

enum class BoxTextureKind {
    DOTS, GRID, DIAGONAL, WAVES, DIAMONDS, PETALS, RINGS, STRIPES, LEAVES, STARS
}

data class BuiltinBoxPattern(
    val id: String,
    val name: String,
    val baseColor: Color,
    val accentColor: Color,
    val borderColor: Color,
    val texture: BoxTextureKind,
) {
    val storageKey: String get() = "builtin:$id"
}

/**
 * 0.27.0：内置 20 张淡色调卡片盒底纹（优先保留四周轮廓边框与角花，深色主题下自动柔化融合）。
 */
object BoxPatternCatalog {
    val PRESETS: List<BuiltinBoxPattern> = listOf(
        BuiltinBoxPattern("01", "晨雾微蓝", Color(0xFFF1F6FC), Color(0xFFDCE9F8), Color(0xFFADC8EB), BoxTextureKind.WAVES),
        BuiltinBoxPattern("02", "暖杏羊皮", Color(0xFFFAF5EC), Color(0xFFF0E4D0), Color(0xFFD9C3A3), BoxTextureKind.GRID),
        BuiltinBoxPattern("03", "樱雪粉雾", Color(0xFFFDF3F6), Color(0xFFF7DDE5), Color(0xFFE3B7C5), BoxTextureKind.PETALS),
        BuiltinBoxPattern("04", "浅苔青瓷", Color(0xFFF1F8F4), Color(0xFFD9ECE1), Color(0xFFACCDB9), BoxTextureKind.LEAVES),
        BuiltinBoxPattern("05", "淡紫薰衣", Color(0xFFF6F3FC), Color(0xFFE6DDF6), Color(0xFFC5B4E3), BoxTextureKind.DOTS),
        BuiltinBoxPattern("06", "海盐薄荷", Color(0xFFEFF9F8), Color(0xFFD6EEEC), Color(0xFFA7D3CF), BoxTextureKind.RINGS),
        BuiltinBoxPattern("07", "燕麦浅棕", Color(0xFFF8F4EE), Color(0xFFEAE0D2), Color(0xFFCBBBA4), BoxTextureKind.DIAGONAL),
        BuiltinBoxPattern("08", "月光银灰", Color(0xFFF4F6F9), Color(0xFFE2E7EE), Color(0xFFBFC8D4), BoxTextureKind.DIAMONDS),
        BuiltinBoxPattern("09", "蜜桃浅粉", Color(0xFFFEF4F0), Color(0xFFF9E0D6), Color(0xFFE5BCA9), BoxTextureKind.WAVES),
        BuiltinBoxPattern("10", "青柚微绿", Color(0xFFF5FAEE), Color(0xFFE2EFD2), Color(0xFFBDD6A2), BoxTextureKind.DOTS),
        BuiltinBoxPattern("11", "星砂米金", Color(0xFFFCF8EE), Color(0xFFF3E9CD), Color(0xFFDACA9A), BoxTextureKind.STARS),
        BuiltinBoxPattern("12", "晴空微靛", Color(0xFFF2F5FD), Color(0xFFDDE5F9), Color(0xFFB2C3EB), BoxTextureKind.STRIPES),
        BuiltinBoxPattern("13", "豆沙浅粉", Color(0xFFFAF2F3), Color(0xFFEDE0E2), Color(0xFFD0B6BA), BoxTextureKind.GRID),
        BuiltinBoxPattern("14", "竹影浅青", Color(0xFFF1F9F5), Color(0xFFD9EEE4), Color(0xFFA9D1BE), BoxTextureKind.LEAVES),
        BuiltinBoxPattern("15", "奶油鹅黄", Color(0xFFFEFAEE), Color(0xFFF8EECC), Color(0xFFE2CE8E), BoxTextureKind.PETALS),
        BuiltinBoxPattern("16", "莫兰迪蓝", Color(0xFFF2F5F8), Color(0xFFDFE6EE), Color(0xFFB6C3D1), BoxTextureKind.RINGS),
        BuiltinBoxPattern("17", "藕荷浅紫", Color(0xFFF9F3F8), Color(0xFFEDE0EC), Color(0xFFCFAEC9), BoxTextureKind.DIAMONDS),
        BuiltinBoxPattern("18", "浅茶琥珀", Color(0xFFFAF5EF), Color(0xFFEDE1D2), Color(0xFFD1BA9E), BoxTextureKind.STRIPES),
        BuiltinBoxPattern("19", "初雪微蓝", Color(0xFFF3F8FD), Color(0xFFE1EEF9), Color(0xFFB7D2EA), BoxTextureKind.STARS),
        BuiltinBoxPattern("20", "暮云淡粉", Color(0xFFFBF3F7), Color(0xFFF2DFEA), Color(0xFFD8B4C9), BoxTextureKind.DIAGONAL),
    )

    fun findBuiltin(pattern: String): BuiltinBoxPattern? {
        val clean = pattern.trim()
        if (!clean.startsWith("builtin:")) return null
        val id = clean.removePrefix("builtin:")
        return PRESETS.firstOrNull { it.id == id }
    }

    fun isCustomImage(pattern: String): Boolean {
        val clean = pattern.trim()
        return clean.isNotEmpty() && !clean.startsWith("builtin:")
    }
}

/**
 * 0.27.0：卡片盒底纹背景渲染器。
 *
 * - 内置 20 张底纹：根据当前卡片/页面容器尺寸动态绘制淡色调纹理与完整四周轮廓边框，确保各种尺寸视图下轮廓都不被裁剪；
 * - 用户上传底纹：采用九宫格（9-slice）边缘轮廓保留算法裁剪/拉伸绘制，优先保证底纹图片四周轮廓完整呈现。
 */
@Composable
fun BoxPatternBackground(
    pattern: String,
    modifier: Modifier = Modifier,
    shape: Shape = RectangleShape,
    isFullPage: Boolean = false,
) {
    val clean = pattern.trim()
    if (clean.isEmpty()) return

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
        preset.accentColor.copy(alpha = 0.42f)
    }
    drawRect(brush = Brush.verticalGradient(listOf(bgTop, bgBottom)))

    val ink = if (isDark) preset.borderColor.copy(alpha = 0.16f) else preset.borderColor.copy(alpha = 0.34f)
    val step = if (isFullPage) 36.dp.toPx() else 24.dp.toPx()
    when (preset.texture) {
        BoxTextureKind.DOTS -> {
            var y = step * 0.5f
            while (y < size.height) {
                var x = step * 0.5f
                while (x < size.width) {
                    drawCircle(color = ink, radius = 1.8.dp.toPx(), center = Offset(x, y))
                    x += step
                }
                y += step
            }
        }
        BoxTextureKind.GRID -> {
            var x = step
            while (x < size.width) {
                drawLine(color = ink, start = Offset(x, 0f), end = Offset(x, size.height), strokeWidth = 0.7.dp.toPx())
                x += step
            }
            var y = step
            while (y < size.height) {
                drawLine(color = ink, start = Offset(0f, y), end = Offset(size.width, y), strokeWidth = 0.7.dp.toPx())
                y += step
            }
        }
        BoxTextureKind.DIAGONAL -> {
            var x = -size.height
            while (x < size.width + size.height) {
                drawLine(color = ink, start = Offset(x, 0f), end = Offset(x + size.height, size.height), strokeWidth = 0.8.dp.toPx())
                x += step
            }
        }
        BoxTextureKind.STRIPES -> {
            var y = step * 0.6f
            while (y < size.height) {
                drawLine(color = ink, start = Offset(0f, y), end = Offset(size.width, y), strokeWidth = 0.9.dp.toPx())
                y += step
            }
        }
        BoxTextureKind.WAVES -> {
            var y = step
            while (y < size.height) {
                val path = Path()
                path.moveTo(0f, y)
                var x = 0f
                while (x < size.width) {
                    path.quadraticTo(x + step * 0.5f, y - 4.dp.toPx(), x + step, y)
                    path.quadraticTo(x + step * 1.5f, y + 4.dp.toPx(), x + step * 2f, y)
                    x += step * 2f
                }
                drawPath(path = path, color = ink, style = Stroke(width = 0.9.dp.toPx()))
                y += step
            }
        }
        BoxTextureKind.DIAMONDS -> {
            val r = step * 0.28f
            var y = step * 0.5f
            while (y < size.height) {
                var x = step * 0.5f
                while (x < size.width) {
                    val p = Path().apply {
                        moveTo(x, y - r)
                        lineTo(x + r, y)
                        lineTo(x, y + r)
                        lineTo(x - r, y)
                        close()
                    }
                    drawPath(path = p, color = ink, style = Stroke(width = 0.8.dp.toPx()))
                    x += step
                }
                y += step
            }
        }
        BoxTextureKind.RINGS -> {
            var y = step * 0.6f
            while (y < size.height) {
                var x = step * 0.6f
                while (x < size.width) {
                    drawCircle(color = ink, radius = step * 0.24f, center = Offset(x, y), style = Stroke(width = 0.8.dp.toPx()))
                    x += step * 1.3f
                }
                y += step * 1.3f
            }
        }
        BoxTextureKind.PETALS, BoxTextureKind.LEAVES -> {
            var y = step * 0.6f
            while (y < size.height) {
                var x = step * 0.6f
                while (x < size.width) {
                    drawOval(
                        color = ink,
                        topLeft = Offset(x - 3.dp.toPx(), y - 6.dp.toPx()),
                        size = Size(6.dp.toPx(), 12.dp.toPx()),
                        style = Stroke(width = 0.8.dp.toPx()),
                    )
                    x += step * 1.4f
                }
                y += step * 1.4f
            }
        }
        BoxTextureKind.STARS -> {
            var y = step * 0.5f
            while (y < size.height) {
                var x = step * 0.5f
                while (x < size.width) {
                    val d = 3.5.dp.toPx()
                    drawLine(ink, Offset(x - d, y), Offset(x + d, y), strokeWidth = 0.8.dp.toPx())
                    drawLine(ink, Offset(x, y - d), Offset(x, y + d), strokeWidth = 0.8.dp.toPx())
                    x += step * 1.25f
                }
                y += step * 1.25f
            }
        }
    }

    // 优先保证四周轮廓完整展示：绘制外圈双层轮廓框与四角装饰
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

/**
 * 0.27.0：九宫格（9-slice）自适应裁剪绘制用户上传底纹图片，
 * 优先保证图片四周 16% 轮廓区域完整对齐容器四边与四角，不受视图高宽比影响。
 */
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
    // 叠加轻柔表面遮罩确保文字可读性
    drawRect(color = overlayBase.copy(alpha = if (isDark) 0.42f else 0.22f))
}
