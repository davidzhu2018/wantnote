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
import com.davidzhu.wantnote.ai.ImageGenAspectRatio
import com.davidzhu.wantnote.ai.ImageGenConfig
import com.davidzhu.wantnote.ai.ImageGenProviderPreset
import com.davidzhu.wantnote.ai.ImageGenProviderProfile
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
 * 0.37.2：设置 → AI 设置 → 图像生成模型设置页面。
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

    fun mergeCurrentEditor(): ImageGenConfig {
        val updatedProfile = ImageGenProviderProfile(
            apiKey = apiKey.trim(),
            model = model.trim(),
            customEndpoint = customEndpoint.trim(),
        )
        return workingConfig
            .withProfile(editingProvider, updatedProfile)
            .copy(
                activeProvider = editingProvider,
                defaultPrompt = defaultPrompt.trim().ifBlank { ImageGenConfig.DEFAULT_ILLUSTRATION_PROMPT },
                defaultAspectRatio = defaultRatio,
            )
    }

    fun switchProvider(target: ImageGenProviderPreset) {
        // 先保留当前正在编辑厂商的改动到 workingConfig
        val updated = workingConfig.withProfile(
            editingProvider,
            ImageGenProviderProfile(
                apiKey = apiKey.trim(),
                model = model.trim(),
                customEndpoint = customEndpoint.trim(),
            ),
        )
        workingConfig = updated
        editingProvider = target
        val p = updated.profileOf(target)
        apiKey = p.apiKey
        model = p.model.ifBlank { target.defaultModel }
        customEndpoint = p.customEndpoint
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
            text = "选择图像生成提供商（可为多个厂商分别填入 Key，生图时自由切换）",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ImageGenProviderPreset.entries.forEach { preset ->
                val configured = workingConfig.isProviderConfigured(preset) ||
                    (preset == editingProvider && apiKey.trim().isNotBlank())
                WantFilterChip(
                    selected = editingProvider == preset,
                    onClick = { switchProvider(preset) },
                    label = {
                        Text(
                            if (configured) "${preset.shortLabel} ✓" else preset.shortLabel,
                        )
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
            Text(
                text = editingProvider.label,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = editingProvider.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            // API Key（仅需填入 Key 即可使用）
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
                onValueChange = { apiKey = it },
                placeholder = "填入 ${editingProvider.shortLabel} 的 API Key 即可开箱使用",
                singleLine = true,
                visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )

            // 模型选择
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
                            onClick = { model = candidate },
                            label = { Text(candidate) },
                        )
                    }
                }
            }
            WantTextField(
                value = model,
                onValueChange = { model = it },
                placeholder = editingProvider.defaultModel.ifBlank { "例如：flux-schnell / dall-e-3" },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            // 接口地址（预设可留空使用默认，自定义必填）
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
                onValueChange = { customEndpoint = it },
                placeholder = editingProvider.defaultEndpoint.ifBlank { "https://your-host/v1/images/generations" },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }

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

        // 默认插图提示词
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "默认插图提示词（卡片 AI 生成插图使用）",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            WantTextButton(
                onClick = {
                    defaultPrompt = ImageGenConfig.DEFAULT_ILLUSTRATION_PROMPT
                    scope.launch { snackbar.showSnackbar("已恢复默认治愈手账插画提示词") }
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

        // 保存按钮
        WantButton(
            onClick = {
                val merged = mergeCurrentEditor()
                if (editingProvider == ImageGenProviderPreset.CUSTOM && merged.resolvedEndpoint(editingProvider).isBlank()) {
                    scope.launch { snackbar.showSnackbar("自定义接口请填写完整的生图接口地址") }
                    return@WantButton
                }
                ImageGenSettingsStore.save(context, merged)
                workingConfig = merged
                scope.launch {
                    val count = merged.configuredProviders().size
                    snackbar.showSnackbar("已保存生图设置（当前默认：${merged.activeProvider.shortLabel}，已配置 $count 个厂商）")
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("保存图像生成设置")
        }

        Spacer(modifier = Modifier.height(18.dp))
    }
}
