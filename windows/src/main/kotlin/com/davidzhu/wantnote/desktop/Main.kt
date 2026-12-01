package com.davidzhu.wantnote.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.davidzhu.wantnote.desktop.model.DesktopNote
import com.davidzhu.wantnote.desktop.storage.FileDesktopNoteStore

fun main() = application {
    val store = remember { FileDesktopNoteStore() }
    Window(
        onCloseRequest = ::exitApplication,
        title = "想记 WantNote (Windows 预览架构)",
        state = rememberWindowState(width = 1180.dp, height = 760.dp),
    ) {
        MaterialTheme {
            DesktopShellScreen(store = store)
        }
    }
}

@Composable
private fun DesktopShellScreen(store: FileDesktopNoteStore) {
    var searchQuery by remember { mutableStateOf("") }
    var selectedBoxId by remember { mutableStateOf<String?>(null) }
    var notes by remember { mutableStateOf(store.listNotes()) }
    var activeNoteId by remember { mutableStateOf(notes.firstOrNull()?.id) }

    val activeNote = remember(notes, activeNoteId) {
        notes.firstOrNull { it.id == activeNoteId }
    }
    var titleDraft by remember(activeNote?.id) { mutableStateOf(activeNote?.title.orEmpty()) }
    var bodyDraft by remember(activeNote?.id) { mutableStateOf(activeNote?.body.orEmpty()) }

    fun refresh() {
        notes = store.listNotes(boxId = selectedBoxId, query = searchQuery)
    }

    Surface(modifier = Modifier.fillMaxSize()) {
        Row(modifier = Modifier.fillMaxSize()) {
            // 1. 左侧卡片盒导航栏
            Column(
                modifier = Modifier
                    .width(220.dp)
                    .fillMaxHeight()
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("想记 WantNote", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Button(
                    onClick = {
                        val created = store.upsertNote(DesktopNote(title = "新建笔记", boxId = selectedBoxId.orEmpty()))
                        refresh()
                        activeNoteId = created.id
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("+ 新建笔记")
                }
                HorizontalDivider()
                Text(
                    text = "全部笔记 (${store.listNotes().size})",
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            selectedBoxId = null
                            refresh()
                        }
                        .padding(vertical = 6.dp),
                    fontWeight = if (selectedBoxId == null) FontWeight.SemiBold else FontWeight.Normal,
                )
                store.listBoxes().forEach { box ->
                    Text(
                        text = box.name,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                selectedBoxId = box.id
                                refresh()
                            }
                            .padding(vertical = 6.dp),
                        fontWeight = if (selectedBoxId == box.id) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
            }

            VerticalDivider()

            // 2. 中间笔记列表栏
            Column(
                modifier = Modifier
                    .width(300.dp)
                    .fillMaxHeight()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = {
                        searchQuery = it
                        refresh()
                    },
                    label = { Text("搜索笔记") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(notes, key = { it.id }) { item ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(
                                    if (item.id == activeNoteId) {
                                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                    } else {
                                        MaterialTheme.colorScheme.surface
                                    },
                                )
                                .clickable { activeNoteId = item.id }
                                .padding(10.dp),
                        ) {
                            Text(
                                text = item.title.ifBlank { "无标题笔记" },
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = item.body.lineSequence().firstOrNull().orEmpty().ifBlank { "空白内容" },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                            )
                        }
                    }
                }
            }

            VerticalDivider()

            // 3. 右侧编辑区
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (activeNote == null) {
                    Text(
                        text = "选择一篇笔记，或点击左侧「+ 新建笔记」开始记录。",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    OutlinedTextField(
                        value = titleDraft,
                        onValueChange = {
                            titleDraft = it
                            store.upsertNote(activeNote.copy(title = titleDraft, body = bodyDraft))
                            refresh()
                        },
                        label = { Text("标题") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = bodyDraft,
                        onValueChange = {
                            bodyDraft = it
                            store.upsertNote(activeNote.copy(title = titleDraft, body = bodyDraft))
                            refresh()
                        },
                        label = { Text("Markdown 正文") },
                        modifier = Modifier.fillMaxWidth().weight(1f),
                    )
                }
            }
        }
    }
}
