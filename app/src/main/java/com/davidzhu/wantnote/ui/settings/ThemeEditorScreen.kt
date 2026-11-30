package com.davidzhu.wantnote.ui.settings

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.davidzhu.wantnote.data.AppSettings
import com.davidzhu.wantnote.data.Tag
import com.davidzhu.wantnote.data.ThemeColorSet
import com.davidzhu.wantnote.data.ThemeCustoms
import com.davidzhu.wantnote.data.ThemePalette
import com.davidzhu.wantnote.ui.LocalSettings
import com.davidzhu.wantnote.ui.components.WantAlertDialog
import com.davidzhu.wantnote.ui.components.WantButton
import com.davidzhu.wantnote.ui.components.WantTextButton
import com.davidzhu.wantnote.ui.components.WantTextField
import com.davidzhu.wantnote.ui.theme.builtinColorSet
import com.davidzhu.wantnote.ui.theme.colorFromArgb
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Text

/**
 * 0.23.3：原「主题定制」页合并进「通用设置」内的可展开定制区块。
 *
 * - 支持覆盖当前选中内置主题的 11 项颜色，并可一键「重置此主题」恢复出厂色；
 * - 支持将当前配色「另存为新主题」，自建主题可直接编辑或删除；
 * - 全部持久化在 AppSettings.themeCustomJson（ThemeCustoms 序列化），保存即刻全局生效。
 */
@Composable
fun ThemeCustomizationSection(
    settings: AppSettings,
    customs: Map<String, ThemeColorSet>,
) {
    val settingsRepo = LocalSettings.current
    val scope = rememberCoroutineScope()
    val selected = settings.themeName
    val isUserTheme = ThemeCustoms.isUserTheme(selected)
    val themeTitle = if (isUserTheme) {
        ThemeCustoms.displayName(selected)
    } else {
        ThemePalette.fromStorage(selected).label
    }

    var expanded by remember { mutableStateOf(false) }
    val snackbarMessage = remember { mutableStateOf<String?>(null) }
    val draft = remember { mutableStateMapOf<String, Long>() }
    var editingField by remember { mutableStateOf<String?>(null) }
    var saveAsDialog by remember { mutableStateOf(false) }

    fun effectiveSet(key: String): ThemeColorSet {
        val builtIn = builtinColorSet(ThemePalette.fromStorage(key))
        return (customs[key] ?: builtIn).mergedOver(builtIn)
    }

    val currentEffective = remember(selected, customs) { effectiveSet(selected) }

    LaunchedEffect(selected, settings.themeCustomJson) {
        val set = effectiveSet(selected)
        ThemeColorSet.FIELDS.forEach { (field, getter) ->
            getter(set)?.let { draft[field] = it }
        }
    }

    fun persist(next: Map<String, ThemeColorSet>, themeName: String = selected) {
        scope.launch {
            settingsRepo.update {
                it.copy(themeCustomJson = ThemeCustoms.serialize(next), themeName = themeName)
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
            .border(
                width = 0.8.dp,
                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f),
                shape = RoundedCornerShape(14.dp),
            )
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded },
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "主题定制",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = if (isUserTheme) {
                        "自定义「$themeTitle」（自建主题）"
                    } else {
                        "自定义「$themeTitle」配色、另存为新主题与重置"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(top = 6.dp),
                ) {
                    listOfNotNull(
                        currentEffective.lightBg,
                        currentEffective.lightInk,
                        currentEffective.highlight,
                        currentEffective.darkBg,
                    ).forEach { argb ->
                        Box(
                            modifier = Modifier
                                .size(14.dp)
                                .background(colorFromArgb(argb), CircleShape)
                                .border(0.5.dp, MaterialTheme.colorScheme.outline, CircleShape),
                        )
                    }
                }
            }
            WantTextButton(onClick = { expanded = !expanded }) {
                Text(if (expanded) "收起" else "展开定制")
            }
        }

        AnimatedVisibility(visible = expanded) {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp),
            ) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
                ThemeColorSet.FIELDS.forEach { (field, getter) ->
                    val value = draft[field] ?: getter(currentEffective) ?: 0xFF000000L
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(26.dp)
                                .background(colorFromArgb(value), CircleShape)
                                .border(0.5.dp, MaterialTheme.colorScheme.outline, CircleShape),
                        )
                        Column(modifier = Modifier.weight(1f).padding(start = 10.dp)) {
                            Text(
                                ThemeColorSet.LABELS[field] ?: field,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                "#%08X".format(value),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        WantTextButton(onClick = { editingField = field }) {
                            Text("修改")
                        }
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    WantButton(onClick = {
                        val updated = customs.toMutableMap()
                        if (isUserTheme) {
                            updated[selected] = ThemeColorSet(
                                lightBg = draft["lightBg"],
                                lightInk = draft["lightInk"],
                                lightMuted = draft["lightMuted"],
                                lightVariant = draft["lightVariant"],
                                lightOutline = draft["lightOutline"],
                                darkBg = draft["darkBg"],
                                darkInk = draft["darkInk"],
                                darkMuted = draft["darkMuted"],
                                darkVariant = draft["darkVariant"],
                                darkOutline = draft["darkOutline"],
                                highlight = draft["highlight"],
                            )
                        } else {
                            // 与出厂配色对比，只保存覆盖项。
                            val factory = builtinColorSet(ThemePalette.fromStorage(selected))
                            updated[selected] = ThemeColorSet(
                                lightBg = draft["lightBg"]?.takeIf { it != factory.lightBg },
                                lightInk = draft["lightInk"]?.takeIf { it != factory.lightInk },
                                lightMuted = draft["lightMuted"]?.takeIf { it != factory.lightMuted },
                                lightVariant = draft["lightVariant"]?.takeIf { it != factory.lightVariant },
                                lightOutline = draft["lightOutline"]?.takeIf { it != factory.lightOutline },
                                darkBg = draft["darkBg"]?.takeIf { it != factory.darkBg },
                                darkInk = draft["darkInk"]?.takeIf { it != factory.darkInk },
                                darkMuted = draft["darkMuted"]?.takeIf { it != factory.darkMuted },
                                darkVariant = draft["darkVariant"]?.takeIf { it != factory.darkVariant },
                                darkOutline = draft["darkOutline"]?.takeIf { it != factory.darkOutline },
                                highlight = draft["highlight"]?.takeIf { it != factory.highlight },
                            )
                        }
                        persist(updated)
                        snackbarMessage.value = "已保存并应用"
                    }) {
                        Text("保存修改")
                    }
                    WantTextButton(onClick = { saveAsDialog = true }) {
                        Text("另存为新主题")
                    }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (!isUserTheme) {
                        WantTextButton(onClick = {
                            val updated = customs.toMutableMap()
                            updated.remove(selected)
                            persist(updated)
                            snackbarMessage.value = "已重置为出厂配色"
                        }) {
                            Text("重置此主题")
                        }
                    } else {
                        WantTextButton(onClick = {
                            val updated = customs.toMutableMap()
                            updated.remove(selected)
                            persist(updated, themeName = ThemePalette.PAPER.name)
                            snackbarMessage.value = "已删除主题"
                        }) {
                            Text("删除此主题")
                        }
                    }
                }
            }
        }
    }

    // 单个颜色的编辑弹窗：预设色板 + 任意十六进制值。
    editingField?.let { field ->
        val current = draft[field] ?: 0xFF000000L
        var hexInput by remember(field) { mutableStateOf("#%08X".format(current)) }
        WantAlertDialog(
            onDismissRequest = { editingField = null },
            title = { Text(ThemeColorSet.LABELS[field] ?: field) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Tag.PALETTE.forEach { preset ->
                            Box(
                                modifier = Modifier
                                    .size(30.dp)
                                    .background(colorFromArgb(preset), CircleShape)
                                    .clickable { hexInput = "#%08X".format(preset) }
                                    .border(
                                        width = if (preset == current) 2.dp else 0.5.dp,
                                        color = MaterialTheme.colorScheme.primary,
                                        shape = CircleShape,
                                    ),
                            )
                        }
                    }
                    WantTextField(
                        value = hexInput,
                        onValueChange = { hexInput = it },
                        label = "ARGB 十六进制，如 #FF3F2A1A",
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                WantTextButton(onClick = {
                    parseArgb(hexInput)?.let { draft[field] = it }
                    editingField = null
                }) { Text("确定") }
            },
            dismissButton = {
                WantTextButton(onClick = { editingField = null }) { Text("取消") }
            },
        )
    }

    if (saveAsDialog) {
        var name by remember { mutableStateOf("") }
        WantAlertDialog(
            onDismissRequest = { saveAsDialog = false },
            title = { Text("另存为新主题") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    WantTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = "主题名称",
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        draft.entries.take(3).forEach { (_, value) ->
                            Box(
                                modifier = Modifier
                                    .size(24.dp)
                                    .background(colorFromArgb(value), RoundedCornerShape(6.dp)),
                            )
                        }
                        Text(
                            "保存当前配色为自建主题",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            confirmButton = {
                WantTextButton(onClick = {
                    val clean = name.trim()
                    if (clean.isEmpty()) return@WantTextButton
                    val key = ThemeCustoms.userKey(clean)
                    val updated = customs.toMutableMap()
                    updated[key] = ThemeColorSet(
                        lightBg = draft["lightBg"],
                        lightInk = draft["lightInk"],
                        lightMuted = draft["lightMuted"],
                        lightVariant = draft["lightVariant"],
                        lightOutline = draft["lightOutline"],
                        darkBg = draft["darkBg"],
                        darkInk = draft["darkInk"],
                        darkMuted = draft["darkMuted"],
                        darkVariant = draft["darkVariant"],
                        darkOutline = draft["darkOutline"],
                        highlight = draft["highlight"],
                    )
                    persist(updated, themeName = key)
                    saveAsDialog = false
                    snackbarMessage.value = "已创建主题：$clean"
                }) { Text("创建") }
            },
            dismissButton = {
                WantTextButton(onClick = { saveAsDialog = false }) { Text("取消") }
            },
        )
    }

    snackbarMessage.value?.let { message ->
        WantAlertDialog(
            onDismissRequest = { snackbarMessage.value = null },
            title = { Text(message) },
            confirmButton = {
                WantTextButton(onClick = { snackbarMessage.value = null }) { Text("好") }
            },
        )
    }
}

/** 解析 "#AARRGGBB" / "AARRGGBB" / "#RRGGBB" / "RRGGBB" 为 ARGB Long。 */
private fun parseArgb(raw: String): Long? {
    val hex = raw.trim().removePrefix("#")
    return when (hex.length) {
        6 -> (0xFF000000L or (hex.toLongOrNull(16) ?: return null))
        8 -> hex.toLongOrNull(16)
        else -> null
    }
}
