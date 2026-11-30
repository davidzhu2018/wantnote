package com.davidzhu.wantnote.ui.settings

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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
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
import top.yukonga.miuix.kmp.basic.Text

/**
 * 0.24.0：设置 → AI设置 → 语音转录提供商配置。
 *
 * 默认使用阿里云 NLS（智能语音交互），所有密钥由 Android Keystore 加密存储。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SpeechToTextSettingsPage(
    padding: PaddingValues,
    vault: SpeechToTextConfigVault,
    onMessage: (String) -> Unit,
) {
    val initial = remember { vault.load() }
    val scope = rememberCoroutineScope()

    var provider by remember { mutableStateOf(initial.provider) }
    var aliyunRegion by remember { mutableStateOf(initial.aliyunRegion) }
    var aliyunAppKey by remember { mutableStateOf(initial.aliyunAppKey) }
    var aliyunAkId by remember { mutableStateOf(initial.aliyunAccessKeyId) }
    var aliyunAkSecret by remember { mutableStateOf(initial.aliyunAccessKeySecret) }
    var aliyunManualToken by remember { mutableStateOf(initial.aliyunManualToken) }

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
            text = "用于录音笔记及本地上传音频的语音转文字。默认使用阿里云 NLS，密钥通过本机 Android Keystore 加密保存。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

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
            SttProviderType.ALIYUN_NLS -> {
                SectionTitle("阿里云 NLS（智能语音交互）配置")
                Text(
                    text = "推荐填写 AppKey + AccessKey ID/Secret（自动签发并缓存 NLS Token）；也可直接填写控制台生成的临时 Token。",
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
                            vault.save(currentDraft())
                            onMessage("已保存阿里云 NLS 语音转录配置")
                        },
                    ) {
                        Text("保存配置")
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
                        Text(if (testing) "测试中…" else "测试连接")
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
                WantButton(
                    onClick = {
                        vault.save(currentDraft())
                        onMessage("已保存 Whisper 语音转录配置")
                    },
                ) {
                    Text("保存配置")
                }
            }
        }
        Spacer(modifier = Modifier.height(24.dp))
    }
}
