package com.davidzhu.wantnote.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.davidzhu.wantnote.sync.EcosystemSyncTaskRecord
import com.davidzhu.wantnote.sync.EcosystemTaskManager
import com.davidzhu.wantnote.sync.EcosystemTaskStatus
import com.davidzhu.wantnote.ui.components.WantFilterChip
import com.davidzhu.wantnote.ui.components.WantTextButton
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 0.41.1：后台任务实时进度横幅。
 * - `platformKey == null` 时展示所有生态平台正在运行的后台任务（用于生态互联首页）。
 * - 指定 `platformKey` 时仅展示当前平台正在运行的后台任务（用于各平台子页顶部，离开页面后返回仍可看到实时进度）。
 */
@Composable
internal fun EcosystemRunningTasksBanner(
    platformKey: String? = null,
    onOpenHistory: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val allTasks by EcosystemTaskManager.observe(context).collectAsStateWithLifecycle()
    val running = remember(allTasks, platformKey) {
        allTasks.filter { rec ->
            rec.status == EcosystemTaskStatus.RUNNING &&
                (platformKey == null || rec.platformKey.equals(platformKey, ignoreCase = true))
        }
    }
    if (running.isEmpty()) return

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f))
            .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "后台同步任务进行中（${running.size}）· 离开页面不会中断",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f),
            )
            if (onOpenHistory != null) {
                WantTextButton(onClick = onOpenHistory) {
                    Text("任务记录")
                }
            }
        }
        running.forEach { task ->
            val pct = (task.progress.coerceIn(0f, 1f) * 100).toInt()
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "[${task.platformLabel}] ${task.title}",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "$pct%",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Text(
                    text = "${task.direction} · ${task.stageMessage.ifBlank { "执行中…" }}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                LinearProgressIndicator(
                    progress = { task.progress.coerceIn(0.04f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp)),
                )
            }
        }
    }
}

private enum class HistoryStatusFilter(val label: String) {
    ALL("全部"),
    RUNNING("进行中"),
    SUCCESS("成功"),
    FAILED("失败"),
}

/**
 * 0.41.1：生态互联同步任务与历史记录子页。
 * 展示所有手动拉取、同步规则（单向/双向）、桥接规则（单向/双向）的实时进度与历史详情：
 * 同步方向、同步内容、状态、结果与报错信息。
 */
@Composable
internal fun EcosystemHistorySubPage(snackbar: SnackbarHostState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val allRecords by EcosystemTaskManager.observe(context).collectAsStateWithLifecycle()
    var filter by remember { mutableStateOf(HistoryStatusFilter.ALL) }

    val runningCount = remember(allRecords) { allRecords.count { it.status == EcosystemTaskStatus.RUNNING } }
    val successCount = remember(allRecords) { allRecords.count { it.status == EcosystemTaskStatus.SUCCESS } }
    val failedCount = remember(allRecords) { allRecords.count { it.status == EcosystemTaskStatus.FAILED } }

    val filtered = remember(allRecords, filter) {
        when (filter) {
            HistoryStatusFilter.ALL -> allRecords
            HistoryStatusFilter.RUNNING -> allRecords.filter { it.status == EcosystemTaskStatus.RUNNING }
            HistoryStatusFilter.SUCCESS -> allRecords.filter { it.status == EcosystemTaskStatus.SUCCESS }
            HistoryStatusFilter.FAILED -> allRecords.filter { it.status == EcosystemTaskStatus.FAILED }
        }
    }

    val timeFmt = remember { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "共 ${allRecords.size} 条 · 进行中 $runningCount · 成功 $successCount · 失败 $failedCount",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            if (successCount + failedCount > 0) {
                WantTextButton(
                    onClick = {
                        EcosystemTaskManager.clearFinishedHistory(context)
                        scope.launch { snackbar.showSnackbar("已清空已完成的同步历史记录") }
                    },
                ) {
                    Text("清空记录")
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            HistoryStatusFilter.entries.forEach { item ->
                WantFilterChip(
                    selected = filter == item,
                    onClick = { filter = item },
                    label = { Text(item.label) },
                )
            }
        }

        if (filtered.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.65f))
                    .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f), RoundedCornerShape(16.dp))
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "暂无符合条件的同步任务记录",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "在生态互联中发起任意平台的手动单向拉取、同步规则或桥接同步后，任务会在后台运行并自动记录到此页面。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            filtered.forEach { rec ->
                EcosystemTaskHistoryCard(
                    record = rec,
                    timeFmt = timeFmt,
                    onCopyError = { errText ->
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("WantNote Sync Error", errText))
                        scope.launch { snackbar.showSnackbar("已复制报错信息") }
                    },
                )
            }
        }

        Spacer(modifier = Modifier.height(24.dp))
    }
}

@Composable
private fun EcosystemTaskHistoryCard(
    record: EcosystemSyncTaskRecord,
    timeFmt: SimpleDateFormat,
    onCopyError: (String) -> Unit,
) {
    val statusColor = when (record.status) {
        EcosystemTaskStatus.RUNNING -> MaterialTheme.colorScheme.primary
        EcosystemTaskStatus.SUCCESS -> Color(0xFF2E7D32)
        EcosystemTaskStatus.FAILED -> MaterialTheme.colorScheme.error
    }
    val statusBg = when (record.status) {
        EcosystemTaskStatus.RUNNING -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
        EcosystemTaskStatus.SUCCESS -> Color(0xFF2E7D32).copy(alpha = 0.14f)
        EcosystemTaskStatus.FAILED -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.72f))
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "[${record.platformLabel}] ${record.title}",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = record.status.label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = statusColor,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(statusBg)
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }

        Text(
            text = "任务类型：${record.taskType}  ·  同步方向：${record.direction}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (record.contentSummary.isNotBlank()) {
            Text(
                text = "同步内容：${record.contentSummary}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }

        if (record.status == EcosystemTaskStatus.RUNNING) {
            val pct = (record.progress.coerceIn(0f, 1f) * 100).toInt()
            Text(
                text = "当前进度：$pct% · ${record.stageMessage.ifBlank { "后台执行中…" }}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            LinearProgressIndicator(
                progress = { record.progress.coerceIn(0.04f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp)),
            )
        }

        if (record.resultSummary.isNotBlank()) {
            Text(
                text = "同步结果：${record.resultSummary}",
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                color = if (record.status == EcosystemTaskStatus.SUCCESS) Color(0xFF2E7D32) else MaterialTheme.colorScheme.onSurface,
            )
        }

        if (record.errorMessage.isNotBlank()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f))
                    .border(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "报错信息",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.error,
                    )
                    WantTextButton(onClick = { onCopyError(record.errorMessage) }) {
                        Text("复制")
                    }
                }
                Text(
                    text = record.errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
        }

        val startStr = if (record.startedAt > 0L) timeFmt.format(Date(record.startedAt)) else "-"
        val durStr = if (record.status == EcosystemTaskStatus.RUNNING) {
            "进行中"
        } else {
            "耗时 ${EcosystemTaskManager.formatDuration(record.durationMs)}"
        }
        Text(
            text = "开始时间：$startStr  ·  $durStr",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
