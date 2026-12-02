package com.davidzhu.wantnote.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.davidzhu.wantnote.desktop.model.DesktopSyncConfig
import com.davidzhu.wantnote.desktop.sync.DesktopCloudSyncGateway
import kotlinx.coroutines.launch

@Composable
fun NewBoxDialog(
    onDismiss: () -> Unit,
    onCreate: (String) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("新建卡片盒") },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("卡片盒名称") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            Button(
                onClick = { if (name.isNotBlank()) onCreate(name.trim()) },
                enabled = name.isNotBlank(),
            ) { Text("创建") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
fun AddTagDialog(
    onDismiss: () -> Unit,
    onAdd: (String) -> Unit,
) {
    var tag by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("添加标签") },
        text = {
            OutlinedTextField(
                value = tag,
                onValueChange = { tag = it },
                label = { Text("标签名称（无需 #）") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            Button(
                onClick = { if (tag.isNotBlank()) onAdd(tag.trim().removePrefix("#")) },
                enabled = tag.isNotBlank(),
            ) { Text("添加") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
fun AddCustomPropertyDialog(
    onDismiss: () -> Unit,
    onAdd: (key: String, value: String) -> Unit,
) {
    var key by remember { mutableStateOf("") }
    var value by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("添加自定义属性") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = key,
                    onValueChange = { key = it },
                    label = { Text("属性名（如：作者 / 评分 / 状态）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    label = { Text("属性值") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { if (key.isNotBlank()) onAdd(key.trim(), value.trim()) },
                enabled = key.isNotBlank(),
            ) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
fun DesktopSyncSettingsDialog(
    initialConfig: DesktopSyncConfig,
    gateway: DesktopCloudSyncGateway,
    onSaveConfig: (DesktopSyncConfig) -> Unit,
    onSynced: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf(initialConfig.webdavUrl) }
    var username by remember { mutableStateOf(initialConfig.webdavUsername) }
    var password by remember { mutableStateOf(initialConfig.webdavPassword) }
    var busy by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf("") }

    fun currentCfg() = initialConfig.copy(
        webdavUrl = url.trim(),
        webdavUsername = username.trim(),
        webdavPassword = password,
    )

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("WebDAV 云同步设置（与手机端互通）") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("WebDAV 服务器地址（如 https://dav.jianguoyun.com/dav/）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text("用户名 / 邮箱") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("应用密码") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        enabled = !busy,
                        onClick = {
                            busy = true
                            statusText = "正在测试连接…"
                            val cfg = currentCfg()
                            onSaveConfig(cfg)
                            scope.launch {
                                val res = gateway.testConnection(cfg)
                                statusText = res.getOrElse { it.message ?: "连接失败" }
                                busy = false
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("测试连接", fontSize = 12.sp) }
                    OutlinedButton(
                        enabled = !busy,
                        onClick = {
                            busy = true
                            statusText = "正在拉取云端数据…"
                            val cfg = currentCfg()
                            onSaveConfig(cfg)
                            scope.launch {
                                val res = gateway.download(cfg, forceFull = false)
                                statusText = res.fold(
                                    onSuccess = {
                                        onSynced()
                                        it.message
                                    },
                                    onFailure = { it.message ?: "下载失败" },
                                )
                                busy = false
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("下载同步", fontSize = 12.sp) }
                    Button(
                        enabled = !busy,
                        onClick = {
                            busy = true
                            statusText = "正在上传本地数据…"
                            val cfg = currentCfg()
                            onSaveConfig(cfg)
                            scope.launch {
                                val res = gateway.upload(cfg, forceFull = false)
                                statusText = res.fold(
                                    onSuccess = { it.message },
                                    onFailure = { it.message ?: "上传失败" },
                                )
                                busy = false
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("上传同步", fontSize = 12.sp) }
                }
                if (statusText.isNotBlank()) {
                    Text(statusText, fontSize = 12.sp, color = DesktopPalette.BrandBlue)
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !busy,
                onClick = {
                    onSaveConfig(currentCfg())
                    onDismiss()
                },
            ) { Text("保存并关闭") }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text("取消") }
        },
    )
}
