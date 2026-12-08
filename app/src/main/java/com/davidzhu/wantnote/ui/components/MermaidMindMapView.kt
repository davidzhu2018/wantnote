package com.davidzhu.wantnote.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.max

data class MindMapNode(
    val text: String,
    val depth: Int,
    val children: List<MindMapNode> = emptyList(),
)

/**
 * 0.38.3：纯 Kotlin Mermaid mindmap 语法解析器（支持缩进树、root((...))、[...]、(...)、{{...}} 节点修饰符）。
 */
object MermaidMindMapParser {
    private fun cleanNodeLabel(raw: String): String {
        var s = raw.trim()
        s = s.replace(Regex("""^[-*+]\s+"""), "")
        s = s.replace(Regex("""^root\s*""", RegexOption.IGNORE_CASE), "")
        // 去除 Mermaid 节点形状包裹符号：((...)), (...), [...], {{...}}, ))...((
        val pairs = listOf(
            "((" to "))",
            "((" to ")",
            "))" to "((",
            "{{" to "}}",
            "[" to "]",
            "(" to ")",
            "{" to "}",
        )
        var changed = true
        while (changed) {
            changed = false
            for ((l, r) in pairs) {
                if (s.startsWith(l) && s.endsWith(r) && s.length > l.length + r.length) {
                    s = s.substring(l.length, s.length - r.length).trim()
                    changed = true
                    break
                }
            }
        }
        s = s.replace(Regex("""^["']|["']$"""), "").trim()
        return s
    }

    fun parse(rawMermaid: String): MindMapNode? {
        val rawLines = rawMermaid
            .replace("\t", "  ")
            .lines()
            .filter { line ->
                val t = line.trim()
                t.isNotEmpty() &&
                    !t.startsWith("%%") &&
                    !t.startsWith("```") &&
                    !t.equals("mindmap", ignoreCase = true) &&
                    !t.startsWith("::icon(") &&
                    !t.startsWith(":::")
            }
        if (rawLines.isEmpty()) return null

        class MutableNode(val text: String, val indent: Int, val children: MutableList<MutableNode> = mutableListOf())

        val roots = mutableListOf<MutableNode>()
        val stack = ArrayDeque<MutableNode>()
        for (line in rawLines) {
            val indent = line.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
            val label = cleanNodeLabel(line)
            if (label.isBlank()) continue
            val node = MutableNode(label, indent)
            while (stack.isNotEmpty() && stack.last().indent >= indent) {
                stack.removeLast()
            }
            if (stack.isEmpty()) {
                roots += node
            } else {
                stack.last().children += node
            }
            stack.addLast(node)
        }
        if (roots.isEmpty()) return null

        fun freeze(n: MutableNode, depth: Int): MindMapNode =
            MindMapNode(n.text, depth, n.children.map { freeze(it, depth + 1) })

        return if (roots.size == 1) {
            freeze(roots.first(), 0)
        } else {
            MindMapNode("思维脑图", 0, roots.map { freeze(it, 1) })
        }
    }
}

private val BRANCH_COLORS = listOf(
    Color(0xFF2563EB), // Blue
    Color(0xFF059669), // Emerald
    Color(0xFFD97706), // Amber
    Color(0xFF7C3AED), // Violet
    Color(0xFFE11D48), // Rose
    Color(0xFF0891B2), // Cyan
)

private data class PositionedNode(
    val node: MindMapNode,
    val xDp: Float,
    val yDp: Float,
    val widthDp: Float,
    val heightDp: Float,
    val branchColor: Color,
    val parent: PositionedNode? = null,
)

private fun layoutMindMap(root: MindMapNode, scale: Float): Triple<List<PositionedNode>, Float, Float> {
    val nodeH = 38f * scale
    val vGap = 14f * scale
    val hGap = 34f * scale
    val padX = 16f * scale
    val padY = 16f * scale

    fun estimateWidth(text: String, depth: Int): Float {
        val charUnit = (if (depth == 0) 15f else 13f) * scale
        val visualLen = text.sumOf { ch -> if (ch.code > 127) 1.0 else 0.58 }.toFloat()
        return (visualLen * charUnit + 28f * scale).coerceIn(76f * scale, 220f * scale)
    }

    val leafHeightMap = IdentityHashMap<MindMapNode, Float>()
    fun subtreeHeight(n: MindMapNode): Float {
        if (n.children.isEmpty()) {
            leafHeightMap[n] = nodeH
            return nodeH
        }
        val total = n.children.sumOf { subtreeHeight(it).toDouble() }.toFloat() + vGap * (n.children.size - 1)
        val h = max(nodeH, total)
        leafHeightMap[n] = h
        return h
    }

    val totalH = subtreeHeight(root)
    val placed = mutableListOf<PositionedNode>()
    var maxRight = 0f

    fun place(
        n: MindMapNode,
        x: Float,
        topY: Float,
        branchColor: Color,
        parent: PositionedNode?,
        branchIdx: Int,
    ) {
        val subH = leafHeightMap[n] ?: nodeH
        val w = estimateWidth(n.text, n.depth)
        val centerY = topY + subH / 2f
        val y = centerY - nodeH / 2f
        val myColor = if (n.depth == 1) BRANCH_COLORS[branchIdx % BRANCH_COLORS.size] else branchColor
        val pn = PositionedNode(n, x, y, w, nodeH, myColor, parent)
        placed += pn
        maxRight = max(maxRight, x + w)

        if (n.children.isNotEmpty()) {
            var cursorY = topY
            n.children.forEachIndexed { idx, child ->
                val ch = leafHeightMap[child] ?: nodeH
                place(child, x + w + hGap, cursorY, myColor, pn, if (n.depth == 0) idx else branchIdx)
                cursorY += ch + vGap
            }
        }
    }

    place(root, padX, padY, BRANCH_COLORS[0], null, 0)
    return Triple(placed, maxRight + padX, totalH + padY * 2f)
}

private class IdentityHashMap<K, V> : java.util.IdentityHashMap<K, V>()

/**
 * 0.38.3：离线原生 Compose Mermaid 思维导图渲染组件（支持缩放、横向滚动与 Mermaid 源码查看/复制）。
 */
@Composable
fun MermaidMindMapView(
    mermaidCode: String,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val parsedRoot = remember(mermaidCode) { MermaidMindMapParser.parse(mermaidCode) }
    var scale by remember { mutableFloatStateOf(1f) }
    var showSource by remember { mutableStateOf(false) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // 顶部快捷操作栏（缩放 + 源码切换）
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!showSource) {
                WantButton(onClick = { scale = (scale - 0.15f).coerceAtLeast(0.45f) }) { Text("缩小") }
                WantButton(onClick = { scale = (scale + 0.15f).coerceAtMost(2.5f) }) { Text("放大") }
                WantButton(onClick = { scale = 1f }) { Text("${(scale * 100).toInt()}%") }
            }
            WantButton(onClick = { showSource = !showSource }) {
                Text(if (showSource) "返回脑图" else "查看源码")
            }
            if (showSource) {
                WantButton(
                    onClick = {
                        val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                        cm?.setPrimaryClip(android.content.ClipData.newPlainText("Mermaid脑图", mermaidCode))
                    },
                ) { Text("复制源码") }
            }
        }

        if (showSource || parsedRoot == null) {
            SelectionContainer {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.78f))
                        .border(1.dp, MiuixTheme.colorScheme.outline.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
                        .padding(14.dp),
                ) {
                    Text(
                        text = mermaidCode.ifBlank { "（暂无 Mermaid 脑图代码）" },
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        } else {
            val (nodes, totalWDp, totalHDp) = remember(parsedRoot, scale) { layoutMindMap(parsedRoot, scale) }
            val density = LocalDensity.current
            val primaryColor = MaterialTheme.colorScheme.primary
            val onPrimary = MaterialTheme.colorScheme.onPrimary
            val surfaceColor = MiuixTheme.colorScheme.surface
            val onSurface = MaterialTheme.colorScheme.onSurface

            val hScrollState = rememberScrollState()
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.55f))
                    .border(1.dp, MiuixTheme.colorScheme.outline.copy(alpha = 0.3f), RoundedCornerShape(16.dp))
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            do {
                                val event = awaitPointerEvent()
                                val pressedCount = event.changes.count { it.pressed }
                                if (pressedCount >= 2) {
                                    val zoomChange = event.calculateZoom()
                                    val panChange = event.calculatePan()
                                    if (zoomChange != 1f) {
                                        scale = (scale * zoomChange).coerceIn(0.45f, 2.5f)
                                    }
                                    if (panChange.x != 0f) {
                                        hScrollState.dispatchRawDelta(-panChange.x)
                                    }
                                    event.changes.forEach { change ->
                                        if (change.positionChanged()) change.consume()
                                    }
                                }
                            } while (event.changes.any { it.pressed })
                        }
                    }
                    .horizontalScroll(hScrollState),
            ) {
                Box(
                    modifier = Modifier
                        .width(totalWDp.dp)
                        .height(totalHDp.dp),
                ) {
                    // 贝塞尔曲线连接线层
                    Canvas(modifier = Modifier.matchParentSize()) {
                        val strokePx = with(density) { (1.8f * scale).dp.toPx() }
                        for (pn in nodes) {
                            val parent = pn.parent ?: continue
                            val startX = with(density) { (parent.xDp + parent.widthDp).dp.toPx() }
                            val startY = with(density) { (parent.yDp + parent.heightDp / 2f).dp.toPx() }
                            val endX = with(density) { pn.xDp.dp.toPx() }
                            val endY = with(density) { (pn.yDp + pn.heightDp / 2f).dp.toPx() }
                            val midX = (startX + endX) / 2f
                            val path = Path().apply {
                                moveTo(startX, startY)
                                cubicTo(midX, startY, midX, endY, endX, endY)
                            }
                            drawPath(
                                path = path,
                                color = pn.branchColor.copy(alpha = 0.72f),
                                style = Stroke(width = strokePx),
                            )
                        }
                    }

                    // 节点胶囊层
                    for (pn in nodes) {
                        val isRoot = pn.node.depth == 0
                        val isLevel1 = pn.node.depth == 1
                        val bg = when {
                            isRoot -> primaryColor
                            isLevel1 -> pn.branchColor.copy(alpha = 0.14f)
                            else -> surfaceColor
                        }
                        val borderColor = when {
                            isRoot -> primaryColor
                            isLevel1 -> pn.branchColor.copy(alpha = 0.75f)
                            else -> pn.branchColor.copy(alpha = 0.35f)
                        }
                        val textColor = if (isRoot) onPrimary else onSurface

                        Box(
                            modifier = Modifier
                                .padding(start = pn.xDp.dp, top = pn.yDp.dp)
                                .width(pn.widthDp.dp)
                                .height(pn.heightDp.dp)
                                .clip(RoundedCornerShape(if (isRoot) 18.dp else 12.dp))
                                .background(bg)
                                .border(if (isLevel1) 1.4.dp else 1.dp, borderColor, RoundedCornerShape(if (isRoot) 18.dp else 12.dp))
                                .padding(horizontal = (10f * scale).dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = pn.node.text,
                                color = textColor,
                                fontSize = (if (isRoot) 14f else 12.5f).times(scale).sp,
                                fontWeight = if (isRoot || isLevel1) FontWeight.SemiBold else FontWeight.Normal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}
