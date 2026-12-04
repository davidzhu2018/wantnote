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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.davidzhu.wantnote.data.NoteBox
import com.davidzhu.wantnote.transfer.WebClipperHistoryStore
import com.davidzhu.wantnote.transfer.WebClipperService
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text

/**
 * 0.29.0：网页剪藏弹窗（异步后台队列版）。
 *
 * - 打开时自动检查剪贴板并提取其中的 URL，检测到链接时主动提示用户是否剪藏；
 * - 提交链接后立即加入后台异步任务队列并关闭弹窗，无需在界面等待，前台顶部会实时提示进度；
 * - 支持小宇宙合集链接自动拆解为任务队列，逐条剪藏。
 */
@Composable
fun WebClipperDialog(
    boxes: List<NoteBox>,
    initialPromptUrl: String? = null,
    onDismiss: () -> Unit,
    onSubmitAsync: (rawInput: String, targetBoxName: String, targetBoxId: String?) -> String?,
) {
    val context = LocalContext.current
    val historyStore = remember(context) { WebClipperHistoryStore(context) }

    var urlInput by remember(initialPromptUrl) { mutableStateOf(initialPromptUrl.orEmpty()) }
    var clipboardUrls by remember { mutableStateOf<List<String>>(emptyList()) }
    var clipboardDismissed by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var boxMenuExpanded by remember { mutableStateOf(false) }

    val existingClipBox = remember(boxes) {
        boxes.firstOrNull { it.name.trim() == WebClipperService.DEFAULT_CLIP_BOX_NAME }
    }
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
        clipboardUrls = WebClipperService.extractUrls(clipText).filter { historyStore.shouldPromptClipboard(it) }
    }

    fun submit(rawInput: String) {
        WebClipperService.extractUrls(rawInput).forEach { historyStore.markDismissed(it) }
        initialPromptUrl?.takeIf { it.isNotBlank() }?.let { historyStore.markDismissed(it) }
        clipboardUrls.forEach { historyStore.markDismissed(it) }
        val chosenBox = selectedBoxId?.let { id -> boxes.firstOrNull { it.id == id } }
        val targetName = chosenBox?.name ?: WebClipperService.DEFAULT_CLIP_BOX_NAME
        val err = onSubmitAsync(rawInput, targetName, chosenBox?.id)
        if (err != null) {
            errorMessage = err
        } else {
            errorMessage = null
        }
    }

    fun handleCancel() {
        val candidate = initialPromptUrl?.takeIf { it.isNotBlank() }
            ?: clipboardUrls.firstOrNull()
        if (!candidate.isNullOrBlank()) {
            historyStore.markDismissed(candidate)
        }
        onDismiss()
    }

    WantAlertDialog(
        onDismissRequest = ::handleCancel,
        title = { Text("网页剪藏") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .padding(top = 1.dp)
                            .size(16.dp),
                    )
                    Text(
                        text = "提交后将在后台异步剪藏，支持公众号、小红书、B站、小宇宙（含合集）、YouTube（含 Shorts）、X、豆瓣、知乎、微信视频号、抖音等平台。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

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
                                    submit(detectedUrl)
                                },
                            ) {
                                Text("后台剪藏")
                            }
                            WantTextButton(
                                onClick = {
                                    historyStore.markDismissed(detectedUrl)
                                    urlInput = detectedUrl
                                    clipboardDismissed = true
                                },
                            ) {
                                Text("仅填入")
                            }
                            WantTextButton(
                                onClick = {
                                    historyStore.markDismissed(detectedUrl)
                                    clipboardDismissed = true
                                },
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
                    label = "粘贴网页链接或小宇宙合集链接（支持多行）",
                    singleLine = false,
                    minLines = 2,
                    maxLines = 4,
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
                            .clickable { boxMenuExpanded = true }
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
                onClick = { submit(urlInput) },
                enabled = urlInput.isNotBlank(),
            ) {
                Text("开始后台剪藏")
            }
        },
        dismissButton = {
            WantTextButton(
                onClick = ::handleCancel,
            ) {
                Text("取消")
            }
        },
    )
}
