package com.davidzhu.wantnote.desktop.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.outlined.Label
import androidx.compose.material.icons.outlined.PermMedia
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.davidzhu.wantnote.desktop.model.DesktopNoteBox

enum class SidebarNavSection(val label: String) {
    ALL_NOTES("笔记"),
    INBOX("收件箱"),
    CALENDAR("日历"),
    BOXES("卡片盒"),
    TAGS("标签"),
    INSIGHTS("洞察"),
    ATTACHMENTS("附件管理"),
    CLIPPER("剪藏管理"),
}

/**
 * 第一段：左侧导航边栏（支持展开 206dp ↔ 缩小为窄图标栏 56dp）。
 */
@Composable
fun DesktopLeftSidebar(
    collapsed: Boolean,
    activeSection: SidebarNavSection,
    selectedBoxId: String?,
    boxes: List<DesktopNoteBox>,
    onSelectSection: (SidebarNavSection) -> Unit,
    onSelectBox: (String) -> Unit,
    onOpenSettings: () -> Unit,
) {
    var pinnedExpanded by remember { mutableStateOf(true) }
    val width = if (collapsed) 54.dp else 206.dp

    Column(
        modifier = Modifier
            .width(width)
            .fillMaxHeight()
            .animateContentSize()
            .padding(start = 6.dp, end = 4.dp, bottom = 8.dp),
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            SidebarNavItem(
                icon = Icons.Outlined.Description,
                label = "笔记",
                collapsed = collapsed,
                selected = activeSection == SidebarNavSection.ALL_NOTES && selectedBoxId == null,
                onClick = { onSelectSection(SidebarNavSection.ALL_NOTES) },
            )
            SidebarNavItem(
                icon = Icons.Outlined.Inbox,
                label = "收件箱",
                collapsed = collapsed,
                selected = activeSection == SidebarNavSection.INBOX,
                onClick = { onSelectSection(SidebarNavSection.INBOX) },
            )
            SidebarNavItem(
                icon = Icons.Outlined.CalendarMonth,
                label = "日历",
                collapsed = collapsed,
                selected = activeSection == SidebarNavSection.CALENDAR,
                onClick = { onSelectSection(SidebarNavSection.CALENDAR) },
            )

            Spacer(modifier = Modifier.height(10.dp))

            // 置顶卡片盒分组
            val pinnedBoxes = boxes.filter { it.pinned }.ifEmpty { boxes.take(4) }
            if (!collapsed && pinnedBoxes.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { pinnedExpanded = !pinnedExpanded }
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "置顶",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = DesktopPalette.TextMuted,
                    )
                    Icon(
                        imageVector = if (pinnedExpanded) Icons.Outlined.ExpandMore else Icons.Outlined.ExpandLess,
                        contentDescription = null,
                        tint = DesktopPalette.TextMuted,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
            if (pinnedExpanded || collapsed) {
                pinnedBoxes.forEach { box ->
                    SidebarNavItem(
                        icon = Icons.Outlined.PushPin,
                        label = box.name,
                        collapsed = collapsed,
                        selected = selectedBoxId == box.id,
                        onClick = { onSelectBox(box.id) },
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            HorizontalDivider(color = DesktopPalette.Divider, modifier = Modifier.padding(horizontal = 8.dp))
            Spacer(modifier = Modifier.height(8.dp))

            SidebarNavItem(
                icon = Icons.Outlined.AutoAwesome,
                label = "AI 洞察",
                collapsed = collapsed,
                selected = activeSection == SidebarNavSection.INSIGHTS,
                onClick = { onSelectSection(SidebarNavSection.INSIGHTS) },
            )
            SidebarNavItem(
                icon = Icons.Outlined.Folder,
                label = "卡片盒",
                collapsed = collapsed,
                selected = activeSection == SidebarNavSection.BOXES && selectedBoxId == null,
                onClick = { onSelectSection(SidebarNavSection.BOXES) },
            )
            SidebarNavItem(
                icon = Icons.Outlined.Label,
                label = "标签",
                collapsed = collapsed,
                selected = activeSection == SidebarNavSection.TAGS,
                onClick = { onSelectSection(SidebarNavSection.TAGS) },
            )
            SidebarNavItem(
                icon = Icons.Outlined.Insights,
                label = "统计视图",
                collapsed = collapsed,
                selected = false,
                onClick = { onSelectSection(SidebarNavSection.INSIGHTS) },
            )
        }

        // 底部次级功能 + 用户栏
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            SidebarNavItem(
                icon = Icons.Outlined.ContentCut,
                label = "剪藏管理",
                collapsed = collapsed,
                selected = activeSection == SidebarNavSection.CLIPPER,
                onClick = { onSelectSection(SidebarNavSection.CLIPPER) },
            )
            SidebarNavItem(
                icon = Icons.Outlined.PermMedia,
                label = "附件管理",
                collapsed = collapsed,
                selected = activeSection == SidebarNavSection.ATTACHMENTS,
                onClick = { onSelectSection(SidebarNavSection.ATTACHMENTS) },
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .padding(horizontal = if (collapsed) 4.dp else 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = if (collapsed) Arrangement.Center else Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(DesktopPalette.BrandGreen.copy(alpha = 0.22f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("想", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = DesktopPalette.BrandGreen)
                }
                if (!collapsed) {
                    Text(
                        text = "想记桌面端",
                        fontSize = 12.sp,
                        color = DesktopPalette.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(DesktopPalette.BrandBlue)
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text("0.29.4", fontSize = 10.sp, color = Color.White, fontWeight = FontWeight.Medium)
                    }
                    Icon(
                        imageVector = Icons.Outlined.Settings,
                        contentDescription = "设置",
                        tint = DesktopPalette.TextSecondary,
                        modifier = Modifier
                            .size(16.dp)
                            .clip(CircleShape)
                            .clickable(onClick = onOpenSettings),
                    )
                }
            }
        }
    }
}

@Composable
private fun SidebarNavItem(
    icon: ImageVector,
    label: String,
    collapsed: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(34.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) DesktopPalette.ItemSelected else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = if (collapsed) 0.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (collapsed) Arrangement.Center else Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (selected) DesktopPalette.TextPrimary else DesktopPalette.TextSecondary,
            modifier = Modifier.size(16.dp),
        )
        if (!collapsed) {
            Text(
                text = label,
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                color = if (selected) DesktopPalette.TextPrimary else DesktopPalette.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
