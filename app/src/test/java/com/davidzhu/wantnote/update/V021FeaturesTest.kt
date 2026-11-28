package com.davidzhu.wantnote.update

import com.davidzhu.wantnote.ai.AiService
import com.davidzhu.wantnote.data.Note
import com.davidzhu.wantnote.sync.SyncSnapshot
import com.davidzhu.wantnote.ui.insights.REVIEW_BG_PRESETS
import com.davidzhu.wantnote.ui.insights.ReviewCardStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class V021FeaturesTest {

    @Test
    fun aiPrompts_containRequiredSummaryAndBusinessInsightDirectives() {
        assertTrue(AiService.CARD_SUMMARY_SYSTEM_PROMPT.contains("作为专业的摘要撰写者"))
        assertTrue(AiService.CARD_SUMMARY_SYSTEM_PROMPT.contains("带有小标题的段落形式"))
        assertTrue(AiService.BUSINESS_INSIGHT_SYSTEM_PROMPT.contains("36氪、虎嗅"))
        assertTrue(AiService.BUSINESS_INSIGHT_SYSTEM_PROMPT.contains("<Preparation>"))
        assertTrue(AiService.BUSINESS_INSIGHT_SYSTEM_PROMPT.contains("<Outline>"))
        assertTrue(AiService.BUSINESS_INSIGHT_SYSTEM_PROMPT.contains("<Writing>"))
    }

    @Test
    fun changelogRegistry_containsHistoricalReleasesAndSupportsRecording() {
        val releases = ChangelogRegistry.allReleases()
        assertTrue(releases.size >= 16)
        assertEquals("0.21.2", releases.first().version)
        assertTrue(releases.any { it.version == "0.21.1" })
        assertTrue(releases.any { it.version == "0.2.0" })

        val md = ChangelogRegistry.formatMarkdown(releases.first())
        assertTrue(md.startsWith("## 0.21.2"))
        assertTrue(md.contains("WebDAV"))
    }

    @Test
    fun syncSnapshot_streamingWriteToFile_roundTripsCleanly() {
        val snap = SyncSnapshot(
            exportedAt = 1700000000000L,
            notes = listOf(
                Note(
                    id = "n1",
                    title = "测试\"引号\"",
                    body = "第一行\n第二行",
                    createdAt = 100L,
                    updatedAt = 200L,
                    pinned = true,
                    starred = true,
                    reviewed = true,
                ),
            ),
            blocks = emptyList(),
            tags = emptyList(),
            noteTags = emptyList(),
            attachments = emptyList(),
        )
        val tmp = File.createTempFile("wantnote-snap-test-", ".json")
        try {
            snap.writeJsonToFile(tmp)
            val parsed = SyncSnapshot.fromJson(tmp.readText(Charsets.UTF_8))
            assertEquals(1, parsed.notes.size)
            assertEquals("测试\"引号\"", parsed.notes[0].title)
            assertEquals("第一行\n第二行", parsed.notes[0].body)
            assertTrue(parsed.notes[0].pinned)
            assertTrue(parsed.notes[0].starred)
            assertTrue(parsed.notes[0].reviewed)
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun reviewDeck_exposesMomentsStyleAndBackgroundPresets() {
        assertEquals(2, ReviewCardStyle.entries.size)
        assertTrue(ReviewCardStyle.entries.any { it == ReviewCardStyle.MOMENTS })
        assertTrue(REVIEW_BG_PRESETS.size >= 6)
    }
}
