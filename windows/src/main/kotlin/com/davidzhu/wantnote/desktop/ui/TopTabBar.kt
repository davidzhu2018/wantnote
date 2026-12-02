package com.davidzhu.wantnote.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.ViewSidebar
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

data class DesktopOpenTab(
    val id: String,
    val title: String,
    val isHome: Boolean = false,
)

/**
 * 顶部浏览器式多标签工具栏：
 * 左侧：应用图标、左侧边栏缩窄切换、搜索、新建笔记；
 * 中间：前进/后退 + 多标签页（Home + 已打开笔记）+ 新建标签；
 * 右侧：云同步触发按钮、右侧属性边栏开/关切换。
 */
@Composable
fun DesktopTopTabBar(
    tabs: List<DesktopOpenTab>,
    activeTabId: String,
    leftSidebarCollapsed: Boolean,
    rightSidebarOpen: Boolean,
    onToggleLeftSidebar: () -> Unit,
    onQuickSearch: () -> Unit,
    onCreateNote: () -> Unit,
    onSelectTab: (String) -> Unit,
    onCloseTab: (String) -> Unit,
    onTriggerSync: () -> Unit,
    onToggleRightSidebar: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .background(DesktopPalette.WindowCanvas)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // 应用标志 + 左侧边栏折叠
        Box(
            modifier = Modifier
                .size(26.dp)
                .clip(RoundedCornerShape(7.dp))
                .background(DesktopPalette.BrandGreen),
            contentAlignment = Alignment.Center,
        ) {
            Text("想", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        }
        TopBarIconButton(
            icon = Icons.Outlined.Menu,
            contentDescription = if (leftSidebarCollapsed) "展开左侧边栏" else "缩小左侧边栏",
            active = !leftSidebarCollapsed,
            onClick = onToggleLeftSidebar,
        )
        TopBarIconButton(
            icon = Icons.Outlined.Search,
            contentDescription = "搜索笔记",
            onClick = onQuickSearch,
        )
        TopBarIconButton(
            icon = Icons.Outlined.EditNote,
            contentDescription = "新建笔记",
            onClick = onCreateNote,
        )

        Spacer(modifier = Modifier.width(4.dp))
        TopBarIconButton(icon = Icons.Outlined.ChevronLeft, contentDescription = "后退", onClick = {})
        TopBarIconButton(icon = Icons.Outlined.ChevronRight, contentDescription = "前进", onClick = {})

        // 中间多标签区
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            tabs.forEach { tab ->
                val selected = tab.id == activeTabId
                Row(
                    modifier = Modifier
                        .height(30.dp)
                        .widthIn(min = 84.dp, max = 186.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (selected) DesktopPalette.TabActive else DesktopPalette.TabInactive)
                        .border(
                            width = if (selected) 0.8.dp else 0.dp,
                            color = if (selected) DesktopPalette.PanelBorder else Color.Transparent,
                            shape = RoundedCornerShape(8.dp),
                        )
                        .clickable { onSelectTab(tab.id) }
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (tab.isHome) {
                        Icon(
                            imageVector = Icons.Outlined.Home,
                            contentDescription = null,
                            tint = DesktopPalette.TextSecondary,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                    Text(
                        text = tab.title.ifBlank { "无标题笔记" },
                        fontSize = 12.sp,
                        fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                        color = if (selected) DesktopPalette.TextPrimary else DesktopPalette.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (!tab.isHome) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = "关闭标签",
                            tint = DesktopPalette.TextMuted,
                            modifier = Modifier
                                .size(13.dp)
                                .clip(CircleShape)
                                .clickable { onCloseTab(tab.id) },
                        )
                    }
                }
            }
            TopBarIconButton(
                icon = Icons.Outlined.Add,
                contentDescription = "新建笔记标签",
                onClick = onCreateNote,
            )
        }

        // 右侧云同步与右侧边栏开关
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(DesktopPalette.BrandBlue.copy(alpha = 0.12f))
                .clickable(onClick = onTriggerSync),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Outlined.CloudSync,
                contentDescription = "云同步",
                tint = DesktopPalette.BrandBlue,
                modifier = Modifier.size(16.dp),
            )
        }
        TopBarIconButton(
            icon = Icons.Outlined.ViewSidebar,
            contentDescription = if (rightSidebarOpen) "关闭右侧属性栏" else "打开右侧属性栏",
            active = rightSidebarOpen,
            onClick = onToggleRightSidebar,
        )
    }
}

@Composable
private fun TopBarIconButton(
    icon: ImageVector,
    contentDescription: String,
    active: Boolean = false,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(28.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(if (active) DesktopPalette.SidebarHover else Color.Transparent)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (active) DesktopPalette.TextPrimary else DesktopPalette.TextSecondary,
            modifier = Modifier.size(17.dp),
        )
    }
}
