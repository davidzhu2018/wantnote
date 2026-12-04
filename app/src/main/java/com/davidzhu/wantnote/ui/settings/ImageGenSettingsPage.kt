package com.davidzhu.wantnote.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.davidzhu.wantnote.ai.CardIllustrationStyle
import com.davidzhu.wantnote.ai.ImageGenAspectRatio
import com.davidzhu.wantnote.ai.ImageGenConfig
import com.davidzhu.wantnote.ai.ImageGenProviderPreset
import com.davidzhu.wantnote.ai.ImageGenProviderProfile
import com.davidzhu.wantnote.ai.ImageGenService
import com.davidzhu.wantnote.ai.ImageGenSettingsStore
import com.davidzhu.wantnote.ui.components.WantButton
import com.davidzhu.wantnote.ui.components.WantFilterChip
import com.davidzhu.wantnote.ui.components.WantTextButton
import com.davidzhu.wantnote.ui.components.WantTextField
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 0.37.3：设置 → AI 设置 → 图像生成模型设置页面（含连通性检查、已验证状态追踪、双内置插图风格与免责声明）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ImageGenSettingsPage(
    padding: PaddingValues,
    snackbar: SnackbarHostState,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val saved by ImageGenSettingsStore.observe(context).collectAsStateWithLifecycle()

    var workingConfig by remember(saved) { mutableStateOf(saved) }
    var editingProvider by remember(saved.activeProvider) { mutableStateOf(saved.activeProvider) }
    var showKey by remember { mutableStateOf(false) }

    val currentProfile = workingConfig.profileOf(editingProvider)
    var apiKey by remember(editingProvider, saved) { mutableStateOf(currentProfile.apiKey) }
    var model by remember(editingProvider, saved) {
        mutableStateOf(currentProfile.model.ifBlank { editingProvider.defaultModel })
    }
    var customEndpoint by remember(editingProvider, saved) {
        mutableStateOf(currentProfile.customEndpoint)
    }
    var defaultPrompt by remember(saved.defaultPrompt) { mutableStateOf(saved.defaultPrompt) }
    var defaultRatio by remember(saved.defaultAspectRatio) { mutableStateOf(saved.defaultAspectRatio) }
    var defaultCardStyle by remember(saved.defaultCardStyle) { mutableStateOf(saved.defaultCardStyle) }

    var testing by remember { mutableStateOf(false) }
    var testStatus by remember(editingProvider) { mutableStateOf<Pair<Boolean, String>?>(null) }

    fun buildProfileForCurrent(verifiedOverride: Boolean? = null): ImageGenProviderProfile {
        val prev = workingConfig.profileOf(editingProvider)
        val trimmedKey = apiKey.trim()
        val trimmedModel = model.trim()
        val trimmedEndpoint = customEndpoint.trim()
        val changed = trimmedKey != prev.apiKey.trim() ||
            trimmedModel != prev.model.trim() ||
            trimmedEndpoint != prev.customEndpoint.trim()
        val verified = verifiedOverride ?: (prev.verified && !changed && trimmedKey.isNotBlank())
        return ImageGenProviderProfile(
            apiKey = trimmedKey,
            model = trimmedModel,
            customEndpoint = trimmedEndpoint,
            verified = verified,
        )
    }

    fun mergeCurrentEditor(verifiedOverride: Boolean? = null): ImageGenConfig {
        return workingConfig
            .withProfile(editingProvider, buildProfileForCurrent(verifiedOverride))
            .copy(
                activeProvider = editingProvider,
                defaultPrompt = defaultPrompt.trim().ifBlank { ImageGenConfig.DEFAULT_ILLUSTRATION_PROMPT },
                defaultAspectRatio = defaultRatio,
                defaultCardStyle = defaultCardStyle,
            )
    }

    fun switchProvider(target: ImageGenProviderPreset) {
        val updated = workingConfig.withProfile(editingProvider, buildProfileForCurrent())
        workingConfig = updated
        editingProvider = target
        val p = updated.profileOf(target)
        apiKey = p.apiKey
        model = p.model.ifBlank { target.defaultModel }
        customEndpoint = p.customEndpoint
        testStatus = null
    }

    fun runConnectivityCheck(saveFirst: Boolean) {
        if (testing) return
        val draft = mergeCurrentEditor(verifiedOverride = false)
        if (editingProvider == ImageGenProviderPreset.CUSTOM && draft.resolvedEndpoint(editingProvider).isBlank()) {
            scope.launch { snackbar.showSnackbar("自定义接口请填写完整的生图接口地址") }
            return
        }
        if (saveFirst) {
            ImageGenSettingsStore.save(context, draft)
            workingConfig = draft
        }
        if (draft.resolvedApiKey(editingProvider).isBlank()) {
            testStatus = false to "请先填入 ${editingProvider.shortLabel} 的 API Key 再进行连通性测试"
            scope.launch { snackbar.showSnackbar("配置已保存，请填入 API Key 后测试连通性") }
            return
        }
        testing = true
        testStatus = null
        scope.launch {
            val res = ImageGenService.testConnectivity(draft, editingProvider)
            testing = false
            res.fold(
                onSuccess = { msg ->
                    val verifiedCfg = draft.withProfile(
                        editingProvider,
                        draft.profileOf(editingProvider).copy(verified = true),
                    )
                    ImageGenSettingsStore.save(context, verifiedCfg)
                    workingConfig = verifiedCfg
                    testStatus = true to msg
                    snackbar.showSnackbar("连通性测试通过，已在生图界面启用 ${editingProvider.shortLabel}")
                },
                onFailure = { err ->
                    val m = err.message ?: "连通性测试失败"
                    if (saveFirst) {
                        ImageGenSettingsStore.save(context, draft)
                        workingConfig = draft
                    }
                    testStatus = false to m
                    snackbar.showSnackbar("连通性测试失败：$m")
                },
            )
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(padding)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 免责声明卡片
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f))
                .border(
                    1.dp,
                    MaterialTheme.colorScheme.outline.copy(alpha = 0.35f),
                    RoundedCornerShape(14.dp),
                )
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "AI 图像生成免责声明",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Text(
                text = ImageGenConfig.DISCLAIMER_TEXT,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.9f),
            )
        }

        // 提供商选择
        Text(
            text = "选择图像生成提供商（通过连通性测试后才会出现在 AI 生图界面）",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ImageGenProviderPreset.entries.forEach { preset ->
                val verified = workingConfig.isProviderVerified(preset)
                WantFilterChip(
                    selected = editingProvider == preset,
                    onClick = { switchProvider(preset) },
                    label = {
                        Text(if (verified) "${preset.shortLabel} ✓" else preset.shortLabel)
                    },
                )
            }
        }

        // 当前选中提供商配置卡片
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.72f))
                .border(
                    1.dp,
                    MiuixTheme.colorScheme.outline.copy(alpha = 0.35f),
                    RoundedCornerShape(16.dp),
                )
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = editingProvider.label,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                val isVerifiedNow = workingConfig.isProviderVerified(editingProvider) &&
                    apiKey.trim() == workingConfig.profileOf(editingProvider).apiKey.trim()
                Text(
                    text = if (isVerifiedNow) "✓ 已通过连通性测试" else "未通过连通性测试",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isVerifiedNow) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = editingProvider.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("API Key（仅加密保存于本机）", style = MaterialTheme.typography.labelLarge)
                WantTextButton(onClick = { showKey = !showKey }) {
                    Text(if (showKey) "隐藏" else "显示")
                }
            }
            WantTextField(
                value = apiKey,
                onValueChange = { apiKey = it; testStatus = null },
                placeholder = "填入 ${editingProvider.shortLabel} 的 API Key 即可开箱使用",
                singleLine = true,
                visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )

            Text("生图模型", style = MaterialTheme.typography.labelLarge)
            if (editingProvider.suggestedModels.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    editingProvider.suggestedModels.forEach { candidate ->
                        WantFilterChip(
                            selected = model.trim() == candidate,
                            onClick = { model = candidate; testStatus = null },
                            label = { Text(candidate) },
                        )
                    }
                }
            }
            WantTextField(
                value = model,
                onValueChange = { model = it; testStatus = null },
                placeholder = editingProvider.defaultModel.ifBlank { "例如：flux-schnell / dall-e-3" },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            Text(
                text = if (editingProvider == ImageGenProviderPreset.CUSTOM) {
                    "接口地址（必填，OpenAI /images/generations 兼容）"
                } else {
                    "接口地址（留空使用官方默认）"
                },
                style = MaterialTheme.typography.labelLarge,
            )
            WantTextField(
                value = customEndpoint,
                onValueChange = { customEndpoint = it; testStatus = null },
                placeholder = editingProvider.defaultEndpoint.ifBlank { "https://your-host/v1/images/generations" },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            testStatus?.let { (ok, msg) ->
                Text(
                    text = if (ok) "✓ $msg" else "✗ $msg",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                WantButton(
                    onClick = { runConnectivityCheck(saveFirst = true) },
                    enabled = !testing,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (testing) "测试中…" else "保存并测试连通性")
                }
                WantButton(
                    onClick = { runConnectivityCheck(saveFirst = false) },
                    enabled = !testing,
                ) {
                    Text("测试连通性")
                }
            }
        }

        // 默认插图风格（内置两套风格）
        Text(
            text = "默认 AI 生成插图风格（两套内置风格，生图时可随时切换）",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CardIllustrationStyle.entries.forEach { st ->
                WantFilterChip(
                    selected = defaultCardStyle == st,
                    onClick = { defaultCardStyle = st },
                    label = { Text(st.label) },
                )
            }
        }
        Text(
            text = if (defaultCardStyle == CardIllustrationStyle.GENERAL) {
                "通用风格提示词：${ImageGenConfig.DEFAULT_GENERAL_ILLUSTRATION_PROMPT}（会自动附带笔记正文）"
            } else {
                "日系漫画插图提示词可在下方自定义编辑（会自动附带笔记正文）。"
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // 默认图片比例
        Text(
            text = "默认生成图片比例",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ImageGenAspectRatio.entries.forEach { ratio ->
                WantFilterChip(
                    selected = defaultRatio == ratio,
                    onClick = { defaultRatio = ratio },
                    label = { Text("${ratio.label} (${ratio.sizeValue})") },
                )
            }
        }

        // 日系漫画插图提示词编辑
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "「日系漫画插图」提示词",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            WantTextButton(
                onClick = {
                    defaultPrompt = ImageGenConfig.DEFAULT_ILLUSTRATION_PROMPT
                    scope.launch { snackbar.showSnackbar("已恢复默认「日系漫画插图」提示词") }
                },
            ) {
                Text("恢复默认")
            }
        }
        WantTextField(
            value = defaultPrompt,
            onValueChange = { defaultPrompt = it },
            minLines = 6,
            maxLines = 12,
            modifier = Modifier.fillMaxWidth(),
        )

        WantButton(
            onClick = {
                val merged = mergeCurrentEditor()
                ImageGenSettingsStore.save(context, merged)
                workingConfig = merged
                scope.launch {
                    snackbar.showSnackbar("已保存风格与提示词设置")
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("保存风格与通用偏好")
        }

        // 0.37.4：用户自定义插图风格管理
        Text(
            text = "已保存的自定义风格（${workingConfig.customStyles.size}）",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
        )
        if (workingConfig.customStyles.isEmpty()) {
            Text(
                text = "暂无自定义风格，可在「AI 生成插图」弹窗中点击「+ 自定义风格」随时追加。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            workingConfig.customStyles.forEach { st ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.72f))
                        .border(1.dp, MiuixTheme.colorScheme.outline.copy(alpha = 0.3f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(st.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
                        Text(
                            text = buildString {
                                append("比例：${st.aspectRatio.label}")
                                if (st.extraStyleTags.isNotBlank()) append(" · 附加：${st.extraStyleTags}")
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    WantButton(
                        onClick = {
                            val next = workingConfig.removeCustomStyle(st.id)
                            ImageGenSettingsStore.save(context, next)
                            workingConfig = next
                            scope.launch { snackbar.showSnackbar("已删除自定义风格「${st.name}」") }
                        },
                    ) {
                        Text("删除")
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(18.dp))
    }
}
