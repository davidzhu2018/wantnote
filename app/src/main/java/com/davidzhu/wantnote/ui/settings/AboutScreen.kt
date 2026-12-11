package com.davidzhu.wantnote.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.davidzhu.wantnote.BuildConfig
import com.davidzhu.wantnote.R
import com.davidzhu.wantnote.data.AppSettings
import com.davidzhu.wantnote.ui.LocalSettings
import com.davidzhu.wantnote.ui.components.WantAlertDialog
import com.davidzhu.wantnote.ui.components.WantButton
import com.davidzhu.wantnote.ui.components.WantCheckbox
import com.davidzhu.wantnote.ui.components.WantTextButton
import com.davidzhu.wantnote.update.ChangelogRegistry
import com.davidzhu.wantnote.update.UpdateCheck
import com.davidzhu.wantnote.update.UpdateCheckResult
import com.davidzhu.wantnote.update.UpdateInfo
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AboutScreen(
    onBack: () -> Unit,
    onUpdateStatus: (UpdateInfo?) -> Unit = {},
) {
    val context = LocalContext.current
    val settingsRepo = LocalSettings.current
    val settings by settingsRepo.observe().collectAsStateWithLifecycle(initialValue = AppSettings.DEFAULT)
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var checking by remember { mutableStateOf(false) }
    var prompt by remember { mutableStateOf<UpdateInfo?>(null) }
    var showChangelog by remember { mutableStateOf(false) }
    var crashLogText by remember { mutableStateOf<String?>(null) }
    var showCrashLog by remember { mutableStateOf(false) }

    fun openUrl(url: String) {
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }
    }

    // 0.17.0：若已勾选「自动检查更新」，每次进入关于菜单时自动检查一次更新，发现新版则弹窗提示。
    LaunchedEffect(Unit) {
        val current = runCatching { settingsRepo.get() }.getOrNull()
        if (current == null || current.autoCheckUpdate) {
            if (!checking) {
                checking = true
                when (val result = UpdateCheck.check()) {
                    is UpdateCheckResult.Available -> {
                        onUpdateStatus(result.info)
                        prompt = result.info
                    }
                    UpdateCheckResult.UpToDate -> {
                        onUpdateStatus(null)
                    }
                    else -> Unit
                }
                checking = false
            }
        }
    }

    val titleStyle = MiuixTheme.textStyles.body1
    val descSizeSp = (titleStyle.fontSize.value - 2f).coerceAtLeast(11f).sp

    SettingsSubScaffold(title = "关于", onBack = onBack, snackbar = snackbar) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Top,
        ) {
            Image(
                painter = painterResource(id = R.drawable.wantnote_logo),
                contentDescription = "想记",
                modifier = Modifier
                    .size(120.dp)
                    .clip(RoundedCornerShape(24.dp)),
            )
            Spacer(modifier = Modifier.height(20.dp))
            Text("想记，想记就记！", style = MaterialTheme.typography.headlineSmall)
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                "当前版本 ${BuildConfig.VERSION_NAME}",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(24.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.65f))
                    .border(1.dp, MiuixTheme.colorScheme.outline.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
                    .clickable {
                        val next = !settings.autoCheckUpdate
                        scope.launch { settingsRepo.update { it.copy(autoCheckUpdate = next) } }
                    }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SettingsColorIcon(spec = SettingsIcons.AutoUpdate, size = 30.dp)
                WantCheckbox(
                    checked = settings.autoCheckUpdate,
                    onCheckedChange = { checked ->
                        scope.launch { settingsRepo.update { it.copy(autoCheckUpdate = checked) } }
                    },
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "自动检查更新",
                        style = titleStyle,
                        fontWeight = FontWeight.Medium,
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "开启后，每次冷启动或进入关于页面时自动检查新版本",
                        style = MiuixTheme.textStyles.footnote1.copy(fontSize = descSizeSp),
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
            WantButton(
                onClick = {
                    if (checking) return@WantButton
                    checking = true
                    scope.launch {
                        when (val result = UpdateCheck.check()) {
                            is UpdateCheckResult.Available -> {
                                onUpdateStatus(result.info)
                                prompt = result.info
                            }
                            UpdateCheckResult.UpToDate -> {
                                onUpdateStatus(null)
                                snackbar.showSnackbar("已是最新版本 ${BuildConfig.VERSION_NAME}")
                            }
                            is UpdateCheckResult.OpenReleases -> {
                                snackbar.showSnackbar(result.reason)
                                openUrl(result.url)
                            }
                            is UpdateCheckResult.Error -> snackbar.showSnackbar(result.message)
                        }
                        checking = false
                    }
                },
                enabled = !checking,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (checking) "正在检查…" else "检查更新")
            }
            Spacer(modifier = Modifier.height(10.dp))
            WantTextButton(
                onClick = { showChangelog = true },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("更新日志")
            }
            Spacer(modifier = Modifier.height(10.dp))
            WantTextButton(
                onClick = {
                    crashLogText = com.davidzhu.wantnote.data.CrashLogStore.readLastCrash(context)
                    if (crashLogText.isNullOrBlank()) {
                        scope.launch { snackbar.showSnackbar("暂无最近崩溃日志") }
                    } else {
                        showCrashLog = true
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("查看最近崩溃日志")
            }
        }
    }

    if (showCrashLog && !crashLogText.isNullOrBlank()) {
        val logText = crashLogText.orEmpty()
        WantAlertDialog(
            onDismissRequest = { showCrashLog = false },
            title = { Text("最近崩溃日志") },
            text = {
                Text(
                    text = logText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            },
            confirmButton = {
                WantTextButton(
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("想记崩溃日志", logText))
                        showCrashLog = false
                        scope.launch { snackbar.showSnackbar("已复制崩溃日志") }
                    },
                ) { Text("复制日志") }
            },
            dismissButton = {
                WantTextButton(
                    onClick = {
                        com.davidzhu.wantnote.data.CrashLogStore.clear(context)
                        crashLogText = null
                        showCrashLog = false
                        scope.launch { snackbar.showSnackbar("已清空崩溃日志") }
                    },
                ) { Text("清空") }
            },
        )
    }

    if (showChangelog) {
        val releases = remember { ChangelogRegistry.allReleases() }
        WantAlertDialog(
            onDismissRequest = { showChangelog = false },
            title = { Text("更新日志") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = "提示：长按任意版本卡片即可复制该条更新日志。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    releases.forEach { entry ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.6f))
                                .combinedClickable(
                                    onClick = {},
                                    onLongClick = {
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                        val md = ChangelogRegistry.formatMarkdown(entry).trim()
                                        cm?.setPrimaryClip(ClipData.newPlainText("想记 v${entry.version} 更新日志", md))
                                        scope.launch { snackbar.showSnackbar("已复制 v${entry.version} 更新日志") }
                                    },
                                )
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "v${entry.version}",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                if (entry.date.isNotBlank()) {
                                    Text(
                                        text = entry.date,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            entry.items.forEach { line ->
                                Text(
                                    text = "• $line",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                WantTextButton(onClick = { showChangelog = false }) { Text("关闭") }
            },
        )
    }

    val info = prompt
    if (info != null) {
        WantAlertDialog(
            onDismissRequest = { prompt = null },
            title = { Text("发现新版本 ${info.versionName}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("GitHub 上的 ${info.releaseName} 新于当前的 ${BuildConfig.VERSION_NAME}。要下载吗？")
                    val notesText = info.releaseNotes.ifBlank { "本次更新包含功能优化与问题修复，点击下载升级即可体验。" }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.72f))
                            .border(1.dp, MiuixTheme.colorScheme.outline.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "v${info.versionName} 更新日志",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 220.dp)
                                .verticalScroll(rememberScrollState()),
                        ) {
                            Text(
                                text = notesText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                WantTextButton(
                    onClick = {
                        openUrl(info.apkUrl ?: info.htmlUrl)
                        prompt = null
                    },
                ) { Text("下载") }
            },
            dismissButton = {
                WantTextButton(onClick = { prompt = null }) { Text("稍后") }
            },
        )
    }
}
