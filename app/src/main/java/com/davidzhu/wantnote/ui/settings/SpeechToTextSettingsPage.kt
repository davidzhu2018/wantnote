package com.davidzhu.wantnote.ui.settings

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.davidzhu.wantnote.audio.SpeechToTextConfigVault
import com.davidzhu.wantnote.audio.SpeechToTextService
import com.davidzhu.wantnote.audio.SttConfig
import com.davidzhu.wantnote.audio.SttProviderType
import com.davidzhu.wantnote.ui.components.WantButton
import com.davidzhu.wantnote.ui.components.WantFilterChip
import com.davidzhu.wantnote.ui.components.WantTextButton
import com.davidzhu.wantnote.ui.components.WantTextField
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text

/**
 * 0.24.4：设置 → AI设置 → 语音转录提供商配置。
 *
 * - 支持 4 种提供商：阿里云 NLS（默认）、硅基流动（免费 SenseVoiceSmall）、Groq Whisper（免费高速）、OpenAI Whisper 兼容；
 * - 内置 Notion 配置说明超链接，点击即可在浏览器打开完整图文配置步骤与 40000010 排查指南。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SpeechToTextSettingsPage(
    padding: PaddingValues,
    vault: SpeechToTextConfigVault,
    onMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val initial = remember { vault.load() }
    val scope = rememberCoroutineScope()

    var provider by remember { mutableStateOf(initial.provider) }
    var aliyunRegion by remember { mutableStateOf(initial.aliyunRegion) }
    var aliyunAppKey by remember { mutableStateOf(initial.aliyunAppKey) }
    var aliyunAkId by remember { mutableStateOf(initial.aliyunAccessKeyId) }
    var aliyunAkSecret by remember { mutableStateOf(initial.aliyunAccessKeySecret) }
    var aliyunManualToken by remember { mutableStateOf(initial.aliyunManualToken) }

    var siliconflowModel by remember { mutableStateOf(initial.siliconflowModel) }
    var siliconflowApiKey by remember { mutableStateOf(initial.siliconflowApiKey) }

    var groqModel by remember { mutableStateOf(initial.groqModel) }
    var groqApiKey by remember { mutableStateOf(initial.groqApiKey) }

    var whisperBaseUrl by remember { mutableStateOf(initial.whisperBaseUrl) }
    var whisperModel by remember { mutableStateOf(initial.whisperModel) }
    var whisperApiKey by remember { mutableStateOf(initial.whisperApiKey) }
    var testing by remember { mutableStateOf(false) }

    fun currentDraft(): SttConfig = SttConfig(
        provider = provider,
        aliyunRegion = aliyunRegion.trim().ifBlank { "cn-shanghai" },
        aliyunAppKey = aliyunAppKey.trim(),
        aliyunAccessKeyId = aliyunAkId.trim(),
        aliyunAccessKeySecret = aliyunAkSecret.trim(),
        aliyunManualToken = aliyunManualToken.trim(),
        siliconflowModel = siliconflowModel.trim().ifBlank { SttConfig.DEFAULT_SILICONFLOW_MODEL },
        siliconflowApiKey = siliconflowApiKey.trim(),
        groqModel = groqModel.trim().ifBlank { SttConfig.DEFAULT_GROQ_MODEL },
        groqApiKey = groqApiKey.trim(),
        whisperBaseUrl = whisperBaseUrl.trim().ifBlank { "https://api.openai.com/v1" },
        whisperModel = whisperModel.trim().ifBlank { "whisper-1" },
        whisperApiKey = whisperApiKey.trim(),
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(padding)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "用于录音笔记及本地上传音频的语音转文字。所有密钥均通过本机 Android Keystore 加密保存。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // Notion 公开配置指南超链接卡片
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f))
                .border(0.8.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                .clickable {
                    runCatching {
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(SpeechToTextConfigVault.CONFIG_GUIDE_URL))
                        context.startActivity(intent)
                    }.onFailure {
                        onMessage("无法打开浏览器，请手动访问配置说明链接")
                    }
                }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "语音转录配置说明（Notion 文档）",
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontWeight = FontWeight.Medium,
                        textDecoration = TextDecoration.Underline,
                    ),
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = "含硅基流动/Groq 免费方案、阿里云 NLS 开通与 40000010 排查步骤",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                contentDescription = "打开配置说明",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
        }

        SectionTitle("转录服务提供商")
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            SttProviderType.entries.forEach { item ->
                WantFilterChip(
                    selected = provider == item,
                    onClick = { provider = item },
                    label = {
                        Text(
                            if (item == SttProviderType.ALIYUN_NLS) "${item.label}（默认）" else item.label,
                        )
                    },
                )
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f))

        when (provider) {
            SttProviderType.SILICONFLOW -> {
                SectionTitle("硅基流动 SiliconFlow（免费推荐 · 国内直连）")
                Text(
                    text = "内置阿里开源 FunAudioLLM/SenseVoiceSmall 模型，免费额度充裕、国内直连无需代理（提示：单个音频最长支持 1 小时）。在 cloud.siliconflow.cn 获取 API Key 即可使用。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    listOf("FunAudioLLM/SenseVoiceSmall", "TeleAI/TeleSpeechASR").forEach { m ->
                        WantFilterChip(
                            selected = siliconflowModel == m,
                            onClick = { siliconflowModel = m },
                            label = { Text(m) },
                        )
                    }
                }
                WantTextField(
                    value = siliconflowModel,
                    onValueChange = { siliconflowModel = it },
                    label = "模型名称（默认 FunAudioLLM/SenseVoiceSmall）",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                WantTextField(
                    value = siliconflowApiKey,
                    onValueChange = { siliconflowApiKey = it },
                    label = "SiliconFlow API Key（sk-...，Keystore 加密保存）",
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    WantButton(
                        onClick = {
                            if (testing) return@WantButton
                            val cfg = currentDraft()
                            vault.save(cfg)
                            testing = true
                            scope.launch {
                                val res = SpeechToTextService.testConnection(cfg)
                                testing = false
                                onMessage(res.fold(
                                    onSuccess = { "已保存并通过连通性测试：$it" },
                                    onFailure = { "配置已保存，但连通性测试失败：${it.message}" },
                                ))
                            }
                        },
                        enabled = !testing,
                    ) {
                        Text(if (testing) "测试中…" else "保存并测试连通性")
                    }
                    WantTextButton(
                        onClick = {
                            if (testing) return@WantTextButton
                            testing = true
                            val cfg = currentDraft()
                            scope.launch {
                                val res = SpeechToTextService.testConnection(cfg)
                                testing = false
                                onMessage(res.getOrElse { "连通性测试失败：${it.message}" })
                            }
                        },
                        enabled = !testing,
                    ) {
                        Text(if (testing) "探测中…" else "测试连通性")
                    }
                }
            }

            SttProviderType.GROQ_WHISPER -> {
                SectionTitle("Groq Whisper（免费高速）")
                Text(
                    text = "免费层每日提供 2,000 次请求 / 28,800 秒音频额度，推理极快，支持 99 种语言。在 console.groq.com 获取 API Key 即可使用。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    listOf("whisper-large-v3-turbo", "whisper-large-v3").forEach { m ->
                        WantFilterChip(
                            selected = groqModel == m,
                            onClick = { groqModel = m },
                            label = { Text(m) },
                        )
                    }
                }
                WantTextField(
                    value = groqModel,
                    onValueChange = { groqModel = it },
                    label = "模型名称（默认 whisper-large-v3-turbo）",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                WantTextField(
                    value = groqApiKey,
                    onValueChange = { groqApiKey = it },
                    label = "Groq API Key（gsk_...，Keystore 加密保存）",
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    WantButton(
                        onClick = {
                            if (testing) return@WantButton
                            val cfg = currentDraft()
                            vault.save(cfg)
                            testing = true
                            scope.launch {
                                val res = SpeechToTextService.testConnection(cfg)
                                testing = false
                                onMessage(res.fold(
                                    onSuccess = { "已保存并通过连通性测试：$it" },
                                    onFailure = { "配置已保存，但连通性测试失败：${it.message}" },
                                ))
                            }
                        },
                        enabled = !testing,
                    ) {
                        Text(if (testing) "测试中…" else "保存并测试连通性")
                    }
                    WantTextButton(
                        onClick = {
                            if (testing) return@WantTextButton
                            testing = true
                            val cfg = currentDraft()
                            scope.launch {
                                val res = SpeechToTextService.testConnection(cfg)
                                testing = false
                                onMessage(res.getOrElse { "连通性测试失败：${it.message}" })
                            }
                        },
                        enabled = !testing,
                    ) {
                        Text(if (testing) "探测中…" else "测试连通性")
                    }
                }
            }

            SttProviderType.ALIYUN_NLS -> {
                SectionTitle("阿里云 NLS（智能语音交互）配置")
                Text(
                    text = "支持自动分片转录，不受 1 小时时长限制。请确认控制台已开通「一句话识别」商用版（与实时/录音文件识别分开计费），并选择与项目一致的地域。遇到 40000010 时应用也会自动尝试上海/北京/深圳网关。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    listOf("cn-shanghai", "cn-beijing", "cn-shenzhen").forEach { reg ->
                        WantFilterChip(
                            selected = aliyunRegion == reg,
                            onClick = { aliyunRegion = reg },
                            label = { Text(reg) },
                        )
                    }
                }
                WantTextField(
                    value = aliyunRegion,
                    onValueChange = { aliyunRegion = it },
                    label = "地域 Region ID 或自定义网关（默认 cn-shanghai）",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                WantTextField(
                    value = aliyunAppKey,
                    onValueChange = { aliyunAppKey = it },
                    label = "NLS AppKey",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                WantTextField(
                    value = aliyunAkId,
                    onValueChange = { aliyunAkId = it },
                    label = "AccessKey ID（自动换取 Token 推荐）",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                WantTextField(
                    value = aliyunAkSecret,
                    onValueChange = { aliyunAkSecret = it },
                    label = "AccessKey Secret（Keystore 加密保存）",
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                WantTextField(
                    value = aliyunManualToken,
                    onValueChange = { aliyunManualToken = it },
                    label = "手动 NLS Token（可选，填写时优先使用）",
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    WantButton(
                        onClick = {
                            if (testing) return@WantButton
                            val cfg = currentDraft()
                            vault.save(cfg)
                            testing = true
                            scope.launch {
                                val res = SpeechToTextService.testConnection(cfg)
                                testing = false
                                onMessage(res.fold(
                                    onSuccess = { "已保存并通过连通性测试：$it" },
                                    onFailure = { "配置已保存，但连通性测试失败：${it.message}" },
                                ))
                            }
                        },
                        enabled = !testing,
                    ) {
                        Text(if (testing) "测试中…" else "保存并测试连通性")
                    }
                    WantTextButton(
                        onClick = {
                            if (testing) return@WantTextButton
                            testing = true
                            val cfg = currentDraft()
                            scope.launch {
                                val res = SpeechToTextService.testAliyunConnection(cfg)
                                testing = false
                                onMessage(res.getOrElse { "测试失败：${it.message}" })
                            }
                        },
                        enabled = !testing,
                    ) {
                        Text(if (testing) "探测中…" else "测试连接")
                    }
                }
            }

            SttProviderType.OPENAI_WHISPER -> {
                SectionTitle("OpenAI Whisper 兼容接口配置")
                WantTextField(
                    value = whisperBaseUrl,
                    onValueChange = { whisperBaseUrl = it },
                    label = "Base URL（如 https://api.openai.com/v1）",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                WantTextField(
                    value = whisperModel,
                    onValueChange = { whisperModel = it },
                    label = "模型名称（默认 whisper-1）",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                WantTextField(
                    value = whisperApiKey,
                    onValueChange = { whisperApiKey = it },
                    label = "API Key（Keystore 加密保存）",
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    WantButton(
                        onClick = {
                            if (testing) return@WantButton
                            val cfg = currentDraft()
                            vault.save(cfg)
                            testing = true
                            scope.launch {
                                val res = SpeechToTextService.testConnection(cfg)
                                testing = false
                                onMessage(res.fold(
                                    onSuccess = { "已保存并通过连通性测试：$it" },
                                    onFailure = { "配置已保存，但连通性测试失败：${it.message}" },
                                ))
                            }
                        },
                        enabled = !testing,
                    ) {
                        Text(if (testing) "测试中…" else "保存并测试连通性")
                    }
                    WantTextButton(
                        onClick = {
                            if (testing) return@WantTextButton
                            testing = true
                            val cfg = currentDraft()
                            scope.launch {
                                val res = SpeechToTextService.testConnection(cfg)
                                testing = false
                                onMessage(res.getOrElse { "连通性测试失败：${it.message}" })
                            }
                        },
                        enabled = !testing,
                    ) {
                        Text(if (testing) "探测中…" else "测试连通性")
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(24.dp))
    }
}
