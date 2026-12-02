package com.davidzhu.wantnote.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.davidzhu.wantnote.imagehost.AttachmentStorageTarget
import com.davidzhu.wantnote.imagehost.ImageHostConfig
import com.davidzhu.wantnote.imagehost.ImageHostConfigStore
import com.davidzhu.wantnote.imagehost.ImageHostType
import com.davidzhu.wantnote.ui.LocalImageHost
import com.davidzhu.wantnote.ui.components.WantAlertDialog
import com.davidzhu.wantnote.ui.components.WantButton
import com.davidzhu.wantnote.ui.components.WantFilterChip
import com.davidzhu.wantnote.ui.components.WantTextButton
import com.davidzhu.wantnote.ui.components.WantTextField
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.SnackbarHost
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.basic.Text

/**
 * 0.36.6：设置 → 内容管理 → 图床设置。
 *
 * 支持 10 种主流图床（Dong img / GitHub / S3 / 码云 / S.EE / 阿里云 / 又拍云 / 七牛云 / 腾讯云 / WebDAV），
 * 支持与「备份与同步」中的 S3 / WebDAV 联动复用，并可分别配置笔记附件与剪藏（图片/音频/视频）的存储位置。
 */
@Composable
fun ImageHostSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val imageHost = LocalImageHost.current
    val saved by ImageHostConfigStore.observe(context).collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    var draft by remember { mutableStateOf(saved) }
    var showTypePicker by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var imageHostConfigured by remember { mutableStateOf(saved.hasStandaloneCredentials() || saved.useSyncS3AsImageHost || saved.useSyncWebDavAsImageHost) }

    LaunchedEffect(saved) {
        draft = saved
    }
    LaunchedEffect(draft) {
        val ready = imageHost.isReady(draft)
        imageHostConfigured = ready
        if (!ready && (
                draft.noteAttachmentTarget == AttachmentStorageTarget.IMAGE_HOST ||
                    draft.clipperImageTarget == AttachmentStorageTarget.IMAGE_HOST ||
                    draft.clipperAudioTarget == AttachmentStorageTarget.IMAGE_HOST ||
                    draft.clipperVideoTarget == AttachmentStorageTarget.IMAGE_HOST
            )
        ) {
            val sanitized = draft.resetTargetsToLocal()
            draft = sanitized
            ImageHostConfigStore.save(context, sanitized)
        }
    }

    fun persist(next: ImageHostConfig, toast: String? = null) {
        draft = next
        ImageHostConfigStore.save(context, next)
        if (!toast.isNullOrBlank()) {
            scope.launch { snackbar.showSnackbar(toast) }
        }
    }

    SettingsSubScaffold(
        title = "图床设置",
        onBack = onBack,
        snackbar = snackbar,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 复用云同步状态提示
            if (draft.useSyncS3AsImageHost || draft.useSyncWebDavAsImageHost) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "当前图床来源：${draft.activeHostSummary()}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = "已在「备份与同步 → 云同步」勾选直接复用同步服务作为图床。如需改用独立图床配置，可点击下方切换。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    WantTextButton(
                        onClick = {
                            persist(
                                draft.copy(
                                    useSyncS3AsImageHost = false,
                                    useSyncWebDavAsImageHost = false,
                                ),
                                "已切换为独立图床配置",
                            )
                        },
                    ) { Text("改用独立图床配置") }
                }
            }

            // 附件存储策略（笔记附件 + 剪藏图片/音频/视频）
            SectionTitle("附件存储位置")
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (!imageHostConfigured) {
                    Text(
                        text = "未配置可用图床时，笔记与剪藏附件仅可选择「本地」存储；完成下方图床配置或复用云同步 S3/WebDAV 后即可开启「图床」。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                fun guardSelect(target: AttachmentStorageTarget, apply: (AttachmentStorageTarget) -> ImageHostConfig) {
                    if (target == AttachmentStorageTarget.IMAGE_HOST && !imageHostConfigured) {
                        scope.launch { snackbar.showSnackbar("请先完成图床配置（或在云同步页勾选 S3 / WebDAV 作为图床）") }
                        return
                    }
                    persist(apply(target))
                }
                TargetRow(
                    title = "笔记里的附件",
                    subtitle = "编辑器插入图片、音频、视频、文件时的默认位置",
                    target = if (imageHostConfigured) draft.noteAttachmentTarget else AttachmentStorageTarget.LOCAL,
                    allowImageHost = imageHostConfigured,
                    onSelect = { t -> guardSelect(t) { draft.copy(noteAttachmentTarget = it) } },
                )
                TargetRow(
                    title = "剪藏里的图片",
                    subtitle = "网页剪藏抓取到的图片保存位置",
                    target = if (imageHostConfigured) draft.clipperImageTarget else AttachmentStorageTarget.LOCAL,
                    allowImageHost = imageHostConfigured,
                    onSelect = { t -> guardSelect(t) { draft.copy(clipperImageTarget = it) } },
                )
                TargetRow(
                    title = "剪藏里的音频",
                    subtitle = "网页剪藏抓取到的音频保存位置",
                    target = if (imageHostConfigured) draft.clipperAudioTarget else AttachmentStorageTarget.LOCAL,
                    allowImageHost = imageHostConfigured,
                    onSelect = { t -> guardSelect(t) { draft.copy(clipperAudioTarget = it) } },
                )
                TargetRow(
                    title = "剪藏里的视频",
                    subtitle = "网页剪藏抓取到的视频保存位置",
                    target = if (imageHostConfigured) draft.clipperVideoTarget else AttachmentStorageTarget.LOCAL,
                    allowImageHost = imageHostConfigured,
                    onSelect = { t -> guardSelect(t) { draft.copy(clipperVideoTarget = it) } },
                )
            }

            // 图床类型选择器
            SectionTitle("选择图床类型")
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                    .border(0.8.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
                    .clickable { showTypePicker = true }
                    .padding(horizontal = 14.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                HostTypeBadge(draft.hostType)
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = draft.hostType.label,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = draft.hostType.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text("切换 ▾", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }

            // 各图床专属配置表单
            SectionTitle("${draft.hostType.label} 参数配置")
            when (draft.hostType) {
                ImageHostType.GITHUB -> {
                    WantTextField(
                        value = draft.githubRepo,
                        onValueChange = { draft = draft.copy(githubRepo = it) },
                        label = "仓库（owner/repo）",
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                    WantTextField(
                        value = draft.githubBranch,
                        onValueChange = { draft = draft.copy(githubBranch = it) },
                        label = "分支（默认 main）",
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                    WantTextField(
                        value = draft.githubToken,
                        onValueChange = { draft = draft.copy(githubToken = it) },
                        label = "Personal Access Token",
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    )
                }
                ImageHostType.GITEE -> {
                    WantTextField(
                        value = draft.giteeRepo,
                        onValueChange = { draft = draft.copy(giteeRepo = it) },
                        label = "仓库（owner/repo）",
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                    WantTextField(
                        value = draft.giteeBranch,
                        onValueChange = { draft = draft.copy(giteeBranch = it) },
                        label = "分支（默认 master）",
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                    WantTextField(
                        value = draft.giteeToken,
                        onValueChange = { draft = draft.copy(giteeToken = it) },
                        label = "私人令牌（access_token）",
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    )
                }
                ImageHostType.S_EE -> {
                    WantTextField(
                        value = draft.seeToken,
                        onValueChange = { draft = draft.copy(seeToken = it) },
                        label = "S.EE API Token",
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    )
                }
                ImageHostType.S3 -> {
                    WantTextField(
                        value = draft.s3Endpoint,
                        onValueChange = { draft = draft.copy(s3Endpoint = it) },
                        label = "Endpoint",
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                    WantTextField(
                        value = draft.s3Bucket,
                        onValueChange = { draft = draft.copy(s3Bucket = it) },
                        label = "Bucket",
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                    WantTextField(
                        value = draft.s3Region,
                        onValueChange = { draft = draft.copy(s3Region = it) },
                        label = "Region",
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                    WantTextField(
                        value = draft.s3AccessKey,
                        onValueChange = { draft = draft.copy(s3AccessKey = it) },
                        label = "Access Key",
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                    WantTextField(
                        value = draft.s3SecretKey,
                        onValueChange = { draft = draft.copy(s3SecretKey = it) },
                        label = "Secret Key",
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    )
                }
                ImageHostType.ALIYUN_OSS -> {
                    WantTextField(
                        value = draft.aliyunRegion,
                        onValueChange = { draft = draft.copy(aliyunRegion = it) },
                        label = "存储区域（如 oss-cn-hangzhou）",
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                    WantTextField(
                        value = draft.aliyunBucket,
                        onValueChange = { draft = draft.copy(aliyunBucket = it) },
                        label = "Bucket 名称",
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                    WantTextField(
                        value = draft.aliyunAccessKey,
                        onValueChange = { draft = draft.copy(aliyunAccessKey = it) },
                        label = "AccessKey ID",
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                    WantTextField(
                        value = draft.aliyunSecretKey,
                        onValueChange = { draft = draft.copy(aliyunSecretKey = it) },
                        label = "AccessKey Secret",
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    )
                }
                ImageHostType.TENCENT_COS -> {
                    WantTextField(
                        value = draft.tencentRegion,
                        onValueChange = { draft = draft.copy(tencentRegion = it) },
                        label = "所属地域（如 ap-guangzhou）",
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                    WantTextField(
                        value = draft.tencentBucket,
                        onValueChange = { draft = draft.copy(tencentBucket = it) },
                        label = "存储桶（bucket-appid）",
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                    WantTextField(
                        value = draft.tencentSecretId,
                        onValueChange = { draft = draft.copy(tencentSecretId = it) },
                        label = "SecretId",
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                    WantTextField(
                        value = draft.tencentSecretKey,
                        onValueChange = { draft = draft.copy(tencentSecretKey = it) },
                        label = "SecretKey",
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    )
                }
                ImageHostType.UPYUN -> {
                    WantTextField(
                        value = draft.upyunBucket,
                        onValueChange = { draft = draft.copy(upyunBucket = it) },
                        label = "云存储服务名（Bucket）",
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                    WantTextField(
                        value = draft.upyunOperator,
                        onValueChange = { draft = draft.copy(upyunOperator = it) },
                        label = "操作员（Operator）",
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                    WantTextField(
                        value = draft.upyunPassword,
                        onValueChange = { draft = draft.copy(upyunPassword = it) },
                        label = "操作员密码",
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    )
                }
                ImageHostType.QINIU -> {
                    WantTextField(
                        value = draft.qiniuBucket,
                        onValueChange = { draft = draft.copy(qiniuBucket = it) },
                        label = "存储空间（Bucket）",
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                    WantTextField(
                        value = draft.qiniuAccessKey,
                        onValueChange = { draft = draft.copy(qiniuAccessKey = it) },
                        label = "AccessKey",
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                    WantTextField(
                        value = draft.qiniuSecretKey,
                        onValueChange = { draft = draft.copy(qiniuSecretKey = it) },
                        label = "SecretKey",
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    )
                    WantTextField(
                        value = draft.qiniuUploadUrl,
                        onValueChange = { draft = draft.copy(qiniuUploadUrl = it) },
                        label = "上传域名（华东 upload.qiniup.com 等）",
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                }
                ImageHostType.WEBDAV -> {
                    WantTextField(
                        value = draft.webdavUrl,
                        onValueChange = { draft = draft.copy(webdavUrl = it) },
                        label = "WebDAV 服务器地址",
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                    WantTextField(
                        value = draft.webdavUsername,
                        onValueChange = { draft = draft.copy(webdavUsername = it) },
                        label = "用户名",
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                    WantTextField(
                        value = draft.webdavPassword,
                        onValueChange = { draft = draft.copy(webdavPassword = it) },
                        label = "密码 / 应用密码",
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    )
                }
            }

            if (draft.hostType != ImageHostType.S_EE) {
                WantTextField(
                    value = draft.pathPrefix,
                    onValueChange = { draft = draft.copy(pathPrefix = it) },
                    label = "存储路径前缀（默认 wantnote-media）",
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
                WantTextField(
                    value = draft.customDomain,
                    onValueChange = { draft = draft.copy(customDomain = it) },
                    label = if (draft.hostType == ImageHostType.QINIU || draft.hostType == ImageHostType.UPYUN) {
                        "访问域名 / 加速域名（必填，如 https://cdn.example.com）"
                    } else {
                        "自定义访问域名 / CDN（可选，如 https://cdn.example.com）"
                    },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
            }

            Spacer(modifier = Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                WantButton(
                    onClick = { persist(draft, "图床配置已保存") },
                    enabled = !testing,
                    modifier = Modifier.weight(1f),
                ) { Text("保存配置") }
                WantTextButton(
                    onClick = {
                        testing = true
                        persist(draft)
                        scope.launch {
                            val res = imageHost.testUpload(draft)
                            testing = false
                            res.onSuccess { url ->
                                snackbar.showSnackbar("测试上传成功：$url")
                            }.onFailure { err ->
                                snackbar.showSnackbar("测试失败：${err.message ?: "请检查配置"}")
                            }
                        }
                    },
                    enabled = !testing,
                    modifier = Modifier.weight(1f),
                ) { Text(if (testing) "正在测试…" else "测试上传") }
            }
            Spacer(modifier = Modifier.height(24.dp))
        }
    }

    if (showTypePicker) {
        WantAlertDialog(
            onDismissRequest = { showTypePicker = false },
            title = { Text("选择图床类型") },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ImageHostType.entries.forEach { type ->
                        val selected = draft.hostType == type && !draft.useSyncS3AsImageHost && !draft.useSyncWebDavAsImageHost
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(
                                    if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                                    else Color.Transparent,
                                )
                                .clickable {
                                    showTypePicker = false
                                    persist(
                                        draft.copy(
                                            hostType = type,
                                            useSyncS3AsImageHost = false,
                                            useSyncWebDavAsImageHost = false,
                                        ),
                                    )
                                }
                                .padding(horizontal = 10.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            HostTypeBadge(type)
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = type.label,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                )
                                Text(
                                    text = type.subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (selected) {
                                Text("已选", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                WantTextButton(onClick = { showTypePicker = false }) { Text("关闭") }
            },
        )
    }
}

@Composable
private fun TargetRow(
    title: String,
    subtitle: String,
    target: AttachmentStorageTarget,
    allowImageHost: Boolean,
    onSelect: (AttachmentStorageTarget) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            AttachmentStorageTarget.entries.forEach { opt ->
                val enabled = opt == AttachmentStorageTarget.LOCAL || allowImageHost
                WantFilterChip(
                    selected = target == opt,
                    onClick = { onSelect(opt) },
                    enabled = enabled,
                    label = { Text(opt.label) },
                )
            }
        }
    }
}

@Composable
private fun HostTypeBadge(type: ImageHostType) {
    val (short, bg) = when (type) {
        ImageHostType.GITHUB -> "GH" to Color(0xFF24292F)
        ImageHostType.S3 -> "S3" to Color(0xFFFF9900)
        ImageHostType.GITEE -> "G" to Color(0xFFC71D23)
        ImageHostType.S_EE -> "S" to Color(0xFF34C759)
        ImageHostType.ALIYUN_OSS -> "阿" to Color(0xFFFF6A00)
        ImageHostType.UPYUN -> "又" to Color(0xFF0099FF)
        ImageHostType.QINIU -> "七" to Color(0xFF077DFF)
        ImageHostType.TENCENT_COS -> "腾" to Color(0xFF00A4FF)
        ImageHostType.WEBDAV -> "WD" to Color(0xFF5856D6)
    }
    Box(
        modifier = Modifier
            .size(34.dp)
            .clip(CircleShape)
            .background(bg),
        contentAlignment = Alignment.Center,
    ) {
        Text(short, color = Color.White, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
    }
}
