package com.davidzhu.wantnote.ui.onboarding

import android.content.Context
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.davidzhu.wantnote.ui.components.WantButton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 0.38.0：新用户首次启动引导状态持久化（仅首次弹出，跳过或完成后不再弹出）。
 */
object OnboardingStore {
    private const val PREFS_NAME = "wantnote_onboarding"
    private const val KEY_COMPLETED = "onboarding_completed_v1"

    @Volatile
    private var loaded = false
    private val _shouldShow = MutableStateFlow(false)

    fun observeShouldShow(context: Context): StateFlow<Boolean> {
        ensureLoaded(context)
        return _shouldShow.asStateFlow()
    }

    fun isCompleted(context: Context): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_COMPLETED, false)
    }

    fun markCompleted(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(KEY_COMPLETED, true).apply()
        loaded = true
        _shouldShow.value = false
    }

    fun triggerReplay() {
        loaded = true
        _shouldShow.value = true
    }

    private fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            _shouldShow.value = !isCompleted(context)
            loaded = true
        }
    }
}

private data class OnboardingPageItem(
    val badge: String,
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
    val highlights: List<Pair<String, String>>,
)

private val ONBOARDING_PAGES = listOf(
    OnboardingPageItem(
        badge = "1 / 4 · 核心编辑器",
        title = "卡片大纲与双链编辑器",
        subtitle = "兼顾所见即所得与 Markdown 源码双模式，让长短笔记都顺手流畅。",
        icon = Icons.Outlined.EditNote,
        highlights = listOf(
            "大纲与源码自由切换" to "支持缩进大纲、标题、任务清单、引用、表格、图片、音视频与文件附件，右上角可随时切换 Markdown 源码模式。",
            "工具栏自定义与 GamePad" to "可在「设置 → 编辑器设置」中拖拽调整工具栏顺序；内置 Markdown GamePad 手柄，单手高效移动光标与排版。",
            "双链、多选与识图生图" to "输入 @ 快速建立笔记双向链接；支持多选段落批量复制、删除或一键带入「AI 生图」，也支持工具栏「OCR 识别」提取图片文字。",
        ),
    ),
    OnboardingPageItem(
        badge = "2 / 4 · AI 智能创作",
        title = "按需配置你的 AI 助手",
        subtitle = "在「设置 → AI 设置」填入各平台 API Key（本机加密存储），即刻解锁全套 AI 能力。",
        icon = Icons.Outlined.AutoAwesome,
        highlights = listOf(
            "大模型与自动整理" to "支持 DeepSeek、智谱、千问、Kimi 及自定义 OpenAI 兼容接口，可自动生成标题、标签、归类卡片盒，并支持卡片 AI 总结与商业洞察。",
            "OCR 识图与语音转录" to "分别支持硅基流动、千问 VL、阿里云 NLS、Groq Whisper 等多方案，配置时可一键测试连通性。",
            "AI 图像生成与独立开关" to "支持硅基流动、豆包、千问等生图模型，内置「日系漫画插图」「通用风格」并支持自定义风格；在「AI 能力选择」中可随时单独开关每项能力。",
        ),
    ),
    OnboardingPageItem(
        badge = "3 / 4 · 同步与图床",
        title = "第三方云同步与图床托管",
        subtitle = "你的数据始终归你掌控，支持多端增量同步与附件图床分流。",
        icon = Icons.Outlined.CloudSync,
        highlights = listOf(
            "WebDAV / S3 增量云同步" to "在「设置 → 备份与同步 → 云同步」配置 WebDAV 或 S3（兼容 Cloudflare R2 / MinIO / 阿里云 OSS），自动同步笔记变更与删除记录。",
            "图床设置与一键复用" to "在「设置 → 内容管理 → 图床设置」可接入 GitHub、S3、阿里云、七牛云等主流图床，也可直接勾选复用已配好的 S3 / WebDAV 同步服务。",
            "灵活切换附件来源" to "点击主页卡片右上角「…」→「外观与附件」，可随时将单篇笔记附件在本地与在线图床之间互转。",
        ),
    ),
    OnboardingPageItem(
        badge = "4 / 4 · 生态与剪藏",
        title = "生态互联与全平台网页剪藏",
        subtitle = "打通主流知识管理工具与内容平台，灵感一站汇聚。",
        icon = Icons.Outlined.Hub,
        highlights = listOf(
            "生态互联双向同步与发送" to "在「设置 → 生态互联」支持 Dinox、语雀、得到大脑（Get 笔记）、写拉松 Writeathon 双向同步及自定义规则，支持 Flomo、inBox 笔记一键发送及 Readwise / 微信读书导入。",
            "多平台一键网页剪藏" to "点击首页底部「+」→「网页剪藏」，支持公众号、小红书、B站、小宇宙（含合集）、YouTube（含 Shorts）、X、豆瓣、知乎、抖音与微信视频号。",
            "卡片右上角「…」快捷菜单" to "点按任意笔记卡片右上角「…」按钮（或长按卡片），即可通过精简分组菜单快速完成标记、AI 工具与跨平台发送。",
        ),
    ),
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun OnboardingDialog(
    onFinish: () -> Unit,
) {
    val pagerState = rememberPagerState(pageCount = { ONBOARDING_PAGES.size })
    val scope = rememberCoroutineScope()

    Dialog(
        onDismissRequest = onFinish,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.93f)
                .heightIn(max = 660.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(MiuixTheme.colorScheme.surface)
                .border(
                    1.dp,
                    MiuixTheme.colorScheme.outline.copy(alpha = 0.35f),
                    RoundedCornerShape(24.dp),
                )
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 顶部栏：欢迎标识 + 跳过按钮
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "欢迎使用想记",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                )
                WantButton(onClick = onFinish) {
                    Text("跳过")
                }
            }

            // 滑动引导页主体
            HorizontalPager(
                state = pagerState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false),
            ) { pageIdx ->
                val item = ONBOARDING_PAGES[pageIdx]
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = item.icon,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                        Column {
                            Text(
                                text = item.badge,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = item.title,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }

                    Text(
                        text = item.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    item.highlights.forEach { (head, body) ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.72f))
                                .border(
                                    1.dp,
                                    MiuixTheme.colorScheme.outline.copy(alpha = 0.28f),
                                    RoundedCornerShape(14.dp),
                                )
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = head,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = body,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                }
            }

            // 页码指示点
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                repeat(ONBOARDING_PAGES.size) { idx ->
                    val active = pagerState.currentPage == idx
                    Box(
                        modifier = Modifier
                            .padding(horizontal = 4.dp)
                            .height(7.dp)
                            .width(if (active) 20.dp else 7.dp)
                            .clip(CircleShape)
                            .background(
                                if (active) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.outline.copy(alpha = 0.35f),
                            ),
                    )
                }
            }

            // 底部导航按钮
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (pagerState.currentPage > 0) {
                    WantButton(
                        onClick = {
                            scope.launch {
                                pagerState.animateScrollToPage(pagerState.currentPage - 1)
                            }
                        },
                    ) {
                        Text("上一步")
                    }
                }
                val isLast = pagerState.currentPage == ONBOARDING_PAGES.lastIndex
                WantButton(
                    onClick = {
                        if (isLast) {
                            onFinish()
                        } else {
                            scope.launch {
                                pagerState.animateScrollToPage(pagerState.currentPage + 1)
                            }
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (isLast) "开始使用想记" else "下一步")
                }
            }
        }
    }
}
