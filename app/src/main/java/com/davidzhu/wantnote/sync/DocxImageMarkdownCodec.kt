package com.davidzhu.wantnote.sync

import android.graphics.BitmapFactory
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * 0.42.6：通用 OOXML (.docx) 双向图文编解码器（供腾讯文档 MCP 与金山文档 MCP 共用）。
 *
 * - 解析（拉取）：从 `.docx` 压缩包读取 `word/document.xml`、`word/_rels/document.xml.rels` 与 `word/media/`，
 *   提取标题、段落、列表、表格及所有内嵌图片（`<a:blip r:embed=...>` / `<v:imagedata r:id=...>`），
 *   将图片二进制落盘至本地 `MediaStorage` 并在原位还原为 `![](media/...)`。
 * - 生成（推送）：将包含 Markdown 图片与 `gallery` 图集的笔记打包为标准 `.docx`，
 *   把每张图片真实二进制内嵌进 `word/media/` 并通过 `<w:drawing><wp:inline>` 渲染，确保云文档原生展示图片。
 */
object DocxImageMarkdownCodec {

    private val MD_IMAGE_REGEX = Regex("""!\[([^\]\n]*)]\(\s*<?([^)\s>]+)>?(?:\s+"[^"]*")?\s*\)""")
    private val HTML_IMAGE_REGEX = Regex("""<img\b[^>]*\bsrc\s*=\s*["']([^"']+)["'][^>]*>""", RegexOption.IGNORE_CASE)

    fun isZipBytes(bytes: ByteArray): Boolean =
        bytes.size >= 4 &&
            bytes[0] == 0x50.toByte() &&
            bytes[1] == 0x4B.toByte() &&
            (bytes[2] == 0x03.toByte() || bytes[2] == 0x05.toByte())

    /**
     * 解析 `.docx` 二进制为 Markdown，并通过 [saveMedia] 将内嵌图片持久化到本地。
     */
    fun parseDocxToMarkdown(
        docxBytes: ByteArray,
        saveMedia: (bytes: ByteArray, ext: String) -> String?,
    ): String {
        if (!isZipBytes(docxBytes)) return ""
        var documentXml = ""
        var relsXml = ""
        val mediaEntries = LinkedHashMap<String, ByteArray>()

        runCatching {
            ZipInputStream(ByteArrayInputStream(docxBytes)).use { zin ->
                var entry = zin.nextEntry
                while (entry != null) {
                    val name = entry.name.replace('\\', '/').trimStart('/')
                    if (!entry.isDirectory) {
                        when {
                            name.equals("word/document.xml", ignoreCase = true) -> {
                                documentXml = zin.readBytes().toString(Charsets.UTF_8)
                            }
                            name.equals("word/_rels/document.xml.rels", ignoreCase = true) -> {
                                relsXml = zin.readBytes().toString(Charsets.UTF_8)
                            }
                            name.startsWith("word/media/", ignoreCase = true) -> {
                                val bytes = zin.readBytes()
                                if (bytes.isNotEmpty() && bytes.size <= 20 * 1024 * 1024) {
                                    mediaEntries[name.lowercase(Locale.US)] = bytes
                                }
                            }
                        }
                    }
                    entry = zin.nextEntry
                }
            }
        }
        if (documentXml.isBlank()) return ""

        // 解析 relationship: rId -> target (例如 media/image1.png)
        val relMap = LinkedHashMap<String, String>()
        if (relsXml.isNotBlank()) {
            val relRegex = Regex("""<Relationship\b([^>]+)/?>""", RegexOption.IGNORE_CASE)
            relRegex.findAll(relsXml).forEach { m ->
                val attrs = m.groupValues[1]
                val id = extractXmlAttr(attrs, "Id")
                val target = extractXmlAttr(attrs, "Target")
                if (id.isNotBlank() && target.isNotBlank()) {
                    relMap[id] = target
                }
            }
        }

        // 缓存已落盘的 rId -> 本地 media/... 路径
        val savedByRelId = HashMap<String, String>()
        fun resolveImageMarkdown(relId: String): String? {
            if (relId.isBlank()) return null
            savedByRelId[relId]?.let { return "![]($it)" }
            val rawTarget = relMap[relId] ?: return null
            if (rawTarget.startsWith("http://", ignoreCase = true) || rawTarget.startsWith("https://", ignoreCase = true)) {
                return "![]($rawTarget)"
            }
            val normalized = rawTarget.replace('\\', '/').removePrefix("../").removePrefix("./").trimStart('/')
            val fullPath = if (normalized.startsWith("word/", ignoreCase = true)) normalized else "word/$normalized"
            val bytes = mediaEntries[fullPath.lowercase(Locale.US)] ?: return null
            val ext = SyncImageResolver.guessImageExtension(null, fullPath, bytes)
                ?: fullPath.substringAfterLast('.', "png").lowercase(Locale.US).ifBlank { "png" }
            val savedPath = runCatching { saveMedia(bytes, ext) }.getOrNull()?.trim().orEmpty()
            if (savedPath.isBlank()) return null
            savedByRelId[relId] = savedPath
            return "![]($savedPath)"
        }

        val bodyXml = Regex("""<w:body\b[^>]*>([\s\S]*?)</w:body>""", RegexOption.IGNORE_CASE)
            .find(documentXml)?.groupValues?.get(1) ?: documentXml

        val blocks = ArrayList<String>()
        // 按文档顺序提取顶层 <w:tbl> 与 <w:p>
        val topElementRegex = Regex("""<w:tbl\b[\s\S]*?</w:tbl>|<w:p\b[^>]*/>|<w:p\b[^>]*>[\s\S]*?</w:p>""", RegexOption.IGNORE_CASE)
        topElementRegex.findAll(bodyXml).forEach { m ->
            val elem = m.value
            if (elem.startsWith("<w:tbl", ignoreCase = true)) {
                val mdTable = parseWordTable(elem, { resolveImageMarkdown(it) })
                if (mdTable.isNotBlank()) blocks += mdTable
            } else {
                val mdPara = parseWordParagraph(elem, { resolveImageMarkdown(it) })
                if (mdPara.isNotBlank()) blocks += mdPara
            }
        }

        return blocks.joinToString("\n\n").replace(Regex("\n{3,}"), "\n\n").trim()
    }

    private fun parseWordParagraph(pXml: String, resolveImage: (String) -> String?): String {
        val styleVal = Regex("""<w:pStyle\b[^>]*\bw:val\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .find(pXml)?.groupValues?.get(1).orEmpty()
        val headingLevel = detectHeadingLevel(styleVal)
        val isListItem = headingLevel == 0 && pXml.contains("<w:numPr", ignoreCase = true)

        val parts = ArrayList<String>()
        val textBuf = StringBuilder()

        fun flushText() {
            val s = textBuf.toString().trim()
            if (s.isNotEmpty()) {
                val formatted = when {
                    headingLevel in 1..6 -> "${"#".repeat(headingLevel)} $s"
                    isListItem -> "- $s"
                    else -> s
                }
                parts += formatted
            }
            textBuf.setLength(0)
        }

        val tokenRegex = Regex(
            """<w:t\b[^>]*>([\s\S]*?)</w:t>|<w:br\b[^>]*/>|<w:tab\b[^>]*/>|<a:blip\b[^>]*>|<v:imagedata\b[^>]*>""",
            RegexOption.IGNORE_CASE,
        )
        tokenRegex.findAll(pXml).forEach { tm ->
            val tok = tm.value
            when {
                tok.startsWith("<w:t", ignoreCase = true) -> {
                    textBuf.append(unescapeXml(tm.groupValues[1]))
                }
                tok.startsWith("<w:br", ignoreCase = true) -> {
                    textBuf.append('\n')
                }
                tok.startsWith("<w:tab", ignoreCase = true) -> {
                    textBuf.append("    ")
                }
                tok.startsWith("<a:blip", ignoreCase = true) -> {
                    val rid = extractXmlAttr(tok, "r:embed").ifBlank { extractXmlAttr(tok, "r:link") }
                    val imgMd = resolveImage(rid)
                    if (!imgMd.isNullOrBlank()) {
                        flushText()
                        parts += imgMd
                    }
                }
                tok.startsWith("<v:imagedata", ignoreCase = true) -> {
                    val rid = extractXmlAttr(tok, "r:id").ifBlank { extractXmlAttr(tok, "o:relid") }
                    val imgMd = resolveImage(rid)
                    if (!imgMd.isNullOrBlank()) {
                        flushText()
                        parts += imgMd
                    }
                }
            }
        }
        flushText()
        return parts.joinToString("\n\n").trim()
    }

    private fun parseWordTable(tblXml: String, resolveImage: (String) -> String?): String {
        val rows = ArrayList<List<String>>()
        val trRegex = Regex("""<w:tr\b[\s\S]*?</w:tr>""", RegexOption.IGNORE_CASE)
        val tcRegex = Regex("""<w:tc\b[\s\S]*?</w:tc>""", RegexOption.IGNORE_CASE)
        val pRegex = Regex("""<w:p\b[^>]*>[\s\S]*?</w:p>""", RegexOption.IGNORE_CASE)

        trRegex.findAll(tblXml).forEach { trM ->
            val cells = ArrayList<String>()
            tcRegex.findAll(trM.value).forEach { tcM ->
                val cellText = pRegex.findAll(tcM.value)
                    .map { pm -> parseWordParagraph(pm.value, resolveImage) }
                    .filter { it.isNotBlank() }
                    .joinToString(" ")
                    .replace('\n', ' ')
                    .replace("|", "\\|")
                    .trim()
                cells += cellText
            }
            if (cells.isNotEmpty()) rows += cells
        }
        if (rows.isEmpty()) return ""
        val colCount = rows.maxOf { it.size }.coerceAtLeast(1)
        val normalized = rows.map { r -> if (r.size >= colCount) r.take(colCount) else r + List(colCount - r.size) { "" } }
        val sb = StringBuilder()
        sb.append("| ").append(normalized.first().joinToString(" | ")).append(" |\n")
        sb.append("| ").append(List(colCount) { "---" }.joinToString(" | ")).append(" |")
        normalized.drop(1).forEach { r ->
            sb.append("\n| ").append(r.joinToString(" | ")).append(" |")
        }
        return sb.toString()
    }

    private fun detectHeadingLevel(styleVal: String): Int {
        val s = styleVal.trim().lowercase(Locale.US)
        if (s.isEmpty()) return 0
        val m = Regex("""(?:heading|标题|h)\s*([1-6])""").find(s)
        if (m != null) return m.groupValues[1].toIntOrNull() ?: 0
        if (s.length == 1 && s[0] in '1'..'6') return s[0] - '0'
        return 0
    }

    private fun extractXmlAttr(tagOrAttrs: String, attrName: String): String {
        val escaped = Regex.escape(attrName)
        return Regex("""\b$escaped\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .find(tagOrAttrs)?.groupValues?.get(1)?.trim().orEmpty()
    }

    private fun unescapeXml(s: String): String = s
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&amp;", "&")

    private fun escapeXml(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    /**
     * 将 Markdown（支持普通图片与 `gallery` 图集）打包为内嵌真实图片二进制的标准 `.docx`。
     *
     * @param fetchImageBytes 根据图片路径或 URL 返回 `(bytes, ext)`，失败返回 null。
     */
    fun buildDocxWithImages(
        title: String,
        markdown: String,
        fetchImageBytes: (src: String) -> Pair<ByteArray, String>?,
    ): ByteArray {
        val expanded = SyncImageResolver.expandGalleryBlocksToMarkdown(markdown)
            .let { md ->
                HTML_IMAGE_REGEX.replace(md) { m ->
                    val src = m.groupValues[1].trim()
                    "![图片]($src)"
                }
            }

        data class EmbeddedImg(
            val relId: String,
            val fileName: String,
            val ext: String,
            val bytes: ByteArray,
            val widthEmu: Long,
            val heightEmu: Long,
            val docPrId: Int,
        )

        val embeddedImages = ArrayList<EmbeddedImg>()
        val usedExts = LinkedHashSet<String>()
        var imgSeq = 0

        fun registerImage(src: String): EmbeddedImg? {
            val fetched = runCatching { fetchImageBytes(src) }.getOrNull() ?: return null
            val (bytes, rawExt) = fetched
            if (bytes.isEmpty()) return null
            val ext = when (rawExt.lowercase(Locale.US).removePrefix(".")) {
                "jpeg", "jpg" -> "jpg"
                "png" -> "png"
                "gif" -> "gif"
                "webp" -> "webp"
                "bmp" -> "bmp"
                else -> SyncImageResolver.guessImageExtension(null, src, bytes) ?: "jpg"
            }
            imgSeq += 1
            val relId = "rIdImg$imgSeq"
            val fileName = "image$imgSeq.$ext"
            usedExts += ext

            // 探测实际像素宽高并限制最大宽度 540pt（约 6.0 inch = 5486400 EMU）
            val (pxW, pxH) = probeImageDimensions(bytes)
            val maxWidthEmu = 5_486_400L
            val rawWidthEmu = pxW.toLong() * 9525L
            val rawHeightEmu = pxH.toLong() * 9525L
            val (wEmu, hEmu) = if (rawWidthEmu > maxWidthEmu && rawWidthEmu > 0L) {
                val scale = maxWidthEmu.toDouble() / rawWidthEmu.toDouble()
                maxWidthEmu to (rawHeightEmu * scale).toLong().coerceAtLeast(300_000L)
            } else {
                rawWidthEmu.coerceIn(600_000L, maxWidthEmu) to rawHeightEmu.coerceIn(400_000L, 7_000_000L)
            }

            val img = EmbeddedImg(relId, fileName, ext, bytes, wEmu, hEmu, docPrId = imgSeq)
            embeddedImages += img
            return img
        }

        fun buildDrawingParagraph(img: EmbeddedImg): String = """
            <w:p>
              <w:r>
                <w:drawing>
                  <wp:inline distT="0" distB="0" distL="0" distR="0">
                    <wp:extent cx="${img.widthEmu}" cy="${img.heightEmu}"/>
                    <wp:docPr id="${img.docPrId}" name="Picture ${img.docPrId}"/>
                    <a:graphic xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                      <a:graphicData uri="http://schemas.openxmlformats.org/drawingml/2006/picture">
                        <pic:pic xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture">
                          <pic:nvPicPr>
                            <pic:cNvPr id="${img.docPrId}" name="${escapeXml(img.fileName)}"/>
                            <pic:cNvPicPr/>
                          </pic:nvPicPr>
                          <pic:blipFill>
                            <a:blip r:embed="${img.relId}"/>
                            <a:stretch><a:fillRect/></a:stretch>
                          </pic:blipFill>
                          <pic:spPr>
                            <a:xfrm>
                              <a:off x="0" y="0"/>
                              <a:ext cx="${img.widthEmu}" cy="${img.heightEmu}"/>
                            </a:xfrm>
                            <a:prstGeom prst="rect"><a:avLst/></a:prstGeom>
                          </pic:spPr>
                        </pic:pic>
                      </a:graphicData>
                    </a:graphic>
                  </wp:inline>
                </w:drawing>
              </w:r>
            </w:p>
        """.trimIndent()

        fun buildTextParagraph(text: String, headingLevel: Int = 0): String {
            val clean = text.trim()
            if (clean.isEmpty()) return "<w:p/>"
            val pPr = if (headingLevel in 1..6) "<w:pPr><w:pStyle w:val=\"Heading$headingLevel\"/></w:pPr>" else ""
            val rPr = when (headingLevel) {
                1 -> "<w:rPr><w:b/><w:sz w:val=\"36\"/></w:rPr>"
                2 -> "<w:rPr><w:b/><w:sz w:val=\"30\"/></w:rPr>"
                3 -> "<w:rPr><w:b/><w:sz w:val=\"26\"/></w:rPr>"
                else -> ""
            }
            return "<w:p>$pPr<w:r>$rPr<w:t xml:space=\"preserve\">${escapeXml(clean)}</w:t></w:r></w:p>"
        }

        val bodyXml = StringBuilder()
        val cleanTitle = title.trim()
        val lines = expanded.replace("\r\n", "\n").split('\n')
        val firstNonBlank = lines.firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        if (cleanTitle.isNotBlank() && !firstNonBlank.startsWith("# $cleanTitle") && firstNonBlank != cleanTitle) {
            bodyXml.append(buildTextParagraph(cleanTitle, headingLevel = 1)).append('\n')
        }

        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val imgMatches = MD_IMAGE_REGEX.findAll(line).toList()
            if (imgMatches.isNotEmpty()) {
                var cursor = 0
                for (m in imgMatches) {
                    val before = line.substring(cursor, m.range.first).trim()
                    if (before.isNotEmpty()) bodyXml.append(buildTextParagraph(before)).append('\n')
                    val src = m.groupValues[2].trim()
                    val img = registerImage(src)
                    if (img != null) {
                        bodyXml.append(buildDrawingParagraph(img)).append('\n')
                    } else if (SyncImageResolver.isRemoteUrl(src)) {
                        bodyXml.append(buildTextParagraph(src)).append('\n')
                    }
                    cursor = m.range.last + 1
                }
                val after = line.substring(cursor).trim()
                if (after.isNotEmpty()) bodyXml.append(buildTextParagraph(after)).append('\n')
                continue
            }

            val headingMatch = Regex("""^(#{1,6})\s+(.+)$""").find(line)
            if (headingMatch != null) {
                val lvl = headingMatch.groupValues[1].length.coerceIn(1, 6)
                bodyXml.append(buildTextParagraph(headingMatch.groupValues[2], headingLevel = lvl)).append('\n')
            } else {
                bodyXml.append(buildTextParagraph(line)).append('\n')
            }
        }

        val extraContentTypes = usedExts.joinToString("\n") { ext ->
            val mime = when (ext) {
                "png" -> "image/png"
                "gif" -> "image/gif"
                "webp" -> "image/webp"
                "bmp" -> "image/bmp"
                else -> "image/jpeg"
            }
            """  <Default Extension="$ext" ContentType="$mime"/>"""
        }

        val contentTypesXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
  <Default Extension="xml" ContentType="application/xml"/>
$extraContentTypes
  <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
</Types>"""

        val rootRelsXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
</Relationships>"""

        val docRelsEntries = embeddedImages.joinToString("\n") { img ->
            """  <Relationship Id="${img.relId}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="media/${img.fileName}"/>"""
        }
        val docRelsXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
$docRelsEntries
</Relationships>"""

        val documentXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
            xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"
            xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing">
  <w:body>
$bodyXml
    <w:sectPr/>
  </w:body>
</w:document>"""

        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zout ->
            fun addText(name: String, content: String) {
                zout.putNextEntry(ZipEntry(name))
                zout.write(content.toByteArray(Charsets.UTF_8))
                zout.closeEntry()
            }
            addText("[Content_Types].xml", contentTypesXml)
            addText("_rels/.rels", rootRelsXml)
            addText("word/_rels/document.xml.rels", docRelsXml)
            addText("word/document.xml", documentXml)
            for (img in embeddedImages) {
                zout.putNextEntry(ZipEntry("word/media/${img.fileName}"))
                zout.write(img.bytes)
                zout.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    private fun probeImageDimensions(bytes: ByteArray): Pair<Int, Int> {
        val decoded = runCatching {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            if (opts.outWidth > 0 && opts.outHeight > 0) opts.outWidth to opts.outHeight else null
        }.getOrNull()
        if (decoded != null) return decoded
        // JVM 单元测试环境 BitmapFactory 可能返回 0x0，解析 PNG/JPEG 头部或回退 640x480
        if (bytes.size >= 24 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte()) {
            val w = ((bytes[16].toInt() and 0xFF) shl 24) or ((bytes[17].toInt() and 0xFF) shl 16) or
                ((bytes[18].toInt() and 0xFF) shl 8) or (bytes[19].toInt() and 0xFF)
            val h = ((bytes[20].toInt() and 0xFF) shl 24) or ((bytes[21].toInt() and 0xFF) shl 16) or
                ((bytes[22].toInt() and 0xFF) shl 8) or (bytes[23].toInt() and 0xFF)
            if (w in 1..20000 && h in 1..20000) return w to h
        }
        return 640 to 480
    }
}
