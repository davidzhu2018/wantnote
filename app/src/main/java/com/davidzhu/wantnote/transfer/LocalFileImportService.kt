package com.davidzhu.wantnote.transfer

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.davidzhu.wantnote.audio.SpeechToTextService
import com.davidzhu.wantnote.data.MediaStorage
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ImportedLocalFile(
    val displayName: String,
    val relativePath: String,
    val isAudio: Boolean,
    val noteTitle: String,
    val noteMarkdown: String,
)

/**
 * 0.24.0：本地文件上传与附件双链封装。
 *
 * - 支持文本/文档（pdf, md, doc, docx, txt 等）与音频（mp3, wav, aac, m4a 等）；
 * - 将文件复制到本机附件目录后，以 `[[file:<relativePath>|<displayName>]]` 双链形式内嵌到新笔记；
 * - 音频文件在详情页自动渲染为带播放与「语音转录」按钮的音频卡片。
 */
object LocalFileImportService {
    val SUPPORTED_DOCUMENT_EXTENSIONS = setOf("pdf", "md", "markdown", "doc", "docx", "txt")
    val SUPPORTED_AUDIO_EXTENSIONS = setOf("mp3", "wav", "aac", "m4a", "ogg", "amr", "flac", "opus")

    val PICKER_MIME_TYPES = arrayOf(
        "application/pdf",
        "text/markdown",
        "text/plain",
        "application/msword",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "audio/mpeg",
        "audio/wav",
        "audio/x-wav",
        "audio/aac",
        "audio/mp4",
        "audio/*",
        "*/*",
    )

    fun attachmentDoubleLink(relativePath: String, displayName: String): String {
        val safeName = displayName.replace("|", " ").replace("]", " ").trim().ifBlank {
            relativePath.substringAfterLast('/')
        }
        return "[[file:$relativePath|$safeName]]"
    }

    fun buildAudioRecordingNote(relativePath: String, nowMs: Long = System.currentTimeMillis()): Pair<String, String> {
        val titleTime = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(nowMs))
        val fileTime = SimpleDateFormat("yyyyMMdd_HHmm", Locale.getDefault()).format(Date(nowMs))
        val title = "录音 $titleTime"
        val fileLabel = "录音_$fileTime.wav"
        val markdown = buildString {
            append(attachmentDoubleLink(relativePath, fileLabel))
            append("\n\n> 点击上方音频卡片可播放录音，或点击「语音转录」将录音转为文字。")
        }
        return title to markdown
    }

    fun buildImportedFileNote(displayName: String, relativePath: String): ImportedLocalFile {
        val isAudio = SpeechToTextService.isAudioPath(displayName) || SpeechToTextService.isAudioPath(relativePath)
        val baseTitle = displayName.substringBeforeLast('.').trim().ifBlank { displayName }
        val link = attachmentDoubleLink(relativePath, displayName)
        val markdown = buildString {
            append(link)
            if (isAudio) {
                append("\n\n> 已导入音频附件，可直接播放或点击「语音转录」生成文字。")
            } else {
                append("\n\n> 已以附件双链形式内嵌本地文件，点击上方卡片即可打开查看。")
            }
        }
        return ImportedLocalFile(
            displayName = displayName,
            relativePath = relativePath,
            isAudio = isAudio,
            noteTitle = baseTitle,
            noteMarkdown = markdown,
        )
    }

    fun appendTranscription(existingMarkdown: String, transcriptionText: String, providerLabel: String): String {
        val clean = transcriptionText.trim()
        if (clean.isEmpty()) return existingMarkdown
        val cleanedExisting = existingMarkdown
            .replace("> 点击上方音频卡片可播放录音，或点击「语音转录」将录音转为文字。", "")
            .replace("> 已导入音频附件，可直接播放或点击「语音转录」生成文字。", "")
            .replace(Regex("\n{3,}"), "\n\n")
            .trimEnd()
        val header = "### 语音转录（$providerLabel）"
        return if (cleanedExisting.isEmpty()) {
            "$header\n\n$clean"
        } else {
            "$cleanedExisting\n\n$header\n\n$clean"
        }
    }

    fun importFromUri(context: Context, media: MediaStorage, uri: Uri): ImportedLocalFile {
        val displayName = resolveDisplayName(context, uri)
        val relativePath = media.importFileWithName(uri, displayName)
        return buildImportedFileNote(displayName = displayName, relativePath = relativePath)
    }

    fun resolveDisplayName(context: Context, uri: Uri): String {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val name = cursor.getString(0)?.trim()
                    if (!name.isNullOrEmpty()) return name
                }
            }
        }
        val last = uri.lastPathSegment?.substringAfterLast('/')?.trim()
        return if (!last.isNullOrEmpty()) last else "本地文件"
    }
}
