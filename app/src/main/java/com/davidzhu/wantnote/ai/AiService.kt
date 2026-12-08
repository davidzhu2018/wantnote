package com.davidzhu.wantnote.ai

import com.davidzhu.wantnote.data.AiModelInfo
import com.davidzhu.wantnote.data.AiProvider
import com.davidzhu.wantnote.data.AiProviderDao
import com.davidzhu.wantnote.data.NoteRepository
import com.davidzhu.wantnote.data.SettingsRepository
import com.davidzhu.wantnote.data.Tag
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class TitleTagSuggestion(
    val title: String,
    val tags: List<String>,
)

class AiException(message: String) : Exception(message)

class AiService(
    private val providerDao: AiProviderDao,
    private val settingsRepository: SettingsRepository,
    private val notes: NoteRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun observeProviders(): Flow<List<AiProvider>> = providerDao.observeAll()

    suspend fun getProviders(): List<AiProvider> = providerDao.getAll()

    suspend fun getProvider(id: String): AiProvider? = providerDao.getById(id)

    suspend fun upsertProvider(provider: AiProvider) {
        providerDao.upsert(provider.copy(updatedAt = System.currentTimeMillis()))
    }

    suspend fun deleteProvider(id: String) {
        providerDao.delete(id)
        settingsRepository.update { settings ->
            settings.copy(
                aiSummaryProviderId = settings.aiSummaryProviderId.takeIf { it != id }.orEmpty(),
                aiTitleTagProviderId = settings.aiTitleTagProviderId.takeIf { it != id }.orEmpty(),
            )
        }
    }

    suspend fun fetchModels(providerId: String): Result<List<AiModelInfo>> = withContext(Dispatchers.IO) {
        val provider = providerDao.getById(providerId)
            ?: return@withContext Result.failure(AiException("找不到该服务提供商"))
        val key = provider.apiKey.trim()
        if (key.isEmpty()) {
            return@withContext Result.failure(AiException("请先填写 API Key"))
        }
        if (provider.baseUrl.isBlank()) {
            return@withContext Result.failure(AiException("请先填写接口地址"))
        }
        runCatching {
            val url = AiHttp.joinUrl(provider.baseUrl, "models")
            val response = AiHttp.get(url, key)
            if (!response.ok) {
                throw AiException("获取模型失败（HTTP ${response.code}）${suffix(response.body, key)}")
            }
            val models = parseModelList(response.body)
            if (models.isEmpty()) {
                throw AiException("没有返回可用模型，请检查接口地址和 Key")
            }
            val previousEnabled = provider.enabledModelIds().toSet()
            val enabled = models.map { it.id }.filter { it in previousEnabled }.ifEmpty {
                models.take(1).map { it.id }
            }
            upsertProvider(
                provider.copy(
                    availableModelsJson = AiProvider.modelsToJson(models),
                    enabledModelsJson = AiProvider.stringListToJson(enabled),
                ),
            )
            maybeSetDefaultModels(provider.id, enabled.first())
            models
        }.recoverCatching { error ->
            throw AiException(AiHttp.userSafeMessage(error, key))
        }
    }

    suspend fun setEnabledModels(providerId: String, modelIds: List<String>) {
        val provider = providerDao.getById(providerId) ?: return
        upsertProvider(provider.copy(enabledModelsJson = AiProvider.stringListToJson(modelIds)))
        val first = modelIds.firstOrNull()
        if (first != null) {
            maybeSetDefaultModels(providerId, first)
        }
    }

    suspend fun complete(providerId: String, modelId: String, system: String, user: String): Result<String> {
        return withContext(Dispatchers.IO) {
            val provider = providerDao.getById(providerId)
                ?: return@withContext Result.failure(AiException("还没有配置可用的模型"))
            val key = provider.apiKey.trim()
            if (key.isEmpty()) {
                return@withContext Result.failure(AiException("还没有配置 API Key"))
            }
            if (modelId.isBlank()) {
                return@withContext Result.failure(AiException("请先选择要使用的模型"))
            }
            runCatching {
                val payload = JSONObject()
                    .put("model", modelId)
                    .put(
                        "messages",
                        JSONArray()
                            .put(JSONObject().put("role", "system").put("content", system))
                            .put(JSONObject().put("role", "user").put("content", user)),
                    )
                    .put("temperature", 0.3)
                val url = AiHttp.joinUrl(provider.baseUrl, "chat/completions")
                val response = AiHttp.postJson(url, key, payload.toString())
                if (!response.ok) {
                    throw AiException("模型请求失败（HTTP ${response.code}）${suffix(response.body, key)}")
                }
                val text = parseChatContent(response.body)
                if (text.isBlank()) throw AiException("模型没有返回内容")
                text
            }.recoverCatching { error ->
                throw AiException(AiHttp.userSafeMessage(error, key))
            }
        }
    }

    /**
     * 0.38.5：AI 原材料选择策略。
     * - 不含音视频：始终以原文作为原材料；
     * - 含音视频：优先以「转录」伴生笔记全文作为原材料；若尚无转录，则回退以原文作为原材料。
     */
    private suspend fun resolveAiInputMaterial(note: com.davidzhu.wantnote.data.Note): String {
        val originalMd = notes.loadContent(note).ifBlank { note.body }
        val transcriptMds = if (com.davidzhu.wantnote.data.NoteTabCompanions.hasAudioOrVideo(originalMd)) {
            notes.findCompanionNotes(note.id)
                .map { c -> c to notes.loadContent(c).ifBlank { c.body } }
                .filter { (_, md) ->
                    com.davidzhu.wantnote.data.NoteTabCompanions.detectCompanionParent(md)?.first ==
                        com.davidzhu.wantnote.data.CompanionTabKind.TRANSCRIPT
                }
                .map { (_, md) -> md }
        } else {
            emptyList()
        }
        return com.davidzhu.wantnote.data.NoteTabCompanions.resolveAiSourceMaterial(
            originalTitle = note.title,
            originalMarkdown = originalMd,
            transcriptMarkdowns = transcriptMds,
        )
    }

    suspend fun generateCardSummary(noteId: String): Result<String> {
        val note = notes.getById(noteId)
            ?: return Result.failure(IllegalStateException("笔记不存在"))
        val input = resolveAiInputMaterial(note)
        if (input.isBlank()) return Result.failure(IllegalStateException("空笔记无法生成 AI 总结"))
        val settings = settingsRepository.get()
        val providerId = settings.aiSummaryProviderId.ifBlank { settings.aiTitleTagProviderId }
        val modelId = settings.aiSummaryModelId.ifBlank { settings.aiTitleTagModelId }
        if (providerId.isBlank() || modelId.isBlank()) {
            return Result.failure(IllegalStateException("请先在「设置 → AI」里配置默认模型"))
        }
        return complete(
            providerId = providerId,
            modelId = modelId,
            system = CARD_SUMMARY_SYSTEM_PROMPT,
            user = input.take(14_000),
        )
    }

    suspend fun generateBusinessInsight(noteId: String): Result<String> {
        val note = notes.getById(noteId)
            ?: return Result.failure(IllegalStateException("笔记不存在"))
        val input = resolveAiInputMaterial(note)
        if (input.isBlank()) return Result.failure(IllegalStateException("空笔记无法生成 AI 商业洞察"))
        val settings = settingsRepository.get()
        val providerId = settings.aiSummaryProviderId.ifBlank { settings.aiTitleTagProviderId }
        val modelId = settings.aiSummaryModelId.ifBlank { settings.aiTitleTagModelId }
        if (providerId.isBlank() || modelId.isBlank()) {
            return Result.failure(IllegalStateException("请先在「设置 → AI」里配置默认模型"))
        }
        return complete(
            providerId = providerId,
            modelId = modelId,
            system = BUSINESS_INSIGHT_SYSTEM_PROMPT,
            user = input.take(14_000),
        )
    }

    /**
     * 0.38.3 / 0.38.5：为笔记详情「脑图」Tab 调用 AI 梳理逻辑并生成 Mermaid mindmap 格式代码。
     */
    suspend fun generateMindMapMermaid(noteId: String): Result<String> {
        val settings = settingsRepository.get()
        val note = notes.getById(noteId)
            ?: return Result.failure(IllegalStateException("笔记不存在"))
        val input = resolveAiInputMaterial(note)
        if (input.isBlank()) {
            return Result.failure(IllegalStateException("笔记内容为空，无法生成脑图"))
        }
        val providerId = settings.aiSummaryProviderId.ifBlank { settings.aiTitleTagProviderId }
        val modelId = settings.aiSummaryModelId.ifBlank { settings.aiTitleTagModelId }
        if (providerId.isBlank() || modelId.isBlank()) {
            return Result.failure(IllegalStateException("请先在「设置 → AI 设置」里配置默认模型"))
        }
        val system = """你是专业的信息架构师。请根据用户提供的笔记原文，梳理其核心逻辑结构，并严格输出 Mermaid mindmap 语法。
要求：
1. 第一行必须是 mindmap
2. 第二行必须是 2 个空格缩进的根节点：  root((简洁主题))
3. 其下展开 3~6 个一级分支（4 空格缩进），每个一级分支下展开 2~4 个二级要点（6 空格缩进），必要时可有三级要点（8 空格缩进）。
4. 节点文字简洁精炼（每个节点尽量不超过 18 个汉字），不要包含括号 () [] {} 以外的特殊符号，不要输出任何解释或前言。"""
        return complete(
            providerId = providerId,
            modelId = modelId,
            system = system,
            user = input.take(12_000),
        ).map { raw ->
            val cleaned = raw.trim()
                .replace(Regex("""(?is)^```mermaid\s*"""), "")
                .replace(Regex("""(?is)^```\s*"""), "")
                .replace(Regex("""(?is)```\s*$"""), "")
                .trim()
            if (cleaned.startsWith("mindmap", ignoreCase = true)) cleaned else "mindmap\n$cleaned"
        }
    }

    suspend fun generateSummary(corpus: String): Result<String> {
        val settings = settingsRepository.get()
        if (!settings.aiEnableSummary) {
            return Result.failure(AiException("AI提炼能力已关闭"))
        }
        val providerId = settings.aiSummaryProviderId
        val modelId = settings.aiSummaryModelId
        if (providerId.isBlank() || modelId.isBlank()) {
            return Result.failure(AiException("请先在设置里配置 AI，并选择用于提炼的模型"))
        }
        val clipped = corpus.take(12_000)
        val system = "你是笔记助手。根据用户提供的笔记内容写一段中文提炼总结（约 200 到 400 字），概括主题、进展、待办和值得注意的点。不要编造笔记中没有的事实。只输出总结正文，不要加标题或前言。"
        val user = if (clipped.isBlank()) "（目前没有笔记正文）" else clipped
        return complete(providerId, modelId, system, user)
    }

    suspend fun generateDailyReport(corpus: String, dateLabel: String): Result<String> {
        val settings = settingsRepository.get()
        if (settings.aiSummaryProviderId.isBlank() || settings.aiSummaryModelId.isBlank()) {
            return Result.failure(IllegalStateException("请先在「设置 → AI」里配置总结模型"))
        }
        return complete(
            providerId = settings.aiSummaryProviderId,
            modelId = settings.aiSummaryModelId,
            system = "你是一位擅长复盘的中文个人知识助理。请基于用户今天（$dateLabel）记录的全部笔记生成一份结构清晰的「AI 日报」，包含：1) 今日核心主题；2) 关键进展与收获；3) 重要想法/摘录；4) 明日待办或行动建议。只使用笔记里的真实内容，不要编造。",
            user = corpus.take(12_000),
        )
    }

    suspend fun generateWeeklyReport(corpus: String, weekLabel: String): Result<String> {
        val settings = settingsRepository.get()
        if (settings.aiSummaryProviderId.isBlank() || settings.aiSummaryModelId.isBlank()) {
            return Result.failure(IllegalStateException("请先在「设置 → AI」里配置总结模型"))
        }
        return complete(
            providerId = settings.aiSummaryProviderId,
            modelId = settings.aiSummaryModelId,
            system = "你是一位擅长周度复盘的中文个人知识助理。请基于用户本自然周（$weekLabel）记录的全部笔记生成一份结构清晰的「AI 周报」，包含：1) 本周概览与主线；2) 重点成果与知识沉淀；3) 跨笔记的共性洞察与模式；4) 下周聚焦建议。只使用笔记里的真实内容，不要编造。",
            user = corpus.take(14_000),
        )
    }

    suspend fun generateInsight(corpus: String): Result<String> {
        val settings = settingsRepository.get()
        if (!settings.aiEnableInsight) {
            return Result.failure(AiException("AI洞察能力已关闭"))
        }
        val providerId = settings.aiSummaryProviderId
        val modelId = settings.aiSummaryModelId
        if (providerId.isBlank() || modelId.isBlank()) {
            return Result.failure(AiException("请先在设置里配置 AI，并选择用于提炼与洞察的模型"))
        }
        val clipped = corpus.take(12_000)
        val system = "你是笔记洞察助手。根据用户的多篇笔记，发掘跨笔记的隐含关联、高频关注点、潜在风险与下一步行动建议（约 250 到 450 字中文）。不要编造笔记中没有的事实。只输出洞察正文，不要加寒暄。"
        val user = if (clipped.isBlank()) "（目前没有笔记正文）" else clipped
        return complete(providerId, modelId, system, user)
    }

    suspend fun generateTitleAndTags(title: String, body: String): Result<TitleTagSuggestion> {
        val settings = settingsRepository.get()
        if (!settings.aiEnableBox) {
            return Result.failure(AiException("AI分配卡片盒能力已关闭"))
        }
        val providerId = settings.aiTitleTagProviderId
        val modelId = settings.aiTitleTagModelId
        if (providerId.isBlank() || modelId.isBlank()) {
            return Result.failure(AiException("请先在设置里配置 AI，并选择用于生成标题和标签的模型"))
        }
        val clipped = buildString {
            if (title.isNotBlank()) {
                append("现有标题：")
                append(title.take(80))
                append('\n')
            }
            append(body.take(8_000))
        }
        val system = """
            你是笔记助手。根据用户的笔记正文，生成一个简短中文标题（不超过 20 个字），以及 1 到 5 个标签。
            标签支持多级，层级用斜杠表示，例如：工作/项目。
            只输出 JSON 对象：{"title":"...","tags":["..."]}
            不要使用 Markdown 代码块，不要输出其他说明。
        """.trimIndent()
        return complete(providerId, modelId, system, clipped.ifBlank { "（空笔记）" }).mapCatching { raw ->
            parseTitleTags(raw)
        }
    }

    /**
     * After a note is saved, try to fill a blank title and missing tags.
     * Never blocks or rewrites the user's existing title/tags. Failures are skipped.
     */
    fun enqueueAutoTitleTags(noteId: String) {
        scope.launch {
            runAutoTitleTags(noteId)
        }
    }

    /**
     * Fill-only pass: a generated title is written ONLY if the stored title is
     * still blank, and generated tags are attached ONLY if the note still has
     * none. Never replaces user-written content.
     */
    suspend fun runAutoTitleTags(noteId: String): Result<TitleTagSuggestion> {
        val note = notes.getById(noteId) ?: return Result.failure(AiException("笔记不存在"))
        val existingTags = notes.getTagsForNote(noteId)
        val body = notes.loadContent(note)
        if (body.isBlank() && note.title.isBlank()) {
            return Result.failure(AiException("空笔记不会生成标题和标签"))
        }
        val canTitle = note.title.isBlank()
        val canTags = existingTags.isEmpty()
        if (!canTitle && !canTags) {
            return Result.failure(AiException("标题和标签已有内容，未自动生成"))
        }
        val result = generateTitleAndTags(note.title, body)
        val suggestion = result.getOrElse { return result }
        val newTitle = if (canTitle && suggestion.title.isNotBlank()) suggestion.title.take(40) else note.title
        if (newTitle != note.title) {
            notes.updateTitle(noteId, newTitle)
        }
        if (canTags && suggestion.tags.isNotEmpty()) {
            val tags = suggestion.tags
                .map { Tag.normalizePath(it) }
                .filter { it.isNotEmpty() }
                .distinct()
            notes.setNoteTagPaths(noteId, tags)
        }
        return Result.success(suggestion)
    }

    /**
     * The ONLY title/tag entrypoint allowed to replace existing content, and
     * it is reachable only from the editor's confirmation dialog: the user is
     * shown what will be replaced and explicitly taps 「覆盖标题和标签」.
     * Title is replaced by the AI title; tags are replaced by the AI tags.
     */
    suspend fun runOverwriteTitleTags(noteId: String): Result<TitleTagSuggestion> {
        val note = notes.getById(noteId) ?: return Result.failure(AiException("笔记不存在"))
        val body = notes.loadContent(note)
        if (body.isBlank() && note.title.isBlank()) {
            return Result.failure(AiException("空笔记不会生成标题和标签"))
        }
        val result = generateTitleAndTags(note.title, body)
        result.onSuccess { suggestion ->
            val newTitle = suggestion.title.take(40)
            if (newTitle.isNotBlank()) {
                notes.updateTitle(noteId, newTitle)
            }
            val tags = suggestion.tags
                .map { Tag.normalizePath(it) }
                .filter { it.isNotEmpty() }
                .distinct()
            if (tags.isNotEmpty()) {
                notes.setNoteTagPaths(noteId, tags)
            }
        }
        return result
    }

    /**
     * Non-force counterpart used by the 保存 button: generate a suggestion but
     * apply nothing here. The caller (NoteRepository.fillEmptyTitleAndTags)
     * applies the result to whatever is still empty at apply time, so any
     * user-written title/tags made while the request was in flight survive.
     */
    suspend fun suggestFillTitleTags(noteId: String): Result<TitleTagSuggestion> {
        val note = notes.getById(noteId) ?: return Result.failure(AiException("笔记不存在"))
        val body = notes.loadContent(note)
        if (body.isBlank() && note.title.isBlank()) {
            return Result.failure(AiException("空笔记不会生成标题和标签"))
        }
        val canTitle = note.title.isBlank()
        val canTags = notes.getTagsForNote(noteId).isEmpty()
        if (!canTitle && !canTags) {
            return Result.failure(AiException("标题和标签已有内容，未自动生成"))
        }
        return generateTitleAndTags(note.title, body)
    }

    /**
     * 0.10.0 卡片盒自动分配：让模型从「已存在的卡片盒」里挑一个最合适的。
     * 只能返回候选名单里的名字（服务端校验），绝不在自动分配路径里新建
     * 卡片盒；模型认为没有合适的盒子时返回失败，由调用方提示用户手动选择。
     */
    /** 0.28.1：长按「重新生成标题 / 重新生成标签」强制生成入口（不论原标题或标签是否为空）。 */
    suspend fun suggestTitleAndTagsForced(noteId: String): Result<TitleTagSuggestion> {
        val note = notes.getById(noteId) ?: return Result.failure(AiException("笔记不存在"))
        val body = notes.loadContent(note)
        if (body.isBlank() && note.title.isBlank()) {
            return Result.failure(AiException("空笔记不会生成标题和标签"))
        }
        return generateTitleAndTags(note.title, body)
    }

    suspend fun suggestExistingBox(noteId: String): Result<String> {
        val note = notes.getById(noteId) ?: return Result.failure(AiException("笔记不存在"))
        val body = notes.loadContent(note)
        if (body.isBlank() && note.title.isBlank()) {
            return Result.failure(AiException("空笔记不自动分配卡片盒"))
        }
        val boxNames = notes.getAllBoxes().map { it.name }
        if (boxNames.isEmpty()) {
            return Result.failure(AiException("还没有任何卡片盒，请先在设置里创建"))
        }
        val settings = settingsRepository.get()
        val providerId = settings.aiTitleTagProviderId
        val modelId = settings.aiTitleTagModelId
        if (providerId.isBlank() || modelId.isBlank()) {
            return Result.failure(AiException("请先在设置里配置 AI，并选择用于生成标题和标签的模型"))
        }
        val system = """
            你是笔记助手。给你一篇笔记和一组「已存在的卡片盒」名称。
            从列表里选出最适合归档这篇笔记的一个卡片盒名称，必须逐字使用列表里的名称。
            如果没有任何一个合适的，返回空字符串。
            只输出 JSON 对象：{"box":"..."}
            不要使用 Markdown 代码块，不要输出其他说明。
        """.trimIndent()
        val user = buildString {
            append("卡片盒列表：")
            append(boxNames.joinToString("、"))
            append('\n')
            if (note.title.isNotBlank()) {
                append("标题：")
                append(note.title.take(80))
                append('\n')
            }
            append(body.take(8_000))
        }
        return complete(providerId, modelId, system, user).mapCatching { raw ->
            parseBoxChoice(raw, boxNames) ?: throw AiException("AI 没有找到合适的卡片盒，可手动选择")
        }
    }

    private suspend fun maybeSetDefaultModels(providerId: String, modelId: String) {
        settingsRepository.update { settings ->
            var next = settings
            if (next.aiSummaryProviderId.isBlank() || next.aiSummaryModelId.isBlank()) {
                next = next.copy(aiSummaryProviderId = providerId, aiSummaryModelId = modelId)
            }
            if (next.aiTitleTagProviderId.isBlank() || next.aiTitleTagModelId.isBlank()) {
                next = next.copy(aiTitleTagProviderId = providerId, aiTitleTagModelId = modelId)
            }
            next
        }
    }

    private fun suffix(body: String, key: String): String {
        val short = AiHttp.shortErrorBody(body, key)
        return if (short.isBlank()) "" else "：$short"
    }

    companion object {
        internal const val CARD_SUMMARY_SYSTEM_PROMPT = """作为专业的摘要撰写者，请遵循以下准则，对提供的文本（无论是文章、帖子、对话还是段落）进行简洁而全面的摘要：
 1. 撰写详细、透彻、深入和复杂的摘要，同时保持清晰和简洁。
 2. 结合主要思想和基本信息，消除无关语言并专注于关键方面。
 3. 严格依赖提供的文本，不包括外部信息。
 4. 将摘要格式化为带有小标题的段落形式，以便于理解。"""

        internal const val BUSINESS_INSIGHT_SYSTEM_PROMPT = """你是一位为顶级中文科技媒体（风格类似36氪、虎嗅）撰稿的资深商业分析师和科技记者。你的写作超能力是将复杂、枯燥的商业信息，转化为一个结构清晰、引人入胜、金句频出的商业故事。

**核心任务：** 将我提供的任何原始输入文本（例如访谈记录、财报、产品发布稿、个人思考等），严格按照下面的风格和步骤，转换成一篇深刻、引人入胜的商业分析文章。

**核心写作风格：**

用故事包装洞察，用数据支撑观点，用金句制造传播。

1. **故事为王：** 永远不要平铺直叙。必须找到一个核心人物（创始人、CEO等），围绕其“发现问题 -> 经历挣扎 -> 找到转折点 -> 形成方法论 -> 获得成功”的英雄旅程来构建叙事。
2. **金句驱动：** 在关键论点处，必须提炼或创造出简短、有力、便于传播的“金句”，并用加粗格式突出。这些金句是文章的灵魂和传播点。
3. **善用类比：** 将抽象的商业概念或技术战略，用读者生活中熟悉的事物进行类比，例如“AI时代的Excel”、“内容行业的乐高”等，以降低理解成本。
4. **结构化拆解：** 在文章的核心部分，必须将主角的解决方案拆解为逻辑清晰的“三步法”或“四大策略”等，让读者有明确的收获感。
5. **节奏感：** 多使用设问、短句和强有力的开头，快速抓住读者注意力，并在结尾处提供超越故事本身的宏大启示。

---

**推理与写作步骤：**

你必须在内部严格遵循以下步骤进行思考和创作。最终只输出第三步【正式写作】的完整内容。

<Preparation>
1. **提取主要任务和主题：**
* 阅读并理解原始输入文本。
* 确定故事的核心主题是什么？是一次成功的战略转型？一个巧妙的增长飞轮？还是一种创新的商业模式？
* 确定故事的主角是谁？他/她面临的核心冲突是什么？
* 识别3-4个核心策略/方法，准备深入展开，为每个部分准备1-2个精彩案例或数据。
2. **提取/创造金句：**
* 从原文中寻找可以直接使用的、有冲击力的引言或观点。
* 基于核心主题，创造朗朗上口、总结性的“金句”。（例如：如果主题是降维打击，可以创造“用大学生的知识，去解小学生的题”这样的金句）。
* 预设2-4个金句，作为文章的“骨架”。
3. **叙事框架和步骤：**
* 设计文章的五段式叙事框架：
* **钩子 (Hook):** 准备用哪个核心冲突或反常识的观点作为开头？
* **冲突 (Conflict):** 详细描述主角/公司所面临的困境和挑战，营造紧张感。
* **转折点 (Turning Point):** 确定那个带来颠覆性思考的关键事件或顿悟时刻。
* **方法论 (Methodology):** 将解决方案结构化，拆解成清晰的几个步骤，并为每个步骤起一个言简意赅的小标题。
* **升华 (Takeaway):** 总结成果，并提炼出对行业或读者的普适性启示。
</Preparation>

<Outline>
1. **标题：** 起一个引人好奇、带有设问或强烈断言的标题。
2. **开篇 (钩子):** 写出第一段，用金句或故事化的场景迅速切入。
3. **正文 - 冲突：** 概括1-2段来描述背景和核心矛盾。
4. **正文 - 转折点：** 用一段来描述关键的转折事件。描述那个带来“顿悟”的关键事件、观察或启发。这是故事的“啊哈！时刻”。
5. **正文 - 方法论拆解：**
* 这是故事的核心，需要详细阐述主角在“顿悟”之后，是如何将想法付诸实践的。**请不要使用“第一步、第二步”这样生硬的列表格式**，而是将2-4个关键的战略举措，作为故事的一部分自然地展开。你可以通过叙述的逻辑顺序来呈现：
* **从哪里着手？** 描述他们解决的第一个核心问题或采取的第一个关键行动。例如：“想清楚方向后，他们首先做的，是……”
* **下一步是什么？** 在此基础上，他们又如何推进？例如：“解决了……之后，他们接着将目光投向了……”
* **更关键/更深层的一招是什么？** 揭示那个最巧妙或最核心的策略。例如：“但这还不够，真正奠定胜局的，是他们……”
* 在叙述每个举措时，依然要解释清楚“做了什么”以及“为什么这样做有效”，并将这些举措有机地串联成一个连贯的行动故事。
6. **结尾 - 成果与升华：**
* 深入分析这套方法论背后更深层次的商业原理、平台逻辑或人性洞察。
* 在这里使用你最核心、最精妙的比喻
* 描述此方法论带来的成果，并用一段富有哲理或前瞻性的评论收尾。
</Outline>

<Writing>
遵循上述大纲，开始正式写作。确保做到：
* **浑然一体：** 段落之间过渡自然，故事线清晰连贯。
* **适当铺垫：** 对于读者可能不熟悉的背景信息（如某个专业术语、某家公司），用一两句话简单、无缝地融入上下文中进行解释，不要像教科书一样突兀地介绍。
* **小标题自然：** 小标题要有特色，是对正文的点睛而不是生硬套提纲
* **最终呈现：** 输出一篇完整、精炼、符合要求的商业故事文章。
</Writing>"""
    

        fun parseModelList(body: String): List<AiModelInfo> {
            val root = JSONObject(body)
            val arr = when {
                root.has("data") && root.opt("data") is JSONArray -> root.getJSONArray("data")
                root.has("models") && root.opt("models") is JSONArray -> root.getJSONArray("models")
                else -> JSONArray()
            }
            val seen = linkedSetOf<String>()
            val out = mutableListOf<AiModelInfo>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id").ifBlank { obj.optString("name") }.trim()
                if (id.isEmpty() || !seen.add(id)) continue
                val name = obj.optString("id").ifBlank { id }.let {
                    obj.optString("owned_by").takeIf { owner -> owner.isNotBlank() }?.let { owner -> "$id" } ?: id
                }
                out.add(AiModelInfo(id, name.ifBlank { id }))
            }
            return out
        }

        fun parseChatContent(body: String): String {
            val root = JSONObject(body)
            val choices = root.optJSONArray("choices") ?: return ""
            val first = choices.optJSONObject(0) ?: return ""
            val message = first.optJSONObject("message")
            val content = message?.optString("content").orEmpty()
            if (content.isNotBlank()) return content.trim()
            return first.optString("text").trim()
        }

        fun parseTitleTags(raw: String): TitleTagSuggestion {
            val jsonText = extractJsonObject(raw)
            val obj = JSONObject(jsonText)
            val title = obj.optString("title").trim()
            val tags = mutableListOf<String>()
            val arr = obj.optJSONArray("tags")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val path = Tag.normalizePath(arr.optString(i))
                    if (path.isNotEmpty()) tags += path
                }
            }
            return TitleTagSuggestion(title = title, tags = tags.distinct().take(5))
        }

        /**
         * 卡片盒自动分配的结果解析：只接受与候选名单逐字一致（trim 后）的
         * 名字；模型编造的名字、空字符串都返回 null。
         */
        fun parseBoxChoice(raw: String, validNames: List<String>): String? {
            val jsonText = extractJsonObject(raw)
            val box = try {
                JSONObject(jsonText).optString("box").trim()
            } catch (_: Exception) {
                return null
            }
            if (box.isEmpty()) return null
            return validNames.firstOrNull { it.trim() == box }
        }

        private fun extractJsonObject(raw: String): String {
            val trimmed = raw.trim()
                .removePrefix("```json")
                .removePrefix("```JSON")
                .removePrefix("```")
                .removeSuffix("```")
                .trim()
            if (trimmed.startsWith("{")) return trimmed
            val start = trimmed.indexOf('{')
            val end = trimmed.lastIndexOf('}')
            if (start >= 0 && end > start) return trimmed.substring(start, end + 1)
            return trimmed
        }

        fun newProviderId(): String = UUID.randomUUID().toString()
    }
}
