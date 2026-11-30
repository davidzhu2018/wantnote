package com.davidzhu.wantnote.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Text

/**
 * 0.25.5：照片图集编解码（用于小绿书/微信公众号贴图剪藏，纯 JVM 可单测）。
 *
 * 在 Markdown 中以 ```gallery 代码块存储每张图片路径（每行一张）。
 */
object PhotoGalleryCodec {
    private const val HEADER_PREFIX = "gallery"

    fun isGalleryCodeBlock(codeBlockText: String): Boolean {
        val firstLine = codeBlockText.lineSequence().firstOrNull()?.trim()?.lowercase().orEmpty()
        return firstLine == HEADER_PREFIX
    }

    fun parseImagePaths(codeBlockText: String): List<String> {
        val lines = codeBlockText.lines()
        if (lines.isEmpty()) return emptyList()
        val body = if (lines.first().trim().equals(HEADER_PREFIX, ignoreCase = true)) {
            lines.drop(1)
        } else {
            lines
        }
        return body.map { it.trim() }.filter { it.isNotEmpty() }
    }

    fun encodeGalleryBlock(imagePaths: List<String>): String {
        val clean = imagePaths.map { it.trim() }.filter { it.isNotEmpty() }
        if (clean.isEmpty()) return ""
        return buildString {
            append("```gallery\n")
            clean.forEach { append(it).append('\n') }
            append("```")
        }
    }
}

/**
 * 0.25.5：照片图集矢量（SVG 风格）滑动组件，支持左右滑动切换图片。
 */
@Composable
fun PhotoGalleryCarousel(
    imagePaths: List<String>,
    modifier: Modifier = Modifier,
) {
    if (imagePaths.isEmpty()) return
    val pagerState = rememberPagerState(pageCount = { imagePaths.size })

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
            .border(0.8.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // 顶部 SVG 风格图集标识与页码
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                GallerySvgBadgeIcon(
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = "照片图集 · 左右滑动切换",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = "${pagerState.currentPage + 1} / ${imagePaths.size}",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f))
                    .padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }

        // 可左右滑动的 HorizontalPager 图片画廊
        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(4f / 3f)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surface),
        ) { page ->
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                NoteImage(
                    path = imagePaths[page],
                    fallbackLabel = "图集第 ${page + 1} 张图片无法显示",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        // 底部指示圆点
        if (imagePaths.size > 1) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val displayCount = minOf(imagePaths.size, 12)
                for (i in 0 until displayCount) {
                    val active = pagerState.currentPage % displayCount == i
                    Box(
                        modifier = Modifier
                            .size(if (active) 7.dp else 5.dp)
                            .clip(CircleShape)
                            .background(
                                if (active) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f)
                                },
                            ),
                    )
                }
            }
        }
    }
}

/** 矢量绘制的 SVG 风格照片图集图标（叠层相框 + 山峰 + 太阳）。 */
@Composable
private fun GallerySvgBadgeIcon(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = w * 0.09f)
        // 后层叠放相框
        drawRoundRect(
            color = tint.copy(alpha = 0.45f),
            topLeft = Offset(w * 0.22f, h * 0.08f),
            size = Size(w * 0.70f, h * 0.68f),
            cornerRadius = CornerRadius(w * 0.14f, w * 0.14f),
            style = stroke,
        )
        // 前层主相框
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.08f, h * 0.24f),
            size = Size(w * 0.72f, h * 0.68f),
            cornerRadius = CornerRadius(w * 0.14f, w * 0.14f),
            style = stroke,
        )
        // 太阳圆点
        drawCircle(
            color = tint,
            radius = w * 0.07f,
            center = Offset(w * 0.30f, h * 0.45f),
        )
        // 山峰折线
        val mountain = Path().apply {
            moveTo(w * 0.16f, h * 0.80f)
            lineTo(w * 0.36f, h * 0.58f)
            lineTo(w * 0.52f, h * 0.72f)
            lineTo(w * 0.64f, h * 0.60f)
            lineTo(w * 0.74f, h * 0.80f)
        }
        drawPath(path = mountain, color = tint, style = stroke)
    }
}
