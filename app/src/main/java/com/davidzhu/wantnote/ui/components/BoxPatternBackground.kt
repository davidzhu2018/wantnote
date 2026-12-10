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
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.rotate
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

enum class BoxTextureKind {
    WASH_SOFT,
    EMBOSSED,
    PARCHMENT,
    WOODGRAIN,
    SEIGAIHA_WAVE,
    ASANOHA_STAR,
    SAKURA_PETALS,
    VINTAGE_CORNER,
    WATERCOLOR_BLOOM,
    GOLD_FOIL_FLECK,
    BAMBOO_LEAVES,
    CHINESE_KEY_FRET,
    WASHI_TAPE_CORNERS,
    LACE_SCALLOP,
    STAR_MOON_SKY,
    POSTAGE_STAMP,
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
        BuiltinBoxPattern("24", "青海波", Color(0xFFF1F7FA), Color(0xFFDCEBF3), Color(0xFF9EC3D9), BoxTextureKind.SEIGAIHA_WAVE),
        BuiltinBoxPattern("25", "麻叶纹", Color(0xFFF9F6F0), Color(0xFFEDE4D4), Color(0xFFCCB899), BoxTextureKind.ASANOHA_STAR),
        BuiltinBoxPattern("26", "樱花信笺", Color(0xFFFEF4F7), Color(0xFFF9E0E8), Color(0xFFE4AFC0), BoxTextureKind.SAKURA_PETALS),
        BuiltinBoxPattern("27", "古典欧花", Color(0xFFFCF8F0), Color(0xFFF2E7D3), Color(0xFFD3BC93), BoxTextureKind.VINTAGE_CORNER),
        BuiltinBoxPattern("28", "水彩花环", Color(0xFFF8F4FC), Color(0xFFE6DCF5), Color(0xFFC1ACE0), BoxTextureKind.WATERCOLOR_BLOOM),
        BuiltinBoxPattern("29", "金箔云母", Color(0xFFFCFBF7), Color(0xFFF4EFE1), Color(0xFFD8C28F), BoxTextureKind.GOLD_FOIL_FLECK),
        BuiltinBoxPattern("30", "竹叶清风", Color(0xFFF2F9F3), Color(0xFFDCEDE0), Color(0xFF9EC4A8), BoxTextureKind.BAMBOO_LEAVES),
        BuiltinBoxPattern("31", "中式回纹", Color(0xFFFAF6EE), Color(0xFFEFE5D2), Color(0xFFCBB692), BoxTextureKind.CHINESE_KEY_FRET),
        BuiltinBoxPattern("32", "和纸胶带", Color(0xFFF9F5F0), Color(0xFFEFE6DC), Color(0xFFCDB9A5), BoxTextureKind.WASHI_TAPE_CORNERS),
        BuiltinBoxPattern("33", "蕾丝花边", Color(0xFFFCF4F8), Color(0xFFF4E1EC), Color(0xFFD8AEC7), BoxTextureKind.LACE_SCALLOP),
        BuiltinBoxPattern("34", "星月夜笺", Color(0xFFF3F5FC), Color(0xFFE0E5F8), Color(0xFFAAB7E4), BoxTextureKind.STAR_MOON_SKY),
        BuiltinBoxPattern("35", "邮票齿孔", Color(0xFFFAF4EC), Color(0xFFEEE2D2), Color(0xFFC9B093), BoxTextureKind.POSTAGE_STAMP),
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
        value = try {
            withContext(Dispatchers.IO) { media.loadPreview(clean, maxSide = 1080) }
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            null
        }
    }
    val bmp = bitmap?.takeIf { !it.isRecycled && it.width > 0 && it.height > 0 }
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
        BoxTextureKind.SEIGAIHA_WAVE -> {
            // 24 青海波：顶部与底部柔和同心半圆水波纹（正中留白护眼）
            val waveColor = if (isDark) preset.borderColor.copy(alpha = 0.16f) else preset.borderColor.copy(alpha = 0.34f)
            val r = if (isFullPage) 18.dp.toPx() else 12.dp.toPx()
            val stroke = Stroke(width = 0.85.dp.toPx())
            fun drawWaveRow(centerY: Float, shiftX: Float) {
                var cx = -r + shiftX
                while (cx < size.width + r) {
                    for (ring in 1..3) {
                        val rr = r * ring / 3f
                        drawArc(
                            color = waveColor,
                            startAngle = 180f,
                            sweepAngle = 180f,
                            useCenter = false,
                            topLeft = Offset(cx - rr, centerY - rr),
                            size = Size(rr * 2f, rr * 2f),
                            style = stroke,
                        )
                    }
                    cx += r * 2f
                }
            }
            drawWaveRow(size.height - r * 0.15f, 0f)
            drawWaveRow(size.height - r * 0.65f, r)
            drawWaveRow(r * 1.15f, r * 0.5f)
        }
        BoxTextureKind.ASANOHA_STAR -> {
            // 25 麻叶纹：四角精致六角几何星芒纹样
            val lineColor = if (isDark) preset.borderColor.copy(alpha = 0.18f) else preset.borderColor.copy(alpha = 0.36f)
            val radius = if (isFullPage) 22.dp.toPx() else 14.dp.toPx()
            val pad = radius * 1.15f
            val centers = listOf(
                Offset(pad, pad),
                Offset(size.width - pad, pad),
                Offset(pad, size.height - pad),
                Offset(size.width - pad, size.height - pad),
            )
            centers.forEach { c ->
                val outer = List(6) { i ->
                    val a = (i * 60.0 - 30.0) * PI / 180.0
                    Offset(c.x + (radius * cos(a)).toFloat(), c.y + (radius * sin(a)).toFloat())
                }
                val inner = List(6) { i ->
                    val a = (i * 60.0) * PI / 180.0
                    Offset(c.x + (radius * 0.45f * cos(a)).toFloat(), c.y + (radius * 0.45f * sin(a)).toFloat())
                }
                for (i in 0 until 6) {
                    drawLine(lineColor, c, outer[i], strokeWidth = 0.8.dp.toPx())
                    drawLine(lineColor, outer[i], outer[(i + 1) % 6], strokeWidth = 0.75.dp.toPx())
                    drawLine(lineColor, outer[i], inner[i], strokeWidth = 0.65.dp.toPx())
                    drawLine(lineColor, outer[(i + 1) % 6], inner[i], strokeWidth = 0.65.dp.toPx())
                }
            }
        }
        BoxTextureKind.SAKURA_PETALS -> {
            // 26 樱花信笺：四角淡雅五瓣樱花与飘落花瓣
            val petalFill = if (isDark) preset.borderColor.copy(alpha = 0.14f) else preset.accentColor.copy(alpha = 0.65f)
            val petalStroke = if (isDark) preset.borderColor.copy(alpha = 0.25f) else preset.borderColor.copy(alpha = 0.55f)
            val r = if (isFullPage) 12.dp.toPx() else 8.dp.toPx()
            fun drawBlossom(center: Offset, radius: Float) {
                for (i in 0 until 5) {
                    val angle = (i * 72.0 - 90.0) * PI / 180.0
                    val pc = Offset(
                        center.x + (radius * 0.62f * cos(angle)).toFloat(),
                        center.y + (radius * 0.62f * sin(angle)).toFloat(),
                    )
                    drawCircle(color = petalFill, radius = radius * 0.48f, center = pc)
                    drawCircle(color = petalStroke, radius = radius * 0.48f, center = pc, style = Stroke(width = 0.6.dp.toPx()))
                }
                drawCircle(color = petalStroke, radius = radius * 0.16f, center = center)
            }
            val m = if (isFullPage) 28.dp.toPx() else 18.dp.toPx()
            drawBlossom(Offset(m, m), r)
            drawBlossom(Offset(size.width - m, size.height - m), r)
            drawBlossom(Offset(size.width - m * 1.15f, m * 0.9f), r * 0.72f)
            drawBlossom(Offset(m * 1.15f, size.height - m * 0.9f), r * 0.72f)
        }
        BoxTextureKind.VINTAGE_CORNER -> {
            // 27 古典欧花：四角对称欧式复古卷草角饰
            val ornament = if (isDark) preset.borderColor.copy(alpha = 0.26f) else preset.borderColor.copy(alpha = 0.58f)
            val pad = if (isFullPage) 16.dp.toPx() else 10.dp.toPx()
            val span = if (isFullPage) 26.dp.toPx() else 16.dp.toPx()
            val stroke = Stroke(width = 1.05.dp.toPx())
            fun drawFlourish(ox: Float, oy: Float, dx: Float, dy: Float) {
                val p1 = Path().apply {
                    moveTo(ox, oy + dy * span)
                    quadraticTo(ox, oy, ox + dx * span, oy)
                }
                drawPath(p1, color = ornament, style = stroke)
                val p2 = Path().apply {
                    moveTo(ox + dx * span * 0.25f, oy + dy * span * 0.85f)
                    quadraticTo(ox + dx * span * 0.18f, oy + dy * span * 0.18f, ox + dx * span * 0.85f, oy + dy * span * 0.25f)
                }
                drawPath(p2, color = ornament.copy(alpha = ornament.alpha * 0.75f), style = Stroke(width = 0.8.dp.toPx()))
                drawCircle(color = ornament, radius = 2.2.dp.toPx(), center = Offset(ox + dx * span * 0.36f, oy + dy * span * 0.36f))
            }
            drawFlourish(pad, pad, 1f, 1f)
            drawFlourish(size.width - pad, pad, -1f, 1f)
            drawFlourish(pad, size.height - pad, 1f, -1f)
            drawFlourish(size.width - pad, size.height - pad, -1f, -1f)
        }
        BoxTextureKind.WATERCOLOR_BLOOM -> {
            // 28 水彩花环：柔和多色水彩边角晕染（淡紫 + 淡桃 + 淡薄荷）
            val a1 = if (isDark) 0.08f else 0.32f
            val blobs = listOf(
                Triple(Offset(size.width * 0.12f, size.height * 0.14f), Color(0xFFE7D3F7).copy(alpha = a1), 0.38f),
                Triple(Offset(size.width * 0.88f, size.height * 0.18f), Color(0xFFFBD8E1).copy(alpha = a1), 0.34f),
                Triple(Offset(size.width * 0.14f, size.height * 0.86f), Color(0xFFD2F0E8).copy(alpha = a1), 0.36f),
                Triple(Offset(size.width * 0.86f, size.height * 0.84f), Color(0xFFFBE9CA).copy(alpha = a1), 0.38f),
            )
            val baseR = maxOf(size.width, size.height)
            blobs.forEach { (center, color, factor) ->
                val rad = baseR * factor
                drawCircle(
                    brush = Brush.radialGradient(listOf(color, Color.Transparent), center = center, radius = rad),
                    radius = rad,
                    center = center,
                )
            }
        }
        BoxTextureKind.GOLD_FOIL_FLECK -> {
            // 29 金箔云母：边缘点缀日式金箔碎屑（避开正文正中区域）
            val foil = if (isDark) Color(0xFFE2C887).copy(alpha = 0.22f) else Color(0xFFDAB96B).copy(alpha = 0.42f)
            val spots = listOf(
                Triple(0.08f, 0.10f, 5.5f), Triple(0.16f, 0.06f, 3.5f), Triple(0.91f, 0.11f, 6.0f),
                Triple(0.84f, 0.07f, 3.8f), Triple(0.07f, 0.89f, 5.2f), Triple(0.15f, 0.93f, 4.0f),
                Triple(0.92f, 0.88f, 6.2f), Triple(0.85f, 0.94f, 3.6f), Triple(0.05f, 0.46f, 3.4f),
                Triple(0.95f, 0.54f, 3.8f), Triple(0.48f, 0.05f, 3.2f), Triple(0.54f, 0.95f, 3.4f),
            )
            val scale = if (isFullPage) 1.35f else 0.95f
            spots.forEachIndexed { idx, (fx, fy, sz) ->
                val cx = size.width * fx
                val cy = size.height * fy
                val side = (sz * scale).dp.toPx()
                rotate(degrees = (idx * 29f) % 90f, pivot = Offset(cx, cy)) {
                    drawRoundRect(
                        color = foil,
                        topLeft = Offset(cx - side * 0.6f, cy - side * 0.35f),
                        size = Size(side * 1.2f, side * 0.7f),
                        cornerRadius = CornerRadius(1.5.dp.toPx(), 1.5.dp.toPx()),
                    )
                }
            }
        }
        BoxTextureKind.BAMBOO_LEAVES -> {
            // 30 竹叶清风：右上与左下淡雅水墨竹枝与竹叶
            val leafColor = if (isDark) preset.borderColor.copy(alpha = 0.20f) else preset.borderColor.copy(alpha = 0.42f)
            val stemStroke = Stroke(width = 1.1.dp.toPx())
            val unit = if (isFullPage) 26.dp.toPx() else 16.dp.toPx()
            fun drawLeaf(anchor: Offset, angleDeg: Float, len: Float) {
                rotate(degrees = angleDeg, pivot = anchor) {
                    val lp = Path().apply {
                        moveTo(anchor.x, anchor.y)
                        quadraticTo(anchor.x + len * 0.45f, anchor.y - len * 0.22f, anchor.x + len, anchor.y)
                        quadraticTo(anchor.x + len * 0.45f, anchor.y + len * 0.22f, anchor.x, anchor.y)
                        close()
                    }
                    drawPath(lp, color = leafColor)
                }
            }
            // 右上角竹枝
            val trStart = Offset(size.width - unit * 0.4f, unit * 0.2f)
            val trMid = Offset(size.width - unit * 1.2f, unit * 1.1f)
            drawLine(leafColor, trStart, trMid, strokeWidth = stemStroke.width)
            drawLeaf(trMid, 155f, unit * 0.95f)
            drawLeaf(trMid, 120f, unit * 0.82f)
            drawLeaf(trMid, 195f, unit * 0.75f)
            // 左下角竹枝
            val blStart = Offset(unit * 0.4f, size.height - unit * 0.2f)
            val blMid = Offset(unit * 1.2f, size.height - unit * 1.1f)
            drawLine(leafColor, blStart, blMid, strokeWidth = stemStroke.width)
            drawLeaf(blMid, -25f, unit * 0.95f)
            drawLeaf(blMid, -60f, unit * 0.82f)
            drawLeaf(blMid, 15f, unit * 0.75f)
        }
        BoxTextureKind.CHINESE_KEY_FRET -> {
            // 31 中式回纹：四角回字拐角装饰
            val fretColor = if (isDark) preset.borderColor.copy(alpha = 0.28f) else preset.borderColor.copy(alpha = 0.62f)
            val pad = if (isFullPage) 15.dp.toPx() else 10.dp.toPx()
            val step = if (isFullPage) 7.dp.toPx() else 4.5.dp.toPx()
            val stroke = Stroke(width = 1.1.dp.toPx())
            fun drawFretCorner(ox: Float, oy: Float, dx: Float, dy: Float) {
                val path = Path().apply {
                    moveTo(ox + dx * step * 3f, oy)
                    lineTo(ox, oy)
                    lineTo(ox, oy + dy * step * 3f)
                    lineTo(ox + dx * step * 2f, oy + dy * step * 3f)
                    lineTo(ox + dx * step * 2f, oy + dy * step * 1.2f)
                    lineTo(ox + dx * step * 1.1f, oy + dy * step * 1.2f)
                    lineTo(ox + dx * step * 1.1f, oy + dy * step * 2f)
                }
                drawPath(path, color = fretColor, style = stroke)
            }
            drawFretCorner(pad, pad, 1f, 1f)
            drawFretCorner(size.width - pad, pad, -1f, 1f)
            drawFretCorner(pad, size.height - pad, 1f, -1f)
            drawFretCorner(size.width - pad, size.height - pad, -1f, -1f)
        }
        BoxTextureKind.WASHI_TAPE_CORNERS -> {
            // 32 和纸胶带：左上与右下对角半透明手账和纸胶带贴纸
            val tapeA = if (isDark) Color(0xFFD8B89C).copy(alpha = 0.22f) else Color(0xFFE7C8AE).copy(alpha = 0.52f)
            val tapeB = if (isDark) Color(0xFFB5CDBB).copy(alpha = 0.22f) else Color(0xFFC8E0CE).copy(alpha = 0.52f)
            val tw = if (isFullPage) 48.dp.toPx() else 30.dp.toPx()
            val th = if (isFullPage) 14.dp.toPx() else 9.dp.toPx()
            rotate(degrees = -35f, pivot = Offset(tw * 0.45f, tw * 0.45f)) {
                drawRect(color = tapeA, topLeft = Offset(-tw * 0.1f, tw * 0.25f), size = Size(tw, th))
            }
            rotate(degrees = -35f, pivot = Offset(size.width - tw * 0.45f, size.height - tw * 0.45f)) {
                drawRect(
                    color = tapeB,
                    topLeft = Offset(size.width - tw * 0.9f, size.height - tw * 0.55f),
                    size = Size(tw, th),
                )
            }
        }
        BoxTextureKind.LACE_SCALLOP -> {
            // 33 蕾丝花边：顶部与底部连续精致圆弧扇贝蕾丝边
            val laceColor = if (isDark) preset.borderColor.copy(alpha = 0.24f) else preset.borderColor.copy(alpha = 0.52f)
            val inset = if (isFullPage) 13.dp.toPx() else 8.dp.toPx()
            val d = if (isFullPage) 14.dp.toPx() else 10.dp.toPx()
            val stroke = Stroke(width = 0.9.dp.toPx())
            var x = inset + d * 0.5f
            while (x + d <= size.width - inset) {
                drawArc(
                    color = laceColor,
                    startAngle = 0f,
                    sweepAngle = 180f,
                    useCenter = false,
                    topLeft = Offset(x, inset - d * 0.35f),
                    size = Size(d, d * 0.7f),
                    style = stroke,
                )
                drawArc(
                    color = laceColor,
                    startAngle = 180f,
                    sweepAngle = 180f,
                    useCenter = false,
                    topLeft = Offset(x, size.height - inset - d * 0.35f),
                    size = Size(d, d * 0.7f),
                    style = stroke,
                )
                x += d
            }
        }
        BoxTextureKind.STAR_MOON_SKY -> {
            // 34 星月夜笺：右上淡雅新月与四角细线星芒
            val skyColor = if (isDark) preset.borderColor.copy(alpha = 0.28f) else preset.borderColor.copy(alpha = 0.56f)
            val m = if (isFullPage) 26.dp.toPx() else 16.dp.toPx()
            val moonR = if (isFullPage) 9.dp.toPx() else 6.dp.toPx()
            // 右上新月轮廓
            val moonCenter = Offset(size.width - m, m)
            drawArc(
                color = skyColor,
                startAngle = 30f,
                sweepAngle = 250f,
                useCenter = false,
                topLeft = Offset(moonCenter.x - moonR, moonCenter.y - moonR),
                size = Size(moonR * 2f, moonR * 2f),
                style = Stroke(width = 1.2.dp.toPx()),
            )
            // 四角细线四角星
            fun drawSparkle(c: Offset, rad: Float) {
                drawLine(skyColor, Offset(c.x - rad, c.y), Offset(c.x + rad, c.y), strokeWidth = 0.85.dp.toPx())
                drawLine(skyColor, Offset(c.x, c.y - rad), Offset(c.x, c.y + rad), strokeWidth = 0.85.dp.toPx())
            }
            val sr = if (isFullPage) 5.5.dp.toPx() else 3.8.dp.toPx()
            drawSparkle(Offset(m, m), sr)
            drawSparkle(Offset(m * 1.45f, m * 0.7f), sr * 0.55f)
            drawSparkle(Offset(m, size.height - m), sr * 0.85f)
            drawSparkle(Offset(size.width - m, size.height - m), sr)
        }
        BoxTextureKind.POSTAGE_STAMP -> {
            // 35 邮票齿孔：复古虚线齿孔内框 + 右上角极淡圆邮戳
            val stampColor = if (isDark) preset.borderColor.copy(alpha = 0.26f) else preset.borderColor.copy(alpha = 0.58f)
            val pad = if (isFullPage) 15.dp.toPx() else 10.dp.toPx()
            if (size.width > pad * 3f && size.height > pad * 3f) {
                drawRoundRect(
                    color = stampColor,
                    topLeft = Offset(pad, pad),
                    size = Size(size.width - pad * 2f, size.height - pad * 2f),
                    cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
                    style = Stroke(
                        width = 1.1.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()), 0f),
                    ),
                )
            }
            val r = if (isFullPage) 11.dp.toPx() else 7.dp.toPx()
            val cx = size.width - pad - r * 1.3f
            val cy = pad + r * 1.3f
            drawCircle(color = stampColor.copy(alpha = stampColor.alpha * 0.65f), radius = r, center = Offset(cx, cy), style = Stroke(width = 0.9.dp.toPx()))
            drawCircle(color = stampColor.copy(alpha = stampColor.alpha * 0.45f), radius = r * 0.72f, center = Offset(cx, cy), style = Stroke(width = 0.6.dp.toPx()))
            drawLine(stampColor.copy(alpha = stampColor.alpha * 0.5f), Offset(cx - r * 1.4f, cy - r * 0.2f), Offset(cx - r * 0.3f, cy - r * 0.2f), strokeWidth = 0.7.dp.toPx())
            drawLine(stampColor.copy(alpha = stampColor.alpha * 0.5f), Offset(cx - r * 1.3f, cy + r * 0.2f), Offset(cx - r * 0.2f, cy + r * 0.2f), strokeWidth = 0.7.dp.toPx())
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
