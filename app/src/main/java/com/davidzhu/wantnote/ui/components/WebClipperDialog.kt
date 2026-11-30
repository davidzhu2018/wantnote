package com.davidzhu.wantnote.ui.components

import android.content.ClipboardManager
import android.content.Context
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Folder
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
import com.davidzhu.wantnote.transfer.WebClipperHistoryStore
import com.davidzhu.wantnote.transfer.WebClipperService
import com.davidzhu.wantnote.ui.LocalMedia
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text

/**
 * 0.24.2：网页剪藏弹窗。
 *
 * - 打开时自动检查剪贴板并提取其中的 URL，检测到链接时主动提示用户是否剪藏；
 * - 目标卡片盒采用下拉列表选择，默认选中名为「剪藏」的卡片盒（不存在时会在剪藏保存阶段自动创建）；
 * - 剪藏时自动下载文章内图片（含微信公众号防盗链图片）保存到本机附件目录。
 */
@Composable
fun WebClipperDialog(
    boxes: List<NoteBox>,
    onDismiss: () -> Unit,
    onClipped: (article: ClippedArticle, targetBoxName: String, targetBoxId: String?) -> Unit,
) {
    val context = LocalContext.current
    val media = LocalMedia.current
    val scope = rememberCoroutineScope()
    val historyStore = remember(context) { WebClipperHistoryStore(context) }

    var urlInput by remember { mutableStateOf("") }
    var clipboardUrls by remember { mutableStateOf<List<String>>(emptyList()) }
    var clipboardDismissed by remember { mutableStateOf(false) }
    var clipping by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var boxMenuExpanded by remember { mutableStateOf(false) }

    val existingClipBox = remember(boxes) {
        boxes.firstOrNull { it.name.trim() == WebClipperService.DEFAULT_CLIP_BOX_NAME }
    }
    // null 表示使用默认「剪藏」卡片盒（存在则归入，不存在则自动创建）
    var selectedBoxId by remember(existingClipBox?.id) { mutableStateOf(existingClipBox?.id) }
    val selectedBoxLabel = remember(selectedBoxId, boxes) {
        selectedBoxId?.let { id -> boxes.firstOrNull { it.id == id }?.name }
            ?: "${WebClipperService.DEFAULT_CLIP_BOX_NAME}（自动新建）"
    }

    LaunchedEffect(Unit) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val clipText = runCatching {
            cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
        }.getOrNull()
        clipboardUrls = WebClipperService.extractUrls(clipText).filterNot { historyStore.isClipped(it) }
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
            val result = WebClipperService.clipUrl(
                rawUrl = normalized,
                saveLocalStream = { input, ext, maxBytes -> media.saveStream(input, ext, maxBytes) },
            )
            clipping = false
            result.onSuccess { article ->
                historyStore.markClipped(normalized)
                historyStore.markClipped(article.url)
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
                modifier = Modifier.fillMaxWidth(),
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
                                Text("仅填入")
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
                    text = "存入卡片盒",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Box(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                            .border(0.8.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                            .clickable(enabled = !clipping) { boxMenuExpanded = true }
                            .padding(horizontal = 12.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Folder,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = selectedBoxLabel,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(
                            imageVector = Icons.Outlined.ArrowDropDown,
                            contentDescription = "选择卡片盒",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    WantDropdownMenu(
                        expanded = boxMenuExpanded,
                        onDismissRequest = { boxMenuExpanded = false },
                    ) {
                        if (existingClipBox == null) {
                            WantDropdownMenuItem(
                                text = { Text("${WebClipperService.DEFAULT_CLIP_BOX_NAME}（自动新建）") },
                                trailingIcon = if (selectedBoxId == null) {
                                    { Icon(Icons.Outlined.Check, contentDescription = null) }
                                } else {
                                    null
                                },
                                onClick = {
                                    selectedBoxId = null
                                    boxMenuExpanded = false
                                },
                            )
                        }
                        boxes.forEach { box ->
                            WantDropdownMenuItem(
                                text = { Text(box.name) },
                                trailingIcon = if (selectedBoxId == box.id) {
                                    { Icon(Icons.Outlined.Check, contentDescription = null) }
                                } else {
                                    null
                                },
                                onClick = {
                                    selectedBoxId = box.id
                                    boxMenuExpanded = false
                                },
                            )
                        }
                    }
                }

                if (clipping) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "正在抓取网页正文、图片与音视频…",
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
