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
import com.davidzhu.wantnote.ai.CustomIllustrationStyle
import com.davidzhu.wantnote.ai.GeneratedImageResult
import com.davidzhu.wantnote.ai.ImageGenAspectRatio
import com.davidzhu.wantnote.ai.ImageGenService
import com.davidzhu.wantnote.ai.ImageGenSettingsStore
import com.davidzhu.wantnote.ai.ImageGenStylePreset
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

enum class AiImageDialogMode {
    /** 首页卡片长按「AI 生成插图」：内置「日系漫画插图」「通用风格」+ 用户自定义风格，始终附带笔记全文 */
    CARD_ILLUSTRATION,

    /** 编辑器工具栏 / 多选块「AI 生图」：可配置提示词、比例、风格与已验证提供商的所有模型 */
    EDITOR_TOOL,
}

private val EXTRA_STYLE_TAG_SUGGESTIONS = listOf(
    "水彩质感",
    "柔光暖调",
    "手账贴纸",
    "胶片颗粒",
    "极简扁平",
    "中国水墨",
    "赛博霓虹",
    "厚涂插画",
)

/**
 * 0.37.4：通用 AI 生图弹窗。
 * - 展示已通过连通性测试的提供商及其全部生图模型；
 * - 支持内置双风格 + 用户追加自定义风格（提示词、宽高比、附加风格）；
 * - 统一底部操作按钮为主题色样式。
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

    val verifiedList = remember(config) { config.verifiedProviders() }
    val initialProvider = remember(verifiedList, config.activeProvider) {
        when {
            config.activeProvider in verifiedList -> config.activeProvider
            else -> verifiedList.firstOrNull()
        }
    }
    var selectedProvider by remember(initialProvider) { mutableStateOf(initialProvider) }
    val availableModels = remember(selectedProvider, config) {
        selectedProvider?.let { config.availableModelsFor(it) }.orEmpty()
    }
    var selectedModel by remember(selectedProvider, config) {
        mutableStateOf(
            selectedProvider?.let { prov ->
                val resolved = config.resolvedModel(prov)
                if (resolved.isNotBlank()) resolved else availableModels.firstOrNull().orEmpty()
            }.orEmpty(),
        )
    }

    var promptText by remember(initialPrompt) { mutableStateOf(initialPrompt) }
    var selectedRatio by remember(config.defaultAspectRatio) { mutableStateOf(config.defaultAspectRatio) }
    var selectedCardStyle by remember(config.defaultCardStyle) { mutableStateOf(config.defaultCardStyle) }
    var selectedEditorStyle by remember { mutableStateOf(ImageGenStylePreset.JAPANESE_COMIC) }
    var selectedCustomStyleId by remember { mutableStateOf<String?>(null) }

    // 新增自定义风格表单状态
    var showAddCustomStyle by remember { mutableStateOf(false) }
    var newStyleName by remember { mutableStateOf("") }
    var newStylePrompt by remember { mutableStateOf("") }
    var newStyleRatio by remember { mutableStateOf(ImageGenAspectRatio.PORTRAIT_3_4) }
    var newStyleExtraTags by remember { mutableStateOf("") }
    var customStyleError by remember { mutableStateOf<String?>(null) }

    var generating by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var stage by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<GeneratedImageResult?>(null) }
    var savingGallery by remember { mutableStateOf(false) }
    var galleryTip by remember { mutableStateOf<String?>(null) }

    val activeCustomStyle = remember(selectedCustomStyleId, config.customStyles) {
        selectedCustomStyleId?.let { id -> config.customStyles.firstOrNull { it.id == id } }
    }

    fun effectiveStyle(): ImageGenStylePreset = if (mode == AiImageDialogMode.CARD_ILLUSTRATION) {
        when (selectedCardStyle) {
            CardIllustrationStyle.JAPANESE_COMIC -> ImageGenStylePreset.JAPANESE_COMIC
            CardIllustrationStyle.GENERAL -> ImageGenStylePreset.GENERAL
        }
    } else {
        selectedEditorStyle
    }

    fun currentStyleDisplayName(): String = activeCustomStyle?.name ?: if (mode == AiImageDialogMode.CARD_ILLUSTRATION) {
        selectedCardStyle.label
    } else {
        selectedEditorStyle.label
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
                customStyleOverride = activeCustomStyle,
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
                .heightIn(max = 700.dp)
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
                WantButton(
                    onClick = onDismiss,
                    enabled = !generating && !savingGallery,
                ) {
                    Text("关闭")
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
                    // 1. 已通过连通性测试的提供商
                    Text(
                        text = "生图提供商（已通过连通性测试：${verifiedList.size} 个）",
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
                                        val models = config.availableModelsFor(prov)
                                        selectedModel = config.resolvedModel(prov).ifBlank { models.firstOrNull().orEmpty() }
                                    }
                                },
                                label = { Text("${prov.shortLabel} ✓") },
                            )
                        }
                    }

                    // 2. 该提供商的全部生图模型（卡片插图 & 编辑器均展示）
                    if (availableModels.isNotEmpty()) {
                        Text("生图模型（共 ${availableModels.size} 个可选）", style = MaterialTheme.typography.labelLarge)
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            availableModels.forEach { m ->
                                WantFilterChip(
                                    selected = selectedModel == m,
                                    onClick = { if (!generating) selectedModel = m },
                                    label = { Text(m) },
                                )
                            }
                        }
                    }
                }

                // 3. 编辑器模式：自定义提示词输入框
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
                }

                // 4. 风格选择（内置风格 + 用户自定义风格 + 追加按钮）
                Text(
                    text = if (mode == AiImageDialogMode.CARD_ILLUSTRATION) {
                        "选择插图风格（均自动附带笔记文字内容）"
                    } else {
                        "风格选择"
                    },
                    style = MaterialTheme.typography.labelLarge,
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (mode == AiImageDialogMode.CARD_ILLUSTRATION) {
                        CardIllustrationStyle.entries.forEach { st ->
                            WantFilterChip(
                                selected = activeCustomStyle == null && selectedCardStyle == st,
                                onClick = {
                                    if (!generating) {
                                        selectedCustomStyleId = null
                                        selectedCardStyle = st
                                    }
                                },
                                label = { Text(st.label) },
                            )
                        }
                    } else {
                        ImageGenStylePreset.entries.forEach { st ->
                            WantFilterChip(
                                selected = activeCustomStyle == null && selectedEditorStyle == st,
                                onClick = {
                                    if (!generating) {
                                        selectedCustomStyleId = null
                                        selectedEditorStyle = st
                                    }
                                },
                                label = { Text(st.label) },
                            )
                        }
                    }

                    // 用户已保存的自定义风格
                    config.customStyles.forEach { custom ->
                        WantFilterChip(
                            selected = selectedCustomStyleId == custom.id,
                            onClick = {
                                if (!generating) {
                                    selectedCustomStyleId = custom.id
                                    selectedRatio = custom.aspectRatio
                                }
                            },
                            label = { Text(custom.name) },
                        )
                    }

                    // 追加自定义风格入口
                    WantFilterChip(
                        selected = showAddCustomStyle,
                        onClick = { if (!generating) showAddCustomStyle = !showAddCustomStyle },
                        label = { Text(if (showAddCustomStyle) "收起自定义" else "+ 自定义风格") },
                    )
                }

                // 当前选中风格说明
                val styleDesc = activeCustomStyle?.let { c ->
                    buildString {
                        append("自定义风格 · 宽高比 ${c.aspectRatio.label}")
                        if (c.extraStyleTags.isNotBlank()) append(" · 附加风格：${c.extraStyleTags}")
                    }
                } ?: if (mode == AiImageDialogMode.CARD_ILLUSTRATION) selectedCardStyle.subtitle else ""
                if (styleDesc.isNotBlank()) {
                    Text(
                        text = styleDesc,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                // 内联追加自定义风格面板
                if (showAddCustomStyle) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f), RoundedCornerShape(14.dp))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "新增自定义风格",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        WantTextField(
                            value = newStyleName,
                            onValueChange = { newStyleName = it; customStyleError = null },
                            placeholder = "风格名称（例如：复古胶片手账 / 极简杂志风）",
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        WantTextField(
                            value = newStylePrompt,
                            onValueChange = { newStylePrompt = it; customStyleError = null },
                            placeholder = "风格提示词（生图时会自动附带笔记正文）",
                            minLines = 3,
                            maxLines = 5,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text("默认宽高比", style = MaterialTheme.typography.labelMedium)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            ImageGenAspectRatio.entries.forEach { ratio ->
                                WantFilterChip(
                                    selected = newStyleRatio == ratio,
                                    onClick = { newStyleRatio = ratio },
                                    label = { Text(ratio.label) },
                                )
                            }
                        }
                        Text("附加风格（可多选快捷标签或手动补充）", style = MaterialTheme.typography.labelMedium)
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            EXTRA_STYLE_TAG_SUGGESTIONS.forEach { tag ->
                                val selectedTag = newStyleExtraTags.split("、", ",", "，")
                                    .map { it.trim() }
                                    .contains(tag)
                                WantFilterChip(
                                    selected = selectedTag,
                                    onClick = {
                                        val list = newStyleExtraTags.split("、", ",", "，")
                                            .map { it.trim() }
                                            .filter { it.isNotBlank() }
                                            .toMutableList()
                                        if (selectedTag) list.remove(tag) else list.add(tag)
                                        newStyleExtraTags = list.joinToString("、")
                                    },
                                    label = { Text(tag) },
                                )
                            }
                        }
                        WantTextField(
                            value = newStyleExtraTags,
                            onValueChange = { newStyleExtraTags = it },
                            placeholder = "附加风格关键词（可选，如：柔光暖调、水彩质感）",
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        customStyleError?.let { e ->
                            Text(e, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            WantButton(
                                onClick = {
                                    val name = newStyleName.trim()
                                    val pr = newStylePrompt.trim()
                                    if (name.isBlank()) {
                                        customStyleError = "请填写风格名称"
                                        return@WantButton
                                    }
                                    if (pr.isBlank() && newStyleExtraTags.trim().isBlank()) {
                                        customStyleError = "请填写风格提示词或至少选择一个附加风格"
                                        return@WantButton
                                    }
                                    val created = CustomIllustrationStyle(
                                        name = name,
                                        prompt = pr,
                                        aspectRatio = newStyleRatio,
                                        extraStyleTags = newStyleExtraTags.trim(),
                                    )
                                    val updatedCfg = config.addOrUpdateCustomStyle(created)
                                    ImageGenSettingsStore.save(context, updatedCfg)
                                    selectedCustomStyleId = created.id
                                    selectedRatio = created.aspectRatio
                                    newStyleName = ""
                                    newStylePrompt = ""
                                    newStyleExtraTags = ""
                                    customStyleError = null
                                    showAddCustomStyle = false
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("保存并选用")
                            }
                            WantButton(
                                onClick = {
                                    showAddCustomStyle = false
                                    customStyleError = null
                                },
                            ) {
                                Text("取消")
                            }
                        }
                    }
                }

                // 5. 图片宽高比（卡片插图 & 编辑器均可随时微调）
                Text("图片宽高比", style = MaterialTheme.typography.labelLarge)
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

                if (result == null && !generating && verifiedList.isNotEmpty()) {
                    WantButton(
                        onClick = { triggerGenerate() },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("生成「${currentStyleDisplayName()}」")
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

                // 图片预览区与底部统一主题色按钮组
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

                    // 0.37.4：统一全部底部操作按钮为主题色 WantButton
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
                            WantButton(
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
                        WantButton(
                            onClick = { onSaveAsNewNote(gen) },
                            enabled = !generating && !savingGallery,
                        ) {
                            Text(if (mode == AiImageDialogMode.CARD_ILLUSTRATION) "保存成笔记" else "保存成新笔记")
                        }
                        WantButton(
                            onClick = { triggerGenerate() },
                            enabled = !generating && !savingGallery && verifiedList.isNotEmpty(),
                        ) {
                            Text("重新生成")
                        }
                        WantButton(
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
