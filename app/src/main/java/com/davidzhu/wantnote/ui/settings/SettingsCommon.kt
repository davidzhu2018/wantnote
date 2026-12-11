package com.davidzhu.wantnote.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import top.yukonga.miuix.kmp.basic.SnackbarHost
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.theme.MiuixTheme
import com.davidzhu.wantnote.ui.components.WantBackTopBar
import com.davidzhu.wantnote.ui.components.WantScaffold
import com.davidzhu.wantnote.ui.components.WantSectionTitle
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.ArrowDropUp
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
fun SectionTitle(text: String, icon: SettingsIconSpec? = null) {
    Row(
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SettingsColorIcon(
            spec = icon ?: SettingsIcons.forSectionTitle(text),
            size = 22.dp,
        )
        WantSectionTitle(text = text)
    }
}

@Composable
fun ChipRow(content: @Composable RowScope.() -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

@Composable
fun SettingsSubScaffold(
    title: String,
    onBack: () -> Unit,
    snackbar: SnackbarHostState? = null,
    actions: @Composable () -> Unit = {},
    content: @Composable (androidx.compose.foundation.layout.PaddingValues) -> Unit,
) {
    WantScaffold(
        containerColor = MiuixTheme.colorScheme.background,
        snackbarHost = { if (snackbar != null) SnackbarHost(snackbar) },
        topBar = {
            WantBackTopBar(
                title = title,
                onBack = onBack,
                actions = { actions() },
            )
        },
        content = content,
    )
}

@Composable
fun UiStyleDropdownRow(
    selected: com.davidzhu.wantnote.data.UiStyle,
    onSelect: (com.davidzhu.wantnote.data.UiStyle) -> Unit,
) {
    var expanded by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    androidx.compose.foundation.layout.Column(
        modifier = androidx.compose.ui.Modifier.fillMaxWidth(),
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp),
    ) {
        Row(
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SettingsColorIcon(spec = SettingsIcons.UiStyleIcon, size = 22.dp)
            top.yukonga.miuix.kmp.basic.Text(
                text = "UI 风格",
                style = androidx.compose.material3.MaterialTheme.typography.titleSmall,
                color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        androidx.compose.foundation.layout.Box {
            com.davidzhu.wantnote.ui.components.WantTextButton(
                onClick = { expanded = !expanded },
                modifier = androidx.compose.ui.Modifier.fillMaxWidth(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            ) {
                androidx.compose.foundation.layout.Row(
                    modifier = androidx.compose.ui.Modifier.fillMaxWidth(),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                ) {
                    androidx.compose.foundation.layout.Column(
                        modifier = androidx.compose.ui.Modifier.weight(1f),
                        horizontalAlignment = androidx.compose.ui.Alignment.Start,
                    ) {
                        top.yukonga.miuix.kmp.basic.Text(
                            text = selected.label,
                            style = androidx.compose.material3.MaterialTheme.typography.bodyLarge,
                        )
                        top.yukonga.miuix.kmp.basic.Text(
                            text = when (selected) {
                                com.davidzhu.wantnote.data.UiStyle.COUI -> "COUI（ColorOS 17 凝光视效、连体圆角卡片、胶囊按钮）"
                                com.davidzhu.wantnote.data.UiStyle.QMUI -> "QMUI（参考 Tencent/QMUI_Android，支持全主题切换，默认蔚蓝配色）"
                                com.davidzhu.wantnote.data.UiStyle.CUSTOM -> "自定义风格（参考 awesome-github-android-ui，自由搭配各组件样式）"
                                com.davidzhu.wantnote.data.UiStyle.MIUIX -> "MiuiX（HyperOS 立体液态玻璃风格，默认）"
                            },
                            style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                            color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    top.yukonga.miuix.kmp.basic.Icon(
                        imageVector = if (expanded) {
                            androidx.compose.material.icons.Icons.Outlined.ArrowDropUp
                        } else {
                            androidx.compose.material.icons.Icons.Outlined.ArrowDropDown
                        },
                        contentDescription = null,
                    )
                }
            }
            com.davidzhu.wantnote.ui.components.WantDropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                modifier = androidx.compose.ui.Modifier.fillMaxWidth(0.9f),
            ) {
                com.davidzhu.wantnote.data.UiStyle.entries.forEach { option ->
                    com.davidzhu.wantnote.ui.components.WantDropdownMenuItem(
                        text = {
                            top.yukonga.miuix.kmp.basic.Text(
                                text = if (option == selected) "✓ ${option.label}" else option.label,
                            )
                        },
                        onClick = {
                            expanded = false
                            onSelect(option)
                        },
                    )
                }
            }
        }
    }
}

@Composable
fun CustomUiStyleSection() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val cfg by com.davidzhu.wantnote.data.CustomUiStyleStore.observe(context).collectAsStateWithLifecycle()
    val scheme = androidx.compose.material3.MaterialTheme.colorScheme

    androidx.compose.foundation.layout.Column(
        modifier = androidx.compose.ui.Modifier
            .fillMaxWidth()
            .padding(top = 12.dp),
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp),
    ) {
        top.yukonga.miuix.kmp.basic.Text(
            text = "自定义组件可视化预览",
            style = androidx.compose.material3.MaterialTheme.typography.titleSmall,
            color = scheme.primary,
        )

        // 实时组件组合效果预览板
        CustomUiLivePreviewBoard(cfg = cfg)

        // 1. 卡片样式（2列微缩图卡片）
        VisualStyleGroup(
            title = "卡片样式",
            options = com.davidzhu.wantnote.data.CustomCardStyle.entries,
            selected = cfg.cardStyle,
            labelOf = { it.label },
            onSelect = { opt ->
                com.davidzhu.wantnote.data.CustomUiStyleStore.update(context) { it.copy(cardStyle = opt) }
            },
            thumbnail = { opt ->
                val shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp)
                val mod = when (opt) {
                    com.davidzhu.wantnote.data.CustomCardStyle.QMUI_FLAT ->
                        androidx.compose.ui.Modifier
                            .fillMaxWidth()
                            .height(34.dp)
                            .background(scheme.surface, shape)
                            .border(1.dp, scheme.outline, shape)
                    com.davidzhu.wantnote.data.CustomCardStyle.LIQUID_GLASS ->
                        androidx.compose.ui.Modifier
                            .fillMaxWidth()
                            .height(34.dp)
                            .background(scheme.surface.copy(alpha = 0.72f), shape)
                            .border(1.2.dp, scheme.primary.copy(alpha = 0.45f), shape)
                    com.davidzhu.wantnote.data.CustomCardStyle.COUI_LUMINOUS ->
                        androidx.compose.ui.Modifier
                            .fillMaxWidth()
                            .height(34.dp)
                            .background(scheme.surface, shape)
                            .border(1.4.dp, scheme.primary.copy(alpha = 0.75f), shape)
                    com.davidzhu.wantnote.data.CustomCardStyle.MATERIAL_ELEVATED ->
                        androidx.compose.ui.Modifier
                            .fillMaxWidth()
                            .height(34.dp)
                            .background(scheme.surfaceVariant, shape)
                }
                androidx.compose.foundation.layout.Box(
                    modifier = mod.padding(horizontal = 8.dp),
                    contentAlignment = androidx.compose.ui.Alignment.CenterStart,
                ) {
                    androidx.compose.foundation.layout.Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(4.dp)) {
                        androidx.compose.foundation.layout.Box(
                            modifier = androidx.compose.ui.Modifier
                                .fillMaxWidth(0.55f)
                                .height(4.dp)
                                .background(scheme.onSurface.copy(alpha = 0.55f), androidx.compose.foundation.shape.RoundedCornerShape(2.dp)),
                        )
                        androidx.compose.foundation.layout.Box(
                            modifier = androidx.compose.ui.Modifier
                                .fillMaxWidth(0.85f)
                                .height(3.dp)
                                .background(scheme.onSurfaceVariant.copy(alpha = 0.35f), androidx.compose.foundation.shape.RoundedCornerShape(2.dp)),
                        )
                    }
                }
            },
        )

        // 2. 按钮样式（2列微缩图卡片）
        VisualStyleGroup(
            title = "按钮样式",
            options = com.davidzhu.wantnote.data.CustomButtonStyle.entries,
            selected = cfg.buttonStyle,
            labelOf = { it.label },
            onSelect = { opt ->
                com.davidzhu.wantnote.data.CustomUiStyleStore.update(context) { it.copy(buttonStyle = opt) }
            },
            thumbnail = { opt ->
                val radius = when (opt) {
                    com.davidzhu.wantnote.data.CustomButtonStyle.PILL -> 999.dp
                    com.davidzhu.wantnote.data.CustomButtonStyle.ROUNDED -> 10.dp
                    com.davidzhu.wantnote.data.CustomButtonStyle.SHARP -> 4.dp
                    com.davidzhu.wantnote.data.CustomButtonStyle.OUTLINED -> 8.dp
                }
                val shape = androidx.compose.foundation.shape.RoundedCornerShape(radius)
                val isOutlined = opt == com.davidzhu.wantnote.data.CustomButtonStyle.OUTLINED
                androidx.compose.foundation.layout.Box(
                    modifier = androidx.compose.ui.Modifier
                        .fillMaxWidth(0.76f)
                        .height(26.dp)
                        .background(if (isOutlined) androidx.compose.ui.graphics.Color.Transparent else scheme.primary, shape)
                        .border(if (isOutlined) 1.3.dp else 0.dp, if (isOutlined) scheme.primary else androidx.compose.ui.graphics.Color.Transparent, shape),
                    contentAlignment = androidx.compose.ui.Alignment.Center,
                ) {
                    top.yukonga.miuix.kmp.basic.Text(
                        text = "确认按钮",
                        style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                        color = if (isOutlined) scheme.primary else scheme.onPrimary,
                    )
                }
            },
        )

        // 3. 顶栏 / 底部导航栏样式
        VisualStyleGroup(
            title = "顶栏 / 底部导航栏样式",
            options = com.davidzhu.wantnote.data.CustomBarStyle.entries,
            selected = cfg.barStyle,
            labelOf = { it.label },
            onSelect = { opt ->
                com.davidzhu.wantnote.data.CustomUiStyleStore.update(context) { it.copy(barStyle = opt) }
            },
            thumbnail = { opt ->
                val shape = when (opt) {
                    com.davidzhu.wantnote.data.CustomBarStyle.SOLID_FLAT -> androidx.compose.foundation.shape.RoundedCornerShape(4.dp)
                    else -> androidx.compose.foundation.shape.RoundedCornerShape(999.dp)
                }
                val bg = when (opt) {
                    com.davidzhu.wantnote.data.CustomBarStyle.MINIMAL_OUTLINE -> androidx.compose.ui.graphics.Color.Transparent
                    com.davidzhu.wantnote.data.CustomBarStyle.FLOATING_GLASS -> scheme.surface.copy(alpha = 0.72f)
                    else -> scheme.surface
                }
                val borderCol = when (opt) {
                    com.davidzhu.wantnote.data.CustomBarStyle.LUMINOUS_BAR,
                    com.davidzhu.wantnote.data.CustomBarStyle.MINIMAL_OUTLINE -> scheme.primary.copy(alpha = 0.7f)
                    else -> scheme.outline
                }
                androidx.compose.foundation.layout.Row(
                    modifier = androidx.compose.ui.Modifier
                        .fillMaxWidth()
                        .height(24.dp)
                        .background(bg, shape)
                        .border(1.dp, borderCol, shape)
                        .padding(horizontal = 10.dp),
                    horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween,
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                ) {
                    repeat(4) { i ->
                        androidx.compose.foundation.layout.Box(
                            modifier = androidx.compose.ui.Modifier
                                .size(if (i == 0) 8.dp else 6.dp)
                                .background(
                                    if (i == 0) scheme.primary else scheme.onSurfaceVariant.copy(alpha = 0.45f),
                                    androidx.compose.foundation.shape.CircleShape,
                                ),
                        )
                    }
                }
            },
        )

        // 4. 弹窗样式
        VisualStyleGroup(
            title = "弹窗样式",
            options = com.davidzhu.wantnote.data.CustomDialogStyle.entries,
            selected = cfg.dialogStyle,
            labelOf = { it.label },
            onSelect = { opt ->
                com.davidzhu.wantnote.data.CustomUiStyleStore.update(context) { it.copy(dialogStyle = opt) }
            },
            thumbnail = { opt ->
                val shape = when (opt) {
                    com.davidzhu.wantnote.data.CustomDialogStyle.ROUNDED_SOFT -> androidx.compose.foundation.shape.RoundedCornerShape(14.dp)
                    com.davidzhu.wantnote.data.CustomDialogStyle.QMUI_CLEAN -> androidx.compose.foundation.shape.RoundedCornerShape(6.dp)
                    com.davidzhu.wantnote.data.CustomDialogStyle.GLASS_FROST -> androidx.compose.foundation.shape.RoundedCornerShape(12.dp)
                }
                val bg = if (opt == com.davidzhu.wantnote.data.CustomDialogStyle.GLASS_FROST) {
                    scheme.surface.copy(alpha = 0.74f)
                } else {
                    scheme.surface
                }
                androidx.compose.foundation.layout.Column(
                    modifier = androidx.compose.ui.Modifier
                        .fillMaxWidth(0.84f)
                        .height(34.dp)
                        .background(bg, shape)
                        .border(1.dp, scheme.outline, shape)
                        .padding(6.dp),
                    verticalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween,
                ) {
                    androidx.compose.foundation.layout.Box(
                        modifier = androidx.compose.ui.Modifier
                            .fillMaxWidth(0.5f)
                            .height(4.dp)
                            .background(scheme.onSurface.copy(alpha = 0.6f), androidx.compose.foundation.shape.RoundedCornerShape(2.dp)),
                    )
                    androidx.compose.foundation.layout.Row(
                        modifier = androidx.compose.ui.Modifier.fillMaxWidth(),
                        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.End,
                    ) {
                        androidx.compose.foundation.layout.Box(
                            modifier = androidx.compose.ui.Modifier
                                .width(22.dp)
                                .height(8.dp)
                                .background(scheme.primary, androidx.compose.foundation.shape.RoundedCornerShape(3.dp)),
                        )
                    }
                }
            },
        )

        // 5. 标签 / 筛选胶囊样式
        VisualStyleGroup(
            title = "标签 / 筛选胶囊样式",
            options = com.davidzhu.wantnote.data.CustomChipStyle.entries,
            selected = cfg.chipStyle,
            labelOf = { it.label },
            onSelect = { opt ->
                com.davidzhu.wantnote.data.CustomUiStyleStore.update(context) { it.copy(chipStyle = opt) }
            },
            thumbnail = { opt ->
                val shape = when (opt) {
                    com.davidzhu.wantnote.data.CustomChipStyle.PILL -> androidx.compose.foundation.shape.RoundedCornerShape(999.dp)
                    com.davidzhu.wantnote.data.CustomChipStyle.SOFT_RECT -> androidx.compose.foundation.shape.RoundedCornerShape(6.dp)
                    com.davidzhu.wantnote.data.CustomChipStyle.OUTLINE_TAG -> androidx.compose.foundation.shape.RoundedCornerShape(6.dp)
                }
                val isOutline = opt == com.davidzhu.wantnote.data.CustomChipStyle.OUTLINE_TAG
                androidx.compose.foundation.layout.Box(
                    modifier = androidx.compose.ui.Modifier
                        .background(if (isOutline) androidx.compose.ui.graphics.Color.Transparent else scheme.primary.copy(alpha = 0.14f), shape)
                        .border(if (isOutline) 1.dp else 0.dp, if (isOutline) scheme.primary else androidx.compose.ui.graphics.Color.Transparent, shape)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    top.yukonga.miuix.kmp.basic.Text(
                        text = "# 标签示例",
                        style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                        color = scheme.primary,
                    )
                }
            },
        )
    }
}

@Composable
private fun CustomUiLivePreviewBoard(cfg: com.davidzhu.wantnote.data.CustomUiStyleConfig) {
    val scheme = androidx.compose.material3.MaterialTheme.colorScheme
    val boardShape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp)

    val barShape = if (cfg.barStyle == com.davidzhu.wantnote.data.CustomBarStyle.SOLID_FLAT) {
        androidx.compose.foundation.shape.RoundedCornerShape(6.dp)
    } else {
        androidx.compose.foundation.shape.RoundedCornerShape(999.dp)
    }
    val cardShape = androidx.compose.foundation.shape.RoundedCornerShape(
        if (cfg.cardStyle == com.davidzhu.wantnote.data.CustomCardStyle.QMUI_FLAT) 8.dp else 14.dp,
    )
    val chipShape = androidx.compose.foundation.shape.RoundedCornerShape(
        if (cfg.chipStyle == com.davidzhu.wantnote.data.CustomChipStyle.PILL) 999.dp else 6.dp,
    )
    val btnShape = androidx.compose.foundation.shape.RoundedCornerShape(
        when (cfg.buttonStyle) {
            com.davidzhu.wantnote.data.CustomButtonStyle.PILL -> 999.dp
            com.davidzhu.wantnote.data.CustomButtonStyle.ROUNDED -> 12.dp
            com.davidzhu.wantnote.data.CustomButtonStyle.SHARP -> 6.dp
            com.davidzhu.wantnote.data.CustomButtonStyle.OUTLINED -> 10.dp
        },
    )

    androidx.compose.foundation.layout.Column(
        modifier = androidx.compose.ui.Modifier
            .fillMaxWidth()
            .background(scheme.surfaceVariant.copy(alpha = 0.55f), boardShape)
            .border(0.8.dp, scheme.outline.copy(alpha = 0.6f), boardShape)
            .padding(12.dp),
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp),
    ) {
        // 模拟顶栏
        androidx.compose.foundation.layout.Row(
            modifier = androidx.compose.ui.Modifier
                .fillMaxWidth()
                .background(
                    if (cfg.barStyle == com.davidzhu.wantnote.data.CustomBarStyle.MINIMAL_OUTLINE) {
                        androidx.compose.ui.graphics.Color.Transparent
                    } else {
                        scheme.surface
                    },
                    barShape,
                )
                .border(
                    width = 1.dp,
                    color = if (cfg.barStyle == com.davidzhu.wantnote.data.CustomBarStyle.LUMINOUS_BAR ||
                        cfg.barStyle == com.davidzhu.wantnote.data.CustomBarStyle.MINIMAL_OUTLINE
                    ) {
                        scheme.primary.copy(alpha = 0.6f)
                    } else {
                        scheme.outline.copy(alpha = 0.7f)
                    },
                    shape = barShape,
                )
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween,
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        ) {
            top.yukonga.miuix.kmp.basic.Text(
                text = "想记 · 实时风格预览",
                style = androidx.compose.material3.MaterialTheme.typography.labelMedium,
                color = scheme.onSurface,
            )
            top.yukonga.miuix.kmp.basic.Text(
                text = cfg.barStyle.label,
                style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                color = scheme.primary,
            )
        }

        // 模拟笔记卡片 + 标签 + 按钮
        androidx.compose.foundation.layout.Column(
            modifier = androidx.compose.ui.Modifier
                .fillMaxWidth()
                .background(
                    if (cfg.cardStyle == com.davidzhu.wantnote.data.CustomCardStyle.LIQUID_GLASS) {
                        scheme.surface.copy(alpha = 0.78f)
                    } else {
                        scheme.surface
                    },
                    cardShape,
                )
                .border(
                    width = if (cfg.cardStyle == com.davidzhu.wantnote.data.CustomCardStyle.MATERIAL_ELEVATED) 0.dp else 1.dp,
                    color = if (cfg.cardStyle == com.davidzhu.wantnote.data.CustomCardStyle.COUI_LUMINOUS) {
                        scheme.primary.copy(alpha = 0.55f)
                    } else {
                        scheme.outline.copy(alpha = 0.75f)
                    },
                    shape = cardShape,
                )
                .padding(12.dp),
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
        ) {
            top.yukonga.miuix.kmp.basic.Text(
                text = "示例笔记卡片（${cfg.cardStyle.label}）",
                style = androidx.compose.material3.MaterialTheme.typography.titleSmall,
                color = scheme.onSurface,
            )
            androidx.compose.foundation.layout.Row(
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp),
            ) {
                val isOutTag = cfg.chipStyle == com.davidzhu.wantnote.data.CustomChipStyle.OUTLINE_TAG
                listOf("# 灵感", "# 读书").forEach { tag ->
                    androidx.compose.foundation.layout.Box(
                        modifier = androidx.compose.ui.Modifier
                            .background(if (isOutTag) androidx.compose.ui.graphics.Color.Transparent else scheme.primary.copy(alpha = 0.14f), chipShape)
                            .border(if (isOutTag) 1.dp else 0.dp, if (isOutTag) scheme.primary else androidx.compose.ui.graphics.Color.Transparent, chipShape)
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    ) {
                        top.yukonga.miuix.kmp.basic.Text(
                            text = tag,
                            style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                            color = scheme.primary,
                        )
                    }
                }
            }
            androidx.compose.foundation.layout.Row(
                modifier = androidx.compose.ui.Modifier.fillMaxWidth(),
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.End,
            ) {
                val isOutBtn = cfg.buttonStyle == com.davidzhu.wantnote.data.CustomButtonStyle.OUTLINED
                androidx.compose.foundation.layout.Box(
                    modifier = androidx.compose.ui.Modifier
                        .background(if (isOutBtn) androidx.compose.ui.graphics.Color.Transparent else scheme.primary, btnShape)
                        .border(if (isOutBtn) 1.2.dp else 0.dp, if (isOutBtn) scheme.primary else androidx.compose.ui.graphics.Color.Transparent, btnShape)
                        .padding(horizontal = 12.dp, vertical = 5.dp),
                ) {
                    top.yukonga.miuix.kmp.basic.Text(
                        text = cfg.buttonStyle.label,
                        style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                        color = if (isOutBtn) scheme.primary else scheme.onPrimary,
                    )
                }
            }
        }
    }
}

@Composable
private fun <T> VisualStyleGroup(
    title: String,
    options: List<T>,
    selected: T,
    labelOf: (T) -> String,
    onSelect: (T) -> Unit,
    thumbnail: @Composable (T) -> Unit,
) {
    val scheme = androidx.compose.material3.MaterialTheme.colorScheme
    androidx.compose.foundation.layout.Column(
        modifier = androidx.compose.ui.Modifier.fillMaxWidth(),
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
    ) {
        top.yukonga.miuix.kmp.basic.Text(
            text = title,
            style = androidx.compose.material3.MaterialTheme.typography.labelMedium,
            color = scheme.onSurfaceVariant,
        )
        options.chunked(2).forEach { rowItems ->
            androidx.compose.foundation.layout.Row(
                modifier = androidx.compose.ui.Modifier.fillMaxWidth(),
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
            ) {
                rowItems.forEach { opt ->
                    val isSel = opt == selected
                    val cardShape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)
                    androidx.compose.foundation.layout.Column(
                        modifier = androidx.compose.ui.Modifier
                            .weight(1f)
                            .background(
                                if (isSel) scheme.primary.copy(alpha = 0.08f) else scheme.surface,
                                cardShape,
                            )
                            .border(
                                width = if (isSel) 1.6.dp else 0.8.dp,
                                color = if (isSel) scheme.primary else scheme.outline.copy(alpha = 0.65f),
                                shape = cardShape,
                            )
                            .clickable { onSelect(opt) }
                            .padding(10.dp),
                        horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
                        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
                    ) {
                        thumbnail(opt)
                        top.yukonga.miuix.kmp.basic.Text(
                            text = if (isSel) "✓ ${labelOf(opt)}" else labelOf(opt),
                            style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                            color = if (isSel) scheme.primary else scheme.onSurface,
                        )
                    }
                }
                if (rowItems.size == 1) {
                    androidx.compose.foundation.layout.Spacer(modifier = androidx.compose.ui.Modifier.weight(1f))
                }
            }
        }
    }
}
