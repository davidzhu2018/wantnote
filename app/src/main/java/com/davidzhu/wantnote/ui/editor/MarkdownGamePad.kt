package com.davidzhu.wantnote.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.FormatIndentDecrease
import androidx.compose.material.icons.automirrored.outlined.FormatIndentIncrease
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.davidzhu.wantnote.ui.components.WantFilterChip
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text

enum class GamePadDpadMode(val label: String) {
    CURSOR("光标"),
    SELECT("选区"),
    LINE_MOVE("行/缩进"),
}

enum class GamePadDirection { UP, DOWN, LEFT, RIGHT }

enum class GamePadTableAction {
    ADD_ROW, ADD_COL, DELETE_ROW, DELETE_COL, DUPLICATE_ROW,
    ALIGN_LEFT, ALIGN_CENTER, ALIGN_RIGHT, MOVE_ROW_UP, MOVE_ROW_DOWN,
}

/**
 * 0.37.0：Markdown GamePad 交互面板（参考 Obsidian 1.16 移动端设计）。
 *
 * - 左侧十字方向键：支持「光标移动」「文本选区扩展」「行上下移动与缩进」三种模式切换；
 * - 右侧快捷功能键：一键插入 Callout、代码块、数学公式、双链嵌入、表格、脚注等；
 * - 当焦点位于表格内部时，自动切换为「表格控制模式」（增删行列、复制行、对齐、移动行）。
 */
@Composable
fun MarkdownGamePadPanel(
    inTableMode: Boolean,
    onDpad: (GamePadDpadMode, GamePadDirection) -> Unit,
    onInsertCallout: () -> Unit,
    onInsertCodeBlock: () -> Unit,
    onInsertMathBlock: () -> Unit,
    onInsertEmbedLink: () -> Unit,
    onInsertTable: () -> Unit,
    onInsertFootnote: () -> Unit,
    onMoveLineUp: () -> Unit,
    onMoveLineDown: () -> Unit,
    onIndent: () -> Unit,
    onOutdent: () -> Unit,
    onTableAction: (GamePadTableAction) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var dpadMode by remember { mutableStateOf(GamePadDpadMode.CURSOR) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .border(0.8.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // 顶部状态条：标题 + 模式切换 + 关闭
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.SportsEsports,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = if (inTableMode) "Markdown GamePad · 表格模式" else "Markdown GamePad",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(onClick = onClose)
                    .padding(4.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = "收起 GamePad",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        if (inTableMode) {
            // 表格专属控制面板
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PadActionKey("+ 加行", Modifier.weight(1f)) { onTableAction(GamePadTableAction.ADD_ROW) }
                    PadActionKey("+ 加列", Modifier.weight(1f)) { onTableAction(GamePadTableAction.ADD_COL) }
                    PadActionKey("复制行", Modifier.weight(1f)) { onTableAction(GamePadTableAction.DUPLICATE_ROW) }
                    PadActionKey("删行", Modifier.weight(1f), danger = true) { onTableAction(GamePadTableAction.DELETE_ROW) }
                    PadActionKey("删列", Modifier.weight(1f), danger = true) { onTableAction(GamePadTableAction.DELETE_COL) }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PadActionKey("左对齐", Modifier.weight(1f)) { onTableAction(GamePadTableAction.ALIGN_LEFT) }
                    PadActionKey("居中", Modifier.weight(1f)) { onTableAction(GamePadTableAction.ALIGN_CENTER) }
                    PadActionKey("右对齐", Modifier.weight(1f)) { onTableAction(GamePadTableAction.ALIGN_RIGHT) }
                    PadActionKey("行上移", Modifier.weight(1f)) { onTableAction(GamePadTableAction.MOVE_ROW_UP) }
                    PadActionKey("行下移", Modifier.weight(1f)) { onTableAction(GamePadTableAction.MOVE_ROW_DOWN) }
                }
            }
        } else {
            // 常规手柄布局：左 D-Pad + 右 Markdown 块与行控制键
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // 左侧：模式切换 + 十字方向键
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        GamePadDpadMode.entries.forEach { m ->
                            WantFilterChip(
                                selected = dpadMode == m,
                                onClick = { dpadMode = m },
                                label = { Text(m.label) },
                            )
                        }
                    }
                    // 十字 D-Pad
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        DpadKey(Icons.Outlined.KeyboardArrowUp, "上") { onDpad(dpadMode, GamePadDirection.UP) }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            DpadKey(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, "左") { onDpad(dpadMode, GamePadDirection.LEFT) }
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f))
                                    .clickable {
                                        val next = GamePadDpadMode.entries[(dpadMode.ordinal + 1) % GamePadDpadMode.entries.size]
                                        dpadMode = next
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = dpadMode.label.take(2),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            DpadKey(Icons.AutoMirrored.Outlined.KeyboardArrowRight, "右") { onDpad(dpadMode, GamePadDirection.RIGHT) }
                        }
                        DpadKey(Icons.Outlined.KeyboardArrowDown, "下") { onDpad(dpadMode, GamePadDirection.DOWN) }
                    }
                }

                // 右侧：Markdown 块插入 + 行移动/缩进
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        PadActionKey("Callout", Modifier.weight(1f), onClick = onInsertCallout)
                        PadActionKey("代码块", Modifier.weight(1f), onClick = onInsertCodeBlock)
                        PadActionKey("公式 $$", Modifier.weight(1f), onClick = onInsertMathBlock)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        PadActionKey("双链 [[]]", Modifier.weight(1f), onClick = onInsertEmbedLink)
                        PadActionKey("表格", Modifier.weight(1f), onClick = onInsertTable)
                        PadActionKey("脚注 [^]", Modifier.weight(1f), onClick = onInsertFootnote)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        PadActionKey("行上移", Modifier.weight(1f), onClick = onMoveLineUp)
                        PadActionKey("行下移", Modifier.weight(1f), onClick = onMoveLineDown)
                        PadIconKey(Icons.AutoMirrored.Outlined.FormatIndentDecrease, "反缩进", Modifier.weight(1f), onOutdent)
                        PadIconKey(Icons.AutoMirrored.Outlined.FormatIndentIncrease, "缩进", Modifier.weight(1f), onIndent)
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(2.dp))
    }
}

@Composable
private fun DpadKey(icon: ImageVector, desc: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(38.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(0.8.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = desc,
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(22.dp),
        )
    }
}

@Composable
private fun PadActionKey(
    label: String,
    modifier: Modifier = Modifier,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .height(38.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(
                if (danger) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f)
                else MaterialTheme.colorScheme.surface,
            )
            .border(
                0.8.dp,
                if (danger) MaterialTheme.colorScheme.error.copy(alpha = 0.45f)
                else MaterialTheme.colorScheme.outline.copy(alpha = 0.45f),
                RoundedCornerShape(10.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            maxLines = 1,
        )
    }
}

@Composable
private fun PadIconKey(
    icon: ImageVector,
    desc: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .height(38.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(0.8.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = desc,
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(18.dp),
        )
    }
}
