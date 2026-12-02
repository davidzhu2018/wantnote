package com.davidzhu.wantnote.ui.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import com.davidzhu.wantnote.ui.components.WantAlertDialog
import com.davidzhu.wantnote.ui.components.WantButton
import com.davidzhu.wantnote.ui.components.WantDropdownMenuItem
import com.davidzhu.wantnote.ui.components.WantFilterChip
import com.davidzhu.wantnote.ui.components.WantLinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import com.davidzhu.wantnote.ui.components.WantTextButton
import com.davidzhu.wantnote.ui.components.WantTextField
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import com.davidzhu.wantnote.ui.components.WantTab
import com.davidzhu.wantnote.ui.components.WantTabRow
import top.yukonga.miuix.kmp.basic.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.davidzhu.wantnote.data.AppSettings
import com.davidzhu.wantnote.data.SyncMethod
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.ui.platform.LocalContext
import com.davidzhu.wantnote.imagehost.ImageHostConfigStore
import com.davidzhu.wantnote.sync.AutoCloudSyncConfig
import com.davidzhu.wantnote.sync.AutoCloudSyncStore
import com.davidzhu.wantnote.data.Dates
import com.davidzhu.wantnote.sync.CloudSyncCoordinator
import com.davidzhu.wantnote.sync.CloudSyncHistoryStore
import com.davidzhu.wantnote.ui.components.WantSwitch
import com.davidzhu.wantnote.ui.LocalBackup
import com.davidzhu.wantnote.ui.LocalSettings
import com.davidzhu.wantnote.ui.LocalSync
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.davidzhu.wantnote.ui.components.WantDropdownMenu

private val BackupSyncTabs = listOf("备份", "云同步")

/**
 * 0.7.0：设置里的「云同步」升级为「备份与同步」，包含两个 Tab：
 * - 备份：本地 zip 备份 / 恢复（笔记、块、标签、附件、字体、全部设置、AI 提供商）。
 * - 云同步：0.6.0 原 CloudSyncScreen 的 WebDAV / S3 能力原样保留。
 */
@Composable
fun BackupSyncScreen(onBack: () -> Unit) {
    val snackbar = remember { SnackbarHostState() }
    var tab by remember { mutableIntStateOf(0) }

    SettingsSubScaffold(title = "备份与同步", onBack = onBack, snackbar = snackbar) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            WantTabRow(selectedTabIndex = tab) {
                BackupSyncTabs.forEachIndexed { index, label ->
                    WantTab(
                        selected = tab == index,
                        onClick = { tab = index },
                        text = { Text(label) },
                    )
                }
            }
            Box(modifier = Modifier.weight(1f)) {
                when (tab) {
                    0 -> BackupTab(snackbar = snackbar)
                    else -> CloudSyncTab(snackbar = snackbar)
                }
            }
        }
    }
}

@Composable
private fun BackupTab(snackbar: SnackbarHostState) {
    val backup = LocalBackup.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf("") }
    var pendingRestore by remember { mutableStateOf<Uri?>(null) }
    var pendingBackupName by remember { mutableStateOf("") }

    val defaultBackupName = remember {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.getDefault()).format(Date())
        "WantNote-备份-$stamp.zip"
    }

    val createLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri ->
        if (uri == null) {
            busy = false
            progress = ""
            scope.launch { snackbar.showSnackbar("已取消备份") }
        } else {
            scope.launch {
                runCatching {
                    val output = withContext(Dispatchers.IO) {
                        context.contentResolver.openOutputStream(uri)
                            ?: throw IllegalStateException("无法写入所选位置")
                    }
                    backup.createBackup(output) { progress = it }
                }.onSuccess { result ->
                    snackbar.showSnackbar(
                        "已备份 ${result.notes} 条笔记、${result.attachments} 个附件、${result.fonts} 个字体",
                    )
                }.onFailure { snackbar.showSnackbar(it.message ?: "备份失败") }
                progress = ""
                busy = false
            }
        }
    }

    val openLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) {
            scope.launch { snackbar.showSnackbar("已取消选择备份文件") }
        } else {
            pendingRestore = uri
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(
            "备份会把全部笔记、块、标签、笔记-标签、附件/媒体、自定义字体，以及全部设置和 AI 提供商（含密钥）打包成一个 zip。恢复会用备份内容覆盖当前数据，请先确认文件来源。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 16.dp),
        )
        SectionTitle("备份")
        Text(
            "保存位置由系统文件选择器决定。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 8.dp),
        )
        WantButton(
            onClick = {
                if (busy) return@WantButton
                busy = true
                progress = "正在准备备份…"
                pendingBackupName = defaultBackupName
                createLauncher.launch(defaultBackupName)
            },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        ) { Text("备份到文件（zip）") }

        Spacer(modifier = Modifier.height(24.dp))
        SectionTitle("恢复")
        Text(
            "选择一个由本应用导出的备份 zip。恢复采用结构化导入，不会覆盖正在使用的数据库文件；笔记、标签、设置和 AI 提供商会写回当前数据目录。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 8.dp),
        )
        WantTextButton(
            onClick = {
                if (busy) return@WantTextButton
                busy = true
                progress = "正在选择备份文件…"
                openLauncher.launch(arrayOf("application/zip", "application/octet-stream"))
            },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        ) { Text("从文件恢复") }

        if (busy) {
            Spacer(modifier = Modifier.height(16.dp))
            WantLinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            if (progress.isNotBlank()) {
                Text(
                    progress,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
        Spacer(modifier = Modifier.height(24.dp))
        if (pendingBackupName.isNotBlank() && !busy) {
            Text(
                "上次选择的备份文件名：$pendingBackupName",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    pendingRestore?.let { uri ->
        WantAlertDialog(
            onDismissRequest = {
                pendingRestore = null
                busy = false
                progress = ""
            },
            title = { Text("恢复备份") },
            text = {
                Text(
                    "恢复会覆盖当前的笔记、标签、设置和 AI 提供商。建议先做一次备份。要继续吗？",
                )
            },
            confirmButton = {
                WantTextButton(
                    onClick = {
                        pendingRestore = null
                        scope.launch {
                            progress = "正在读取备份…"
                            runCatching {
                                val input = withContext(Dispatchers.IO) {
                                    context.contentResolver.openInputStream(uri)
                                        ?: throw IllegalStateException("无法读取所选备份")
                                }
                                backup.restoreBackup(input) { progress = it }
                            }.onSuccess { result ->
                                val warning = if (result.missingAttachments > 0) {
                                    "，${result.missingAttachments} 个附件缺失已跳过"
                                } else {
                                    ""
                                }
                                snackbar.showSnackbar(
                                    "已恢复 ${result.notes} 条笔记、${result.attachments} 个附件$warning",
                                )
                            }.onFailure { snackbar.showSnackbar(it.message ?: "恢复失败") }
                            progress = ""
                            busy = false
                        }
                    },
                ) { Text("恢复") }
            },
            dismissButton = {
                WantTextButton(onClick = {
                    pendingRestore = null
                    busy = false
                    progress = ""
                }) { Text("取消") }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CloudSyncTab(snackbar: SnackbarHostState) {
    val settingsRepo = LocalSettings.current
    val sync = LocalSync.current
    val settings by settingsRepo.observe().collectAsStateWithLifecycle(initialValue = AppSettings.DEFAULT)
    val scope = rememberCoroutineScope()
    val isGlobalSyncing by CloudSyncCoordinator.isSyncing.collectAsStateWithLifecycle()
    val globalProgress by CloudSyncCoordinator.syncProgress.collectAsStateWithLifecycle()
    var localBusy by remember { mutableStateOf(false) }
    val busy = localBusy || isGlobalSyncing
    val syncProgress = globalProgress?.first ?: 0f
    val syncStage = globalProgress?.second.orEmpty()

    var method by remember { mutableStateOf(settings.syncMethodOption) }
    var expanded by remember { mutableStateOf(false) }
    var webdavUrl by remember { mutableStateOf(settings.webdavUrl) }
    var webdavUser by remember { mutableStateOf(settings.webdavUsername) }
    var webdavPassword by remember { mutableStateOf(settings.webdavPassword) }
    var s3Endpoint by remember { mutableStateOf(settings.s3Endpoint) }
    var s3Bucket by remember { mutableStateOf(settings.s3Bucket) }
    var s3Region by remember { mutableStateOf(settings.s3Region) }
    var s3Access by remember { mutableStateOf(settings.s3AccessKey) }
    var s3Secret by remember { mutableStateOf(settings.s3SecretKey) }
    var s3Prefix by remember { mutableStateOf(settings.s3Prefix) }

    LaunchedEffect(settings.id, settings.syncMethod, settings.webdavUrl, settings.s3Endpoint, settings.s3Bucket) {
        val resolved = runCatching { sync.resolvedSettings() }.getOrDefault(settings)
        method = resolved.syncMethodOption
        webdavUrl = resolved.webdavUrl
        webdavUser = resolved.webdavUsername
        webdavPassword = resolved.webdavPassword
        s3Endpoint = resolved.s3Endpoint
        s3Bucket = resolved.s3Bucket
        s3Region = resolved.s3Region
        s3Access = resolved.s3AccessKey
        s3Secret = resolved.s3SecretKey
        s3Prefix = resolved.s3Prefix
    }

    fun draft(): AppSettings = settings.copy(
        syncMethod = method.name,
        webdavUrl = webdavUrl.trim(),
        webdavUsername = webdavUser.trim(),
        webdavPassword = webdavPassword,
        s3Endpoint = s3Endpoint.trim(),
        s3Bucket = s3Bucket.trim(),
        s3Region = s3Region.trim(),
        s3AccessKey = s3Access.trim(),
        s3SecretKey = s3Secret,
        s3Prefix = s3Prefix.trim(),
    )

    fun runAction(initialStage: String, block: suspend ((Float, String) -> Unit) -> Result<String>) {
        if (busy) return
        localBusy = true
        scope.launch {
            try {
                val result = CloudSyncCoordinator.runManualSync(initialStage, block)
                result.onSuccess { snackbar.showSnackbar(it) }
                    .onFailure { snackbar.showSnackbar(it.message ?: "操作失败") }
            } finally {
                localBusy = false
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Text(
            "凭证只保存在本机。上传会把笔记、标签和附件放到远程的 wantnote/ 目录；下载按更新时间较新者覆盖，不会清空未出现在远程清单里的本地笔记。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 16.dp),
        )
        SectionTitle("同步方式")
        Box {
            WantTextButton(
                onClick = { expanded = true },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("默认同步方式：${method.label}", modifier = Modifier.weight(1f))
                Text("▾", style = MaterialTheme.typography.labelLarge)
            }
            WantDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                SyncMethod.entries.forEach { option ->
                    WantDropdownMenuItem(
                        text = { Text(option.label) },
                        onClick = {
                            method = option
                            expanded = false
                            scope.launch { settingsRepo.update { it.copy(syncMethod = option.name) } }
                        },
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        Row {
            SyncMethod.entries.forEach { option ->
                WantFilterChip(
                    selected = method == option,
                    onClick = {
                        method = option
                        scope.launch { settingsRepo.update { it.copy(syncMethod = option.name) } }
                    },
                    label = { Text(option.label) },
                    modifier = Modifier.padding(end = 8.dp),
                )
            }
        }

        Spacer(modifier = Modifier.height(20.dp))
        val syncCtx = LocalContext.current
        val hostCfg by ImageHostConfigStore.observe(syncCtx).collectAsStateWithLifecycle()
        if (method == SyncMethod.WEBDAV) {
            SectionTitle("WebDAV")
            WantTextField(value = webdavUrl, onValueChange = { webdavUrl = it }, label = "服务器地址", modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp), singleLine = true)
            WantTextField(value = webdavUser, onValueChange = { webdavUser = it }, label = "用户名", modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp), singleLine = true)
            WantTextField(
                value = webdavPassword,
                onValueChange = { webdavPassword = it },
                label = "密码",
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text("将此 WebDAV 服务作为图床使用", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "开启后可直接复用上述 WebDAV 账号上传图床附件（支持填写公开反代域名，留空则使用 WebDAV 直链并在本机自动鉴权预览）",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                WantSwitch(
                    checked = hostCfg.useSyncWebDavAsImageHost,
                    onCheckedChange = { checked ->
                        ImageHostConfigStore.update(syncCtx) {
                            val next = it.copy(
                                useSyncWebDavAsImageHost = checked,
                                useSyncS3AsImageHost = if (checked) false else it.useSyncS3AsImageHost,
                            )
                            if (!checked && !next.useSyncS3AsImageHost && !next.hasStandaloneCredentials()) next.resetTargetsToLocal() else next
                        }
                    },
                )
            }
            if (hostCfg.useSyncWebDavAsImageHost) {
                WantTextField(
                    value = hostCfg.syncWebDavPublicDomain,
                    onValueChange = { dom ->
                        ImageHostConfigStore.update(syncCtx) { it.copy(syncWebDavPublicDomain = dom) }
                    },
                    label = "WebDAV 图床公开访问域名（可选，如 https://img.example.com）",
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    singleLine = true,
                )
            }
        } else {
            SectionTitle("S3")
            WantTextField(value = s3Endpoint, onValueChange = { s3Endpoint = it }, label = "Endpoint", modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp), singleLine = true)
            WantTextField(value = s3Bucket, onValueChange = { s3Bucket = it }, label = "Bucket", modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp), singleLine = true)
            WantTextField(value = s3Region, onValueChange = { s3Region = it }, label = "Region", modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp), singleLine = true)
            WantTextField(value = s3Access, onValueChange = { s3Access = it }, label = "Access Key", modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp), singleLine = true)
            WantTextField(
                value = s3Secret,
                onValueChange = { s3Secret = it },
                label = "Secret Key",
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            )
            WantTextField(value = s3Prefix, onValueChange = { s3Prefix = it }, label = "Prefix（可选）", modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp), singleLine = true)
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text("将此 S3 服务作为图床使用", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "开启后可直接复用上述 S3 存储桶作为图床，无需重复填写凭据",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                WantSwitch(
                    checked = hostCfg.useSyncS3AsImageHost,
                    onCheckedChange = { checked ->
                        ImageHostConfigStore.update(syncCtx) {
                            val next = it.copy(
                                useSyncS3AsImageHost = checked,
                                useSyncWebDavAsImageHost = if (checked) false else it.useSyncWebDavAsImageHost,
                            )
                            if (!checked && !next.useSyncWebDavAsImageHost && !next.hasStandaloneCredentials()) next.resetTargetsToLocal() else next
                        }
                    },
                )
            }
            if (hostCfg.useSyncS3AsImageHost) {
                WantTextField(
                    value = hostCfg.syncS3PublicDomain,
                    onValueChange = { dom ->
                        ImageHostConfigStore.update(syncCtx) { it.copy(syncS3PublicDomain = dom) }
                    },
                    label = "S3 图床自定义公开域名 / CDN（可选）",
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    singleLine = true,
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
        WantButton(
            onClick = { runAction("正在测试连接…") { cb -> sync.testAndSave(draft(), cb) } },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        ) { Text("测试并保存") }
        Spacer(modifier = Modifier.height(8.dp))
        var confirmForceAction by remember { mutableStateOf<String?>(null) }
        WantTextButton(
            onClick = {
                runAction("正在增量上传…") { cb ->
                    sync.saveCredentialsSecurely(draft())
                    sync.upload(forceFull = false, onProgress = cb)
                }
            },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        ) { Text("上传（增量）") }
        Spacer(modifier = Modifier.height(8.dp))
        WantTextButton(
            onClick = { runAction("正在增量下载…") { cb -> sync.download(forceFull = false, onProgress = cb) } },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        ) { Text("下载（增量）") }
        Spacer(modifier = Modifier.height(8.dp))
        WantTextButton(
            onClick = { confirmForceAction = "upload" },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        ) { Text("强制上传到云端", color = MaterialTheme.colorScheme.error) }
        Spacer(modifier = Modifier.height(8.dp))
        WantTextButton(
            onClick = { confirmForceAction = "download" },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        ) { Text("强制下载到本地", color = MaterialTheme.colorScheme.error) }

        if (confirmForceAction != null) {
            val isUpload = confirmForceAction == "upload"
            WantAlertDialog(
                onDismissRequest = { confirmForceAction = null },
                title = { Text(if (isUpload) "强制上传到云端？" else "强制下载到本地？") },
                text = {
                    Text(
                        if (isUpload) {
                            "将跳过内容比对，强制把本地全部笔记、附件与配置全量上传并覆盖云端数据，是否继续？"
                        } else {
                            "将跳过内容比对，强制清空本地笔记并用云端全量数据覆盖本地，是否继续？"
                        },
                    )
                },
                confirmButton = {
                    WantButton(
                        onClick = {
                            confirmForceAction = null
                            if (isUpload) {
                                runAction("正在强制全量上传…") { cb ->
                                    sync.saveCredentialsSecurely(draft())
                                    sync.upload(forceFull = true, onProgress = cb)
                                }
                            } else {
                                runAction("正在强制全量下载…") { cb ->
                                    sync.download(forceFull = true, onProgress = cb)
                                }
                            }
                        },
                    ) { Text(if (isUpload) "确认强制上传" else "确认强制下载") }
                },
                dismissButton = {
                    WantTextButton(onClick = { confirmForceAction = null }) { Text("取消") }
                },
            )
        }
        if (busy) {
            Spacer(modifier = Modifier.height(14.dp))
            WantLinearProgressIndicator(
                progress = { syncProgress },
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = "${syncStage.ifBlank { "同步中…" }} (${(syncProgress * 100).toInt()}%)",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        Spacer(modifier = Modifier.height(20.dp))
        SectionTitle("自动云同步")
        run {
            val ctx = LocalContext.current
            val autoStore = remember(ctx) { AutoCloudSyncStore(ctx) }
            val autoConfig by autoStore.configFlow.collectAsStateWithLifecycle()
            fun updateAuto(transform: (AutoCloudSyncConfig) -> AutoCloudSyncConfig) {
                val next = transform(autoConfig)
                autoStore.save(next)
                CloudSyncCoordinator.applySchedule(ctx, next)
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("定时自动云同步", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "按设定的时间间隔自动检测并执行云同步（可与变更检测并存）",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    WantSwitch(
                        checked = autoConfig.intervalSyncEnabled,
                        onCheckedChange = { enabled ->
                            updateAuto { it.copy(intervalSyncEnabled = enabled) }
                        },
                    )
                }
                if (autoConfig.intervalSyncEnabled) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        AutoCloudSyncConfig.INTERVAL_OPTIONS_MINUTES.forEach { mins ->
                            WantFilterChip(
                                selected = autoConfig.intervalMinutes == mins,
                                onClick = { updateAuto { it.copy(intervalMinutes = mins) } },
                                label = { Text(AutoCloudSyncConfig.intervalLabel(mins)) },
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("变更检测自动同步", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "本地有更新自动上传，云端有更新自动下载（可与定时同步并存）",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    WantSwitch(
                        checked = autoConfig.changeSyncEnabled,
                        onCheckedChange = { enabled ->
                            updateAuto { it.copy(changeSyncEnabled = enabled) }
                        },
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(20.dp))
        SectionTitle("同步历史记录")
        run {
            val ctx = LocalContext.current
            val historyStore = remember(ctx) { CloudSyncHistoryStore(ctx) }
            val records by historyStore.recordsFlow.collectAsStateWithLifecycle()
            var showAllHistory by remember { mutableStateOf(false) }

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (records.isEmpty()) "暂无云同步历史记录" else "最近 ${minOf(records.size, 5)} 条（共 ${records.size} 条）",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (records.isNotEmpty()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            WantTextButton(onClick = { showAllHistory = true }) { Text("查看全部") }
                            WantTextButton(onClick = { historyStore.clear() }) { Text("清空") }
                        }
                    }
                }
                records.take(5).forEach { rec ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "${rec.direction} · ${if (rec.success) "成功" else "失败"} · 耗时 ${CloudSyncHistoryStore.formatDuration(rec.durationMs)}",
                                style = MaterialTheme.typography.labelLarge,
                                color = if (rec.success) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                            )
                            Text(
                                text = Dates.formatTimestamp(rec.startedAt),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (rec.summary.isNotBlank()) {
                            Text(
                                text = rec.summary,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (rec.resultMessage.isNotBlank()) {
                            Text(
                                text = rec.resultMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }

            if (showAllHistory) {
                WantAlertDialog(
                    onDismissRequest = { showAllHistory = false },
                    title = { Text("云同步历史记录（${records.size} 条）") },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            records.forEach { rec ->
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = "${Dates.formatTimestamp(rec.startedAt)} · ${rec.direction} · ${if (rec.success) "成功" else "失败"} · ${CloudSyncHistoryStore.formatDuration(rec.durationMs)}",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (rec.success) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                                    )
                                    if (rec.summary.isNotBlank()) {
                                        Text(rec.summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    if (rec.resultMessage.isNotBlank()) {
                                        Text(rec.resultMessage, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }
                    },
                    confirmButton = {
                        WantTextButton(onClick = { showAllHistory = false }) { Text("关闭") }
                    },
                )
            }
        }
        Spacer(modifier = Modifier.height(24.dp))
    }
}
