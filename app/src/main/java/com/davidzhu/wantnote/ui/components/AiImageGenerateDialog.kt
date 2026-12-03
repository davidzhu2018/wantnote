package com.davidzhu.wantnote.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.davidzhu.wantnote.ai.GeneratedImageResult
import com.davidzhu.wantnote.ai.ImageGenAspectRatio
import com.davidzhu.wantnote.ai.ImageGenProviderPreset
import com.davidzhu.wantnote.ai.ImageGenService
import com.davidzhu.wantnote.ai.ImageGenSettingsStore
import com.davidzhu.wantnote.ai.ImageGenStylePreset
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

enum class AiImageDialogMode {
    /** 首页卡片长按「AI 生成插图」：直接用默认提示词 + 笔记内容自动生成 */
    CARD_ILLUSTRATION,

    /** 编辑器工具栏 / 多选块「AI 生图」：可配置提示词、比例、风格、提供商与模型 */
    EDITOR_TOOL,
}

/**
 * 0.37.2：通用 AI 生图弹窗（兼容首页卡片插图与编辑器 AI 生图两种模式）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiImageGenerateDialog(
    mode: AiImageDialogMode,
    initialPrompt: String,
    noteTitleHint: String = "",
    onDismiss: () -> Unit,
    onInsertAtTop: (GeneratedImageResult) -> Unit,
    onInsertAtBottom: (GeneratedImageResult) -> Unit,
    onInsertAtCursor: ((GeneratedImageResult) -> Unit)? = null,
    onSaveAsNewNote: (GeneratedImageResult) -> Unit,
    onSavedToGallery: ((String) -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val config by ImageGenSettingsStore.observe(context).collectAsStateWithLifecycle()

    val configuredList = remember(config) { config.configuredProviders() }
    var selectedProvider by remember(config.activeProvider) { mutableStateOf(config.activeProvider) }
    var selectedModel by remember(selectedProvider, config) {
        mutableStateOf(config.resolvedModel(selectedProvider))
    }
    var promptText by remember(initialPrompt) { mutableStateOf(initialPrompt) }
    var selectedRatio by remember(config.defaultAspectRatio) { mutableStateOf(config.defaultAspectRatio) }
    var selectedStyle by remember(mode) {
        mutableStateOf(
            if (mode == AiImageDialogMode.CARD_ILLUSTRATION) {
                ImageGenStylePreset.DEFAULT_JOURNAL
            } else {
                ImageGenStylePreset.DEFAULT_JOURNAL
            },
        )
    }

    var generating by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var stage by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<GeneratedImageResult?>(null) }
    var savingGallery by remember { mutableStateOf(false) }
    var galleryTip by remember { mutableStateOf<String?>(null) }

    fun triggerGenerate() {
        if (generating) return
        generating = true
        progress = 0.05f
        stage = "正在准备生图请求…"
        errorMsg = null
        galleryTip = null
        scope.launch {
            val res = ImageGenService.generate(
                context = context,
                userContent = promptText,
                providerOverride = selectedProvider,
                modelOverride = selectedModel,
                aspectRatio = selectedRatio,
                style = selectedStyle,
                onProgress = { p, s ->
                    progress = p
                    stage = s
                },
            )
            generating = false
            res.fold(
                onSuccess = { gen ->
                    result = gen
                    errorMsg = null
                },
                onFailure = { err ->
                    errorMsg = err.message ?: "生成失败，请检查「设置 → AI 设置 → 图像生成模型设置」"
                },
            )
        }
    }

    // 卡片长按「AI 生成插图」模式自动立即开始生成
    LaunchedEffect(mode) {
        if (mode == AiImageDialogMode.CARD_ILLUSTRATION) {
            triggerGenerate()
        }
    }

    Dialog(
        onDismissRequest = { if (!generating && !savingGallery) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.93f)
                .heightIn(max = 680.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(MiuixTheme.colorScheme.surface)
                .border(1.dp, MiuixTheme.colorScheme.outline.copy(alpha = 0.35f), RoundedCornerShape(22.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // 标题栏
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (mode == AiImageDialogMode.CARD_ILLUSTRATION) "AI 生成笔记插图" else "AI 生图",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    val sub = buildString {
                        if (noteTitleHint.isNotBlank()) append("「$noteTitleHint」 · ")
                        append("${selectedProvider.shortLabel} / ${selectedModel.ifBlank { selectedProvider.defaultModel }}")
                    }
                    Text(
                        text = sub,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                WantTextButton(
                    onClick = onDismiss,
                    enabled = !generating && !savingGallery,
                ) {
                    Text("取消")
                }
            }

            // 内容滚动区
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // 编辑器模式：配置面板（提示词、比例、风格、多提供商切换）
                if (mode == AiImageDialogMode.EDITOR_TOOL) {
                    Text("提示词 / 画面描述", style = MaterialTheme.typography.labelLarge)
                    WantTextField(
                        value = promptText,
                        onValueChange = { promptText = it },
                        placeholder = "描述你想生成的画面，或先多选笔记段落带入此处…",
                        minLines = 3,
                        maxLines = 6,
                        enabled = !generating,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Text("图片比例", style = MaterialTheme.typography.labelLarge)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        ImageGenAspectRatio.entries.forEach { ratio ->
                            WantFilterChip(
                                selected = selectedRatio == ratio,
                                onClick = { if (!generating) selectedRatio = ratio },
                                label = { Text(ratio.label) },
                            )
                        }
                    }

                    Text("风格选择", style = MaterialTheme.typography.labelLarge)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        ImageGenStylePreset.entries.forEach { st ->
                            WantFilterChip(
                                selected = selectedStyle == st,
                                onClick = { if (!generating) selectedStyle = st },
                                label = { Text(st.label) },
                            )
                        }
                    }

                    // 提供商与模型选择（多个已配置厂商时优先展示，也可切换任意厂商）
                    val providerCandidates = remember(configuredList, selectedProvider) {
                        if (configuredList.size >= 2) {
                            configuredList
                        } else {
                            (configuredList + selectedProvider + ImageGenProviderPreset.entries).distinct()
                        }
                    }
                    Text(
                        text = if (configuredList.size >= 2) {
                            "生图提供商（已配置 ${configuredList.size} 个）"
                        } else {
                            "生图提供商与模型"
                        },
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        providerCandidates.forEach { prov ->
                            val isCfg = config.isProviderConfigured(prov)
                            WantFilterChip(
                                selected = selectedProvider == prov,
                                onClick = {
                                    if (!generating) {
                                        selectedProvider = prov
                                        selectedModel = config.resolvedModel(prov)
                                    }
                                },
                                label = { Text(if (isCfg) "${prov.shortLabel} ✓" else prov.shortLabel) },
                            )
                        }
                    }

                    if (selectedProvider.suggestedModels.size > 1) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            selectedProvider.suggestedModels.forEach { m ->
                                WantFilterChip(
                                    selected = selectedModel == m,
                                    onClick = { if (!generating) selectedModel = m },
                                    label = { Text(m) },
                                )
                            }
                        }
                    }

                    if (result == null && !generating) {
                        WantButton(
                            onClick = { triggerGenerate() },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("开始生成图片")
                        }
                    }
                } else {
                    // 卡片插图模式：如果配置了多个厂商，允许快速切换重新生成
                    if (configuredList.size >= 2 && !generating) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("切换模型：", style = MaterialTheme.typography.labelMedium)
                            configuredList.forEach { prov ->
                                WantFilterChip(
                                    selected = selectedProvider == prov,
                                    onClick = {
                                        selectedProvider = prov
                                        selectedModel = config.resolvedModel(prov)
                                    },
                                    label = { Text(prov.shortLabel) },
                                )
                            }
                        }
                    }
                }

                // 实时生成进度条
                if (generating) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f))
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = stage.ifBlank { "正在生成插画…" },
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = "${(progress.coerceIn(0f, 1f) * 100).toInt()}%",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        LinearProgressIndicator(
                            progress = { progress.coerceIn(0.05f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp)),
                        )
                    }
                }

                // 错误提示
                errorMsg?.let { err ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "生成失败",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        WantButton(onClick = { triggerGenerate() }) {
                            Text("重试")
                        }
                    }
                }

                // 图片预览区
                result?.let { gen ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 180.dp, max = 340.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
                            .border(
                                1.dp,
                                MaterialTheme.colorScheme.outline.copy(alpha = 0.25f),
                                RoundedCornerShape(14.dp),
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(
                            bitmap = gen.bitmap.asImageBitmap(),
                            contentDescription = "AI 生成图片预览",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 340.dp),
                        )
                    }

                    galleryTip?.let { tip ->
                        Text(
                            text = tip,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }

                    Text(
                        text = "提示：图片由 ${gen.providerLabel}（${gen.model}）AI 生成，内容仅供参考。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    // 下方操作按钮组
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        WantButton(
                            onClick = { onInsertAtTop(gen) },
                            enabled = !generating && !savingGallery,
                        ) {
                            Text("插入到文首")
                        }
                        WantButton(
                            onClick = { onInsertAtBottom(gen) },
                            enabled = !generating && !savingGallery,
                        ) {
                            Text("插入到文尾")
                        }
                        if (mode == AiImageDialogMode.EDITOR_TOOL && onInsertAtCursor != null) {
                            WantButton(
                                onClick = { onInsertAtCursor(gen) },
                                enabled = !generating && !savingGallery,
                            ) {
                                Text("插入到当前光标处")
                            }
                        }
                        if (mode == AiImageDialogMode.CARD_ILLUSTRATION) {
                            WantTextButton(
                                onClick = {
                                    savingGallery = true
                                    scope.launch {
                                        val saveRes = ImageGenService.saveToGallery(context, gen.bytes, gen.extension)
                                        savingGallery = false
                                        saveRes.fold(
                                            onSuccess = { path ->
                                                galleryTip = "已保存到本地相册：$path"
                                                onSavedToGallery?.invoke(path)
                                            },
                                            onFailure = { e ->
                                                galleryTip = "保存失败：${e.message ?: "请检查存储权限"}"
                                            },
                                        )
                                    }
                                },
                                enabled = !generating && !savingGallery,
                            ) {
                                Text(if (savingGallery) "保存中…" else "保存到本地")
                            }
                        }
                        WantTextButton(
                            onClick = { onSaveAsNewNote(gen) },
                            enabled = !generating && !savingGallery,
                        ) {
                            Text(if (mode == AiImageDialogMode.CARD_ILLUSTRATION) "保存成笔记" else "保存成新笔记")
                        }
                        WantTextButton(
                            onClick = { triggerGenerate() },
                            enabled = !generating && !savingGallery,
                        ) {
                            Text("重新生成")
                        }
                        WantTextButton(
                            onClick = onDismiss,
                            enabled = !generating && !savingGallery,
                        ) {
                            Text("取消")
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(2.dp))
        }
    }
}
