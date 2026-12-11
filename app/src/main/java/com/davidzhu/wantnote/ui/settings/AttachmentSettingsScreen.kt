package com.davidzhu.wantnote.ui.settings

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaPlayer
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.davidzhu.wantnote.data.AppSettings
import com.davidzhu.wantnote.data.MediaStorage
import com.davidzhu.wantnote.sync.AutoCloudSyncStore
import com.davidzhu.wantnote.ui.LocalMedia
import com.davidzhu.wantnote.ui.LocalNotes
import com.davidzhu.wantnote.ui.LocalSettings
import com.davidzhu.wantnote.ui.components.FullscreenVideoPlayerDialog
import com.davidzhu.wantnote.ui.components.WantAlertDialog
import com.davidzhu.wantnote.ui.components.WantLinearProgressIndicator
import com.davidzhu.wantnote.ui.components.WantSwitch
import com.davidzhu.wantnote.ui.components.WantTab
import com.davidzhu.wantnote.ui.components.WantTabRow
import com.davidzhu.wantnote.ui.components.WantTextButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.basic.Text
import java.io.File
import java.util.Locale

private val TabLabels = listOf("文件", "图片", "音频", "视频")
private val TabKinds = listOf(
    MediaStorage.AttachmentKind.FILE,
    MediaStorage.AttachmentKind.IMAGE,
    MediaStorage.AttachmentKind.AUDIO,
    MediaStorage.AttachmentKind.VIDEO,
)

@Composable
fun AttachmentSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val settingsRepo = LocalSettings.current
    val notes = LocalNotes.current
    val media = LocalMedia.current
    val settings by settingsRepo.observe().collectAsStateWithLifecycle(initialValue = AppSettings.DEFAULT)
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    var tab by remember { mutableIntStateOf(0) }
    var items by remember { mutableStateOf(listOf<MediaStorage.StoredAttachment>()) }
    var confirmClear by remember { mutableStateOf(false) }
    var tick by remember { mutableIntStateOf(0) }
    var previewImageItem by remember { mutableStateOf<MediaStorage.StoredAttachment?>(null) }
    var playingVideoItem by remember { mutableStateOf<MediaStorage.StoredAttachment?>(null) }

    // 音频 Tab 内嵌播放器状态（同时仅播一条）
    var playingAudioPath by remember { mutableStateOf<String?>(null) }
    var audioIsPlaying by remember { mutableStateOf(false) }
    var audioPosMs by remember { mutableIntStateOf(0) }
    var audioDurMs by remember { mutableIntStateOf(0) }
    var audioPlayer by remember { mutableStateOf<MediaPlayer?>(null) }

    fun releaseAudioPlayer() {
        runCatching {
            audioPlayer?.stop()
            audioPlayer?.release()
        }
        audioPlayer = null
        playingAudioPath = null
        audioIsPlaying = false
        audioPosMs = 0
        audioDurMs = 0
    }

    DisposableEffect(Unit) {
        onDispose { releaseAudioPlayer() }
    }

    LaunchedEffect(audioIsPlaying, playingAudioPath) {
        while (audioIsPlaying && audioPlayer != null) {
            val mp = audioPlayer
            if (mp != null && runCatching { mp.isPlaying }.getOrDefault(false)) {
                audioPosMs = runCatching { mp.currentPosition }.getOrDefault(audioPosMs)
                if (audioDurMs <= 0) audioDurMs = runCatching { mp.duration }.getOrDefault(0)
            }
            delay(250)
        }
    }

    fun toggleAudioPlayback(item: MediaStorage.StoredAttachment) {
        if (playingAudioPath == item.relativePath && audioPlayer != null) {
            val mp = audioPlayer!!
            if (audioIsPlaying) {
                runCatching { mp.pause() }
                audioIsPlaying = false
            } else {
                runCatching {
                    mp.start()
                    audioIsPlaying = true
                }.onFailure {
                    scope.launch { snackbar.showSnackbar("播放失败：${it.message ?: "无法恢复播放"}") }
                }
            }
            return
        }
        releaseAudioPlayer()
        if (!item.file.exists()) {
            scope.launch { snackbar.showSnackbar("音频文件不存在") }
            return
        }
        runCatching {
            val mp = MediaPlayer().apply {
                setDataSource(item.file.absolutePath)
                prepare()
                setOnCompletionListener {
                    audioIsPlaying = false
                    audioPosMs = duration
                }
            }
            audioPlayer = mp
            playingAudioPath = item.relativePath
            audioDurMs = mp.duration.coerceAtLeast(0)
            audioPosMs = 0
            mp.start()
            audioIsPlaying = true
        }.onFailure {
            releaseAudioPlayer()
            scope.launch { snackbar.showSnackbar("无法播放音频，尝试用系统默认应用打开") }
            openAttachmentWithSystem(context, item.file) { msg -> scope.launch { snackbar.showSnackbar(msg) } }
        }
    }

    LaunchedEffect(tick, settings.profileAvatarPath) {
        val avatarPath = settings.profileAvatarPath
        val blocks = notes.getAllBlocks()
        val allNotes = notes.getAllNotes()
        val allBoxes = notes.getAllBoxes()
        val refs = mutableMapOf<String, MutableList<String>>()
        val protectedPatternPaths = mutableSetOf<String>()

        blocks.forEach { block ->
            val path = block.mediaPath
            if (path.isNotBlank()) {
                refs.getOrPut(path) { mutableListOf() }.add(block.noteId)
                val liveCompanion = com.davidzhu.wantnote.media.LivePhotoHelper.companionVideoPath(path)
                if (media.fileFor(liveCompanion).exists()) {
                    refs.getOrPut(liveCompanion) { mutableListOf() }.add(block.noteId)
                }
            }
            if (block.blockType == com.davidzhu.wantnote.data.BlockType.CODE &&
                com.davidzhu.wantnote.ui.components.PhotoGalleryCodec.isGalleryCodeBlock(block.text)
            ) {
                com.davidzhu.wantnote.ui.components.PhotoGalleryCodec.parseImagePaths(block.text).forEach { gPath ->
                    if (gPath.isNotBlank() && !media.isRemote(gPath)) {
                        refs.getOrPut(gPath) { mutableListOf() }.add(block.noteId)
                    }
                }
            }
        }
        val galleryBodyRegex = Regex("(?s)```gallery\\s*\\n(.*?)\\n```")
        allNotes.forEach { n ->
            galleryBodyRegex.findAll(n.body).forEach { m ->
                m.groupValues[1].lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.forEach { gPath ->
                    if (!media.isRemote(gPath)) {
                        refs.getOrPut(gPath) { mutableListOf() }.add(n.id)
                    }
                }
            }
            if (com.davidzhu.wantnote.ui.components.BoxPatternCatalog.isCustomImage(n.backgroundPattern)) {
                protectedPatternPaths += n.backgroundPattern.trim()
                refs.getOrPut(n.backgroundPattern.trim()) { mutableListOf() }.add(n.id)
            }
        }
        allBoxes.forEach { b ->
            if (com.davidzhu.wantnote.ui.components.BoxPatternCatalog.isCustomImage(b.backgroundPattern)) {
                protectedPatternPaths += b.backgroundPattern.trim()
            }
        }
        val listed = media.listMediaFiles().map { file ->
            val relative = media.relativePathOf(file)
            val noteIds = refs[relative]?.distinct().orEmpty()
            val isAvatar = MediaStorage.isAvatarProtected(relative, avatarPath) || relative in protectedPatternPaths
            MediaStorage.StoredAttachment(
                relativePath = relative,
                file = file,
                kind = MediaStorage.kindOf(relative),
                size = file.length(),
                referenced = noteIds.isNotEmpty() || isAvatar,
                noteIds = noteIds,
                protectedByProfile = isAvatar,
            )
        }
        val extra = refs.keys.filter { path -> listed.none { it.relativePath == path } }.map { path ->
            val file = media.fileFor(path)
            val isAvatar = MediaStorage.isAvatarProtected(path, avatarPath) || path in protectedPatternPaths
            MediaStorage.StoredAttachment(
                relativePath = path,
                file = file,
                kind = MediaStorage.kindOf(path),
                size = if (file.exists()) file.length() else 0L,
                referenced = true,
                noteIds = refs[path]?.distinct().orEmpty(),
                protectedByProfile = isAvatar,
            )
        }
        items = listed + extra
    }

    val kind = TabKinds[tab]
    val visible = items.filter { it.kind == kind }
    // 0.25.0：严格保护用户头像不被计入未引用附件、不被清理删除
    val unused = items.filter { !it.referenced && !it.protectedByProfile }

    SettingsSubScaffold(title = "附件管理", onBack = onBack, snackbar = snackbar) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    SettingsColorIcon(spec = SettingsIcons.CompressImage, size = 30.dp)
                    Column(modifier = Modifier.weight(1f)) {
                        Text("图片压缩", style = MaterialTheme.typography.titleMedium)
                        Text("开启后，从相册插入的图片会缩小并转成 JPEG。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    WantSwitch(
                        checked = settings.compressImages,
                        onCheckedChange = { checked ->
                            scope.launch { settingsRepo.update { it.copy(compressImages = checked) } }
                        },
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    SettingsColorIcon(spec = SettingsIcons.CompressVideo, size = 30.dp)
                    Column(modifier = Modifier.weight(1f)) {
                        Text("视频压缩", style = MaterialTheme.typography.titleMedium)
                        Text("开关会保存在本机。本包导入视频时仍按原文件保存（完整转码未接入）。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    WantSwitch(
                        checked = settings.compressVideos,
                        onCheckedChange = { checked ->
                            scope.launch { settingsRepo.update { it.copy(compressVideos = checked) } }
                        },
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                WantTextButton(
                    onClick = { confirmClear = true },
                    enabled = unused.isNotEmpty(),
                ) {
                    Text("清理未引用附件（${unused.size}）")
                }
            }

            WantTabRow(selectedTabIndex = tab) {
                TabLabels.forEachIndexed { index, label ->
                    WantTab(
                        selected = tab == index,
                        onClick = { tab = index },
                        text = { Text(label) },
                    )
                }
            }

            if (visible.isEmpty()) {
                Text(
                    "这一类还没有附件。",
                    modifier = Modifier.padding(16.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                when (kind) {
                    MediaStorage.AttachmentKind.FILE -> {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(visible, key = { it.relativePath }) { item ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                                        .clickable {
                                            openAttachmentWithSystem(context, item.file) { msg ->
                                                scope.launch { snackbar.showSnackbar(msg) }
                                            }
                                        }
                                        .padding(horizontal = 12.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(40.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(MaterialTheme.colorScheme.primaryContainer),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.Description,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(22.dp),
                                        )
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = item.file.name.ifBlank { item.relativePath },
                                            style = MaterialTheme.typography.bodyLarge,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = "${formatSize(item.size)} · ${referenceLabel(item)}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                                        contentDescription = "使用系统默认工具打开",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }

                    MediaStorage.AttachmentKind.IMAGE -> {
                        // 图片 Tab：不显示文件名，展示 3 列缩略图网格，点击查看大图
                        val rows = remember(visible) { visible.chunked(3) }
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(rows, key = { row -> row.joinToString("|") { it.relativePath } }) { rowItems ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    rowItems.forEach { item ->
                                        ImageThumbTile(
                                            item = item,
                                            media = media,
                                            onClick = { previewImageItem = item },
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                    repeat(3 - rowItems.size) {
                                        Spacer(modifier = Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }

                    MediaStorage.AttachmentKind.AUDIO -> {
                        // 音频 Tab：展示可视化音频缩略图卡片，点击直接播放/暂停，也可系统打开
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            items(visible, key = { it.relativePath }) { item ->
                                val isCurrent = playingAudioPath == item.relativePath
                                val isPlayingThis = isCurrent && audioIsPlaying
                                val progress = if (isCurrent && audioDurMs > 0) {
                                    (audioPosMs.toFloat() / audioDurMs.toFloat()).coerceIn(0f, 1f)
                                } else {
                                    0f
                                }
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                                        .border(
                                            width = if (isCurrent) 1.2.dp else 0.6.dp,
                                            color = if (isCurrent) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)
                                            },
                                            shape = RoundedCornerShape(14.dp),
                                        )
                                        .clickable { toggleAudioPlayback(item) }
                                        .padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        // 音频缩略图方块 + 播放/暂停按钮
                                        Box(
                                            modifier = Modifier
                                                .size(54.dp)
                                                .clip(RoundedCornerShape(12.dp))
                                                .background(MaterialTheme.colorScheme.primaryContainer),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(
                                                imageVector = if (isPlayingThis) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                                                contentDescription = if (isPlayingThis) "暂停播放" else "播放音频",
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(30.dp),
                                            )
                                        }
                                        Column(modifier = Modifier.weight(1f)) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Outlined.GraphicEq,
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.primary,
                                                    modifier = Modifier.size(15.dp),
                                                )
                                                Text(
                                                    text = item.file.extension.uppercase(Locale.ROOT).ifBlank { "AUDIO" } +
                                                        " 音频 · ${formatSize(item.size)}",
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    fontWeight = FontWeight.Medium,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                            Text(
                                                text = if (isCurrent && audioDurMs > 0) {
                                                    "${formatMs(audioPosMs)} / ${formatMs(audioDurMs)} · ${referenceLabel(item)}"
                                                } else {
                                                    "点击直接播放 · ${referenceLabel(item)}"
                                                },
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.padding(top = 2.dp),
                                            )
                                        }
                                        IconButton(
                                            onClick = {
                                                openAttachmentWithSystem(context, item.file) { msg ->
                                                    scope.launch { snackbar.showSnackbar(msg) }
                                                }
                                            },
                                        ) {
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                                                contentDescription = "用系统默认工具打开",
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                    }
                                    if (isCurrent) {
                                        WantLinearProgressIndicator(
                                            progress = { progress },
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    MediaStorage.AttachmentKind.VIDEO -> {
                        // 视频 Tab：展示 2 列首帧缩略图网格，点击直接播放
                        val rows = remember(visible) { visible.chunked(2) }
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            items(rows, key = { row -> row.joinToString("|") { it.relativePath } }) { rowItems ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    rowItems.forEach { item ->
                                        VideoThumbTile(
                                            item = item,
                                            media = media,
                                            onClick = {
                                                releaseAudioPlayer()
                                                playingVideoItem = item
                                            },
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                    if (rowItems.size == 1) {
                                        Spacer(modifier = Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // 图片大图预览弹窗
    previewImageItem?.let { item ->
        val fullBmp by produceState<Bitmap?>(initialValue = null, key1 = item.relativePath) {
            value = withContext(Dispatchers.IO) { media.decodePreview(item.relativePath, maxSide = 1440) }
        }
        WantAlertDialog(
            onDismissRequest = { previewImageItem = null },
            title = { Text(if (item.protectedByProfile) "用户头像" else "图片预览") },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val bmp = fullBmp
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "查看大图",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 360.dp)
                                .clip(RoundedCornerShape(10.dp)),
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(180.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("加载图片中…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Text(
                        text = "${formatSize(item.size)} · ${referenceLabel(item)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                WantTextButton(onClick = { previewImageItem = null }) { Text("关闭") }
            },
            dismissButton = {
                WantTextButton(
                    onClick = {
                        openAttachmentWithSystem(context, item.file) { msg ->
                            scope.launch { snackbar.showSnackbar(msg) }
                        }
                    },
                ) { Text("系统打开") }
            },
        )
    }

    // 0.25.5：附件管理点击视频默认全屏播放，支持横竖屏翻转
    playingVideoItem?.let { item ->
        FullscreenVideoPlayerDialog(
            file = item.file,
            onDismiss = { playingVideoItem = null },
        )
    }

    if (confirmClear) {
        WantAlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("清理未引用附件") },
            text = { Text("将删除 ${unused.size} 个没有任何笔记引用的文件（已自动保护用户头像），此操作不可撤销。") },
            confirmButton = {
                WantTextButton(
                    onClick = {
                        scope.launch {
                            var deleted = 0
                            unused.forEach { item ->
                                if (!item.protectedByProfile && media.deleteRelative(item.relativePath)) {
                                    deleted += 1
                                }
                            }
                            if (deleted > 0) {
                                AutoCloudSyncStore(context).setPendingRemoteOrphanCleanup(true)
                            }
                            confirmClear = false
                            tick += 1
                            snackbar.showSnackbar(
                                if (deleted > 0) "已清理 $deleted 个本地未引用附件，下次云同步将同步清理云端" else "没有可清理的未引用附件",
                            )
                        }
                    },
                ) { Text("删除") }
            },
            dismissButton = {
                WantTextButton(onClick = { confirmClear = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun ImageThumbTile(
    item: MediaStorage.StoredAttachment,
    media: MediaStorage,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val thumb by produceState<Bitmap?>(initialValue = null, key1 = item.relativePath) {
        value = withContext(Dispatchers.IO) { media.decodePreview(item.relativePath, maxSide = 360) }
    }
    Box(
        modifier = modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onClick),
    ) {
        val bmp = thumb
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "图片缩略图",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(
                imageVector = Icons.Outlined.Image,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.Center).size(28.dp),
            )
        }
        if (item.protectedByProfile || !item.referenced) {
            Text(
                text = if (item.protectedByProfile) "头像" else "未引用",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                color = Color.White,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(4.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color.Black.copy(alpha = 0.58f))
                    .padding(horizontal = 5.dp, vertical = 2.dp),
            )
        }
    }
}

@Composable
private fun VideoThumbTile(
    item: MediaStorage.StoredAttachment,
    media: MediaStorage,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val thumb by produceState<Bitmap?>(initialValue = null, key1 = item.relativePath) {
        value = withContext(Dispatchers.IO) { media.decodeVideoThumbnail(item.relativePath, maxSide = 480) }
    }
    Box(
        modifier = modifier
            .aspectRatio(16f / 10f)
            .clip(RoundedCornerShape(12.dp))
            .background(Color.Black.copy(alpha = 0.85f))
            .clickable(onClick = onClick),
    ) {
        val bmp = thumb
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "视频缩略图",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(
                imageVector = Icons.Outlined.Videocam,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.7f),
                modifier = Modifier.align(Alignment.Center).size(30.dp),
            )
        }
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .size(40.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.55f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Outlined.PlayArrow,
                contentDescription = "播放视频",
                tint = Color.White,
                modifier = Modifier.size(26.dp),
            )
        }
        Text(
            text = formatSize(item.size),
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
            color = Color.White,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(6.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(Color.Black.copy(alpha = 0.6f))
                .padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

private fun referenceLabel(item: MediaStorage.StoredAttachment): String {
    return when {
        item.protectedByProfile -> "用户头像（已保护）"
        item.referenced -> "已被 ${item.noteIds.size} 条笔记引用"
        else -> "未被任何笔记引用"
    }
}

private fun openAttachmentWithSystem(context: Context, file: File, onError: (String) -> Unit) {
    if (!file.exists()) {
        onError("文件不存在")
        return
    }
    runCatching {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val mime = guessMimeForFile(file.name)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(Intent.createChooser(intent, "选择应用打开"))
    }.onFailure {
        onError("无法调用系统应用打开此文件")
    }
}

private fun guessMimeForFile(fileName: String): String {
    return when (fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
        "pdf" -> "application/pdf"
        "md", "markdown", "txt" -> "text/plain"
        "doc" -> "application/msword"
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "mp3" -> "audio/mpeg"
        "wav" -> "audio/wav"
        "aac" -> "audio/aac"
        "m4a" -> "audio/mp4"
        "ogg", "opus" -> "audio/ogg"
        "flac" -> "audio/flac"
        "mp4", "m4v" -> "video/mp4"
        "webm" -> "video/webm"
        "mkv" -> "video/x-matroska"
        "mov" -> "video/quicktime"
        else -> "*/*"
    }
}

private fun formatSize(size: Long): String {
    if (size < 1024) return "$size B"
    val kb = size / 1024.0
    if (kb < 1024) return String.format("%.1f KB", kb)
    val mb = kb / 1024.0
    return String.format("%.1f MB", mb)
}

private fun formatMs(ms: Int): String {
    val totalSec = (ms / 1000).coerceAtLeast(0)
    return "%02d:%02d".format(totalSec / 60, totalSec % 60)
}
