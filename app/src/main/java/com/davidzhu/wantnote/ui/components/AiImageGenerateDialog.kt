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
import com.davidzhu.wantnote.ai.CardIllustrationStyle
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
    /** 首页卡片长按「AI 生成插图」：内置「日系漫画插图」「通用风格」双风格，始终附带笔记全文 */
    CARD_ILLUSTRATION,

    /** 编辑器工具栏 / 多选块「AI 生图」：可配置提示词、比例、风格与已验证提供商 */
    EDITOR_TOOL,
}

/**
 * 0.37.3：通用 AI 生图弹窗。
 * - 仅展示已通过连通性测试的提供商；
 * - 卡片插图模式提供「日系漫画插图」与「通用风格」两套内置风格，无论选择哪种风格均将笔记正文作为提示词发给 AI。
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

    // 0.37.3：只展示已通过连通性测试的提供商
    val verifiedList = remember(config) { config.verifiedProviders() }
    val initialProvider = remember(verifiedList, config.activeProvider) {
        when {
            config.activeProvider in verifiedList -> config.activeProvider
            else -> verifiedList.firstOrNull()
        }
    }
    var selectedProvider by remember(initialProvider) { mutableStateOf(initialProvider) }
    var selectedModel by remember(selectedProvider, config) {
        mutableStateOf(selectedProvider?.let { config.resolvedModel(it) }.orEmpty())
    }
    var promptText by remember(initialPrompt) { mutableStateOf(initialPrompt) }
    var selectedRatio by remember(config.defaultAspectRatio) { mutableStateOf(config.defaultAspectRatio) }
    var selectedCardStyle by remember(config.defaultCardStyle) { mutableStateOf(config.defaultCardStyle) }
    var selectedEditorStyle by remember { mutableStateOf(ImageGenStylePreset.JAPANESE_COMIC) }

    var generating by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var stage by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<GeneratedImageResult?>(null) }
    var savingGallery by remember { mutableStateOf(false) }
    var galleryTip by remember { mutableStateOf<String?>(null) }

    fun effectiveStyle(): ImageGenStylePreset = if (mode == AiImageDialogMode.CARD_ILLUSTRATION) {
        when (selectedCardStyle) {
            CardIllustrationStyle.JAPANESE_COMIC -> ImageGenStylePreset.JAPANESE_COMIC
            CardIllustrationStyle.GENERAL -> ImageGenStylePreset.GENERAL
        }
    } else {
        selectedEditorStyle
    }

    fun triggerGenerate() {
        if (generating) return
        val prov = selectedProvider
        if (prov == null || verifiedList.isEmpty()) {
            errorMsg = "暂无已通过连通性测试的生图提供商，请先前往「设置 → AI 设置 → 图像生成模型设置」配置 API Key 并完成连通性测试。"
            return
        }
        generating = true
        progress = 0.05f
        stage = "正在准备生图请求…"
        errorMsg = null
        galleryTip = null
        scope.launch {
            val res = ImageGenService.generate(
                context = context,
                userContent = promptText,
                providerOverride = prov,
                modelOverride = selectedModel,
                aspectRatio = selectedRatio,
                style = effectiveStyle(),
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
                        val prov = selectedProvider
                        if (prov != null) {
                            append("${prov.shortLabel} / ${selectedModel.ifBlank { prov.defaultModel }}")
                        } else {
                            append("尚未配置已通过测试的提供商")
                        }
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
                // 未通过连通性测试的空状态提示
                if (verifiedList.isEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f))
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "暂无可用的图像生成提供商",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        Text(
                            text = "请先前往「设置 → AI 设置 → 图像生成模型设置」填入 API Key 并点击「保存并测试连通性」。仅展示通过连通性测试的提供商。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                } else {
                    // 仅展示已通过连通性测试的提供商（≥1 个时展示，≥2 个可自由切换）
                    Text(
                        text = if (verifiedList.size >= 2) {
                            "生图提供商（已通过连通性测试：${verifiedList.size} 个）"
                        } else {
                            "当前生图提供商（已通过连通性测试）"
                        },
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        verifiedList.forEach { prov ->
                            WantFilterChip(
                                selected = selectedProvider == prov,
                                onClick = {
                                    if (!generating) {
                                        selectedProvider = prov
                                        selectedModel = config.resolvedModel(prov)
                                    }
                                },
                                label = { Text("${prov.shortLabel} ✓") },
                            )
                        }
                    }

                    val activeProv = selectedProvider
                    if (activeProv != null && activeProv.suggestedModels.size > 1 && mode == AiImageDialogMode.EDITOR_TOOL) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            activeProv.suggestedModels.forEach { m ->
                                WantFilterChip(
                                    selected = selectedModel == m,
                                    onClick = { if (!generating) selectedModel = m },
                                    label = { Text(m) },
                                )
                            }
                        }
                    }
                }

                if (mode == AiImageDialogMode.CARD_ILLUSTRATION) {
                    // 卡片插图模式：双内置风格选择（日系漫画插图 / 通用风格），均自动附带笔记正文
                    Text("选择插图风格（自动附带笔记文字内容）", style = MaterialTheme.typography.labelLarge)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CardIllustrationStyle.entries.forEach { st ->
                            WantFilterChip(
                                selected = selectedCardStyle == st,
                                onClick = { if (!generating) selectedCardStyle = st },
                                label = { Text(st.label) },
                            )
                        }
                    }
                    Text(
                        text = selectedCardStyle.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    if (result == null && !generating && verifiedList.isNotEmpty()) {
                        WantButton(
                            onClick = { triggerGenerate() },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("生成「${selectedCardStyle.label}」")
                        }
                    }
                } else {
                    // 编辑器模式：提示词、比例、风格选择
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
                                selected = selectedEditorStyle == st,
                                onClick = { if (!generating) selectedEditorStyle = st },
                                label = { Text(st.label) },
                            )
                        }
                    }

                    if (result == null && !generating && verifiedList.isNotEmpty()) {
                        WantButton(
                            onClick = { triggerGenerate() },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("开始生成图片")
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
                        if (verifiedList.isNotEmpty()) {
                            WantButton(onClick = { triggerGenerate() }) {
                                Text("重试")
                            }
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
                            enabled = !generating && !savingGallery && verifiedList.isNotEmpty(),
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
