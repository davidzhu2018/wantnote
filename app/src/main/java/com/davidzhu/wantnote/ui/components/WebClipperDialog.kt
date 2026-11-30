package com.davidzhu.wantnote.ui.components

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.davidzhu.wantnote.data.NoteBox
import com.davidzhu.wantnote.transfer.ClippedArticle
import com.davidzhu.wantnote.transfer.WebClipperService
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text

/**
 * 0.24.0：网页剪藏弹窗。
 *
 * - 打开时自动检查剪贴板并提取其中的 URL，检测到链接时主动提示用户是否剪藏；
 * - 支持手动输入/粘贴链接；
 * - 支持选择目标卡片盒，默认选中名为「剪藏」的卡片盒（不存在时会在剪藏保存阶段自动创建）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WebClipperDialog(
    boxes: List<NoteBox>,
    onDismiss: () -> Unit,
    onClipped: (article: ClippedArticle, targetBoxName: String, targetBoxId: String?) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var urlInput by remember { mutableStateOf("") }
    var clipboardUrls by remember { mutableStateOf<List<String>>(emptyList()) }
    var clipboardDismissed by remember { mutableStateOf(false) }
    var clipping by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    val existingClipBox = remember(boxes) {
        boxes.firstOrNull { it.name.trim() == WebClipperService.DEFAULT_CLIP_BOX_NAME }
    }
    // null 表示使用默认「剪藏」卡片盒（存在则归入，不存在则自动创建）
    var selectedBoxId by remember(existingClipBox?.id) { mutableStateOf(existingClipBox?.id) }

    LaunchedEffect(Unit) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val clipText = runCatching {
            cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
        }.getOrNull()
        clipboardUrls = WebClipperService.extractUrls(clipText)
    }

    fun startClip(rawUrl: String) {
        if (clipping) return
        val normalized = WebClipperService.normalizeUrl(rawUrl)
        if (normalized == null) {
            errorMessage = "请输入有效的网页链接（以 http:// 或 https:// 开头）"
            return
        }
        errorMessage = null
        clipping = true
        scope.launch {
            val result = WebClipperService.clipUrl(normalized)
            clipping = false
            result.onSuccess { article ->
                val chosenBox = selectedBoxId?.let { id -> boxes.firstOrNull { it.id == id } }
                val targetName = chosenBox?.name ?: WebClipperService.DEFAULT_CLIP_BOX_NAME
                onClipped(article, targetName, chosenBox?.id)
            }.onFailure { err ->
                errorMessage = err.message ?: "网页剪藏失败，请检查网络或链接是否可访问"
            }
        }
    }

    WantAlertDialog(
        onDismissRequest = { if (!clipping) onDismiss() },
        title = { Text("网页剪藏") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val detectedUrl = clipboardUrls.firstOrNull()
                if (detectedUrl != null && !clipboardDismissed) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f))
                            .border(0.8.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "检测到剪贴板链接，是否剪藏？",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = detectedUrl,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            WantButton(
                                onClick = {
                                    urlInput = detectedUrl
                                    startClip(detectedUrl)
                                },
                                enabled = !clipping,
                            ) {
                                Text("立即剪藏")
                            }
                            WantTextButton(
                                onClick = {
                                    urlInput = detectedUrl
                                    clipboardDismissed = true
                                },
                                enabled = !clipping,
                            ) {
                                Text("仅填入链接")
                            }
                            WantTextButton(
                                onClick = { clipboardDismissed = true },
                                enabled = !clipping,
                            ) {
                                Text("忽略")
                            }
                        }
                    }
                }

                WantTextField(
                    value = urlInput,
                    onValueChange = {
                        urlInput = it
                        errorMessage = null
                    },
                    label = "粘贴或输入网页链接（https://...）",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                Text(
                    text = "存入卡片盒（默认「剪藏」，不存在将自动创建）",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (existingClipBox == null) {
                        WantFilterChip(
                            selected = selectedBoxId == null,
                            onClick = { selectedBoxId = null },
                            label = { Text("剪藏（自动新建）") },
                        )
                    }
                    boxes.forEach { box ->
                        WantFilterChip(
                            selected = selectedBoxId == box.id,
                            onClick = { selectedBoxId = box.id },
                            label = { Text(box.name) },
                        )
                    }
                }

                if (clipping) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "正在抓取并解析网页正文…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    WantLinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }

                if (errorMessage != null) {
                    Text(
                        text = errorMessage.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            WantButton(
                onClick = { startClip(urlInput) },
                enabled = !clipping && urlInput.isNotBlank(),
            ) {
                Text(if (clipping) "剪藏中…" else "开始剪藏")
            }
        },
        dismissButton = {
            WantTextButton(
                onClick = onDismiss,
                enabled = !clipping,
            ) {
                Text("取消")
            }
        },
    )
}
