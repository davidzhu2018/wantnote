package com.davidzhu.wantnote.ui.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.rounded.Star
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import com.davidzhu.wantnote.ui.components.WantCheckbox
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.davidzhu.wantnote.data.BlockType
import com.davidzhu.wantnote.transfer.MarkdownCodec
import com.davidzhu.wantnote.ui.LocalMedia
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.material3.MaterialTheme
import com.davidzhu.wantnote.data.LiquidGlassSurfaceRole
import com.davidzhu.wantnote.data.UiStyle
import com.davidzhu.wantnote.ui.theme.LocalUiStyle
import com.davidzhu.wantnote.ui.components.liquidGlassSurface
import top.yukonga.miuix.kmp.basic.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.davidzhu.wantnote.data.Dates
import com.davidzhu.wantnote.data.HomeViewMode
import com.davidzhu.wantnote.data.NoteLink
import com.davidzhu.wantnote.data.NoteWithDetails
import com.davidzhu.wantnote.data.SearchText
import com.davidzhu.wantnote.ui.components.MarkdownText
import com.davidzhu.wantnote.ui.components.NoteMediaThumb
import com.davidzhu.wantnote.ui.components.BoxPatternBackground
import com.davidzhu.wantnote.ui.components.BoxPatternCatalog
import com.davidzhu.wantnote.ui.components.TagChipRow

/**
 * Raised 3D card chrome shared by every home view (grid cards, waterfall,
 * minimal list, timestamp list). Draws a real soft drop shadow below the
 * card plus a hairline top edge, so each note card reads as lifted off the
 * paper background instead of flat against it.
 */
private val NoteCardShape = RoundedCornerShape(20.dp)

@Composable
private fun Modifier.noteCardShadow(elevation: Int): Modifier {
    return shadow(
        elevation = elevation.dp,
        shape = NoteCardShape,
        clip = false,
        ambientColor = Color.Black.copy(alpha = 0.28f),
        spotColor = Color.Black.copy(alpha = 0.52f),
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NoteCard(
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
    elevation: Int = 11,
    backgroundPattern: String = "",
    multiSelectMode: Boolean = false,
    selected: Boolean = false,
    onToggleSelect: () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val isCoui = LocalUiStyle.current == UiStyle.COUI
    val shape = if (isCoui) RoundedCornerShape(24.dp) else NoteCardShape
    // MiuiX 保持高对比立体浮起；COUI 使用 ColorOS 17 纯净白/深灰凝光卡片与 24dp 大圆角。
    val liftedSurface = if (isCoui) {
        if (isDark) {
            lerp(MaterialTheme.colorScheme.surfaceVariant, Color.White, 0.06f)
        } else {
            lerp(MaterialTheme.colorScheme.surfaceVariant, Color.White, 0.78f)
        }
    } else if (isDark) {
        lerp(MaterialTheme.colorScheme.surfaceVariant, Color.White, 0.14f)
    } else {
        lerp(MaterialTheme.colorScheme.surfaceVariant, Color.White, 0.80f)
    }
    val cardElevation = maxOf(elevation, 13)
    val selectedBorder = if (multiSelectMode && selected) {
        Modifier.border(2.dp, MaterialTheme.colorScheme.primary, shape)
    } else {
        Modifier
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .liquidGlassSurface(
                shape = shape,
                role = LiquidGlassSurfaceRole.CARD,
                baseColor = liftedSurface,
                elevationOverride = cardElevation.dp,
                borderWidth = 1.3.dp,
            )
            .then(selectedBorder)
            .combinedClickable(
                onClick = { if (multiSelectMode) onToggleSelect() else onClick() },
                onLongClick = { if (multiSelectMode) onToggleSelect() else onLongClick() },
            ),
    ) {
        if (backgroundPattern.isNotBlank()) {
            BoxPatternBackground(
                pattern = backgroundPattern,
                shape = shape,
                modifier = Modifier.matchParentSize(),
            )
        }
        Column(modifier = Modifier.fillMaxWidth(), content = content)
        if (multiSelectMode) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.88f))
                    .padding(2.dp),
            ) {
                WantCheckbox(
                    checked = selected,
                    onCheckedChange = { onToggleSelect() },
                )
            }
        } else {
            // 0.37.9：卡片右上角显性「…」更多操作按钮，点击与长按一致唤出操作菜单
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 6.dp, end = 6.dp)
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.76f))
                    .clickable(onClick = onLongClick),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.MoreHoriz,
                    contentDescription = "更多操作",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun NoteStatusBadges(
    pinned: Boolean,
    starred: Boolean,
    modifier: Modifier = Modifier,
) {
    if (!pinned && !starred) return
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (pinned) {
            Icon(
                imageVector = Icons.Outlined.PushPin,
                contentDescription = "已置顶",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(14.dp),
            )
        }
        if (starred) {
            Icon(
                imageVector = Icons.Rounded.Star,
                contentDescription = "已星标",
                tint = Color(0xFFF59E0B),
                modifier = Modifier.size(15.dp),
            )
        }
    }
}

internal val LocalOnHomeImageClick = compositionLocalOf<(List<String>, Int) -> Unit> { { _, _ -> } }

@Composable
private fun HomeClickableMediaThumb(
    item: NoteWithDetails,
    media: com.davidzhu.wantnote.data.NoteBlock?,
    modifier: Modifier = Modifier,
    corner: androidx.compose.ui.unit.Dp = 8.dp,
    compact: Boolean = false,
) {
    val onClickImage = LocalOnHomeImageClick.current
    NoteMediaThumb(
        media = media,
        modifier = modifier,
        corner = corner,
        compact = compact,
        onImageClick = {
            val imgs = collectNoteImages(item)
            if (imgs.isNotEmpty()) {
                val idx = media?.mediaPath?.let { p -> imgs.indexOf(p).takeIf { it >= 0 } } ?: 0
                onClickImage(imgs, idx)
            }
        },
    )
}

private fun collectNoteImages(item: NoteWithDetails): List<String> {
    val out = LinkedHashSet<String>()
    item.galleryImagePaths
        .forEach { if (it.isNotBlank()) out += it }
    item.blocks
        .filter { it.blockType == com.davidzhu.wantnote.data.BlockType.IMAGE && it.mediaPath.isNotBlank() }
        .forEach { out += it.mediaPath }
    return out.toList()
}

@Composable
fun NoteCollection(
    items: List<NoteWithDetails>,
    viewMode: HomeViewMode,
    onOpenNote: (String) -> Unit,
    onLongPressNote: (String) -> Unit = {},
    modifier: Modifier = Modifier,
    emptyText: String? = null,
    links: List<NoteLink> = emptyList(),
    profileNickname: String = "",
    profileAvatarPath: String = "",
    multiSelectMode: Boolean = false,
    selectedIds: Set<String> = emptySet(),
    onToggleSelect: (String) -> Unit = {},
    externalHasMore: Boolean? = null,
    externalTotalCount: Int? = null,
    onExternalLoadMore: (() -> Unit)? = null,
    onClickImage: (List<String>, Int) -> Unit = { _, _ -> },
) {
    if (items.isEmpty()) {
        if (emptyText != null) {
            Text(
                text = emptyText,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 24.dp),
            )
        }
        return
    }
    val ordered = if (onExternalLoadMore != null) {
        items // SQLite 已按 pinned DESC, updatedAt DESC 排好序，跳过主线程重排
    } else {
        remember(items) {
            items.sortedWith(compareByDescending<NoteWithDetails> { it.note.pinned }.thenByDescending { it.note.updatedAt })
        }
    }
    val pageSize = 50
    var loadedCount by remember(viewMode) { mutableIntStateOf(pageSize) }
    val visibleItems = if (onExternalLoadMore != null) {
        ordered
    } else {
        remember(ordered, loadedCount) {
            ordered.take(loadedCount.coerceAtMost(ordered.size))
        }
    }
    val effectiveTotal = externalTotalCount ?: ordered.size
    val hasMore = externalHasMore ?: (visibleItems.size < ordered.size)
    val loadMore: () -> Unit = onExternalLoadMore ?: {
        if (loadedCount < ordered.size) {
            loadedCount = (loadedCount + pageSize).coerceAtMost(ordered.size)
        }
    }
    CompositionLocalProvider(
        LocalOnHomeImageClick provides if (multiSelectMode) ({ _, _ -> }) else onClickImage,
    ) {
        when (viewMode) {
            HomeViewMode.CARD -> CardView(visibleItems, effectiveTotal, hasMore, loadMore, onOpenNote, onLongPressNote, links, multiSelectMode, selectedIds, onToggleSelect, modifier)
            HomeViewMode.WATERFALL -> WaterfallView(visibleItems, effectiveTotal, hasMore, loadMore, onOpenNote, onLongPressNote, links, multiSelectMode, selectedIds, onToggleSelect, modifier)
            HomeViewMode.MINIMAL -> MinimalView(visibleItems, effectiveTotal, hasMore, loadMore, onOpenNote, onLongPressNote, links, multiSelectMode, selectedIds, onToggleSelect, modifier)
            HomeViewMode.TIMESTAMP -> TimestampView(visibleItems, effectiveTotal, hasMore, loadMore, onOpenNote, onLongPressNote, links, multiSelectMode, selectedIds, onToggleSelect, modifier)
            HomeViewMode.MOMENTS -> MomentsView(
                items = visibleItems,
                totalCount = effectiveTotal,
                hasMore = hasMore,
                onLoadMore = loadMore,
                onOpenNote = onOpenNote,
                onLongPressNote = onLongPressNote,
                links = links,
                profileNickname = profileNickname,
                profileAvatarPath = profileAvatarPath,
                multiSelectMode = multiSelectMode,
                selectedIds = selectedIds,
                onToggleSelect = onToggleSelect,
                modifier = modifier,
            )
        }
    }
}

/**
 * Card footer showing this note's relations from the SAME ID-based
 * `note_links` data the 图谱 tab uses. `→` marks outgoing links, `←`
 * incoming ones; tapping navigates straight to the other note. Links whose
 * other endpoint no longer resolves (deleted before the FK cascade ran) are
 * skipped instead of crashing or navigating nowhere.
 */
@Composable
private fun NoteLinkFooter(
    noteId: String,
    links: List<NoteLink>,
    linkTitles: Map<String, String>,
    onOpenNote: (String) -> Unit,
) {
    if (links.isEmpty()) return
    val outgoing = remember(noteId, links) { links.filter { it.sourceNoteId == noteId } }
    val incoming = remember(noteId, links) { links.filter { it.targetNoteId == noteId } }
    if (outgoing.isEmpty() && incoming.isEmpty()) return
    Column(
        modifier = Modifier.padding(top = 6.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        outgoing.forEach { link ->
            val title = linkTitles[link.targetNoteId] ?: return@forEach
            FooterLink(arrow = "→", title = title) { onOpenNote(link.targetNoteId) }
        }
        incoming.forEach { link ->
            val title = linkTitles[link.sourceNoteId] ?: return@forEach
            FooterLink(arrow = "←", title = title) { onOpenNote(link.sourceNoteId) }
        }
    }
}

@Composable
private fun FooterLink(arrow: String, title: String, onClick: () -> Unit) {
    Text(
        text = "$arrow $title",
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 2.dp),
    )
}


@Composable
private fun PreviewText(
    text: String,
    linkTitles: Map<String, String>,
    maxLines: Int,
    modifier: Modifier = Modifier,
) {
    if (text.isBlank()) return
    MarkdownText(
        text = text,
        linkTitles = linkTitles,
        maxLines = maxLines,
        modifier = modifier,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        renderInlineImages = false,
    )
}

@Composable
private fun CardView(items: List<NoteWithDetails>, totalCount: Int, hasMore: Boolean, onLoadMore: () -> Unit, onOpenNote: (String) -> Unit, onLongPressNote: (String) -> Unit, links: List<NoteLink>, multiSelectMode: Boolean = false, selectedIds: Set<String> = emptySet(), onToggleSelect: (String) -> Unit = {}, modifier: Modifier = Modifier) {
    val gridState = rememberLazyGridState()
    val currentLoadMore by rememberUpdatedState(onLoadMore)
    val currentItemCount by rememberUpdatedState(items.size)
    val currentHasMore by rememberUpdatedState(hasMore)
    LaunchedEffect(gridState) {
        snapshotFlow { gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .distinctUntilChanged()
            .collect { last -> if (currentHasMore && currentItemCount > 0 && last >= currentItemCount - 8) currentLoadMore() }
    }
    val linkTitles = remember(items) { items.associate { it.note.id to SearchText.displayTitle(it.note) } }
    LazyVerticalGrid(
        state = gridState,
        columns = GridCells.Fixed(2),
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 14.dp, top = 10.dp, end = 14.dp, bottom = if (multiSelectMode) 104.dp else 28.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(items, key = { it.note.id }) { item ->
            NoteCard(onClick = { onOpenNote(item.note.id) }, onLongClick = { onLongPressNote(item.note.id) }, elevation = 8, backgroundPattern = BoxPatternCatalog.resolveEffectivePattern(item.note.backgroundPattern, item.noteBox?.backgroundPattern.orEmpty()), multiSelectMode = multiSelectMode, selected = item.note.id in selectedIds, onToggleSelect = { onToggleSelect(item.note.id) }) {
                val galleryImages = item.galleryImagePaths.take(9)
                if (galleryImages.isNotEmpty()) {
                    Box(modifier = Modifier.padding(start = 10.dp, top = 10.dp, end = 10.dp)) {
                        MomentsNineGrid(images = galleryImages)
                    }
                } else {
                    val media = item.firstMedia
                    if (media != null) {
                        HomeClickableMediaThumb(
                            item = item,
                            media = media,
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(4f / 3f),
                            corner = 0.dp,
                        )
                    }
                }
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = SearchText.displayTitle(item.note),
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        NoteStatusBadges(pinned = item.note.pinned, starred = item.note.starred)
                        if (!multiSelectMode) Spacer(modifier = Modifier.width(30.dp))
                    }
                    val preview = remember(item.note.id, item.note.updatedAt) { SearchText.previewMarkdown(item.note) }
                    PreviewText(
                        text = preview,
                        linkTitles = linkTitles,
                        maxLines = 5,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                    TagChipRow(tags = item.tags, modifier = Modifier.padding(top = 8.dp), max = 3)
                    Text(
                        text = Dates.formatTime(item.note.updatedAt),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    NoteLinkFooter(
                        noteId = item.note.id,
                        links = links,
                        linkTitles = linkTitles,
                        onOpenNote = onOpenNote,
                    )
                }
            }
        }
        if (hasMore) {
            item(key = "load-more-card", span = { GridItemSpan(maxLineSpan) }) {
                LazyLoadFooter(loaded = items.size, total = totalCount, onClick = onLoadMore)
            }
        }
    }
}

@Composable
private fun LazyLoadFooter(loaded: Int, total: Int, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = if (total > loaded) "已加载 $loaded / $total 篇，继续上滑或点击加载更多…" else "已加载 $loaded 篇，继续上滑或点击加载更多…",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun WaterfallView(items: List<NoteWithDetails>, totalCount: Int, hasMore: Boolean, onLoadMore: () -> Unit, onOpenNote: (String) -> Unit, onLongPressNote: (String) -> Unit, links: List<NoteLink>, multiSelectMode: Boolean = false, selectedIds: Set<String> = emptySet(), onToggleSelect: (String) -> Unit = {}, modifier: Modifier = Modifier) {
    val staggeredState = rememberLazyStaggeredGridState()
    val currentLoadMore by rememberUpdatedState(onLoadMore)
    val currentItemCount by rememberUpdatedState(items.size)
    val currentHasMore by rememberUpdatedState(hasMore)
    LaunchedEffect(staggeredState) {
        snapshotFlow { staggeredState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .distinctUntilChanged()
            .collect { last -> if (currentHasMore && currentItemCount > 0 && last >= currentItemCount - 8) currentLoadMore() }
    }
    val linkTitles = remember(items) { items.associate { it.note.id to SearchText.displayTitle(it.note) } }
    LazyVerticalStaggeredGrid(
        state = staggeredState,
        columns = StaggeredGridCells.Fixed(2),
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 14.dp, top = 10.dp, end = 14.dp, bottom = if (multiSelectMode) 104.dp else 28.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalItemSpacing = 12.dp,
    ) {
        items(items, key = { it.note.id }) { item ->
            val preview = remember(item.note.id, item.note.updatedAt) { SearchText.previewMarkdown(item.note) }
            val maxLines = when {
                preview.length > 120 -> 8
                preview.length > 60 -> 5
                preview.length > 20 -> 3
                else -> 2
            }
            NoteCard(onClick = { onOpenNote(item.note.id) }, onLongClick = { onLongPressNote(item.note.id) }, elevation = 8, backgroundPattern = BoxPatternCatalog.resolveEffectivePattern(item.note.backgroundPattern, item.noteBox?.backgroundPattern.orEmpty()), multiSelectMode = multiSelectMode, selected = item.note.id in selectedIds, onToggleSelect = { onToggleSelect(item.note.id) }) {
                val galleryImages = item.galleryImagePaths.take(9)
                if (galleryImages.isNotEmpty()) {
                    Box(modifier = Modifier.padding(start = 8.dp, top = 8.dp, end = 8.dp)) {
                        MomentsNineGrid(images = galleryImages)
                    }
                } else {
                    val media = item.firstMedia
                    if (media != null) {
                        val ratio = if (media.blockType.name == "VIDEO") 16f / 9f else 1f
                        HomeClickableMediaThumb(
                            item = item,
                            media = media,
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(ratio),
                            corner = 0.dp,
                        )
                    }
                }
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = SearchText.displayTitle(item.note),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        NoteStatusBadges(pinned = item.note.pinned, starred = item.note.starred)
                        if (!multiSelectMode) Spacer(modifier = Modifier.width(30.dp))
                    }
                    PreviewText(
                        text = preview,
                        linkTitles = linkTitles,
                        maxLines = maxLines,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                    TagChipRow(tags = item.tags, modifier = Modifier.padding(top = 8.dp), max = 3)
                    Text(
                        text = Dates.formatTime(item.note.updatedAt),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    NoteLinkFooter(
                        noteId = item.note.id,
                        links = links,
                        linkTitles = linkTitles,
                        onOpenNote = onOpenNote,
                    )
                }
            }
        }
        if (hasMore) {
            item(key = "load-more-waterfall", span = StaggeredGridItemSpan.FullLine) {
                LazyLoadFooter(loaded = items.size, total = totalCount, onClick = onLoadMore)
            }
        }
    }
}

@Composable
private fun MinimalView(items: List<NoteWithDetails>, totalCount: Int, hasMore: Boolean, onLoadMore: () -> Unit, onOpenNote: (String) -> Unit, onLongPressNote: (String) -> Unit, links: List<NoteLink>, multiSelectMode: Boolean = false, selectedIds: Set<String> = emptySet(), onToggleSelect: (String) -> Unit = {}, modifier: Modifier = Modifier) {
    val listState = rememberLazyListState()
    val currentLoadMore by rememberUpdatedState(onLoadMore)
    val currentItemCount by rememberUpdatedState(items.size)
    val currentHasMore by rememberUpdatedState(hasMore)
    LaunchedEffect(listState) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .distinctUntilChanged()
            .collect { last -> if (currentHasMore && currentItemCount > 0 && last >= currentItemCount - 8) currentLoadMore() }
    }
    val linkTitles = remember(items) { items.associate { it.note.id to SearchText.displayTitle(it.note) } }
    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 12.dp, top = 6.dp, end = 12.dp, bottom = if (multiSelectMode) 104.dp else 28.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(items, key = { it.note.id }) { item ->
            NoteCard(onClick = { onOpenNote(item.note.id) }, onLongClick = { onLongPressNote(item.note.id) }, elevation = 5, backgroundPattern = BoxPatternCatalog.resolveEffectivePattern(item.note.backgroundPattern, item.noteBox?.backgroundPattern.orEmpty()), multiSelectMode = multiSelectMode, selected = item.note.id in selectedIds, onToggleSelect = { onToggleSelect(item.note.id) }) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val media = item.firstMedia
                    if (media != null) {
                        HomeClickableMediaThumb(
                            item = item,
                            media = media,
                            modifier = Modifier
                                .padding(end = 12.dp)
                                .size(40.dp),
                            compact = true,
                            corner = 6.dp,
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = SearchText.displayTitle(item.note),
                                style = MaterialTheme.typography.bodyLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            NoteStatusBadges(pinned = item.note.pinned, starred = item.note.starred)
                            if (!multiSelectMode) Spacer(modifier = Modifier.width(30.dp))
                        }
                        TagChipRow(tags = item.tags, max = 2)
                        NoteLinkFooter(
                            noteId = item.note.id,
                            links = links,
                            linkTitles = linkTitles,
                            onOpenNote = onOpenNote,
                        )
                    }
                    Text(
                        text = Dates.formatTime(item.note.updatedAt),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 12.dp),
                    )
                }
            }
        }
        if (hasMore) {
            item(key = "load-more-minimal") {
                LazyLoadFooter(loaded = items.size, total = totalCount, onClick = onLoadMore)
            }
        }
    }
}

@Composable
private fun TimestampView(
    items: List<NoteWithDetails>,
    totalCount: Int,
    hasMore: Boolean,
    onLoadMore: () -> Unit,
    onOpenNote: (String) -> Unit,
    onLongPressNote: (String) -> Unit,
    links: List<NoteLink>,
    multiSelectMode: Boolean = false,
    selectedIds: Set<String> = emptySet(),
    onToggleSelect: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val linkTitles = remember(items) { items.associate { it.note.id to SearchText.displayTitle(it.note) } }
    val pinnedNotes = items.filter { it.note.pinned }
    val normalNotes = items.filter { !it.note.pinned }
    val grouped = normalNotes.groupBy { Dates.dayKey(it.note.updatedAt) }
    val keys = grouped.keys.toList()
    val listState = rememberLazyListState()
    val currentLoadMore by rememberUpdatedState(onLoadMore)
    val currentHasMore by rememberUpdatedState(hasMore)
    LaunchedEffect(listState) {
        snapshotFlow {
            val totalRendered = listState.layoutInfo.totalItemsCount
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            last to totalRendered
        }.distinctUntilChanged().collect { (last, totalRendered) ->
            if (currentHasMore && totalRendered > 0 && last >= totalRendered - 8) currentLoadMore()
        }
    }
    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 12.dp, top = 6.dp, end = 12.dp, bottom = if (multiSelectMode) 104.dp else 28.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (pinnedNotes.isNotEmpty()) {
            item(key = "header-pinned") {
                Text(
                    text = "置顶",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
                )
            }
            items(pinnedNotes, key = { it.note.id }) { item ->
                TimestampNoteRow(item, linkTitles, links, onOpenNote, onLongPressNote, multiSelectMode, item.note.id in selectedIds) { onToggleSelect(item.note.id) }
            }
        }
        keys.forEach { key ->
            val dayNotes = grouped[key].orEmpty()
            val firstDayNote = dayNotes.firstOrNull() ?: return@forEach
            val dayLabel = Dates.formatDay(firstDayNote.note.updatedAt)
            item(key = "header-$key") {
                Text(
                    text = dayLabel,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
                )
            }
            items(dayNotes, key = { it.note.id }) { item ->
                TimestampNoteRow(item, linkTitles, links, onOpenNote, onLongPressNote, multiSelectMode, item.note.id in selectedIds) { onToggleSelect(item.note.id) }
            }
        }
        if (hasMore) {
            item(key = "load-more-ts") {
                LazyLoadFooter(loaded = items.size, total = totalCount, onClick = onLoadMore)
            }
        }
    }
}

@Composable
private fun TimestampNoteRow(
    item: NoteWithDetails,
    linkTitles: Map<String, String>,
    links: List<NoteLink>,
    onOpenNote: (String) -> Unit,
    onLongPressNote: (String) -> Unit,
    multiSelectMode: Boolean,
    selected: Boolean,
    onToggleSelect: () -> Unit,
) {
    NoteCard(
        onClick = { onOpenNote(item.note.id) },
        onLongClick = { onLongPressNote(item.note.id) },
        elevation = 5,
        backgroundPattern = BoxPatternCatalog.resolveEffectivePattern(item.note.backgroundPattern, item.noteBox?.backgroundPattern.orEmpty()),
        multiSelectMode = multiSelectMode,
        selected = selected,
        onToggleSelect = onToggleSelect,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            val galleryImages = item.galleryImagePaths.take(9)
            val media = item.firstMedia
            if (galleryImages.isEmpty() && media != null) {
                HomeClickableMediaThumb(
                            item = item,
                    media = media,
                    modifier = Modifier
                        .padding(end = 12.dp, top = 4.dp)
                        .size(56.dp),
                    corner = 6.dp,
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = Dates.formatTimestamp(item.note.updatedAt),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    NoteStatusBadges(pinned = item.note.pinned, starred = item.note.starred)
                    if (!multiSelectMode) Spacer(modifier = Modifier.width(30.dp))
                }
                Text(
                    text = SearchText.displayTitle(item.note),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
                val preview = remember(item.note.id, item.note.updatedAt) { SearchText.previewMarkdown(item.note) }
                PreviewText(
                    text = preview,
                    linkTitles = linkTitles,
                    maxLines = 2,
                )
                if (galleryImages.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    MomentsNineGrid(images = galleryImages)
                }
                TagChipRow(tags = item.tags, modifier = Modifier.padding(top = 6.dp), max = 3)
                NoteLinkFooter(
                    noteId = item.note.id,
                    links = links,
                    linkTitles = linkTitles,
                    onOpenNote = onOpenNote,
                )
            }
        }
    }
}


/**
 * 0.17.2：仿微信朋友圈视图。
 * 展示用户头像、昵称、正文前 200 字、最多 9 张图片九宫格以及发布时间。
 */
@Composable
private fun MomentsView(
    items: List<NoteWithDetails>,
    totalCount: Int,
    hasMore: Boolean,
    onLoadMore: () -> Unit,
    onOpenNote: (String) -> Unit,
    onLongPressNote: (String) -> Unit,
    links: List<NoteLink>,
    profileNickname: String,
    profileAvatarPath: String,
    multiSelectMode: Boolean = false,
    selectedIds: Set<String> = emptySet(),
    onToggleSelect: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val media = LocalMedia.current
    val linkTitles = remember(items) { items.associate { it.note.id to SearchText.displayTitle(it.note) } }
    val displayName = profileNickname.trim().ifBlank { "想记用户" }
    val avatarBitmap by produceState<Bitmap?>(initialValue = null, profileAvatarPath) {
        value = if (profileAvatarPath.isBlank()) {
            null
        } else {
            try {
                withContext(Dispatchers.IO) { media.loadPreview(profileAvatarPath, maxSide = 256) }
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                null
            }
        }
    }
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val nicknameColor = if (isDark) Color(0xFF7DA7D9) else Color(0xFF576B95)

    val listState = rememberLazyListState()
    val currentLoadMore by rememberUpdatedState(onLoadMore)
    val currentItemCount by rememberUpdatedState(items.size)
    val currentHasMore by rememberUpdatedState(hasMore)
    LaunchedEffect(listState) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .distinctUntilChanged()
            .collect { last -> if (currentHasMore && currentItemCount > 0 && last >= currentItemCount - 8) currentLoadMore() }
    }
    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 14.dp, top = 8.dp, end = 14.dp, bottom = if (multiSelectMode) 104.dp else 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(items, key = { it.note.id }) { item ->
            val clippedAuthor = remember(item.note.id, item.note.body) {
                com.davidzhu.wantnote.transfer.ClippedAuthorMeta.parse(item.note.body)
            }
            val cardDisplayName = clippedAuthor?.name?.takeIf { it.isNotBlank() } ?: displayName
            val cardAvatarPath = clippedAuthor?.avatarPath?.takeIf { it.isNotBlank() }
            val cardAuthorBitmap by produceState<Bitmap?>(initialValue = null, cardAvatarPath) {
                value = if (cardAvatarPath.isNullOrBlank()) {
                    null
                } else {
                    try {
                        withContext(Dispatchers.IO) { media.loadPreview(cardAvatarPath, maxSide = 256) }
                    } catch (t: Throwable) {
                        if (t is kotlinx.coroutines.CancellationException) throw t
                        null
                    }
                }
            }
            val images = remember(item.note.id, item.note.body, item.blocks) {
                extractMomentImages(item)
            }
            val bodyExcerpt = remember(item.note.id, item.note.title, item.note.body) {
                extractMomentsExcerpt(item.note.body, maxChars = 200)
            }
            NoteCard(
                onClick = { onOpenNote(item.note.id) },
                onLongClick = { onLongPressNote(item.note.id) },
                elevation = 7,
                backgroundPattern = BoxPatternCatalog.resolveEffectivePattern(item.note.backgroundPattern, item.noteBox?.backgroundPattern.orEmpty()),
                multiSelectMode = multiSelectMode,
                selected = item.note.id in selectedIds,
                onToggleSelect = { onToggleSelect(item.note.id) },
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    // 左侧用户/剪藏作者头像（圆角方形，仿微信朋友圈）
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                        contentAlignment = Alignment.Center,
                    ) {
                        val bmp = (cardAuthorBitmap ?: avatarBitmap)?.takeIf { !it.isRecycled }
                        if (bmp != null) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = cardDisplayName,
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Outlined.Person,
                                contentDescription = cardDisplayName,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(26.dp),
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = cardDisplayName,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = nicknameColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            NoteStatusBadges(pinned = item.note.pinned, starred = item.note.starred)
                            if (!multiSelectMode) Spacer(modifier = Modifier.width(30.dp))
                        }
                        if (item.note.title.isNotBlank()) {
                            Text(
                                text = item.note.title.trim(),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(top = 4.dp),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (bodyExcerpt.isNotBlank()) {
                            MarkdownText(
                                text = bodyExcerpt,
                                linkTitles = linkTitles,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                renderInlineImages = false,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                        if (images.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(8.dp))
                            MomentsNineGrid(images = images)
                        }
                        val videoBlock = item.firstVideoBlock
                        if (videoBlock != null) {
                            Spacer(modifier = Modifier.height(8.dp))
                            HomeClickableMediaThumb(
                            item = item,
                                media = videoBlock,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(160.dp)
                                    .clip(RoundedCornerShape(10.dp)),
                            )
                        }
                        val audioBlock = item.firstAudioBlock
                        if (audioBlock != null) {
                            Spacer(modifier = Modifier.height(8.dp))
                            HomeClickableMediaThumb(
                            item = item,
                                media = audioBlock,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(68.dp)
                                    .clip(RoundedCornerShape(10.dp)),
                            )
                        }
                        TagChipRow(tags = item.tags, modifier = Modifier.padding(top = 8.dp), max = 3)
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
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        Text(
                            text = Dates.formatTimestamp(
                                if (item.note.createdAt > 0L) item.note.createdAt else item.note.updatedAt,
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                        NoteLinkFooter(
                            noteId = item.note.id,
                            links = links,
                            linkTitles = linkTitles,
                            onOpenNote = onOpenNote,
                        )
                    }
                }
            }
        }
        if (hasMore) {
            item(key = "load-more-moments") {
                LazyLoadFooter(loaded = items.size, total = totalCount, onClick = onLoadMore)
            }
        }
    }
}

/** 从块列表与正文 Markdown / HTML `<img>` 中提取最多 9 张图片路径或 URL。 */
internal fun extractMomentImages(item: NoteWithDetails): List<String> {
    val result = LinkedHashSet<String>()
    item.galleryImagePaths.forEach { result += it }
    item.blocks
        .filter { it.blockType == BlockType.IMAGE && it.mediaPath.isNotBlank() }
        .forEach { result += it.mediaPath.trim() }
    val mdImgRegex = Regex("""!\[[^\]]*]\(([^)\s]+)[^)]*\)""")
    mdImgRegex.findAll(item.note.body).forEach { m ->
        val url = m.groupValues[1].trim()
        if (url.isNotEmpty()) result += url
    }
    val htmlImgRegex = Regex("""(?i)<img\b([^>]*)>""")
    htmlImgRegex.findAll(item.note.body).forEach { m ->
        val url = MarkdownCodec.extractHtmlAttr(m.groupValues[1], "src").orEmpty().trim()
        if (url.isNotEmpty()) result += url
    }
    return result.take(9)
}

/** 提取正文前 200 字（剥离图片源码与块级前缀，保留可读文字）。 */
internal fun extractMomentsExcerpt(body: String, maxChars: Int = 200): String {
    val withoutMeta = com.davidzhu.wantnote.transfer.ClippedAuthorMeta.stripMarker(body)
    val withoutGallery = withoutMeta.replace(Regex("(?s)```gallery\\b.*?```"), "")
    val cleaned = withoutGallery.trim().lineSequence()
        .map { line ->
            var text = line.trim()
            text = text.removePrefix("[x] ").removePrefix("[ ] ")
            text = text.replace(Regex("""^#{1,6}\s+"""), "")
            text = text.replace(Regex("""^>\s?"""), "")
            text = text.replace(Regex("""^```.*$"""), "")
            text = text.replace(Regex("""^~~~.*$"""), "")
            text = text.replace(Regex("""^[-*+]\s+"""), "")
            text = text.replace(Regex("""^\d+[.)]\s+"""), "")
            text = text.replace(Regex("""^---+$"""), "")
            SearchText.stripImagesForPreview(text)
        }
        .filter { it.isNotBlank() }
        .joinToString("\n")
    return if (cleaned.length > maxChars) cleaned.take(maxChars) + "…" else cleaned
}

@Composable
internal fun MomentsNineGrid(images: List<String>) {
    val onClickImage = LocalOnHomeImageClick.current
    if (images.size == 1) {
        MomentImageTile(
            path = images.first(),
            onClick = { onClickImage(images, 0) },
            modifier = Modifier
                .fillMaxWidth(0.72f)
                .aspectRatio(4f / 3f),
        )
        return
    }
    val cols = if (images.size == 4) 2 else 3
    val rows = images.chunked(cols)
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        rows.forEachIndexed { rowIdx, row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                row.forEachIndexed { colIdx, path ->
                    val globalIdx = rowIdx * cols + colIdx
                    MomentImageTile(
                        path = path,
                        onClick = { onClickImage(images, globalIdx) },
                        modifier = Modifier
                            .weight(1f)
                            .aspectRatio(1f),
                    )
                }
                repeat(cols - row.size) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun MomentImageTile(path: String, onClick: (() -> Unit)? = null, modifier: Modifier = Modifier) {
    val media = LocalMedia.current
    val bitmap by produceState<Bitmap?>(initialValue = null, path) {
        value = try {
            withContext(Dispatchers.IO) { media.loadPreview(path, maxSide = 720) }
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            null
        }
    }
    val bmp = bitmap?.takeIf { !it.isRecycled }
    if (bmp != null) {
        Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = "笔记图片",
            modifier = modifier.clip(RoundedCornerShape(6.dp)).then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
            contentScale = ContentScale.Crop,
        )
    } else {
        Box(
            modifier = modifier
                .clip(RoundedCornerShape(6.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "图片",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
