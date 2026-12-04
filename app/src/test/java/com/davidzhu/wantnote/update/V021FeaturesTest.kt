package com.davidzhu.wantnote.update

import com.davidzhu.wantnote.ai.AiService
import com.davidzhu.wantnote.data.Note
import com.davidzhu.wantnote.sync.SyncSnapshot
import com.davidzhu.wantnote.ui.insights.REVIEW_BG_PRESETS
import com.davidzhu.wantnote.ui.insights.ReviewAutoPlayInterval
import com.davidzhu.wantnote.ui.insights.ReviewCardStyle
import com.davidzhu.wantnote.ui.insights.applySwipeDamping
import com.davidzhu.wantnote.ui.insights.shouldCompleteReviewSwipe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        assertTrue(releases.size >= 17)
        assertEquals("0.37.6", releases.first().version)
        assertTrue(releases.any { it.version == "0.21.2" })
        assertTrue(releases.any { it.version == "0.2.0" })

        val md = ChangelogRegistry.formatMarkdown(releases.first())
        assertTrue(md.startsWith("## 0.37.6"))
        assertTrue(md.contains("Writeathon"))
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
    fun reviewDeck_fanStackSwipeThresholdDampingAndAutoPlayIntervals() {
        assertEquals(2, ReviewCardStyle.entries.size)
        assertTrue(REVIEW_BG_PRESETS.size >= 6)

        // 1/3 threshold: 99px < 100px rebounds; 100px >= 100px completes
        assertFalse(shouldCompleteReviewSwipe(99f, 300f))
        assertFalse(shouldCompleteReviewSwipe(-99f, 300f))
        assertTrue(shouldCompleteReviewSwipe(100f, 300f))
        assertTrue(shouldCompleteReviewSwipe(-105f, 300f))

        // Damping reduces delta as offset grows, and even more at boundaries
        val d0 = applySwipeDamping(0f, 10f, 300f, atBoundary = false)
        val dFar = applySwipeDamping(250f, 10f, 300f, atBoundary = false)
        val dEdge = applySwipeDamping(0f, 10f, 300f, atBoundary = true)
        assertTrue(dFar < d0)
        assertTrue(dEdge < d0)

        // Auto-play intervals include 3s, 5s, 10s, 20s
        val secs = ReviewAutoPlayInterval.entries.map { it.seconds }
        assertEquals(listOf(0, 3, 5, 10, 20), secs)
    }

    @Test
    fun updateCheck_formatsReleaseNotesCleanly() {
        val cleaned = UpdateCheck.formatReleaseNotes("## 想记 0.23.2\n\n- **优化** 主页渲染速度\n- 修复更新日志")
        assertTrue(cleaned.contains("想记 0.23.2"))
        assertTrue(cleaned.contains("优化 主页渲染速度"))
        assertTrue(!cleaned.contains("##"))
        assertTrue(!cleaned.contains("**"))
        assertEquals("", UpdateCheck.formatReleaseNotes("null"))
    }

    @Test
    fun settingsEntries_mergesThemeCustomizationIntoGeneralSettings() {
        val entries = com.davidzhu.wantnote.ui.settings.SettingsEntries
        assertFalse(entries.any { it.route == "settings/themes" || it.title == "主题定制" })
        val general = entries.first { it.route == "settings/general" }
        assertEquals("通用设置", general.title)
        assertTrue(general.subtitle.contains("主题"))
    }
}
