package com.davidzhu.wantnote.ui.settings

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Autorenew
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.Brush
import androidx.compose.material.icons.rounded.CloudQueue
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.FontDownload
import androidx.compose.material.icons.rounded.FormatSize
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.ImportExport
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.LocalOffer
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PhotoSizeSelectLarge
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Style
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Summarize
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Title
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VideoSettings
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.davidzhu.wantnote.data.UiStyle
import com.davidzhu.wantnote.ui.theme.LocalUiStyle
import top.yukonga.miuix.kmp.basic.Icon

/**
 * 0.44.2：设置页全彩语义图标规范。
 * 采用双色渐变圆角底板 + 高对比度矢量图标，并根据浅色/深色主题及 UI 风格自动微调明度、描边与圆角。
 */
data class SettingsIconSpec(
    val icon: ImageVector,
    val startColor: Color,
    val endColor: Color,
)

object SettingsIcons {
    // 一级设置页（14 项）
    val Account = SettingsIconSpec(Icons.Rounded.AccountCircle, Color(0xFF38BDF8), Color(0xFF2563EB))
    val Stats = SettingsIconSpec(Icons.Rounded.BarChart, Color(0xFF22D3EE), Color(0xFF0284C7))
    val General = SettingsIconSpec(Icons.Rounded.Palette, Color(0xFFFB923C), Color(0xFFEC4899))
    val Editor = SettingsIconSpec(Icons.Rounded.EditNote, Color(0xFF818CF8), Color(0xFF4F46E5))
    val Boxes = SettingsIconSpec(Icons.Rounded.Inventory2, Color(0xFFFBBF24), Color(0xFFD97706))
    val Tags = SettingsIconSpec(Icons.Rounded.LocalOffer, Color(0xFF34D399), Color(0xFF059669))
    val Attachments = SettingsIconSpec(Icons.Rounded.AttachFile, Color(0xFF2DD4BF), Color(0xFF0D9488))
    val Clipper = SettingsIconSpec(Icons.Rounded.ContentCut, Color(0xFFFB7185), Color(0xFFE11D48))
    val ImageHost = SettingsIconSpec(Icons.Rounded.CloudUpload, Color(0xFF38BDF8), Color(0xFF0369A1))
    val CloudSync = SettingsIconSpec(Icons.Rounded.Sync, Color(0xFF4ADE80), Color(0xFF16A34A))
    val ImportExport = SettingsIconSpec(Icons.Rounded.ImportExport, Color(0xFF60A5FA), Color(0xFF3B82F6))
    val Ecosystem = SettingsIconSpec(Icons.Rounded.Hub, Color(0xFFA78BFA), Color(0xFF6366F1))
    val Ai = SettingsIconSpec(Icons.Rounded.AutoAwesome, Color(0xFFC084FC), Color(0xFFEC4899))
    val About = SettingsIconSpec(Icons.Rounded.Info, Color(0xFF94A3B8), Color(0xFF475569))

    // AI 设置二级与三级
    val AiProviders = SettingsIconSpec(Icons.Rounded.Dns, Color(0xFF60A5FA), Color(0xFF2563EB))
    val AiModels = SettingsIconSpec(Icons.Rounded.Psychology, Color(0xFFA78BFA), Color(0xFF7C3AED))
    val AiCapabilities = SettingsIconSpec(Icons.Rounded.AutoFixHigh, Color(0xFFF472B6), Color(0xFF9333EA))
    val SpeechToText = SettingsIconSpec(Icons.Rounded.Mic, Color(0xFFFB923C), Color(0xFFEA580C))
    val Ocr = SettingsIconSpec(Icons.Rounded.DocumentScanner, Color(0xFF2DD4BF), Color(0xFF0F766E))
    val ImageGen = SettingsIconSpec(Icons.Rounded.Brush, Color(0xFFFB7185), Color(0xFFDB2777))

    val CapTitle = SettingsIconSpec(Icons.Rounded.Title, Color(0xFF38BDF8), Color(0xFF2563EB))
    val CapTag = SettingsIconSpec(Icons.Rounded.LocalOffer, Color(0xFF34D399), Color(0xFF059669))
    val CapBox = SettingsIconSpec(Icons.Rounded.Inventory2, Color(0xFFFBBF24), Color(0xFFD97706))
    val CapSummary = SettingsIconSpec(Icons.Rounded.Summarize, Color(0xFF22D3EE), Color(0xFF0284C7))
    val CapInsight = SettingsIconSpec(Icons.Rounded.Insights, Color(0xFFA78BFA), Color(0xFF6D28D9))
    val CapAudio = SettingsIconSpec(Icons.Rounded.GraphicEq, Color(0xFFFB923C), Color(0xFFEA580C))
    val CapOcr = SettingsIconSpec(Icons.Rounded.DocumentScanner, Color(0xFF2DD4BF), Color(0xFF0D9488))
    val CapImage = SettingsIconSpec(Icons.Rounded.Image, Color(0xFFF472B6), Color(0xFFDB2777))

    // 生态互联公共入口
    val EcoHistory = SettingsIconSpec(Icons.Rounded.History, Color(0xFF38BDF8), Color(0xFF0284C7))
    val EcoBridge = SettingsIconSpec(Icons.Rounded.SwapHoriz, Color(0xFFA78BFA), Color(0xFF4F46E5))

    // 剪藏管理开关
    val ClipperMaster = SettingsIconSpec(Icons.Rounded.ContentCut, Color(0xFFFB7185), Color(0xFFE11D48))
    val ClipperClipboard = SettingsIconSpec(Icons.Rounded.ContentPaste, Color(0xFF60A5FA), Color(0xFF2563EB))
    val ClipperImage = SettingsIconSpec(Icons.Rounded.Image, Color(0xFF34D399), Color(0xFF059669))
    val ClipperVideo = SettingsIconSpec(Icons.Rounded.Videocam, Color(0xFFA78BFA), Color(0xFF7C3AED))
    val ClipperAudio = SettingsIconSpec(Icons.Rounded.Headphones, Color(0xFFFB923C), Color(0xFFEA580C))
    val ClipperTranscribeAudio = SettingsIconSpec(Icons.Rounded.Mic, Color(0xFF2DD4BF), Color(0xFF0D9488))
    val ClipperTranscribeVideo = SettingsIconSpec(Icons.Rounded.Subtitles, Color(0xFF818CF8), Color(0xFF4F46E5))

    // 附件管理开关
    val CompressImage = SettingsIconSpec(Icons.Rounded.PhotoSizeSelectLarge, Color(0xFF34D399), Color(0xFF0D9488))
    val CompressVideo = SettingsIconSpec(Icons.Rounded.VideoSettings, Color(0xFFA78BFA), Color(0xFF6366F1))

    // 通用 / 编辑器 / 同步 / 导入导出 / 关于
    val UiStyleIcon = SettingsIconSpec(Icons.Rounded.Style, Color(0xFF818CF8), Color(0xFF3B82F6))
    val ThemeIcon = SettingsIconSpec(Icons.Rounded.Palette, Color(0xFFFB923C), Color(0xFFEC4899))
    val DayNight = SettingsIconSpec(Icons.Rounded.DarkMode, Color(0xFFF59E0B), Color(0xFF6366F1))
    val Storage = SettingsIconSpec(Icons.Rounded.Folder, Color(0xFF2DD4BF), Color(0xFF059669))
    val Font = SettingsIconSpec(Icons.Rounded.FontDownload, Color(0xFF60A5FA), Color(0xFF2563EB))
    val FontSize = SettingsIconSpec(Icons.Rounded.FormatSize, Color(0xFFA78BFA), Color(0xFF7C3AED))
    val ToolbarOrder = SettingsIconSpec(Icons.Rounded.Tune, Color(0xFFFBBF24), Color(0xFFEA580C))
    val Backup = SettingsIconSpec(Icons.Rounded.Backup, Color(0xFF34D399), Color(0xFF059669))
    val Restore = SettingsIconSpec(Icons.Rounded.Restore, Color(0xFFFBBF24), Color(0xFFD97706))
    val WebDav = SettingsIconSpec(Icons.Rounded.CloudQueue, Color(0xFF38BDF8), Color(0xFF0284C7))
    val S3 = SettingsIconSpec(Icons.Rounded.Storage, Color(0xFFFB923C), Color(0xFFEA580C))
    val AutoSync = SettingsIconSpec(Icons.Rounded.Autorenew, Color(0xFF4ADE80), Color(0xFF16A34A))
    val GeneralImport = SettingsIconSpec(Icons.Rounded.FolderOpen, Color(0xFF60A5FA), Color(0xFF2563EB))
    val ExportNotes = SettingsIconSpec(Icons.Rounded.FileDownload, Color(0xFF34D399), Color(0xFF0D9488))
    val Credentials = SettingsIconSpec(Icons.Rounded.Key, Color(0xFFFBBF24), Color(0xFFEA580C))
    val AutoUpdate = SettingsIconSpec(Icons.Rounded.SystemUpdate, Color(0xFF34D399), Color(0xFF0284C7))
    val DefaultSetting = SettingsIconSpec(Icons.Rounded.Settings, Color(0xFF60A5FA), Color(0xFF4F46E5))

    fun forRoute(route: String): SettingsIconSpec = when (route) {
        "settings/account" -> Account
        "settings/stats" -> Stats
        "settings/general" -> General
        "settings/editor" -> Editor
        "settings/boxes" -> Boxes
        "settings/tags" -> Tags
        "settings/attachments" -> Attachments
        "settings/clipper" -> Clipper
        "settings/imagehost" -> ImageHost
        "settings/sync" -> CloudSync
        "settings/importexport" -> ImportExport
        "settings/ecosystem" -> Ecosystem
        "settings/ai" -> Ai
        "settings/about" -> About
        else -> DefaultSetting
    }

    internal fun resolveSectionIconKey(title: String): String {
        val t = title.trim()
        return when {
            t.contains("主题") -> "theme"
            t.contains("日夜") -> "daynight"
            t.contains("存储") -> "storage"
            t.contains("字体大小") -> "fontsize"
            t.contains("字体") -> "font"
            t.contains("工具栏") -> "toolbar"
            t.contains("备份") -> "backup"
            t.contains("恢复") -> "restore"
            t.contains("WebDAV", ignoreCase = true) -> "webdav"
            t.contains("S3", ignoreCase = true) -> "s3"
            t.contains("自动") && t.contains("同步") -> "autosync"
            t.contains("历史") -> "history"
            t.contains("同步") -> "sync"
            t.contains("图床") -> "imagehost"
            t.contains("导出") -> "export"
            t.contains("文件") -> "file"
            t.contains("OCR", ignoreCase = true) -> "ocr"
            t.contains("提示词") -> "ai"
            t.contains("凭据") || t.contains("配置") || t.contains("参数") -> "credentials"
            t.contains("转录") || t.contains("Whisper", ignoreCase = true) || t.contains("语音") || t.contains("硅基") || t.contains("Groq", ignoreCase = true) -> "stt"
            t.contains("卡片盒") -> "boxes"
            else -> "default"
        }
    }

    fun forSectionTitle(title: String): SettingsIconSpec = when (resolveSectionIconKey(title)) {
        "theme" -> ThemeIcon
        "daynight" -> DayNight
        "storage" -> Storage
        "fontsize" -> FontSize
        "font" -> Font
        "toolbar" -> ToolbarOrder
        "backup" -> Backup
        "restore" -> Restore
        "webdav" -> WebDav
        "s3" -> S3
        "autosync" -> AutoSync
        "history" -> EcoHistory
        "sync" -> CloudSync
        "imagehost" -> ImageHost
        "export" -> ExportNotes
        "file" -> GeneralImport
        "ocr" -> Ocr
        "ai" -> Ai
        "credentials" -> Credentials
        "stt" -> SpeechToText
        "boxes" -> Boxes
        else -> DefaultSetting
    }
}

@Composable
fun SettingsColorIcon(
    spec: SettingsIconSpec,
    modifier: Modifier = Modifier,
    size: Dp = 32.dp,
    contentDescription: String? = null,
) {
    val surfaceColor = MaterialTheme.colorScheme.surface
    val isDark = surfaceColor.luminance() < 0.5f
    val uiStyle = LocalUiStyle.current
    val cornerRadius = when (uiStyle) {
        UiStyle.COUI -> size * 0.31f
        UiStyle.QMUI -> size * 0.22f
        else -> size * 0.28f
    }
    val shape = RoundedCornerShape(cornerRadius)

    val topColor = if (isDark) lerp(spec.startColor, surfaceColor, 0.16f) else spec.startColor
    val bottomColor = if (isDark) lerp(spec.endColor, surfaceColor, 0.10f) else spec.endColor
    val borderColor = if (isDark) {
        spec.startColor.copy(alpha = 0.42f)
    } else {
        Color.White.copy(alpha = 0.28f)
    }
    val fgTint = if (isDark) Color(0xFFF8FAFC) else Color.White

    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(
                brush = Brush.linearGradient(
                    colors = listOf(topColor, bottomColor),
                    start = Offset.Zero,
                    end = Offset(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY),
                ),
            )
            .border(width = 0.7.dp, color = borderColor, shape = shape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = spec.icon,
            contentDescription = contentDescription,
            tint = fgTint,
            modifier = Modifier.size(size * 0.58f),
        )
    }
}

@Composable
fun SettingsLogoIcon(
    @DrawableRes logoRes: Int,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    size: Dp = 32.dp,
) {
    val surfaceColor = MaterialTheme.colorScheme.surface
    val isDark = surfaceColor.luminance() < 0.5f
    val uiStyle = LocalUiStyle.current
    val cornerRadius = when (uiStyle) {
        UiStyle.COUI -> size * 0.31f
        UiStyle.QMUI -> size * 0.22f
        else -> size * 0.28f
    }
    val shape = RoundedCornerShape(cornerRadius)
    val backing = if (isDark) Color(0xFFF1F5F9) else Color.White

    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(backing)
            .border(
                width = 0.6.dp,
                color = MaterialTheme.colorScheme.outline.copy(alpha = if (isDark) 0.45f else 0.25f),
                shape = shape,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = painterResource(id = logoRes),
            contentDescription = contentDescription,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxSize()
                .clip(shape),
        )
    }
}
