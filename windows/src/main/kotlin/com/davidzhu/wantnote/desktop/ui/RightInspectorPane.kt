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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Comment
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Update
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.davidzhu.wantnote.desktop.model.DesktopNote
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class InspectorTab(val label: String, val icon: ImageVector) {
    PROPERTIES("属性", Icons.Outlined.Tune),
    BACKLINKS("双链", Icons.Outlined.Link),
    NOTES("批注", Icons.Outlined.Comment),
    AI("AI", Icons.Outlined.AutoAwesome),
    HISTORY("历史", Icons.Outlined.History),
}

/**
 * 第四段：右侧属性与摘要边栏（纯白圆角面板，可完全关闭）。
 */
@Composable
fun DesktopRightInspectorPane(
    note: DesktopNote?,
    onClose: () -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    var activeTab by remember { mutableStateOf(InspectorTab.PROPERTIES) }

    Column(
        modifier = Modifier
            .width(300.dp)
            .fillMaxHeight()
            .clip(shape)
            .background(DesktopPalette.PanelSurface)
            .border(0.8.dp, DesktopPalette.PanelBorder, shape),
    ) {
        // 顶部图标 Tab 栏 + 关闭按钮
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp)
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                InspectorTab.entries.forEach { tab ->
                    val selected = tab == activeTab
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(7.dp))
                            .background(if (selected) DesktopPalette.ItemSelected else Color.Transparent)
                            .clickable { activeTab = tab }
                            .padding(horizontal = 7.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = tab.icon,
                            contentDescription = tab.label,
                            tint = if (selected) DesktopPalette.TextPrimary else DesktopPalette.TextMuted,
                            modifier = Modifier.size(14.dp),
                        )
                        if (selected) {
                            Text(
                                text = tab.label,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = DesktopPalette.TextPrimary,
                            )
                        }
                    }
                }
            }
            Icon(
                imageVector = Icons.Outlined.Close,
                contentDescription = "关闭右侧边栏",
                tint = DesktopPalette.TextMuted,
                modifier = Modifier
                    .size(16.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onClose),
            )
        }
        HorizontalDivider(color = DesktopPalette.Divider)

        if (note == null) {
            Box(
                modifier = Modifier.fillMaxWidth().padding(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text("未选中笔记", fontSize = 12.sp, color = DesktopPalette.TextMuted)
            }
            return
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (activeTab) {
                InspectorTab.PROPERTIES -> {
                    val shortId = if (note.id.length > 14) "${note.id.take(8)}..${note.id.takeLast(4)}" else note.id
                    InspectorRow(Icons.Outlined.Info, "类型", note.noteType)
                    InspectorRow(Icons.Outlined.Fingerprint, "笔记 ID", shortId, mono = true)
                    InspectorRow(Icons.Outlined.Schedule, "创建时间", formatDateTime(note.createdAt))
                    InspectorRow(Icons.Outlined.Update, "更新时间", formatDateTime(note.updatedAt))
                    InspectorRow(
                        Icons.Outlined.Link,
                        "来源",
                        note.sourceUrl.ifBlank { "本地记录" },
                    )
                    InspectorRow(
                        Icons.Outlined.Palette,
                        "底纹样式",
                        note.backgroundPattern.ifBlank { "跟随卡片盒" },
                    )

                    Spacer(modifier = Modifier.height(4.dp))
                    HorizontalDivider(color = DesktopPalette.Divider)
                    Spacer(modifier = Modifier.height(2.dp))

                    Text(
                        text = "属性",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = DesktopPalette.TextPrimary,
                    )
                    if (note.customProperties.isEmpty()) {
                        Text(
                            text = "+ 添加属性  ·  暂无自定义属性",
                            fontSize = 12.sp,
                            color = DesktopPalette.TextMuted,
                        )
                    } else {
                        note.customProperties.forEach { (k, v) ->
                            InspectorRow(Icons.Outlined.Tune, k, v)
                        }
                    }

                    Spacer(modifier = Modifier.height(4.dp))
                    HorizontalDivider(color = DesktopPalette.Divider)
                    Spacer(modifier = Modifier.height(2.dp))

                    Text(
                        text = "摘要",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = DesktopPalette.TextPrimary,
                    )
                    Text(
                        text = note.summary.ifBlank {
                            note.body.take(180).ifBlank { "暂无摘要，支持后续接入 AI 自动提炼笔记要点。" }
                        },
                        fontSize = 12.sp,
                        lineHeight = 19.sp,
                        color = DesktopPalette.TextSecondary,
                    )
                }
                InspectorTab.BACKLINKS -> {
                    Text("双向链接（反向引用）将在 Phase 2 与 Android 索引互通后自动展示。", fontSize = 12.sp, color = DesktopPalette.TextSecondary)
                }
                InspectorTab.NOTES -> {
                    Text("划词批注与灵感卡片列表（规划中）。", fontSize = 12.sp, color = DesktopPalette.TextSecondary)
                }
                InspectorTab.AI -> {
                    Text("AI 摘要、重新生成标题/标签与自动分配卡片盒（将在 Phase 2 复用 Android AiService）。", fontSize = 12.sp, color = DesktopPalette.TextSecondary)
                }
                InspectorTab.HISTORY -> {
                    Text("本地与云同步版本历史记录。", fontSize = 12.sp, color = DesktopPalette.TextSecondary)
                }
            }
        }
    }
}

@Composable
private fun InspectorRow(
    icon: ImageVector,
    label: String,
    value: String,
    mono: Boolean = false,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = DesktopPalette.TextMuted,
            modifier = Modifier.size(14.dp),
        )
        Text(
            text = label,
            fontSize = 12.sp,
            color = DesktopPalette.TextSecondary,
            modifier = Modifier.width(64.dp),
        )
        Text(
            text = value,
            fontSize = 12.sp,
            fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default,
            color = DesktopPalette.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

private fun formatDateTime(ts: Long): String {
    if (ts <= 0L) return "-"
    return SimpleDateFormat("yyyy年MM月dd日 HH:mm", Locale.CHINA).format(Date(ts))
}
