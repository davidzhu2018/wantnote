package com.davidzhu.wantnote.desktop

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.davidzhu.wantnote.desktop.model.DesktopNote
import com.davidzhu.wantnote.desktop.model.DesktopNoteBox
import com.davidzhu.wantnote.desktop.storage.FileDesktopNoteStore
import com.davidzhu.wantnote.desktop.ui.DesktopLeftSidebar
import com.davidzhu.wantnote.desktop.ui.DesktopNoteEditorPane
import com.davidzhu.wantnote.desktop.ui.DesktopNoteListPane
import com.davidzhu.wantnote.desktop.ui.DesktopOpenTab
import com.davidzhu.wantnote.desktop.ui.DesktopPalette
import com.davidzhu.wantnote.desktop.ui.DesktopRightInspectorPane
import com.davidzhu.wantnote.desktop.ui.DesktopTopTabBar
import com.davidzhu.wantnote.desktop.ui.SidebarNavSection
import com.davidzhu.wantnote.desktop.ui.WantNoteDesktopTheme

fun main() = application {
    val store = remember { FileDesktopNoteStore().also(::seedInitialDemoIfEmpty) }
    Window(
        onCloseRequest = ::exitApplication,
        title = "想记 WantNote — Windows 桌面端",
        state = rememberWindowState(width = 1360.dp, height = 840.dp),
    ) {
        WantNoteDesktopTheme {
            WantNoteDesktopApp(store = store)
        }
    }
}

/**
 * 0.29.4：四段式 Windows 桌面端主界面。
 * 1. 左侧边栏（支持缩小为窄图标栏）
 * 2. 列表区域（纯白圆角卡片流）
 * 3. 正文区域（纯白圆角编辑器 + 分段切换 + 底部悬浮工具胶囊）
 * 4. 右侧边栏（属性 / 双链 / 批注 / AI / 摘要，支持完全关闭与重开）
 */
@Composable
fun WantNoteDesktopApp(store: FileDesktopNoteStore) {
    var leftSidebarCollapsed by remember { mutableStateOf(false) }
    var rightSidebarOpen by remember { mutableStateOf(true) }
    var activeSection by remember { mutableStateOf(SidebarNavSection.ALL_NOTES) }
    var selectedBoxId by remember { mutableStateOf<String?>(null) }
    var searchQuery by remember { mutableStateOf("") }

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
        notes = store.listNotes(boxId = selectedBoxId, query = searchQuery)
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
            ),
        )
        refreshList()
        openNoteInTab(created)
    }

    val activeNote = remember(notes, activeNoteId) {
        notes.firstOrNull { it.id == activeNoteId }
    }
    val activeBoxName = remember(activeNote?.boxId, boxes) {
        boxes.firstOrNull { it.id == activeNote?.boxId }?.name.orEmpty()
    }
    val scopeTitle = remember(activeSection, selectedBoxId, boxes) {
        selectedBoxId?.let { id -> boxes.firstOrNull { it.id == id }?.name }
            ?: if (activeSection == SidebarNavSection.ALL_NOTES) "所有" else activeSection.label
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
            onQuickSearch = { /* 聚焦列表搜索框 */ },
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
            onTriggerSync = { /* Phase 2 接入增量云同步 */ },
            onToggleRightSidebar = { rightSidebarOpen = !rightSidebarOpen },
        )

        // 四段式主体区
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
                    refreshList()
                },
                onSelectBox = { boxId ->
                    selectedBoxId = boxId
                    activeSection = SidebarNavSection.BOXES
                    refreshList()
                },
                onOpenSettings = { /* Phase 2 打开桌面端设置弹窗 */ },
            )

            // 第 2 段：列表区域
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

            // 第 3 段：正文区域（自适应占满剩余空间）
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
                onAddTagClick = { rightSidebarOpen = true },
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
}

private fun seedInitialDemoIfEmpty(store: FileDesktopNoteStore) {
    if (store.listNotes().isNotEmpty() || store.listBoxes().isNotEmpty()) return
    val inbox = store.upsertBox(DesktopNoteBox(id = "box_inbox", name = "日常速记", sortOrder = 0, pinned = true))
    val clip = store.upsertBox(DesktopNoteBox(id = "box_clip", name = "剪藏", sortOrder = 1, pinned = true))
    val arch = store.upsertBox(DesktopNoteBox(id = "box_arch", name = "产品与架构", sortOrder = 2, pinned = true))
    store.upsertNote(
        DesktopNote(
            id = "welcome-win-0294",
            title = "欢迎使用想记 Windows 四段式桌面端",
            body = "想记 Windows 桌面端采用四段式卡片工作台：\n\n1. 左侧导航边栏支持一键缩小为紧凑图标栏\n2. 中间卡片列表支持实时搜索与星标筛选\n3. 正文区支持笔记/原文/总结/来源切换与悬浮工具条\n4. 右侧属性与摘要边栏支持随时关闭，聚焦沉浸式写作",
            boxId = arch.id,
            tags = listOf("Windows", "四段式", "想记"),
            noteType = "笔记",
            summary = "想记 Windows 桌面端四段式布局概览，涵盖可缩小左侧边栏、卡片列表区、沉浸正文区与可关闭右侧属性摘要边栏。",
        ),
    )
    store.upsertNote(
        DesktopNote(
            id = "demo-clip-0294",
            title = "网页剪藏与跨端同步说明",
            body = "Windows 端与 Android 端共用 wantnote/manifest.json 增量云同步协议，后续接入 WebDAV / S3 后可实现手机与电脑双向实时同步。",
            boxId = clip.id,
            tags = listOf("云同步", "剪藏"),
            noteType = "素材",
            sourceUrl = "https://github.com/davidzhu2018/wantnote",
        ),
    )
    store.upsertNote(
        DesktopNote(
            id = "demo-inbox-0294",
            title = "今日灵感速记",
            body = "支持 35 套浅色调底纹样式与超小字号阅读体验。",
            boxId = inbox.id,
            tags = listOf("灵感"),
            noteType = "速记",
        ),
    )
}
