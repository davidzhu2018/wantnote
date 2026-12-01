package com.davidzhu.wantnote.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DriveFileRenameOutline
import androidx.compose.material.icons.outlined.Folder
import com.davidzhu.wantnote.ui.components.WantAlertDialog
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import com.davidzhu.wantnote.ui.components.WantListItem
import androidx.compose.material3.MaterialTheme
import com.davidzhu.wantnote.ui.components.WantTextField
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.basic.Text
import com.davidzhu.wantnote.ui.components.WantTextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.davidzhu.wantnote.data.NoteBox
import com.davidzhu.wantnote.data.NoteRepository
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Upload
import androidx.compose.material.icons.outlined.Wallpaper
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import com.davidzhu.wantnote.ui.LocalMedia
import com.davidzhu.wantnote.ui.LocalNotes
import com.davidzhu.wantnote.ui.components.BoxPatternBackground
import com.davidzhu.wantnote.ui.components.BoxPatternCatalog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch

private sealed class BoxDialog {
    data object Create : BoxDialog()
    data class Rename(val box: NoteBox) : BoxDialog()
    data class Delete(val box: NoteBox) : BoxDialog()
    data class Pattern(val box: NoteBox) : BoxDialog()
}

/**
 * 设置 →「卡片盒管理」：卡片盒的增删查改。
 *
 * - 新建：输入名称点一次「确定」即关窗并提示（名称为空或重名保持弹窗并内联提示）。
 * - 重命名：铅笔按钮，成功后先关窗再提示。
 * - 删除：二次确认；盒内笔记全部自动移入默认「暂存箱」，内容、标签、
 *   链接都不受影响。「暂存箱」本身不可删除。
 */
@Composable
fun BoxManagementScreen(onBack: () -> Unit) {
    val notes = LocalNotes.current
    val media = LocalMedia.current
    val boxes by notes.observeBoxes().collectAsStateWithLifecycle(initialValue = emptyList())
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var dialog by remember { mutableStateOf<BoxDialog?>(null) }
    var draftName by remember { mutableStateOf("") }
    var dialogError by remember { mutableStateOf<String?>(null) }
    var submitting by remember { mutableStateOf(false) }
    var counts by remember { mutableStateOf<Map<String, Int>>(emptyMap()) }

    // 笔记数随盒列表一起刷新（每次列表变化重算一次）。
    LaunchedEffect(boxes) {
        counts = notes.boxNoteCounts()
    }

    var pendingPatternBoxId by remember { mutableStateOf<String?>(null) }
    val patternImagePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri: Uri? ->
        val targetId = pendingPatternBoxId
        pendingPatternBoxId = null
        if (uri == null || targetId == null) return@rememberLauncherForActivityResult
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) { media.importImage(uri, compress = false) }
            }.onSuccess { relPath ->
                notes.updateBoxBackgroundPattern(targetId, relPath)
                dialog = null
                snackbar.showSnackbar("已上传并应用自定义底纹图片")
            }.onFailure {
                snackbar.showSnackbar("底纹图片导入失败")
            }
        }
    }

    SettingsSubScaffold(title = "卡片盒管理", onBack = onBack, snackbar = snackbar) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "共 ${boxes.size} 个卡片盒",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                WantTextButton(
                    onClick = {
                        draftName = ""
                        dialogError = null
                        dialog = BoxDialog.Create
                    },
                ) {
                    Icon(Icons.Outlined.Add, contentDescription = null)
                    Text("新建卡片盒", modifier = Modifier.padding(start = 4.dp))
                }
            }
            Text(
                "删除卡片盒时，盒内笔记会自动移入「${NoteBox.DEFAULT_NAME}」，不会丢失内容。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 8.dp),
            )
            LazyColumn(modifier = Modifier.fillMaxSize()) {
                items(boxes, key = { it.id }) { box ->
                    val isDefault = box.id == NoteBox.DEFAULT_ID
                    WantListItem(
                        headlineContent = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    Icons.Outlined.Folder,
                                    contentDescription = null,
                                    modifier = Modifier.padding(end = 8.dp),
                                )
                                Text(box.name)
                                if (isDefault) {
                                    Text(
                                        "（默认）",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(start = 6.dp),
                                    )
                                }
                            }
                        },
                        supportingContent = {
                            val patLabel = when {
                                box.backgroundPattern.isBlank() -> ""
                                box.backgroundPattern.startsWith("builtin:") ->
                                    " · 底纹：${BoxPatternCatalog.findBuiltin(box.backgroundPattern)?.name ?: "内置"}"
                                else -> " · 底纹：自定义图片"
                            }
                            Text("${counts[box.id] ?: 0} 篇笔记$patLabel")
                        },
                        trailingContent = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = {
                                    dialogError = null
                                    dialog = BoxDialog.Pattern(box)
                                }) {
                                    Icon(Icons.Outlined.Wallpaper, contentDescription = "设置底纹")
                                }
                                IconButton(onClick = {
                                    draftName = box.name
                                    dialogError = null
                                    dialog = BoxDialog.Rename(box)
                                }) {
                                    Icon(Icons.Outlined.DriveFileRenameOutline, contentDescription = "重命名")
                                }
                                IconButton(
                                    onClick = {
                                        dialogError = null
                                        dialog = BoxDialog.Delete(box)
                                    },
                                    enabled = !isDefault,
                                ) {
                                    Icon(Icons.Outlined.Delete, contentDescription = "删除")
                                }
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = false) { },
                    )
                }
            }
        }
    }

    val current = dialog
    if (current != null) {
        val title = when (current) {
            BoxDialog.Create -> "新建卡片盒"
            is BoxDialog.Rename -> "重命名卡片盒"
            is BoxDialog.Delete -> "删除卡片盒"
            is BoxDialog.Pattern -> "设置底纹：${current.box.name}"
        }
        WantAlertDialog(
            onDismissRequest = {
                if (!submitting) {
                    dialog = null
                    dialogError = null
                }
            },
            title = { Text(title) },
            text = {
                when (current) {
                    is BoxDialog.Pattern -> {
                        val selectedPat = current.box.backgroundPattern
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                WantTextButton(
                                    onClick = {
                                        scope.launch {
                                            notes.updateBoxBackgroundPattern(current.box.id, "")
                                            dialog = null
                                            snackbar.showSnackbar("已清除卡片盒底纹")
                                        }
                                    },
                                ) { Text("恢复无底纹") }
                                WantTextButton(
                                    onClick = {
                                        pendingPatternBoxId = current.box.id
                                        patternImagePicker.launch(
                                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                                        )
                                    },
                                ) {
                                    Icon(Icons.Outlined.Upload, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Text("上传底纹图片", modifier = Modifier.padding(start = 4.dp))
                                }
                            }
                            if (BoxPatternCatalog.isCustomImage(selectedPat)) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(64.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .border(1.5.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(10.dp)),
                                ) {
                                    BoxPatternBackground(
                                        pattern = selectedPat,
                                        shape = RoundedCornerShape(10.dp),
                                    )
                                    Text(
                                        "当前：已上传自定义底纹",
                                        style = MaterialTheme.typography.labelMedium,
                                        modifier = Modifier
                                            .align(Alignment.Center)
                                            .clip(RoundedCornerShape(50))
                                            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.8f))
                                            .padding(horizontal = 10.dp, vertical = 4.dp),
                                    )
                                }
                            }
                            Text(
                                "内置 20 款淡色调底纹（点击即应用）",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            LazyVerticalGrid(
                                columns = GridCells.Fixed(4),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 260.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                items(BoxPatternCatalog.PRESETS, key = { it.id }) { preset ->
                                    val isSelected = selectedPat == preset.storageKey
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(10.dp))
                                            .clickable {
                                                scope.launch {
                                                    notes.updateBoxBackgroundPattern(current.box.id, preset.storageKey)
                                                    dialog = null
                                                    snackbar.showSnackbar("已设置底纹「${preset.name}」")
                                                }
                                            },
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .aspectRatio(1f)
                                                .clip(RoundedCornerShape(10.dp))
                                                .border(
                                                    width = if (isSelected) 2.dp else 0.8.dp,
                                                    color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.4f),
                                                    shape = RoundedCornerShape(10.dp),
                                                ),
                                        ) {
                                            BoxPatternBackground(
                                                pattern = preset.storageKey,
                                                shape = RoundedCornerShape(10.dp),
                                            )
                                            if (isSelected) {
                                                Icon(
                                                    imageVector = Icons.Outlined.CheckCircle,
                                                    contentDescription = "已选中",
                                                    tint = MaterialTheme.colorScheme.primary,
                                                    modifier = Modifier
                                                        .align(Alignment.TopEnd)
                                                        .padding(3.dp)
                                                        .size(16.dp),
                                                )
                                            }
                                        }
                                        Text(
                                            text = preset.name,
                                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.padding(top = 2.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                    is BoxDialog.Delete -> {
                        val count = counts[current.box.id] ?: 0
                        Text(
                            "确定删除「${current.box.name}」吗？盒内 $count 篇笔记会自动移入" +
                                "「${NoteBox.DEFAULT_NAME}」，笔记内容不会被删除。",
                        )
                    }
                    else -> {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            WantTextField(
                                value = draftName,
                                onValueChange = {
                                    draftName = it
                                    if (dialogError != null) dialogError = null
                                },
                                label = "卡片盒名称",
                                singleLine = true,
                                isError = dialogError != null,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            dialogError?.let { message ->
                                Text(
                                    text = message,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                WantTextButton(
                    enabled = !submitting,
                    onClick = {
                        if (submitting) return@WantTextButton
                        submitting = true
                        scope.launch {
                            try {
                                when (current) {
                                    BoxDialog.Create -> {
                                        val created = notes.createBox(draftName)
                                        if (created == null) {
                                            dialogError = if (draftName.isBlank()) {
                                                "请填写卡片盒名称"
                                            } else {
                                                "已存在同名卡片盒"
                                            }
                                        } else {
                                            // 0.11.0 N1：确认成功后先立即关窗，再展示 snackbar，避免挂起导致要再点一次。
                                            dialog = null
                                            dialogError = null
                                            submitting = false
                                            snackbar.showSnackbar("已创建「${created.name}」")
                                            return@launch
                                        }
                                    }
                                    is BoxDialog.Rename -> {
                                        try {
                                            val renamed = notes.renameBox(current.box.id, draftName)
                                            if (renamed == null) {
                                                dialogError = "请填写卡片盒名称"
                                            } else {
                                                dialog = null
                                                dialogError = null
                                                submitting = false
                                                snackbar.showSnackbar("已重命名为「${renamed.name}」")
                                                return@launch
                                            }
                                        } catch (error: NoteRepository.BoxNameConflict) {
                                            dialogError = error.message ?: "卡片盒名称已存在"
                                        }
                                    }
                                    is BoxDialog.Pattern -> {
                                        dialog = null
                                        dialogError = null
                                        submitting = false
                                        return@launch
                                    }
                                    is BoxDialog.Delete -> {
                                        val deleted = notes.deleteBox(current.box.id)
                                        dialog = null
                                        dialogError = null
                                        submitting = false
                                        snackbar.showSnackbar(
                                            if (deleted) {
                                                "已删除「${current.box.name}」，笔记已移入「${NoteBox.DEFAULT_NAME}」"
                                            } else {
                                                "默认卡片盒不能删除"
                                            },
                                        )
                                        return@launch
                                    }
                                }
                            } finally {
                                submitting = false
                            }
                        }
                    },
                ) {
                    Text(if (current is BoxDialog.Delete) "删除" else "确定")
                }
            },
            dismissButton = {
                WantTextButton(
                    enabled = !submitting,
                    onClick = {
                        dialog = null
                        dialogError = null
                    },
                ) { Text("取消") }
            },
        )
    }
}
