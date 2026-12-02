package com.davidzhu.wantnote.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material.icons.outlined.ViewList
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.davidzhu.wantnote.desktop.model.DesktopNote
import com.davidzhu.wantnote.desktop.model.DesktopNoteBox

/**
 * 第二段：笔记列表区域（纯白圆角卡片面板，仿参考截图布局）。
 */
@Composable
fun DesktopNoteListPane(
    scopeTitle: String,
    searchQuery: String,
    notes: List<DesktopNote>,
    boxes: List<DesktopNoteBox>,
    activeNoteId: String?,
    onSearchChange: (String) -> Unit,
    onSelectNote: (DesktopNote) -> Unit,
    onToggleStar: (DesktopNote) -> Unit,
) {
    val boxNameById = boxes.associate { it.id to it.name }
    val shape = RoundedCornerShape(12.dp)

    Column(
        modifier = Modifier
            .width(292.dp)
            .fillMaxHeight()
            .clip(shape)
            .background(DesktopPalette.PanelSurface)
            .border(0.8.dp, DesktopPalette.PanelBorder, shape),
    ) {
        // 顶部范围筛选栏
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = scopeTitle,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = DesktopPalette.TextPrimary,
                )
                Icon(
                    imageVector = Icons.Outlined.ExpandMore,
                    contentDescription = null,
                    tint = DesktopPalette.TextSecondary,
                    modifier = Modifier.size(16.dp),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(
                    imageVector = Icons.Outlined.ViewList,
                    contentDescription = "列表视图",
                    tint = DesktopPalette.TextSecondary,
                    modifier = Modifier.size(16.dp),
                )
                Icon(
                    imageVector = Icons.Outlined.SwapVert,
                    contentDescription = "排序",
                    tint = DesktopPalette.TextSecondary,
                    modifier = Modifier.size(16.dp),
                )
            }
        }

        // 浅灰圆角搜索栏
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .height(34.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(DesktopPalette.SearchSurface)
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Search,
                contentDescription = null,
                tint = DesktopPalette.TextMuted,
                modifier = Modifier.size(15.dp),
            )
            Box(modifier = Modifier.weight(1f)) {
                if (searchQuery.isEmpty()) {
                    Text("搜索", fontSize = 12.sp, color = DesktopPalette.TextMuted)
                }
                BasicTextField(
                    value = searchQuery,
                    onValueChange = onSearchChange,
                    singleLine = true,
                    textStyle = TextStyle(fontSize = 12.sp, color = DesktopPalette.TextPrimary),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // 笔记列表卡片流
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            items(notes, key = { it.id }) { note ->
                val selected = note.id == activeNoteId
                val boxLabel = boxNameById[note.boxId].orEmpty().ifBlank { "未分类" }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(9.dp))
                        .background(if (selected) DesktopPalette.ItemSelected else Color.Transparent)
                        .clickable { onSelectNote(note) }
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = note.title.ifBlank { "无标题笔记" },
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = DesktopPalette.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(
                            imageVector = if (note.starred) Icons.Outlined.Star else Icons.Outlined.StarBorder,
                            contentDescription = "星标",
                            tint = if (note.starred) DesktopPalette.TagAccent else DesktopPalette.TextMuted,
                            modifier = Modifier
                                .size(14.dp)
                                .clickable { onToggleStar(note) },
                        )
                        Text(
                            text = formatRelativeTime(note.updatedAt),
                            fontSize = 11.sp,
                            color = DesktopPalette.TextMuted,
                        )
                    }

                    Text(
                        text = note.summary.ifBlank {
                            note.body.replace("\n", " ").trim().ifBlank { "暂无正文内容" }
                        },
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = DesktopPalette.TextSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Folder,
                            contentDescription = null,
                            tint = DesktopPalette.TextMuted,
                            modifier = Modifier.size(12.dp),
                        )
                        Text(
                            text = boxLabel,
                            fontSize = 11.sp,
                            color = DesktopPalette.TextMuted,
                            maxLines = 1,
                        )
                        note.tags.take(3).forEach { tag ->
                            Text(
                                text = "#$tag",
                                fontSize = 11.sp,
                                color = DesktopPalette.TagAccent,
                                maxLines = 1,
                            )
                        }
                    }
                }
                if (!selected) {
                    HorizontalDivider(
                        color = DesktopPalette.Divider.copy(alpha = 0.7f),
                        modifier = Modifier.padding(horizontal = 10.dp),
                    )
                }
            }
        }
    }
}

private fun formatRelativeTime(ts: Long): String {
    if (ts <= 0L) return "刚刚"
    val diffMs = (System.currentTimeMillis() - ts).coerceAtLeast(0L)
    val mins = diffMs / 60_000L
    val hours = mins / 60L
    val days = hours / 24L
    return when {
        mins < 1L -> "刚刚"
        mins < 60L -> "${mins}分钟前"
        hours < 24L -> "${hours}小时前"
        else -> "${days}天前"
    }
}
