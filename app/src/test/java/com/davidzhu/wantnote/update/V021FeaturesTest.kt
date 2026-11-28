package com.davidzhu.wantnote.update

import com.davidzhu.wantnote.ai.AiService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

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
        assertTrue(releases.size >= 15)
        assertEquals("0.21.0", releases.first().version)
        assertTrue(releases.any { it.version == "0.20.1" })
        assertTrue(releases.any { it.version == "0.2.0" })

        val md = ChangelogRegistry.formatMarkdown(releases.first())
        assertTrue(md.startsWith("## 0.21.0"))
        assertTrue(md.contains("更新日志"))
    }
}
