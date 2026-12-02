package com.davidzhu.wantnote.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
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
fun SectionTitle(text: String) {
    WantSectionTitle(text = text)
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
        top.yukonga.miuix.kmp.basic.Text(
            text = "UI 风格",
            style = androidx.compose.material3.MaterialTheme.typography.titleSmall,
            color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
        )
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
                                com.davidzhu.wantnote.data.UiStyle.QMUI -> "QMUI（参考 Tencent/QMUI_Android：清爽浅灰底、QMUI 蓝、利落微圆角）"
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

    androidx.compose.foundation.layout.Column(
        modifier = androidx.compose.ui.Modifier
            .fillMaxWidth()
            .padding(top = 12.dp),
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp),
    ) {
        top.yukonga.miuix.kmp.basic.Text(
            text = "自定义组件样式（即时生效）",
            style = androidx.compose.material3.MaterialTheme.typography.titleSmall,
            color = androidx.compose.material3.MaterialTheme.colorScheme.primary,
        )

        top.yukonga.miuix.kmp.basic.Text(
            text = "卡片样式",
            style = androidx.compose.material3.MaterialTheme.typography.labelMedium,
            color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ChipRow {
            com.davidzhu.wantnote.data.CustomCardStyle.entries.forEach { opt ->
                com.davidzhu.wantnote.ui.components.WantFilterChip(
                    selected = cfg.cardStyle == opt,
                    onClick = { com.davidzhu.wantnote.data.CustomUiStyleStore.update(context) { it.copy(cardStyle = opt) } },
                    label = { top.yukonga.miuix.kmp.basic.Text(opt.label) },
                )
            }
        }

        top.yukonga.miuix.kmp.basic.Text(
            text = "按钮样式",
            style = androidx.compose.material3.MaterialTheme.typography.labelMedium,
            color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ChipRow {
            com.davidzhu.wantnote.data.CustomButtonStyle.entries.forEach { opt ->
                com.davidzhu.wantnote.ui.components.WantFilterChip(
                    selected = cfg.buttonStyle == opt,
                    onClick = { com.davidzhu.wantnote.data.CustomUiStyleStore.update(context) { it.copy(buttonStyle = opt) } },
                    label = { top.yukonga.miuix.kmp.basic.Text(opt.label) },
                )
            }
        }

        top.yukonga.miuix.kmp.basic.Text(
            text = "顶栏 / 底部导航栏样式",
            style = androidx.compose.material3.MaterialTheme.typography.labelMedium,
            color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ChipRow {
            com.davidzhu.wantnote.data.CustomBarStyle.entries.forEach { opt ->
                com.davidzhu.wantnote.ui.components.WantFilterChip(
                    selected = cfg.barStyle == opt,
                    onClick = { com.davidzhu.wantnote.data.CustomUiStyleStore.update(context) { it.copy(barStyle = opt) } },
                    label = { top.yukonga.miuix.kmp.basic.Text(opt.label) },
                )
            }
        }

        top.yukonga.miuix.kmp.basic.Text(
            text = "弹窗样式",
            style = androidx.compose.material3.MaterialTheme.typography.labelMedium,
            color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ChipRow {
            com.davidzhu.wantnote.data.CustomDialogStyle.entries.forEach { opt ->
                com.davidzhu.wantnote.ui.components.WantFilterChip(
                    selected = cfg.dialogStyle == opt,
                    onClick = { com.davidzhu.wantnote.data.CustomUiStyleStore.update(context) { it.copy(dialogStyle = opt) } },
                    label = { top.yukonga.miuix.kmp.basic.Text(opt.label) },
                )
            }
        }

        top.yukonga.miuix.kmp.basic.Text(
            text = "标签 / 筛选胶囊样式",
            style = androidx.compose.material3.MaterialTheme.typography.labelMedium,
            color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ChipRow {
            com.davidzhu.wantnote.data.CustomChipStyle.entries.forEach { opt ->
                com.davidzhu.wantnote.ui.components.WantFilterChip(
                    selected = cfg.chipStyle == opt,
                    onClick = { com.davidzhu.wantnote.data.CustomUiStyleStore.update(context) { it.copy(chipStyle = opt) } },
                    label = { top.yukonga.miuix.kmp.basic.Text(opt.label) },
                )
            }
        }
    }
}
