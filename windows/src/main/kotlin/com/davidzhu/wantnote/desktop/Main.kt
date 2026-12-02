package com.davidzhu.wantnote.desktop

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.davidzhu.wantnote.desktop.model.DesktopNote
import com.davidzhu.wantnote.desktop.model.DesktopNoteBox
import com.davidzhu.wantnote.desktop.storage.DesktopSortMode
import com.davidzhu.wantnote.desktop.storage.FileDesktopNoteStore
import com.davidzhu.wantnote.desktop.sync.WebDavDesktopSyncGateway
import com.davidzhu.wantnote.desktop.ui.AddCustomPropertyDialog
import com.davidzhu.wantnote.desktop.ui.AddTagDialog
import com.davidzhu.wantnote.desktop.ui.DesktopLeftSidebar
import com.davidzhu.wantnote.desktop.ui.DesktopNoteEditorPane
import com.davidzhu.wantnote.desktop.ui.DesktopNoteListPane
import com.davidzhu.wantnote.desktop.ui.DesktopOpenTab
import com.davidzhu.wantnote.desktop.ui.DesktopPalette
import com.davidzhu.wantnote.desktop.ui.DesktopRightInspectorPane
import com.davidzhu.wantnote.desktop.ui.DesktopSyncSettingsDialog
import com.davidzhu.wantnote.desktop.ui.DesktopTopTabBar
import com.davidzhu.wantnote.desktop.ui.NewBoxDialog
import com.davidzhu.wantnote.desktop.ui.SidebarNavSection
import com.davidzhu.wantnote.desktop.ui.WantNoteDesktopTheme

fun main() = application {
    val store = remember { FileDesktopNoteStore().also(::seedInitialDemoIfEmpty) }
    Window(
        onCloseRequest = ::exitApplication,
        title = "想记 WantNote 0.30.1 — Windows 桌面端",
        state = rememberWindowState(width = 1360.dp, height = 840.dp),
    ) {
        WantNoteDesktopTheme {
            WantNoteDesktopApp(store = store)
        }
    }
}

@Composable
fun WantNoteDesktopApp(store: FileDesktopNoteStore) {
    val syncGateway = remember(store) { WebDavDesktopSyncGateway(store) }
    var leftSidebarCollapsed by remember { mutableStateOf(false) }
    var rightSidebarOpen by remember { mutableStateOf(true) }
    var activeSection by remember { mutableStateOf(SidebarNavSection.ALL_NOTES) }
    var selectedBoxId by remember { mutableStateOf<String?>(null) }
    var selectedTag by remember { mutableStateOf<String?>(null) }
    var searchQuery by remember { mutableStateOf("") }
    var sortMode by remember { mutableStateOf(DesktopSortMode.UPDATED_DESC) }

    var newBoxDialogOpen by remember { mutableStateOf(false) }
    var addTagDialogOpen by remember { mutableStateOf(false) }
    var addPropDialogOpen by remember { mutableStateOf(false) }
    var syncDialogOpen by remember { mutableStateOf(false) }
    var deleteConfirmNoteId by remember { mutableStateOf<String?>(null) }

    var boxes by remember { mutableStateOf(store.listBoxes()) }
    var notes by remember { mutableStateOf(store.listNotes()) }
    var activeNoteId by remember { mutableStateOf(notes.firstOrNull()?.id) }

    val openTabs = remember {
        mutableStateListOf<DesktopOpenTab>().apply {
            add(DesktopOpenTab(id = "home", title = "Home", isHome = true))
            notes.firstOrNull()?.let { first ->
                add(DesktopOpenTab(id = first.id, title = first.title.ifBlank { "无标题笔记" }))
            }
        }
    }
    var activeTabId by remember { mutableStateOf(notes.firstOrNull()?.id ?: "home") }

    fun refreshList() {
        boxes = store.listBoxes()
        notes = store.listNotes(
            boxId = selectedBoxId,
            query = searchQuery,
            onlyInbox = activeSection == SidebarNavSection.INBOX,
            tagFilter = selectedTag,
            sortMode = sortMode,
        )
    }

    fun openNoteInTab(note: DesktopNote) {
        activeNoteId = note.id
        if (openTabs.none { it.id == note.id }) {
            openTabs.add(DesktopOpenTab(id = note.id, title = note.title.ifBlank { "无标题笔记" }))
        }
        activeTabId = note.id
    }

    fun createNewNote() {
        val created = store.upsertNote(
            DesktopNote(
                title = "新建笔记",
                boxId = selectedBoxId.orEmpty(),
                tags = selectedTag?.let { listOf(it) }.orEmpty(),
            ),
        )
        refreshList()
        openNoteInTab(created)
    }

    val activeNote = remember(notes, activeNoteId) {
        notes.firstOrNull { it.id == activeNoteId }
            ?: store.listNotes().firstOrNull { it.id == activeNoteId }
    }
    val activeBoxName = remember(activeNote?.boxId, boxes) {
        boxes.firstOrNull { it.id == activeNote?.boxId }?.name.orEmpty()
    }
    val scopeTitle = remember(activeSection, selectedBoxId, selectedTag, boxes) {
        when {
            selectedTag != null -> "#$selectedTag"
            selectedBoxId != null -> boxes.firstOrNull { it.id == selectedBoxId }?.name ?: "卡片盒"
            activeSection == SidebarNavSection.ALL_NOTES -> "所有"
            else -> activeSection.label
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(DesktopPalette.WindowCanvas),
    ) {
        DesktopTopTabBar(
            tabs = openTabs,
            activeTabId = activeTabId,
            leftSidebarCollapsed = leftSidebarCollapsed,
            rightSidebarOpen = rightSidebarOpen,
            onToggleLeftSidebar = { leftSidebarCollapsed = !leftSidebarCollapsed },
            onQuickSearch = { activeSection = SidebarNavSection.ALL_NOTES },
            onCreateNote = ::createNewNote,
            onSelectTab = { tabId ->
                activeTabId = tabId
                if (tabId != "home") {
                    activeNoteId = tabId
                }
            },
            onCloseTab = { tabId ->
                openTabs.removeAll { it.id == tabId }
                if (activeTabId == tabId) {
                    val next = openTabs.lastOrNull()
                    activeTabId = next?.id ?: "home"
                    if (next != null && !next.isHome) {
                        activeNoteId = next.id
                    }
                }
            },
            onTriggerSync = { syncDialogOpen = true },
            onToggleRightSidebar = { rightSidebarOpen = !rightSidebarOpen },
        )

        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxSize()
                .padding(start = 2.dp, end = 8.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // 第 1 段：左侧边栏（支持缩小）
            DesktopLeftSidebar(
                collapsed = leftSidebarCollapsed,
                activeSection = activeSection,
                selectedBoxId = selectedBoxId,
                boxes = boxes,
                onSelectSection = { section ->
                    activeSection = section
                    selectedBoxId = null
                    selectedTag = null
                    if (section == SidebarNavSection.BOXES) {
                        newBoxDialogOpen = true
                    }
                    refreshList()
                },
                onSelectBox = { boxId ->
                    selectedBoxId = boxId
                    selectedTag = null
                    activeSection = SidebarNavSection.BOXES
                    refreshList()
                },
                onOpenSettings = { syncDialogOpen = true },
            )

            // 第 2 段：列表区域（或日历 / 标签 / 统计专属辅助列表）
            if (activeSection == SidebarNavSection.CALENDAR) {
                DesktopCalendarPane(
                    groups = store.listDateGroups(),
                    activeNoteId = activeNoteId,
                    onSelectNote = ::openNoteInTab,
                )
            } else if (activeSection == SidebarNavSection.TAGS && selectedTag == null) {
                DesktopTagCloudPane(
                    tags = store.listAllTags(),
                    onSelectTag = { tag ->
                        selectedTag = tag
                        refreshList()
                    },
                )
            } else if (activeSection == SidebarNavSection.INSIGHTS) {
                DesktopStatsPane(store = store)
            } else {
                DesktopNoteListPane(
                    scopeTitle = scopeTitle,
                    searchQuery = searchQuery,
                    notes = notes,
                    boxes = boxes,
                    activeNoteId = activeNoteId,
                    onSearchChange = {
                        searchQuery = it
                        refreshList()
                    },
                    onSelectNote = ::openNoteInTab,
                    onToggleStar = { target ->
                        store.upsertNote(target.copy(starred = !target.starred))
                        refreshList()
                    },
                )
            }

            // 第 3 段：正文区域
            DesktopNoteEditorPane(
                note = activeNote,
                boxName = activeBoxName,
                modifier = Modifier.weight(1f),
                onTitleChange = { newTitle ->
                    val current = activeNote ?: return@DesktopNoteEditorPane
                    store.upsertNote(current.copy(title = newTitle))
                    val idx = openTabs.indexOfFirst { it.id == current.id }
                    if (idx >= 0) {
                        openTabs[idx] = openTabs[idx].copy(title = newTitle.ifBlank { "无标题笔记" })
                    }
                    refreshList()
                },
                onBodyChange = { newBody ->
                    val current = activeNote ?: return@DesktopNoteEditorPane
                    store.upsertNote(current.copy(body = newBody))
                    refreshList()
                },
                onAddTagClick = { addTagDialogOpen = true },
            )

            // 第 4 段：右侧属性与摘要边栏（支持完全关闭）
            AnimatedVisibility(visible = rightSidebarOpen) {
                DesktopRightInspectorPane(
                    note = activeNote,
                    onClose = { rightSidebarOpen = false },
                )
            }
        }
    }

    if (newBoxDialogOpen) {
        NewBoxDialog(
            onDismiss = { newBoxDialogOpen = false },
            onCreate = { name ->
                val created = store.upsertBox(DesktopNoteBox(name = name, pinned = true, sortOrder = boxes.size))
                selectedBoxId = created.id
                newBoxDialogOpen = false
                refreshList()
            },
        )
    }

    if (addTagDialogOpen && activeNote != null) {
        AddTagDialog(
            onDismiss = { addTagDialogOpen = false },
            onAdd = { newTag ->
                val updatedTags = (activeNote.tags + newTag).distinct()
                store.upsertNote(activeNote.copy(tags = updatedTags))
                addTagDialogOpen = false
                refreshList()
            },
        )
    }

    if (addPropDialogOpen && activeNote != null) {
        AddCustomPropertyDialog(
            onDismiss = { addPropDialogOpen = false },
            onAdd = { k, v ->
                val nextProps = activeNote.customProperties.toMutableMap().apply { put(k, v) }
                store.upsertNote(activeNote.copy(customProperties = nextProps))
                addPropDialogOpen = false
                refreshList()
            },
        )
    }

    if (syncDialogOpen) {
        DesktopSyncSettingsDialog(
            initialConfig = store.loadSyncConfig(),
            gateway = syncGateway,
            onSaveConfig = { store.saveSyncConfig(it) },
            onSynced = { refreshList() },
            onDismiss = { syncDialogOpen = false },
        )
    }

    if (deleteConfirmNoteId != null) {
        val targetId = deleteConfirmNoteId!!
        AlertDialog(
            onDismissRequest = { deleteConfirmNoteId = null },
            title = { Text("删除笔记？") },
            text = { Text("删除后将移除该篇本地笔记，确定继续吗？") },
            confirmButton = {
                Button(onClick = {
                    store.deleteNote(targetId)
                    openTabs.removeAll { it.id == targetId }
                    if (activeNoteId == targetId) activeNoteId = null
                    deleteConfirmNoteId = null
                    refreshList()
                }) { Text("删除") }
            },
            dismissButton = { TextButton(onClick = { deleteConfirmNoteId = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun DesktopCalendarPane(
    groups: List<Pair<String, List<DesktopNote>>>,
    activeNoteId: String?,
    onSelectNote: (DesktopNote) -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier = Modifier
            .width(292.dp)
            .fillMaxHeight()
            .clip(shape)
            .background(DesktopPalette.PanelSurface)
            .border(0.8.dp, DesktopPalette.PanelBorder, shape)
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("日历归档", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = DesktopPalette.TextPrimary)
        HorizontalDivider(color = DesktopPalette.Divider)
        groups.forEach { (date, items) ->
            Text("$date (${items.size})", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = DesktopPalette.BrandBlue)
            items.forEach { n ->
                Text(
                    text = n.title.ifBlank { "无标题笔记" },
                    fontSize = 12.sp,
                    color = if (n.id == activeNoteId) DesktopPalette.TextPrimary else DesktopPalette.TextSecondary,
                    fontWeight = if (n.id == activeNoteId) FontWeight.SemiBold else FontWeight.Normal,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (n.id == activeNoteId) DesktopPalette.ItemSelected else DesktopPalette.PanelSurface)
                        .clickable { onSelectNote(n) }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun DesktopTagCloudPane(
    tags: List<Pair<String, Int>>,
    onSelectTag: (String) -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier = Modifier
            .width(292.dp)
            .fillMaxHeight()
            .clip(shape)
            .background(DesktopPalette.PanelSurface)
            .border(0.8.dp, DesktopPalette.PanelBorder, shape)
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("全部标签 (${tags.size})", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = DesktopPalette.TextPrimary)
        HorizontalDivider(color = DesktopPalette.Divider)
        if (tags.isEmpty()) {
            Text("暂无标签，可在正文区点击「+ 添加属性」新增标签。", fontSize = 12.sp, color = DesktopPalette.TextMuted)
        } else {
            tags.forEach { (tag, count) ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(DesktopPalette.SearchSurface)
                        .clickable { onSelectTag(tag) }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("# $tag", fontSize = 13.sp, color = DesktopPalette.TagAccent, fontWeight = FontWeight.Medium)
                    Text("$count 篇", fontSize = 12.sp, color = DesktopPalette.TextMuted)
                }
            }
        }
    }
}

@Composable
private fun DesktopStatsPane(store: FileDesktopNoteStore) {
    val stats = store.computeStats()
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier = Modifier
            .width(292.dp)
            .fillMaxHeight()
            .clip(shape)
            .background(DesktopPalette.PanelSurface)
            .border(0.8.dp, DesktopPalette.PanelBorder, shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("数据统计与洞察", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = DesktopPalette.TextPrimary)
        HorizontalDivider(color = DesktopPalette.Divider)
        StatCard("总笔记数", "${stats.noteCount} 篇")
        StatCard("卡片盒数量", "${stats.boxCount} 个")
        StatCard("标签数量", "${stats.tagCount} 个")
        StatCard("星标笔记", "${stats.starredCount} 篇")
        StatCard("累计字数", "${stats.totalChars} 字")
    }
}

@Composable
private fun StatCard(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(DesktopPalette.SearchSurface)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, fontSize = 12.sp, color = DesktopPalette.TextSecondary)
        Text(value, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = DesktopPalette.TextPrimary)
    }
}

private fun seedInitialDemoIfEmpty(store: FileDesktopNoteStore) {
    if (store.listNotes().isNotEmpty() || store.listBoxes().isNotEmpty()) return
    val inbox = store.upsertBox(DesktopNoteBox(id = "box_inbox", name = "日常速记", sortOrder = 0, pinned = true))
    val clip = store.upsertBox(DesktopNoteBox(id = "box_clip", name = "剪藏", sortOrder = 1, pinned = true))
    val arch = store.upsertBox(DesktopNoteBox(id = "box_arch", name = "产品与架构", sortOrder = 2, pinned = true))
    store.upsertNote(
        DesktopNote(
            id = "welcome-win-0301",
            title = "欢迎使用想记 Windows 四段式桌面端",
            body = "想记 Windows 桌面端 0.30.1 已接入：\n\n1. 四段式工作台（可缩小左侧边栏、列表区、正文区、可关闭右侧属性边栏）\n2. 真实卡片盒新建、标签聚合、日历归档与数据统计视图\n3. 点击右上角云同步图标或左下角设置图标，即可配置 WebDAV 与手机端互通同步！",
            boxId = arch.id,
            tags = listOf("Windows", "四段式", "想记"),
            noteType = "笔记",
            summary = "想记 Windows 桌面端 0.30.1 功能概览：支持四段式布局、日历归档、标签筛选、数据统计与 WebDAV 跨端同步。",
        ),
    )
    store.upsertNote(
        DesktopNote(
            id = "demo-clip-0301",
            title = "网页剪藏与跨端同步说明",
            body = "Windows 端与 Android 端共用 wantnote/manifest.json 增量云同步协议，配置同一 WebDAV 即可实现手机与电脑双向同步。",
            boxId = clip.id,
            tags = listOf("云同步", "剪藏"),
            noteType = "素材",
            sourceUrl = "https://github.com/davidzhu2018/wantnote",
        ),
    )
    store.upsertNote(
        DesktopNote(
            id = "demo-inbox-0301",
            title = "今日灵感速记",
            body = "支持 35 套浅色调底纹样式、QMUI 全主题切换与自定义组件可视化搭配。",
            boxId = inbox.id,
            tags = listOf("灵感"),
            noteType = "速记",
        ),
    )
}
