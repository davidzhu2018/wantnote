package com.davidzhu.wantnote.ui.insights

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.davidzhu.wantnote.data.Dates
import com.davidzhu.wantnote.data.NoteWithDetails
import com.davidzhu.wantnote.data.SearchText
import com.davidzhu.wantnote.ui.LocalMedia
import com.davidzhu.wantnote.ui.components.MarkdownText
import com.davidzhu.wantnote.ui.components.TagChipRow
import com.davidzhu.wantnote.ui.components.WantButton
import com.davidzhu.wantnote.ui.components.WantFilterChip
import com.davidzhu.wantnote.ui.components.WantLinearProgressIndicator
import com.davidzhu.wantnote.ui.components.WantTextButton
import com.davidzhu.wantnote.ui.home.MomentsNineGrid
import com.davidzhu.wantnote.ui.home.extractMomentImages
import com.davidzhu.wantnote.ui.home.extractMomentsExcerpt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import kotlin.math.abs

/** 0.21.2：独立回顾页面的卡片样式选项。 */
enum class ReviewCardStyle(val label: String) {
    MOMENTS("朋友圈样式"),
    STANDARD("标准卡片"),
}

/** 0.22.0：回顾卡片自动轮播时间间隔选项（关闭 / 3秒 / 5秒 / 10秒 / 20秒）。 */
enum class ReviewAutoPlayInterval(val seconds: Int, val label: String) {
    OFF(0, "关闭"),
    SEC_3(3, "3秒"),
    SEC_5(5, "5秒"),
    SEC_10(10, "10秒"),
    SEC_20(20, "20秒"),
}

/**
 * 0.22.0：滑动判定规则——水平滑动幅度达到卡片宽度的 1/3 时触发切卡，
 * 小于 1/3 时弹性反弹回原位。
 */
internal fun shouldCompleteReviewSwipe(dragOffsetPx: Float, cardWidthPx: Float): Boolean {
    if (cardWidthPx <= 0f) return false
    return abs(dragOffsetPx) >= (cardWidthPx / 3f)
}

/**
 * 0.22.0：滑动阻尼函数——随位移增大平滑施加阻力，边界方向阻力更强。
 */
internal fun applySwipeDamping(
    currentOffsetPx: Float,
    dragDeltaPx: Float,
    cardWidthPx: Float,
    atBoundary: Boolean,
): Float {
    val safeWidth = cardWidthPx.coerceAtLeast(1f)
    val baseFactor = 1f / (1f + abs(currentOffsetPx) / (safeWidth * 0.85f))
    val factor = if (atBoundary) baseFactor * 0.35f else baseFactor * 0.82f
    return dragDeltaPx * factor
}

/** 0.21.2：独立回顾页面的沉浸式背景色预设。 */
data class ReviewBgPreset(
    val id: String,
    val label: String,
    val color: Color?, // null 表示跟随主题背景
)

val REVIEW_BG_PRESETS = listOf(
    ReviewBgPreset("theme", "跟随主题", null),
    ReviewBgPreset("night", "深邃星夜", Color(0xFF111827)),
    ReviewBgPreset("paper", "暖纸米白", Color(0xFFF5EFE6)),
    ReviewBgPreset("mist", "静谧雾蓝", Color(0xFFE6F0FA)),
    ReviewBgPreset("forest", "森系青黛", Color(0xFFE6F4EC)),
    ReviewBgPreset("dusk", "暮色微醺", Color(0xFF231A2E)),
    ReviewBgPreset("blush", "晨光柔粉", Color(0xFFFAEDF0)),
)

/**
 * 0.22.0：独立全屏折扇式 3D 堆叠回顾页面。
 * - 缩小卡片尺寸，采用折扇（底部枢轴扇形展开）3D 堆叠与立体阴影；
 * - 左右滑动带物理阻尼，达到卡片宽度 1/3 切换，小于 1/3 弹性回弹；
 * - 支持自动轮播（3 秒 / 5 秒 / 10 秒 / 20 秒）与随时暂停/恢复；
 * - 支持朋友圈样式 / 标准卡片样式与 7 种沉浸式背景色切换。
 */
@Composable
fun ReviewDeckDialog(
    batch: List<NoteWithDetails>,
    linkTitles: Map<String, String>,
    profileNickname: String,
    profileAvatarPath: String,
    roundMarkedReviewed: Boolean,
    onMarkRoundReviewed: () -> Unit,
    onNextBatch: () -> Unit,
    onOpenNote: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        BackHandler(onBack = onDismiss)
        ReviewDeckContent(
            batch = batch,
            linkTitles = linkTitles,
            profileNickname = profileNickname,
            profileAvatarPath = profileAvatarPath,
            roundMarkedReviewed = roundMarkedReviewed,
            onMarkRoundReviewed = onMarkRoundReviewed,
            onNextBatch = onNextBatch,
            onOpenNote = { noteId ->
                onDismiss()
                onOpenNote(noteId)
            },
            onBack = onDismiss,
        )
    }
}

@Composable
private fun ReviewDeckContent(
    batch: List<NoteWithDetails>,
    linkTitles: Map<String, String>,
    profileNickname: String,
    profileAvatarPath: String,
    roundMarkedReviewed: Boolean,
    onMarkRoundReviewed: () -> Unit,
    onNextBatch: () -> Unit,
    onOpenNote: (String) -> Unit,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val media = LocalMedia.current
    var cardStyle by remember { mutableStateOf(ReviewCardStyle.MOMENTS) }
    var bgPreset by remember { mutableStateOf(REVIEW_BG_PRESETS[0]) } // 0.27.0：默认跟随主题
    var showStylePanel by remember { mutableStateOf(false) }
    var autoPlayInterval by remember { mutableStateOf(ReviewAutoPlayInterval.OFF) }
    var autoPlayPaused by remember { mutableStateOf(false) }

    var currentIndex by remember(batch) { mutableIntStateOf(0) }
    val safeIndex = currentIndex.coerceIn(0, (batch.size - 1).coerceAtLeast(0))

    val dragX = remember { Animatable(0f) }
    var animating by remember { mutableStateOf(false) }
    var isDragging by remember { mutableStateOf(false) }

    val avatarBitmap by produceState<Bitmap?>(initialValue = null, profileAvatarPath) {
        value = if (profileAvatarPath.isBlank()) {
            null
        } else {
            withContext(Dispatchers.IO) { media.loadPreview(profileAvatarPath, maxSide = 256) }
        }
    }

    LaunchedEffect(safeIndex, batch.size) {
        if (batch.isNotEmpty() && safeIndex == batch.lastIndex) {
            onMarkRoundReviewed()
        }
    }

    val bgColor = bgPreset.color ?: MaterialTheme.colorScheme.background
    val isDarkBg = bgColor.luminance() < 0.45f
    val fgColor = if (isDarkBg) Color(0xFFF3F4F6) else Color(0xFF1F2937)
    val subFgColor = if (isDarkBg) Color(0xFF9CA3AF) else Color(0xFF6B7280)
    val cardSurface = if (isDarkBg) Color(0xFF1E2433) else Color.White

    // 自动轮播协程（3s / 5s / 10s / 20s；拖动期间自动暂停，滑到末尾自动停止）
    val autoPlayActive = autoPlayInterval != ReviewAutoPlayInterval.OFF && !autoPlayPaused && batch.size > 1
    LaunchedEffect(autoPlayActive, autoPlayInterval, safeIndex, batch.size, isDragging) {
        if (!autoPlayActive || isDragging) return@LaunchedEffect
        if (safeIndex >= batch.lastIndex) {
            autoPlayPaused = true
            return@LaunchedEffect
        }
        delay(autoPlayInterval.seconds * 1000L)
        if (!animating && !isDragging && safeIndex < batch.lastIndex) {
            animating = true
            dragX.animateTo(-1050f, animationSpec = tween(durationMillis = 280))
            currentIndex = (safeIndex + 1).coerceAtMost(batch.lastIndex)
            dragX.snapTo(0f)
            animating = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(bgColor)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // 顶部栏
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                        contentDescription = "返回",
                        tint = fgColor,
                    )
                }
                Column {
                    Text(
                        text = "卡片回顾（${if (batch.isEmpty()) 0 else safeIndex + 1} / ${batch.size}）",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = fgColor,
                    )
                    val subtitle = when {
                        autoPlayActive -> "自动轮播中 · 每 ${autoPlayInterval.label} 切换"
                        roundMarkedReviewed -> "本轮已标记「已回顾」"
                        else -> "滑动超过 1/3 切换，松手可弹性回弹"
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = subFgColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = {
                        if (autoPlayInterval == ReviewAutoPlayInterval.OFF) {
                            autoPlayInterval = ReviewAutoPlayInterval.SEC_5
                            autoPlayPaused = false
                            if (safeIndex >= batch.lastIndex && batch.size > 1) currentIndex = 0
                        } else {
                            autoPlayPaused = !autoPlayPaused
                            if (!autoPlayPaused && safeIndex >= batch.lastIndex && batch.size > 1) {
                                currentIndex = 0
                            }
                        }
                    },
                ) {
                    Icon(
                        imageVector = if (autoPlayActive) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                        contentDescription = if (autoPlayActive) "暂停轮播" else "自动轮播",
                        tint = if (autoPlayActive) MaterialTheme.colorScheme.primary else fgColor,
                    )
                }
                IconButton(onClick = { showStylePanel = !showStylePanel }) {
                    Icon(
                        imageVector = Icons.Outlined.Palette,
                        contentDescription = "样式、背景与轮播",
                        tint = if (showStylePanel) MaterialTheme.colorScheme.primary else fgColor,
                    )
                }
            }
        }

        // 顶部进度条
        WantLinearProgressIndicator(
            progress = { if (batch.isEmpty()) 0f else (safeIndex + 1).toFloat() / batch.size.toFloat() },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
        )

        // 快捷自动轮播间隔条（关闭 / 3秒 / 5秒 / 10秒 / 20秒）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text("自动轮播", style = MaterialTheme.typography.labelSmall, color = subFgColor)
            ReviewAutoPlayInterval.entries.forEach { option ->
                val selected = autoPlayInterval == option && (!autoPlayPaused || option == ReviewAutoPlayInterval.OFF)
                WantFilterChip(
                    selected = selected,
                    onClick = {
                        autoPlayInterval = option
                        autoPlayPaused = false
                        if (option != ReviewAutoPlayInterval.OFF && safeIndex >= batch.lastIndex && batch.size > 1) {
                            currentIndex = 0
                        }
                    },
                    label = { Text(option.label) },
                )
            }
        }

        // 可折叠样式与背景色面板
        AnimatedVisibility(visible = showStylePanel) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(if (isDarkBg) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.05f))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("卡片样式", style = MaterialTheme.typography.labelMedium, color = fgColor)
                    ReviewCardStyle.entries.forEach { style ->
                        WantFilterChip(
                            selected = cardStyle == style,
                            onClick = { cardStyle = style },
                            label = { Text(style.label) },
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("背景色", style = MaterialTheme.typography.labelMedium, color = fgColor)
                    REVIEW_BG_PRESETS.forEach { preset ->
                        val selected = preset.id == bgPreset.id
                        val swatchColor = preset.color ?: MaterialTheme.colorScheme.surfaceVariant
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.clickable { bgPreset = preset },
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .background(swatchColor)
                                    .border(
                                        width = if (selected) 2.5.dp else 1.dp,
                                        color = if (selected) MaterialTheme.colorScheme.primary else subFgColor.copy(alpha = 0.5f),
                                        shape = CircleShape,
                                    ),
                            )
                            Text(
                                text = preset.label,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (selected) MaterialTheme.colorScheme.primary else subFgColor,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                        }
                    }
                }
            }
        }

        // 中央 3D 折扇扇形堆叠舞台
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            val density = LocalDensity.current
            val stageWidthPx = with(density) { maxWidth.toPx().coerceAtLeast(300f) }
            // 卡片宽度缩小为舞台的 78%，四周留出足够空间展示折扇扇形展开与立体投影
            val cardWidthDp = (maxWidth * 0.78f).coerceIn(240.dp, 320.dp)
            val cardHeightDp = (maxHeight * 0.78f).coerceIn(320.dp, 410.dp)
            val cardWidthPx = with(density) { cardWidthDp.toPx().coerceAtLeast(240f) }

            fun goNext() {
                if (animating || safeIndex >= batch.lastIndex) return
                animating = true
                scope.launch {
                    dragX.animateTo(-stageWidthPx * 1.2f, animationSpec = tween(durationMillis = 240))
                    currentIndex = (safeIndex + 1).coerceAtMost(batch.lastIndex)
                    dragX.snapTo(0f)
                    animating = false
                }
            }

            fun goPrev() {
                if (animating || safeIndex <= 0) return
                animating = true
                scope.launch {
                    currentIndex = (safeIndex - 1).coerceAtLeast(0)
                    dragX.snapTo(-stageWidthPx * 1.05f)
                    dragX.animateTo(
                        targetValue = 0f,
                        animationSpec = spring(
                            dampingRatio = 0.72f,
                            stiffness = Spring.StiffnessMediumLow,
                        ),
                    )
                    animating = false
                }
            }

            if (batch.isEmpty()) {
                Text("当前没有可回顾的笔记", color = subFgColor)
            } else {
                val threshold = cardWidthPx / 3f
                val dragProgress = (abs(dragX.value) / threshold).coerceIn(0f, 1f)
                val fanPivot = TransformOrigin(0.5f, 1.18f)

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(safeIndex, batch.size, cardWidthPx) {
                            detectHorizontalDragGestures(
                                onDragStart = { isDragging = true },
                                onDragEnd = {
                                    isDragging = false
                                    if (animating) return@detectHorizontalDragGestures
                                    val dx = dragX.value
                                    val passed = shouldCompleteReviewSwipe(dx, cardWidthPx)
                                    when {
                                        passed && dx < 0f && safeIndex < batch.lastIndex -> goNext()
                                        passed && dx > 0f && safeIndex > 0 -> goPrev()
                                        else -> scope.launch {
                                            // 小于 1/3 时弹性反弹回原位
                                            dragX.animateTo(
                                                targetValue = 0f,
                                                animationSpec = spring(
                                                    dampingRatio = Spring.DampingRatioMediumBouncy,
                                                    stiffness = Spring.StiffnessMediumLow,
                                                ),
                                            )
                                        }
                                    }
                                },
                                onDragCancel = {
                                    isDragging = false
                                    if (!animating) {
                                        scope.launch {
                                            dragX.animateTo(
                                                0f,
                                                spring(
                                                    dampingRatio = Spring.DampingRatioMediumBouncy,
                                                    stiffness = Spring.StiffnessMediumLow,
                                                ),
                                            )
                                        }
                                    }
                                },
                                onHorizontalDrag = { _, dragAmount ->
                                    if (!animating) {
                                        val atLeftEdge = safeIndex == 0 && (dragX.value + dragAmount) > 0f
                                        val atRightEdge = safeIndex == batch.lastIndex && (dragX.value + dragAmount) < 0f
                                        val damped = applySwipeDamping(
                                            currentOffsetPx = dragX.value,
                                            dragDeltaPx = dragAmount,
                                            cardWidthPx = cardWidthPx,
                                            atBoundary = atLeftEdge || atRightEdge,
                                        )
                                        scope.launch {
                                            val next = (dragX.value + damped).coerceIn(-stageWidthPx * 1.15f, stageWidthPx * 0.95f)
                                            dragX.snapTo(next)
                                        }
                                    }
                                },
                            )
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    // 1. 左侧折扇底叶（若存在上一张，露出向左展开的扇叶，右滑时更有真实归位感）
                    if (safeIndex > 0) {
                        val prevItem = batch[safeIndex - 1]
                        val rightPull = (dragX.value / threshold).coerceIn(0f, 1f)
                        val leftAngle = -8.5f * (1f - rightPull * 0.55f)
                        val leftShiftX = with(density) { (-20f * (1f - rightPull * 0.5f)).dp.toPx() }
                        val leftShiftY = with(density) { (10f * (1f - rightPull * 0.5f)).dp.toPx() }
                        val leftScale = 0.91f + 0.05f * rightPull
                        Box(
                            modifier = Modifier
                                .size(width = cardWidthDp, height = cardHeightDp)
                                .graphicsLayer {
                                    cameraDistance = 14f * density.density
                                    transformOrigin = fanPivot
                                    translationX = leftShiftX
                                    translationY = leftShiftY
                                    rotationZ = leftAngle
                                    rotationY = 7f * (1f - rightPull)
                                    scaleX = leftScale
                                    scaleY = leftScale
                                    alpha = 0.72f + 0.22f * rightPull
                                }
                                .shadow(
                                    elevation = 14.dp,
                                    shape = RoundedCornerShape(22.dp),
                                    ambientColor = Color.Black.copy(alpha = 0.42f),
                                    spotColor = Color.Black.copy(alpha = 0.62f),
                                )
                                .clip(RoundedCornerShape(22.dp))
                                .background(cardSurface)
                                .border(
                                    1.2.dp,
                                    if (isDarkBg) Color.White.copy(alpha = 0.16f) else Color.Black.copy(alpha = 0.10f),
                                    RoundedCornerShape(22.dp),
                                ),
                        ) {
                            ReviewCardContentRouter(
                                style = cardStyle,
                                item = prevItem,
                                linkTitles = linkTitles,
                                profileNickname = profileNickname,
                                avatarBitmap = avatarBitmap,
                                isDarkCard = isDarkBg,
                                isReviewed = prevItem.note.reviewed || roundMarkedReviewed,
                            )
                        }
                    }

                    // 2. 右侧折扇扇形堆叠（depth = 3, 2, 1）+ 顶层主卡片（depth = 0）
                    val leftPull = (-dragX.value / threshold).coerceIn(0f, 1f)
                    listOf(3, 2, 1, 0).forEach { depth ->
                        val cardIdx = safeIndex + depth
                        if (cardIdx < batch.size) {
                            val item = batch[cardIdx]
                            val isTop = depth == 0
                            // 左滑时后方折扇叶片同步向正面收拢放大；右滑时保持折扇展开
                            val effDepth = if (isTop) 0f else (depth - leftPull).coerceAtLeast(0f)
                            val fanAngleZ = effDepth * 7.2f // 0°, +7.2°, +14.4°, +21.6° 折扇展开角
                            val fanShiftX = with(density) { (effDepth * 16f).dp.toPx() }
                            val fanShiftY = with(density) { (effDepth * 9f).dp.toPx() }
                            val fanScale = (1f - effDepth * 0.055f).coerceIn(0.80f, 1f)
                            val fanAlpha = (1f - effDepth * 0.14f).coerceIn(0.56f, 1f)
                            val cardElevation = (24 - depth * 4).coerceAtLeast(8).dp

                            Box(
                                modifier = Modifier
                                    .size(width = cardWidthDp, height = cardHeightDp)
                                    .graphicsLayer {
                                        cameraDistance = 14f * density.density
                                        transformOrigin = fanPivot
                                        scaleX = fanScale
                                        scaleY = fanScale
                                        alpha = fanAlpha
                                        if (isTop) {
                                            translationX = dragX.value
                                            // 拖动时沿折扇弧线轻微偏转与 3D 透视旋转
                                            rotationZ = (dragX.value / cardWidthPx) * 16f
                                            rotationY = -(dragX.value / cardWidthPx) * 20f
                                            translationY = abs(dragX.value / cardWidthPx) * 18f
                                        } else {
                                            translationX = fanShiftX
                                            translationY = fanShiftY
                                            rotationZ = fanAngleZ
                                            rotationY = -effDepth * 6.5f
                                        }
                                    }
                                    .shadow(
                                        elevation = cardElevation,
                                        shape = RoundedCornerShape(22.dp),
                                        ambientColor = Color.Black.copy(alpha = 0.45f),
                                        spotColor = Color.Black.copy(alpha = 0.68f),
                                    )
                                    .clip(RoundedCornerShape(22.dp))
                                    .background(cardSurface)
                                    .border(
                                        width = if (isTop) 1.4.dp else 1.1.dp,
                                        color = if (isDarkBg) {
                                            Color.White.copy(alpha = if (isTop) 0.24f else 0.14f)
                                        } else {
                                            Color.Black.copy(alpha = if (isTop) 0.12f else 0.08f)
                                        },
                                        shape = RoundedCornerShape(22.dp),
                                    ),
                            ) {
                                ReviewCardContentRouter(
                                    style = cardStyle,
                                    item = item,
                                    linkTitles = linkTitles,
                                    profileNickname = profileNickname,
                                    avatarBitmap = avatarBitmap,
                                    isDarkCard = isDarkBg,
                                    isReviewed = item.note.reviewed || roundMarkedReviewed,
                                )
                            }
                        }
                    }
                }
            }
        }

        // 底部控制栏
        if (batch.isNotEmpty()) {
            val currentItem = batch[safeIndex]
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WantTextButton(
                    onClick = {
                        if (!animating && safeIndex > 0) {
                            animating = true
                            scope.launch {
                                currentIndex = safeIndex - 1
                                dragX.snapTo(-900f)
                                dragX.animateTo(0f, spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow))
                                animating = false
                            }
                        }
                    },
                    enabled = safeIndex > 0 && !animating,
                ) { Text("上一张") }

                WantTextButton(
                    onClick = { onOpenNote(currentItem.note.id) },
                    modifier = Modifier.weight(1f),
                ) { Text("查看全文") }

                if (safeIndex < batch.lastIndex) {
                    WantButton(
                        onClick = {
                            if (!animating) {
                                animating = true
                                scope.launch {
                                    dragX.animateTo(-1000f, tween(240))
                                    currentIndex = safeIndex + 1
                                    dragX.snapTo(0f)
                                    animating = false
                                }
                            }
                        },
                        enabled = !animating,
                    ) { Text("下一张") }
                } else {
                    WantButton(
                        onClick = {
                            onMarkRoundReviewed()
                            onNextBatch()
                        },
                    ) { Text("再来一批") }
                }
            }
        }
    }
}

@Composable
private fun ReviewCardContentRouter(
    style: ReviewCardStyle,
    item: NoteWithDetails,
    linkTitles: Map<String, String>,
    profileNickname: String,
    avatarBitmap: Bitmap?,
    isDarkCard: Boolean,
    isReviewed: Boolean,
) {
    when (style) {
        ReviewCardStyle.MOMENTS -> ReviewMomentsCardBody(
            item = item,
            linkTitles = linkTitles,
            profileNickname = profileNickname,
            avatarBitmap = avatarBitmap,
            isDarkCard = isDarkCard,
            isReviewed = isReviewed,
        )
        ReviewCardStyle.STANDARD -> ReviewStandardCardBody(
            item = item,
            linkTitles = linkTitles,
            isDarkCard = isDarkCard,
            isReviewed = isReviewed,
        )
    }
}

@Composable
private fun ReviewMomentsCardBody(
    item: NoteWithDetails,
    linkTitles: Map<String, String>,
    profileNickname: String,
    avatarBitmap: Bitmap?,
    isDarkCard: Boolean,
    isReviewed: Boolean,
) {
    val displayName = profileNickname.trim().ifBlank { "想记用户" }
    val nicknameColor = if (isDarkCard) Color(0xFF7DA7D9) else Color(0xFF576B95)
    val fg = if (isDarkCard) Color(0xFFF3F4F6) else Color(0xFF1F2937)
    val sub = if (isDarkCard) Color(0xFF9CA3AF) else Color(0xFF6B7280)
    val images = remember(item.note.id, item.note.body, item.blocks) { extractMomentImages(item) }
    val excerpt = remember(item.note.id, item.note.body) { extractMomentsExcerpt(item.note.body, maxChars = 360) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(if (isDarkCard) Color(0xFF2B3245) else Color(0xFFF1F3F5)),
                contentAlignment = Alignment.Center,
            ) {
                if (avatarBitmap != null) {
                    Image(
                        bitmap = avatarBitmap.asImageBitmap(),
                        contentDescription = displayName,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                } else {
                    Icon(
                        imageVector = Icons.Outlined.Person,
                        contentDescription = displayName,
                        tint = sub,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = displayName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = nicknameColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    ReviewedBadgePill(isReviewed = isReviewed)
                }
                Text(
                    text = Dates.formatTimestamp(item.note.updatedAt),
                    style = MaterialTheme.typography.labelSmall,
                    color = sub,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        Spacer(modifier = Modifier.height(10.dp))
        if (item.note.title.isNotBlank()) {
            Text(
                text = item.note.title.trim(),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = fg,
                modifier = Modifier.padding(bottom = 5.dp),
            )
        }
        if (excerpt.isNotBlank()) {
            MarkdownText(
                text = excerpt,
                linkTitles = linkTitles,
                style = MaterialTheme.typography.bodyMedium,
                color = fg,
                renderInlineImages = false,
            )
        }
        if (images.isNotEmpty()) {
            Spacer(modifier = Modifier.height(8.dp))
            MomentsNineGrid(images = images)
        }
        TagChipRow(tags = item.tags, modifier = Modifier.padding(top = 8.dp), max = 4)
        if (item.note.locationName.isNotBlank()) {
            Row(
                modifier = Modifier.padding(top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.LocationOn,
                    contentDescription = "位置",
                    tint = nicknameColor,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = item.note.locationName,
                    style = MaterialTheme.typography.labelSmall,
                    color = nicknameColor,
                )
            }
        }
    }
}

@Composable
private fun ReviewStandardCardBody(
    item: NoteWithDetails,
    linkTitles: Map<String, String>,
    isDarkCard: Boolean,
    isReviewed: Boolean,
) {
    val fg = if (isDarkCard) Color(0xFFF3F4F6) else Color(0xFF1F2937)
    val sub = if (isDarkCard) Color(0xFF9CA3AF) else Color(0xFF6B7280)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = Dates.formatTimestamp(item.note.updatedAt),
                style = MaterialTheme.typography.labelSmall,
                color = sub,
            )
            ReviewedBadgePill(isReviewed = isReviewed)
        }
        Text(
            text = SearchText.displayTitle(item.note),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = fg,
        )
        TagChipRow(tags = item.tags, max = 4)
        val body = item.note.body.trim().take(900)
        if (body.isNotBlank()) {
            MarkdownText(
                text = body,
                linkTitles = linkTitles,
                style = MaterialTheme.typography.bodyMedium,
                color = fg,
                renderInlineImages = false,
            )
        }
    }
}

@Composable
private fun ReviewedBadgePill(isReviewed: Boolean) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(
                if (isReviewed) Color(0xFF2FA84F).copy(alpha = 0.18f)
                else MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
            )
            .padding(horizontal = 8.dp, vertical = 2.dp),
    ) {
        Text(
            text = if (isReviewed) "已回顾" else "未回顾",
            style = MaterialTheme.typography.labelSmall,
            color = if (isReviewed) Color(0xFF2FA84F) else MaterialTheme.colorScheme.primary,
        )
    }
}
