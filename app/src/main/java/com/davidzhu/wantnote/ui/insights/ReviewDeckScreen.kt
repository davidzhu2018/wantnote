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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Person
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
 * 0.21.2：独立全屏回顾页面。
 * - 支持切换卡片样式（朋友圈样式 / 标准卡片）与自定义背景色；
 * - 3D 堆叠卡片图集，支持左右滑动动态效果（左滑当前卡片飞出进入下一张，右滑前一张卡片从左侧动态滑入）；
 * - 滑到最后一张或点击「再来一批」时自动将本轮回顾笔记标为「已回顾」。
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
    var bgPreset by remember { mutableStateOf(REVIEW_BG_PRESETS[1]) } // 默认深邃星夜，突出 3D 立体层次
    var showStylePanel by remember { mutableStateOf(false) }

    var currentIndex by remember(batch) { mutableIntStateOf(0) }
    val safeIndex = currentIndex.coerceIn(0, (batch.size - 1).coerceAtLeast(0))

    // 卡片水平位移（用于顶层卡片左滑飞出 / 前一张卡片右滑飞入的动态效果）
    val dragX = remember { Animatable(0f) }
    var animating by remember { mutableStateOf(false) }

    // 朋友圈头像预加载
    val avatarBitmap by produceState<Bitmap?>(initialValue = null, profileAvatarPath) {
        value = if (profileAvatarPath.isBlank()) {
            null
        } else {
            withContext(Dispatchers.IO) { media.loadPreview(profileAvatarPath, maxSide = 256) }
        }
    }

    // 到达最后一张自动标记本轮「已回顾」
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
            Row(verticalAlignment = Alignment.CenterVertically) {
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
                    Text(
                        text = if (roundMarkedReviewed) "本轮已标记「已回顾」" else "左滑下一张 · 右滑回看上一张",
                        style = MaterialTheme.typography.labelSmall,
                        color = subFgColor,
                    )
                }
            }
            IconButton(onClick = { showStylePanel = !showStylePanel }) {
                Icon(
                    imageVector = Icons.Outlined.Palette,
                    contentDescription = "样式与背景",
                    tint = if (showStylePanel) MaterialTheme.colorScheme.primary else fgColor,
                )
            }
        }

        // 顶部进度条
        WantLinearProgressIndicator(
            progress = { if (batch.isEmpty()) 0f else (safeIndex + 1).toFloat() / batch.size.toFloat() },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
        )

        // 可折叠样式与背景色调整面板
        AnimatedVisibility(visible = showStylePanel) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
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

        // 中央 3D 堆叠卡片舞台
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 14.dp),
            contentAlignment = Alignment.Center,
        ) {
            val density = LocalDensity.current
            val widthPx = with(density) { maxWidth.toPx().coerceAtLeast(300f) }
            val swipeThreshold = widthPx * 0.28f

            fun goNext() {
                if (animating || safeIndex >= batch.lastIndex) return
                animating = true
                scope.launch {
                    dragX.animateTo(-widthPx * 1.25f, animationSpec = tween(durationMillis = 220))
                    currentIndex = (safeIndex + 1).coerceAtMost(batch.lastIndex)
                    dragX.snapTo(0f)
                    animating = false
                }
            }

            fun goPrev() {
                if (animating || safeIndex <= 0) return
                animating = true
                scope.launch {
                    // 先切换到前一张，并让前一张从屏幕左侧动态滑入回到前景（3D 翻回效果）
                    currentIndex = (safeIndex - 1).coerceAtLeast(0)
                    dragX.snapTo(-widthPx * 1.15f)
                    dragX.animateTo(
                        targetValue = 0f,
                        animationSpec = spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow),
                    )
                    animating = false
                }
            }

            if (batch.isEmpty()) {
                Text("当前没有可回顾的笔记", color = subFgColor)
            } else {
                val dragProgress = (abs(dragX.value) / swipeThreshold).coerceIn(0f, 1f)
                val visibleDepths = listOf(2, 1, 0)

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(safeIndex, batch.size, widthPx) {
                            detectHorizontalDragGestures(
                                onDragEnd = {
                                    if (animating) return@detectHorizontalDragGestures
                                    val dx = dragX.value
                                    when {
                                        dx < -swipeThreshold && safeIndex < batch.lastIndex -> goNext()
                                        dx > swipeThreshold && safeIndex > 0 -> goPrev()
                                        else -> scope.launch {
                                            dragX.animateTo(
                                                0f,
                                                animationSpec = spring(
                                                    dampingRatio = Spring.DampingRatioMediumBouncy,
                                                    stiffness = Spring.StiffnessMedium,
                                                ),
                                            )
                                        }
                                    }
                                },
                                onDragCancel = {
                                    if (!animating) {
                                        scope.launch { dragX.animateTo(0f) }
                                    }
                                },
                                onHorizontalDrag = { _, dragAmount ->
                                    if (!animating) {
                                        scope.launch {
                                            val next = (dragX.value + dragAmount).coerceIn(-widthPx * 1.2f, widthPx * 0.9f)
                                            dragX.snapTo(next)
                                        }
                                    }
                                },
                            )
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    visibleDepths.forEach { depth ->
                        val cardIdx = safeIndex + depth
                        if (cardIdx < batch.size) {
                            val item = batch[cardIdx]
                            val isTop = depth == 0
                            // 底层卡片随顶层滑动实时上浮、放大、提亮，产生真实 3D 堆叠纵深感
                            val effectiveDepth = if (isTop) 0f else (depth - dragProgress).coerceAtLeast(0f)
                            val cardScale = 1f - effectiveDepth * 0.058f
                            val cardTranslateY = with(density) { (effectiveDepth * 18f).dp.toPx() }
                            val cardAlpha = (1f - effectiveDepth * 0.18f).coerceIn(0.55f, 1f)
                            val cardRotationX = -effectiveDepth * 2.2f

                            val cardMod = Modifier
                                .fillMaxWidth()
                                .height(460.dp)
                                .graphicsLayer {
                                    cameraDistance = 16f * density.density
                                    scaleX = cardScale
                                    scaleY = cardScale
                                    alpha = cardAlpha
                                    if (isTop) {
                                        translationX = dragX.value
                                        rotationZ = (dragX.value / widthPx) * 14f
                                        rotationY = -(dragX.value / widthPx) * 18f
                                    } else {
                                        translationY = cardTranslateY
                                        rotationX = cardRotationX
                                    }
                                }
                                .shadow(
                                    elevation = (18 - depth * 4).coerceAtLeast(6).dp,
                                    shape = RoundedCornerShape(24.dp),
                                    ambientColor = Color.Black.copy(alpha = 0.35f),
                                    spotColor = Color.Black.copy(alpha = 0.50f),
                                )
                                .clip(RoundedCornerShape(24.dp))
                                .background(cardSurface)
                                .border(
                                    width = 1.dp,
                                    color = if (isDarkBg) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.08f),
                                    shape = RoundedCornerShape(24.dp),
                                )

                            Box(modifier = cardMod) {
                                when (cardStyle) {
                                    ReviewCardStyle.MOMENTS -> ReviewMomentsCardBody(
                                        item = item,
                                        linkTitles = linkTitles,
                                        profileNickname = profileNickname,
                                        avatarBitmap = avatarBitmap,
                                        isDarkCard = isDarkBg,
                                        isReviewed = item.note.reviewed || roundMarkedReviewed,
                                    )
                                    ReviewCardStyle.STANDARD -> ReviewStandardCardBody(
                                        item = item,
                                        linkTitles = linkTitles,
                                        isDarkCard = isDarkBg,
                                        isReviewed = item.note.reviewed || roundMarkedReviewed,
                                    )
                                }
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
                                dragX.animateTo(0f, spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow))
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
                                    dragX.animateTo(-1000f, tween(220))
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
    val excerpt = remember(item.note.id, item.note.body) { extractMomentsExcerpt(item.note.body, maxChars = 420) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(18.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(10.dp))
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
                        modifier = Modifier.size(26.dp),
                    )
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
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
        Spacer(modifier = Modifier.height(12.dp))
        if (item.note.title.isNotBlank()) {
            Text(
                text = item.note.title.trim(),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = fg,
                modifier = Modifier.padding(bottom = 6.dp),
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
            Spacer(modifier = Modifier.height(10.dp))
            MomentsNineGrid(images = images)
        }
        TagChipRow(tags = item.tags, modifier = Modifier.padding(top = 10.dp), max = 5)
        if (item.note.locationName.isNotBlank()) {
            Row(
                modifier = Modifier.padding(top = 8.dp),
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
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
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
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            color = fg,
        )
        TagChipRow(tags = item.tags, max = 5)
        val body = item.note.body.trim().take(1000)
        if (body.isNotBlank()) {
            MarkdownText(
                text = body,
                linkTitles = linkTitles,
                style = MaterialTheme.typography.bodyLarge,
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
