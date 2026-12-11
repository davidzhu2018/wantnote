package com.davidzhu.wantnote.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.davidzhu.wantnote.transfer.ClipperSettingsStore
import com.davidzhu.wantnote.ui.components.WantSwitch
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Text

/**
 * 0.29.0：设置 → 内容管理 → 剪藏管理。
 * 包含：剪藏总开关、内容控制（图片/视频/音频）、转录功能（音频自动转录/视频自动转录）。
 */
@Composable
fun ClipperSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val settings by ClipperSettingsStore.observe(context).collectAsStateWithLifecycle()
    val masterOn = settings.enabled

    SettingsSubScaffold(title = "剪藏管理", onBack = onBack) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // 1. 剪藏总开关
            ClipperSectionCard(title = "剪藏总开关") {
                ClipperSwitchRow(
                    title = "开启网页剪藏",
                    icon = SettingsIcons.ClipperMaster,
                    subtitle = "关闭后将禁止剪藏，隐藏长按加号菜单与桌面快捷方式中的剪藏入口，下方设置项同步置灰",
                    checked = settings.enabled,
                    enabled = true,
                    onCheckedChange = { checked ->
                        ClipperSettingsStore.update(context) { it.copy(enabled = checked) }
                    },
                )
            }

            // 2. 剪贴板监听
            ClipperSectionCard(
                title = "剪贴板监听",
                modifier = Modifier.alpha(if (masterOn) 1f else 0.45f),
            ) {
                ClipperSwitchRow(
                    title = "自动监听剪贴板链接",
                    icon = SettingsIcons.ClipperClipboard,
                    subtitle = "进入应用时自动检测剪贴板中支持剪藏的链接并弹窗提示；点击取消或已剪藏过的链接不再重复提示",
                    checked = settings.autoWatchClipboard,
                    enabled = masterOn,
                    onCheckedChange = { checked ->
                        ClipperSettingsStore.update(context) { it.copy(autoWatchClipboard = checked) }
                    },
                )
            }

            // 3. 内容控制
            ClipperSectionCard(
                title = "内容控制",
                modifier = Modifier.alpha(if (masterOn) 1f else 0.45f),
            ) {
                ClipperSwitchRow(
                    title = "剪藏图片",
                    icon = SettingsIcons.ClipperImage,
                    subtitle = "保存网页与多图图集中的图片（默认开启）",
                    checked = settings.clipImages,
                    enabled = masterOn,
                    onCheckedChange = { checked ->
                        ClipperSettingsStore.update(context) { it.copy(clipImages = checked) }
                    },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.22f))
                ClipperSwitchRow(
                    title = "剪藏视频",
                    icon = SettingsIcons.ClipperVideo,
                    subtitle = "保存网页内嵌视频与短视频文件（默认开启）",
                    checked = settings.clipVideos,
                    enabled = masterOn,
                    onCheckedChange = { checked ->
                        ClipperSettingsStore.update(context) { it.copy(clipVideos = checked) }
                    },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.22f))
                ClipperSwitchRow(
                    title = "剪藏音频",
                    icon = SettingsIcons.ClipperAudio,
                    subtitle = "保存播客音频、微信语音等音频文件（默认开启）",
                    checked = settings.clipAudios,
                    enabled = masterOn,
                    onCheckedChange = { checked ->
                        ClipperSettingsStore.update(context) { it.copy(clipAudios = checked) }
                    },
                )
            }

            // 3. 转录功能
            ClipperSectionCard(
                title = "转录功能",
                modifier = Modifier.alpha(if (masterOn) 1f else 0.45f),
            ) {
                ClipperSwitchRow(
                    title = "音频自动转录",
                    icon = SettingsIcons.ClipperTranscribeAudio,
                    subtitle = "剪藏到音频后自动调用语音转录服务，并将文本追加到笔记正文",
                    checked = settings.autoTranscribeAudio,
                    enabled = masterOn,
                    onCheckedChange = { checked ->
                        ClipperSettingsStore.update(context) { it.copy(autoTranscribeAudio = checked) }
                    },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.22f))
                ClipperSwitchRow(
                    title = "视频自动转录",
                    icon = SettingsIcons.ClipperTranscribeVideo,
                    subtitle = "剪藏到视频后自动提取音轨并转录，将文本追加到笔记正文",
                    checked = settings.autoTranscribeVideo,
                    enabled = masterOn,
                    onCheckedChange = { checked ->
                        ClipperSettingsStore.update(context) { it.copy(autoTranscribeVideo = checked) }
                    },
                )
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun ClipperSectionCard(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surface)
                .border(0.8.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
                .padding(horizontal = 14.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            content()
        }
    }
}

@Composable
private fun ClipperSwitchRow(
    title: String,
    subtitle: String,
    icon: SettingsIconSpec,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SettingsColorIcon(spec = icon, size = 30.dp)
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.titleSmall)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        WantSwitch(
            checked = checked,
            onCheckedChange = { if (enabled) onCheckedChange(it) },
            enabled = enabled,
        )
    }
}
