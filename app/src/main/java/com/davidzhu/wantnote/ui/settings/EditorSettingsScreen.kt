package com.davidzhu.wantnote.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DragHandle
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.zIndex
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.davidzhu.wantnote.ui.components.WantFilterChip
import androidx.compose.material3.MaterialTheme
import com.davidzhu.wantnote.ui.components.WantTextButton
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.basic.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.davidzhu.wantnote.data.AppSettings
import com.davidzhu.wantnote.data.EditorFontOption
import com.davidzhu.wantnote.data.FontScaleOption
import com.davidzhu.wantnote.ui.LocalMedia
import com.davidzhu.wantnote.ui.LocalSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EditorSettingsScreen(onBack: () -> Unit) {
    val settingsRepo = LocalSettings.current
    val media = LocalMedia.current
    val settings by settingsRepo.observe().collectAsStateWithLifecycle(initialValue = AppSettings.DEFAULT)
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) { media.importFont(uri) }
            }.onSuccess { path ->
                settingsRepo.update {
                    it.copy(editorFontId = EditorFontOption.CUSTOM.id, customFontPath = path)
                }
                snackbar.showSnackbar("已添加自定义字体")
            }.onFailure {
                snackbar.showSnackbar("无法导入字体，请选择 TTF 或 OTF 文件")
            }
        }
    }

    val customName = settings.customFontPath.substringAfterLast('/').ifBlank { "未选择" }

    SettingsSubScaffold(title = "编辑器设置", onBack = onBack, snackbar = snackbar) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            SectionTitle("界面字体")
            Text(
                "内置字体均为 SIL Open Font License。Noto 系列已裁剪到 GB2312 常用汉字；生僻字可改用系统默认或自行添加完整字体。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 8.dp),
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
                verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
            ) {
                EditorFontOption.entries.filter { it != EditorFontOption.CUSTOM }.forEach { option ->
                    WantFilterChip(
                        selected = settings.editorFont == option,
                        onClick = {
                            scope.launch { settingsRepo.update { it.copy(editorFontId = option.id) } }
                        },
                        label = { Text(option.label) },
                    )
                }
                WantFilterChip(
                    selected = settings.editorFont == EditorFontOption.CUSTOM,
                    onClick = {
                        if (settings.customFontPath.isNotBlank()) {
                            scope.launch { settingsRepo.update { it.copy(editorFontId = EditorFontOption.CUSTOM.id) } }
                        } else {
                            picker.launch(arrayOf("font/ttf", "font/otf", "application/x-font-ttf", "application/font-sfnt", "*/*"))
                        }
                    },
                    label = { Text("自定义字体") },
                )
            }
            if (settings.editorFont == EditorFontOption.CUSTOM) {
                Text(
                    "当前文件：$customName",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            WantTextButton(
                onClick = {
                    picker.launch(arrayOf("font/ttf", "font/otf", "application/x-font-ttf", "application/font-sfnt", "*/*"))
                },
            ) {
                Text("添加自定义字体（TTF / OTF）")
            }
            if (settings.customFontPath.isNotBlank()) {
                val file = File(context.filesDir, settings.customFontPath)
                Text(
                    if (file.exists()) "已保存到应用私有目录，卸载应用时会一并移除。" else "自定义字体文件不存在，请重新添加。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }

            Spacer(modifier = Modifier.height(24.dp))
            SectionTitle("字体大小")
            ChipRow {
                FontScaleOption.entries.forEach { option ->
                    WantFilterChip(
                        selected = settings.fontScaleOption == option,
                        onClick = {
                            scope.launch { settingsRepo.update { it.copy(fontScale = option.name) } }
                        },
                        label = { Text(option.label) },
                    )
                }
            }
            Text(
                "字号会作用于编辑器和阅读界面。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
            )

            Spacer(modifier = Modifier.height(28.dp))
            val savedOrder by com.davidzhu.wantnote.ui.editor.EditorToolbarOrderStore.observe(context).collectAsStateWithLifecycle()
            val localOrder = remember { mutableStateListOf<com.davidzhu.wantnote.ui.editor.EditorToolId>() }
            var draggingKey by remember { mutableStateOf<String?>(null) }
            var dragOffsetY by remember { mutableFloatStateOf(0f) }
            val density = LocalDensity.current

            LaunchedEffect(savedOrder) {
                if (draggingKey == null && localOrder.toList() != savedOrder) {
                    localOrder.clear()
                    localOrder.addAll(savedOrder)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SectionTitle("工具栏排序")
                com.davidzhu.wantnote.ui.components.WantTextButton(
                    onClick = {
                        com.davidzhu.wantnote.ui.editor.EditorToolbarOrderStore.reset(context)
                    },
                ) { Text("恢复默认") }
            }
            Text(
                "按住右侧手柄持续上下拖拽（或点击上下箭头）即可连续调整编辑器工具栏按钮顺序，松手后自动保存。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 10.dp),
            )

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                localOrder.forEachIndexed { index, tool ->
                    key(tool.storageKey) {
                        val isDragging = draggingKey == tool.storageKey
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .zIndex(if (isDragging) 1f else 0f)
                                .graphicsLayer {
                                    translationY = if (isDragging) dragOffsetY else 0f
                                    scaleX = if (isDragging) 1.02f else 1f
                                    scaleY = if (isDragging) 1.02f else 1f
                                }
                                .clip(RoundedCornerShape(12.dp))
                                .background(
                                    if (isDragging) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f)
                                    else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                )
                                .border(
                                    width = 0.8.dp,
                                    color = if (isDragging) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.35f),
                                    shape = RoundedCornerShape(12.dp),
                                )
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "${index + 1}.",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(end = 8.dp),
                            )
                            Text(
                                text = tool.label,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(
                                onClick = {
                                    val cur = localOrder.indexOf(tool)
                                    if (cur > 0) {
                                        val moved = localOrder.removeAt(cur)
                                        localOrder.add(cur - 1, moved)
                                        com.davidzhu.wantnote.ui.editor.EditorToolbarOrderStore.save(context, localOrder.toList())
                                    }
                                },
                                enabled = index > 0,
                            ) {
                                Icon(Icons.Outlined.KeyboardArrowUp, contentDescription = "上移")
                            }
                            IconButton(
                                onClick = {
                                    val cur = localOrder.indexOf(tool)
                                    if (cur >= 0 && cur < localOrder.lastIndex) {
                                        val moved = localOrder.removeAt(cur)
                                        localOrder.add(cur + 1, moved)
                                        com.davidzhu.wantnote.ui.editor.EditorToolbarOrderStore.save(context, localOrder.toList())
                                    }
                                },
                                enabled = index < localOrder.lastIndex,
                            ) {
                                Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = "下移")
                            }
                            Icon(
                                imageVector = Icons.Outlined.DragHandle,
                                contentDescription = "拖拽排序",
                                tint = if (isDragging) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .padding(horizontal = 8.dp, vertical = 6.dp)
                                    .pointerInput(tool.storageKey) {
                                        val rowHeightPx = with(density) { 58.dp.toPx() }
                                        detectDragGestures(
                                            onDragStart = {
                                                draggingKey = tool.storageKey
                                                dragOffsetY = 0f
                                            },
                                            onDragEnd = {
                                                draggingKey = null
                                                dragOffsetY = 0f
                                                com.davidzhu.wantnote.ui.editor.EditorToolbarOrderStore.save(context, localOrder.toList())
                                            },
                                            onDragCancel = {
                                                draggingKey = null
                                                dragOffsetY = 0f
                                                com.davidzhu.wantnote.ui.editor.EditorToolbarOrderStore.save(context, localOrder.toList())
                                            },
                                            onDrag = { change, dragAmount ->
                                                change.consume()
                                                dragOffsetY += dragAmount.y
                                                while (dragOffsetY > rowHeightPx) {
                                                    val cur = localOrder.indexOf(tool)
                                                    if (cur >= 0 && cur < localOrder.lastIndex) {
                                                        val moved = localOrder.removeAt(cur)
                                                        localOrder.add(cur + 1, moved)
                                                        dragOffsetY -= rowHeightPx
                                                    } else {
                                                        break
                                                    }
                                                }
                                                while (dragOffsetY < -rowHeightPx) {
                                                    val cur = localOrder.indexOf(tool)
                                                    if (cur > 0) {
                                                        val moved = localOrder.removeAt(cur)
                                                        localOrder.add(cur - 1, moved)
                                                        dragOffsetY += rowHeightPx
                                                    } else {
                                                        break
                                                    }
                                                }
                                            },
                                        )
                                    },
                            )
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}
