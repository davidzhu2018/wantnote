package com.davidzhu.wantnote.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.davidzhu.wantnote.data.UiStyle
import com.davidzhu.wantnote.ui.components.WantListItem
import com.davidzhu.wantnote.ui.components.WantScaffold
import com.davidzhu.wantnote.ui.components.WantTopBar
import com.davidzhu.wantnote.ui.theme.LocalUiStyle
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

data class SettingsEntry(
    val title: String,
    val subtitle: String,
    val route: String,
)

data class SettingsGroup(
    val title: String,
    val entries: List<SettingsEntry>,
)

/** 0.25.4：设置页按使用心智分为 5 组独立卡片。 */
val SettingsGroups = listOf(
    SettingsGroup(
        title = "账号与概览",
        entries = listOf(
            SettingsEntry("账号管理", "设置用户名与头像", "settings/account"),
            SettingsEntry("数据统计", "笔记与卡片盒统计、时段分布与创作热力图", "settings/stats"),
        ),
    ),
    SettingsGroup(
        title = "外观与编辑",
        entries = listOf(
            SettingsEntry("通用设置", "界面风格、主题配色与定制、日夜切换", "settings/general"),
            SettingsEntry("编辑器设置", "界面字体、字号", "settings/editor"),
        ),
    ),
    SettingsGroup(
        title = "内容管理",
        entries = listOf(
            SettingsEntry("卡片盒管理", "卡片盒增删查改", "settings/boxes"),
            SettingsEntry("标签管理", "增删查改、颜色和子标签", "settings/tags"),
            SettingsEntry("附件管理", "文件、图片、音频、视频与压缩", "settings/attachments"),
            SettingsEntry("剪藏管理", "剪藏总开关、内容控制与自动转录", "settings/clipper"),
            SettingsEntry("图床设置", "主流图床配置与笔记/剪藏附件存储位置", "settings/imagehost"),
        ),
    ),
    SettingsGroup(
        title = "数据与智能",
        entries = listOf(
            SettingsEntry("备份与同步", "本地备份/恢复与 WebDAV / S3 云同步", "settings/sync"),
            SettingsEntry("导入导出", "Markdown、HTML、flomo 等笔记导入与导出", "settings/importexport"),
            SettingsEntry("生态互联", "双向同步、单向同步与桥接互联", "settings/ecosystem"),
            SettingsEntry("AI设置", "模型、语音转录与密钥（仅保存在本机）", "settings/ai"),
        ),
    ),
    SettingsGroup(
        title = "其他",
        entries = listOf(
            SettingsEntry("关于", "版本、更新日志与检查更新", "settings/about"),
        ),
    ),
)

val SettingsEntries: List<SettingsEntry> = SettingsGroups.flatMap { it.entries }

@Composable
fun SettingsScreen(onOpen: (String) -> Unit) {
    WantScaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            WantTopBar(
                title = "设置",
            )
        },
    ) { padding ->
        val isCoui = LocalUiStyle.current == UiStyle.COUI
        val titleStyle = MiuixTheme.textStyles.body1
        val descSizeSp = (titleStyle.fontSize.value - 2f).coerceAtLeast(11f).sp
        val cardRadius = if (isCoui) 22.dp else 16.dp
        val cardShape = RoundedCornerShape(cardRadius)

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            items(SettingsGroups, key = { it.title }) { group ->
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = group.title,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 8.dp, bottom = 6.dp),
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(cardShape)
                            .background(MiuixTheme.colorScheme.surface)
                            .border(
                                width = 0.8.dp,
                                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f),
                                shape = cardShape,
                            ),
                    ) {
                        group.entries.forEachIndexed { idx, entry ->
                            WantListItem(
                                leadingContent = {
                                    SettingsColorIcon(
                                        spec = SettingsIcons.forRoute(entry.route),
                                        size = 32.dp,
                                    )
                                },
                                headlineContent = {
                                    Text(
                                        text = entry.title,
                                        style = titleStyle,
                                        fontWeight = FontWeight.Medium,
                                        color = MiuixTheme.colorScheme.onSurface,
                                    )
                                },
                                supportingContent = {
                                    Text(
                                        text = entry.subtitle,
                                        style = MiuixTheme.textStyles.footnote1.copy(fontSize = descSizeSp),
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    )
                                },
                                trailingContent = {
                                    Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null)
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onOpen(entry.route) },
                            )
                            if (idx < group.entries.lastIndex) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                    color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f),
                                )
                            }
                        }
                    }
                }
            }
            item {
                Spacer(modifier = Modifier.height(12.dp))
            }
        }
    }
}
