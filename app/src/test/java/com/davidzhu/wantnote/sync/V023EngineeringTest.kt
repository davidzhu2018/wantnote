package com.davidzhu.wantnote.sync

import com.davidzhu.wantnote.data.CjkTokenizer
import com.davidzhu.wantnote.data.DeletedNote
import com.davidzhu.wantnote.data.EditorMode
import com.davidzhu.wantnote.data.Note
import com.davidzhu.wantnote.data.ThemePalette
import com.davidzhu.wantnote.ui.editor.EditorViewModel
import com.davidzhu.wantnote.ui.home.HomeFilter
import com.davidzhu.wantnote.ui.home.HomeViewModel
import com.davidzhu.wantnote.ui.settings.DinoxSyncViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class V023EngineeringTest {

    private fun note(id: String, updatedAt: Long, title: String = "T-$id") = Note(
        id = id,
        title = title,
        body = "Body $id",
        createdAt = 100L,
        updatedAt = updatedAt,
    )

    @Test
    fun themePalettes_includeAllFiveNewThemes() {
        val labels = ThemePalette.entries.map { it.label }.toSet()
        assertTrue("天真蓝" in labels)
        assertTrue("梦幻紫" in labels)
        assertTrue("清新绿" in labels)
        assertTrue("复古红" in labels)
        assertTrue("高级灰" in labels)
        assertEquals(10, ThemePalette.entries.size)
    }

    @Test
    fun syncConflictResolver_propagatesRemoteTombstoneDeletion() {
        val local = listOf(note("a", updatedAt = 1000L), note("b", updatedAt = 2000L))
        val remote = listOf(note("b", updatedAt = 3000L), note("c", updatedAt = 1500L))
        val remoteTombstones = listOf(DeletedNote(noteId = "a", deletedAt = 1200L))

        val plan = SyncConflictResolver.computePlan(
            localNotes = local,
            remoteNotes = remote,
            localTombstones = emptyList(),
            remoteTombstones = remoteTombstones,
        )

        assertEquals(listOf("a"), plan.toDeleteLocalIds)
        assertEquals(setOf("b", "c"), plan.toApplyRemote.map { it.id }.toSet())
        assertEquals(1, plan.mergedTombstones.size)
        assertEquals("a", plan.mergedTombstones[0].noteId)
    }

    @Test
    fun syncConflictResolver_localNewerEditOverridesOlderRemoteTombstone() {
        val local = listOf(note("a", updatedAt = 5000L))
        val remoteTombstones = listOf(DeletedNote(noteId = "a", deletedAt = 2000L))

        val plan = SyncConflictResolver.computePlan(
            localNotes = local,
            remoteNotes = emptyList(),
            localTombstones = emptyList(),
            remoteTombstones = remoteTombstones,
        )

        assertTrue(plan.toDeleteLocalIds.isEmpty())
    }

    @Test
    fun cjkTokenizer_generatesUnigramsBigramsAndSafeFtsQuery() {
        val indexed = CjkTokenizer.tokenizeForIndex("想记APP支持中文分词123")
        assertTrue(indexed.contains("想记"))
        assertTrue(indexed.contains("中文"))
        assertTrue(indexed.contains("分词"))
        assertTrue(indexed.contains("app"))
        assertTrue(indexed.contains("123"))

        val query = CjkTokenizer.buildMatchQuery("中文分词")
        assertTrue(query.contains("\"中文\"*"))
        assertTrue(query.contains("\"分词\"*"))
    }

    @Test
    fun syncSnapshot_streamsAndParsesDeletedNotesTombstones() {
        val snap = SyncSnapshot(
            exportedAt = 1700000000000L,
            notes = listOf(note("n1", updatedAt = 200L)),
            blocks = emptyList(),
            tags = emptyList(),
            noteTags = emptyList(),
            attachments = emptyList(),
            deletedNotes = listOf(DeletedNote("deleted-1", 1700000000123L)),
        )
        val tmp = File.createTempFile("wantnote-tombstone-", ".json")
        try {
            snap.writeJsonToFile(tmp)
            val parsed = SyncSnapshot.fromJson(tmp.readText(Charsets.UTF_8))
            assertEquals(1, parsed.deletedNotes.size)
            assertEquals("deleted-1", parsed.deletedNotes[0].noteId)
            assertEquals(1700000000123L, parsed.deletedNotes[0].deletedAt)
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun viewModels_manageStateTransitionsCleanly() {
        val homeVm = HomeViewModel()
        homeVm.setFilter(HomeFilter.Starred)
        assertEquals(HomeFilter.Starred, homeVm.uiState.value.filter)
        homeVm.enterMultiSelect("n1")
        assertTrue(homeVm.uiState.value.multiSelectMode)
        assertEquals(setOf("n1"), homeVm.uiState.value.selectedIds)
        homeVm.toggleSelect("n2")
        assertEquals(setOf("n1", "n2"), homeVm.uiState.value.selectedIds)
        homeVm.invertSelection(listOf("n1", "n2", "n3"))
        assertEquals(setOf("n3"), homeVm.uiState.value.selectedIds)
        homeVm.exitMultiSelect()
        assertFalse(homeVm.uiState.value.multiSelectMode)

        val editorVm = EditorViewModel()
        editorVm.initModeIfNeeded(EditorMode.SOURCE)
        assertEquals(EditorMode.SOURCE, editorVm.uiState.value.mode)
        editorVm.setMode(EditorMode.WYSIWYG)
        assertEquals(EditorMode.WYSIWYG, editorVm.uiState.value.mode)

        val dinoxVm = DinoxSyncViewModel()
        dinoxVm.beginImport()
        assertTrue(dinoxVm.uiState.value.importingFromDinox)
        dinoxVm.updateImportProgress(5, 10, "导入中")
        assertEquals(5, dinoxVm.uiState.value.importDone)
        dinoxVm.finishImport()
        assertFalse(dinoxVm.uiState.value.importingFromDinox)
    }
}
