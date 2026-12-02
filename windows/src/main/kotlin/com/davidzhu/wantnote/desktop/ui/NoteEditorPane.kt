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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FormatListBulleted
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.davidzhu.wantnote.desktop.model.DesktopNote

private enum class EditorViewTab(val label: String) {
    NOTE("笔记"),
    ORIGINAL("原文"),
    SUMMARY("总结"),
    SOURCE("来源"),
}

/**
 * 第三段：正文编辑与阅读区域（纯白圆角主面板 + 顶部模式分段切换 + 底部居中悬浮工具胶囊）。
 */
@Composable
fun DesktopNoteEditorPane(
    note: DesktopNote?,
    boxName: String,
    modifier: Modifier = Modifier,
    onTitleChange: (String) -> Unit,
    onBodyChange: (String) -> Unit,
    onAddTagClick: () -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    var activeTab by remember(note?.id) { mutableStateOf(EditorViewTab.NOTE) }

    Box(
        modifier = modifier
            .fillMaxHeight()
            .clip(shape)
            .background(DesktopPalette.PanelSurface)
            .border(0.8.dp, DesktopPalette.PanelBorder, shape),
    ) {
        if (note == null) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "在左侧选择一篇笔记，或点击顶部「新建笔记」开始创作",
                    fontSize = 13.sp,
                    color = DesktopPalette.TextMuted,
                )
            }
            return@Box
        }

        Column(modifier = Modifier.fillMaxSize()) {
            // 顶部正文工具条：左侧卡片盒 + 中间分段胶囊 + 右侧功能图标
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Folder,
                        contentDescription = null,
                        tint = DesktopPalette.TextSecondary,
                        modifier = Modifier.size(15.dp),
                    )
                    Text(
                        text = boxName.ifBlank { "未分类" },
                        fontSize = 12.sp,
                        color = DesktopPalette.TextSecondary,
                    )
                }

                // 分段视图切换（笔记 / 原文 / 总结 / 来源）
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    EditorViewTab.entries.forEach { tab ->
                        val selected = tab == activeTab
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(if (selected) DesktopPalette.ItemSelected else Color.Transparent)
                                .clickable { activeTab = tab }
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = tab.label,
                                fontSize = 12.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (selected) DesktopPalette.TextPrimary else DesktopPalette.TextSecondary,
                            )
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(Icons.Outlined.GridView, contentDescription = "底纹样式", tint = DesktopPalette.TextSecondary, modifier = Modifier.size(16.dp))
                    Icon(Icons.Outlined.LockOpen, contentDescription = "锁定", tint = DesktopPalette.TextSecondary, modifier = Modifier.size(16.dp))
                    Icon(Icons.Outlined.MoreHoriz, contentDescription = "更多", tint = DesktopPalette.TextSecondary, modifier = Modifier.size(16.dp))
                }
            }
            HorizontalDivider(color = DesktopPalette.Divider)

            // 正文滚动内容区
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 32.dp, vertical = 22.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // 大号标题输入
                Box(modifier = Modifier.fillMaxWidth()) {
                    if (note.title.isEmpty()) {
                        Text(
                            text = "输入笔记标题…",
                            fontSize = 24.sp,
                            fontWeight = FontWeight.Bold,
                            color = DesktopPalette.TextMuted,
                        )
                    }
                    BasicTextField(
                        value = note.title,
                        onValueChange = onTitleChange,
                        textStyle = TextStyle(
                            fontSize = 24.sp,
                            lineHeight = 32.sp,
                            fontWeight = FontWeight.Bold,
                            color = DesktopPalette.TextPrimary,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                // 标签与快捷属性胶囊行
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    note.tags.forEach { tag ->
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(DesktopPalette.TagChipBg)
                                .padding(horizontal = 8.dp, vertical = 3.dp),
                        ) {
                            Text("# $tag", fontSize = 11.sp, color = DesktopPalette.TextSecondary)
                        }
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(onClick = onAddTagClick)
                            .padding(horizontal = 6.dp, vertical = 3.dp),
                    ) {
                        Text("+ 添加属性", fontSize = 11.sp, color = DesktopPalette.TextMuted)
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))

                when (activeTab) {
                    EditorViewTab.NOTE, EditorViewTab.ORIGINAL -> {
                        Box(modifier = Modifier.fillMaxWidth()) {
                            if (note.body.isEmpty()) {
                                Text(
                                    text = "开始记录你的想法（支持 Markdown 与 [[双链]]）…",
                                    fontSize = 14.sp,
                                    color = DesktopPalette.TextMuted,
                                )
                            }
                            BasicTextField(
                                value = note.body,
                                onValueChange = onBodyChange,
                                textStyle = TextStyle(
                                    fontSize = 14.sp,
                                    lineHeight = 24.sp,
                                    color = DesktopPalette.TextPrimary,
                                ),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                    EditorViewTab.SUMMARY -> {
                        Text(
                            text = note.summary.ifBlank { "暂无 AI 摘要，可在右侧属性栏或下方悬浮工具条生成摘要。" },
                            fontSize = 14.sp,
                            lineHeight = 24.sp,
                            color = DesktopPalette.TextSecondary,
                        )
                    }
                    EditorViewTab.SOURCE -> {
                        Text(
                            text = if (note.sourceUrl.isNotBlank()) "原文来源：${note.sourceUrl}" else "当前笔记为本地原创，无外部剪藏来源链接。",
                            fontSize = 13.sp,
                            color = DesktopPalette.BrandBlue,
                        )
                    }
                }

                Spacer(modifier = Modifier.height(64.dp))
            }
        }

        // 底部居中悬浮工具胶囊（仿参考图）
        Surface(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 16.dp),
            shape = RoundedCornerShape(12.dp),
            shadowElevation = 6.dp,
            color = DesktopPalette.PanelSurface,
        ) {
            Row(
                modifier = Modifier
                    .border(0.8.dp, DesktopPalette.PanelBorder, RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.Search, contentDescription = "文内查找", tint = DesktopPalette.TextSecondary, modifier = Modifier.size(16.dp))
                Icon(Icons.Outlined.AutoAwesome, contentDescription = "AI 助手", tint = DesktopPalette.TextSecondary, modifier = Modifier.size(16.dp))
                Icon(Icons.Outlined.VolumeUp, contentDescription = "语音朗读", tint = DesktopPalette.TextSecondary, modifier = Modifier.size(16.dp))
                Icon(Icons.Outlined.FormatListBulleted, contentDescription = "大纲目录", tint = DesktopPalette.TextSecondary, modifier = Modifier.size(16.dp))
                Icon(Icons.Outlined.MoreHoriz, contentDescription = "更多工具", tint = DesktopPalette.TextSecondary, modifier = Modifier.size(16.dp))
            }
        }
    }
}
