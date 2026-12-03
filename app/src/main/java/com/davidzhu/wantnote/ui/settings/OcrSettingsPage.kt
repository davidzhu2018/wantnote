package com.davidzhu.wantnote.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.davidzhu.wantnote.ai.OcrConfig
import com.davidzhu.wantnote.ai.OcrProviderPreset
import com.davidzhu.wantnote.ai.OcrSettingsStore
import com.davidzhu.wantnote.ui.components.WantButton
import com.davidzhu.wantnote.ui.components.WantFilterChip
import com.davidzhu.wantnote.ui.components.WantTextField
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.basic.Text

/**
 * 0.36.9：设置 → AI 设置 → OCR 方案设置子页面。
 *
 * 默认选中硅基流动 OCR 模型（DeepSeek-OCR），同时支持阿里云通义千问 VL、智谱 GLM-4V、
 * OpenAI Vision、Google Gemini Vision 与自定义 OpenAI 兼容接口。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OcrSettingsPage(
    padding: PaddingValues,
    snackbar: SnackbarHostState,
) {
    val context = LocalContext.current
    val saved by OcrSettingsStore.observe(context).collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    var provider by remember { mutableStateOf(saved.provider) }
    var apiKey by remember { mutableStateOf(saved.apiKey) }
    var customEndpoint by remember { mutableStateOf(saved.customEndpoint) }
    var model by remember { mutableStateOf(saved.model) }
    var prompt by remember { mutableStateOf(saved.prompt) }

    LaunchedEffect(saved) {
        provider = saved.provider
        apiKey = saved.apiKey
        customEndpoint = saved.customEndpoint
        model = saved.model
        prompt = saved.prompt
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(padding)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "配置图片文字识别（OCR）引擎。默认推荐使用硅基流动 OCR 模型，填入 API Key 即可在编辑器「OCR」工具与笔记详情全屏看图中使用。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        SectionTitle("选择 OCR 方案")
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OcrProviderPreset.entries.forEach { preset ->
                WantFilterChip(
                    selected = provider == preset,
                    onClick = {
                        provider = preset
                        if (preset != OcrProviderPreset.CUSTOM) {
                            model = preset.defaultModel
                            customEndpoint = ""
                        }
                    },
                    label = { Text(preset.label) },
                )
            }
        }
        Text(
            text = provider.subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                .padding(horizontal = 12.dp, vertical = 8.dp),
        )

        SectionTitle("接口与凭据")
        WantTextField(
            value = apiKey,
            onValueChange = { apiKey = it },
            label = "API Key",
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        )

        if (provider == OcrProviderPreset.CUSTOM) {
            WantTextField(
                value = customEndpoint,
                onValueChange = { customEndpoint = it },
                label = "接口地址（如 https://api.example.com/v1/chat/completions）",
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )
        } else {
            WantTextField(
                value = customEndpoint.ifBlank { provider.defaultEndpoint },
                onValueChange = { customEndpoint = it },
                label = "接口地址（已预填，可按需修改中转地址）",
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )
        }

        WantTextField(
            value = model,
            onValueChange = { model = it },
            label = "OCR 模型名称",
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
        )

        if (provider.suggestedModels.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                provider.suggestedModels.forEach { m ->
                    WantFilterChip(
                        selected = model.trim() == m,
                        onClick = { model = m },
                        label = { Text(m) },
                    )
                }
            }
        }

        SectionTitle("识别提示词（可选）")
        WantTextField(
            value = prompt,
            onValueChange = { prompt = it },
            label = "OCR 提示词",
            modifier = Modifier.fillMaxWidth(),
            singleLine = false,
            minLines = 2,
        )

        WantButton(
            onClick = {
                val cfg = OcrConfig(
                    provider = provider,
                    apiKey = apiKey.trim(),
                    customEndpoint = if (customEndpoint.trim() == provider.defaultEndpoint) "" else customEndpoint.trim(),
                    model = model.trim().ifBlank { provider.defaultModel },
                    prompt = prompt.trim().ifBlank { OcrConfig.DEFAULT_OCR_PROMPT },
                )
                OcrSettingsStore.save(context, cfg)
                scope.launch {
                    snackbar.showSnackbar(
                        if (cfg.isConfigured()) "OCR 方案已保存（${cfg.provider.label} · ${cfg.resolvedModel()}）"
                        else "配置已保存，请记得填入 API Key",
                    )
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("保存 OCR 方案")
        }
    }
}
