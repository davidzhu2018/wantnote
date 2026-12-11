package com.davidzhu.wantnote.update

/**
 * 单条版本更新日志条目。
 */
data class ReleaseChangelog(
    val version: String,
    val date: String,
    val items: List<String>,
)

/**
 * 0.21.0：专门负责编写与维护版本更新日志的接口。
 * 每次打包前通过 [recordRelease]（或配套脚本 `scripts/write_changelog.py`）
 * 将本次修改以简短要点写入更新日志注册表。
 */
interface ChangelogWriter {
    fun recordRelease(version: String, date: String, items: List<String>): ReleaseChangelog
    fun allReleases(): List<ReleaseChangelog>
    fun formatMarkdown(entry: ReleaseChangelog): String
}

/**
 * 想记内置历史版本更新日志注册表（按版本号倒序排列）。
 * 配套命令行写入工具：`scripts/write_changelog.py`。
 */
object ChangelogRegistry : ChangelogWriter {

    private val dynamicEntries = ArrayList<ReleaseChangelog>()

    /** 静态打包内置的历代版本更新日志（最新在前）。 */
    val builtInEntries: List<ReleaseChangelog> = listOf(
        // CHANGELOG_ENTRIES_START
        ReleaseChangelog(
            version = "0.44.2",
            date = "2026-12-11",
            items = listOf(
                "设置页全面视觉升级：为一级设置页全部 14 项入口及所有二级、三级子设置项（AI 设置与 8 项 AI 能力开关、导入导出、剪藏管理 7 项开关、附件压缩开关、生态互联历史与桥接、关于自动更新及全部子页分组标题）配上语义匹配的全彩渐变圆角图标与官方平台彩色 Logo，并自动适配浅色/深色主题与不同 UI 风格圆角",
            ),
        ),
        ReleaseChangelog(
            version = "0.44.1",
            date = "2026-12-11",
            items = listOf(
                "生态互联页面升级：全部 31 个同步平台名称前新增官方 Logo 图标，已配置成功的平台新增绿色圆点与「已配置」状态标识（含分组已配置计数）",
                "生态互联页面支持直接拖拽排序：按住平台右侧拖拽手柄或长按卡片即可实时拖动调整「双向同步」与「单向同步」分组顺序并持久化保存，支持一键恢复默认排序",
                "修复 Linko 平台 OAuth 授权成功后获取不到标签和主题的问题：过滤写操作工具、并行调用全部只读标签/主题/概览工具、增强嵌套 JSON 与 Markdown/纯文本解析，并在专用工具返回为空时自动从远端笔记聚合主题与标签",
                "修复 EdgeEver 单向拉取提示拉取成功但新增 0 的问题：修复 Android JSONObject 将 JSON null 的 deletedAt 误解析为字符串「null」导致全部正常笔记被误判为已删除的缺陷，并兼容嵌套 data.memos 与 excerpt 字段",
            ),
        ),
        ReleaseChangelog(
            version = "0.44.0",
            date = "2026-12-11",
            items = listOf(
                "修复发送到 FlowUs 时外链图片显示「该类型块暂不支持Image」的问题：改用 FlowUs 官方块规范支持的内嵌块（type=embed）渲染公网图床图片，并在拉取同步时完整还原为 Markdown 图片语法，同时保留书签/超链接兜底",
                "彻底修复主页删除一条笔记后马上删除另一条发生闪退的问题：将主页笔记操作菜单与单条/批量删除确认重构为纯同窗口 Compose 浮层（消除连续删除时高频创建销毁独立 Dialog Window 与列表重组竞态），并增加删除乐观隐藏与 Toast 队列合并防冲突",
            ),
        ),
        ReleaseChangelog(
            version = "0.43.9",
            date = "2026-12-11",
            items = listOf(
                "生态互联新增 Linko（https://www.linko.study/mcp）Remote MCP 双向同步：支持 OAuth 2.1（DCR + PKCE）浏览器一键安全登录与自动续期、手动单向拉取、单向/双向同步规则、单笔记发送（发送菜单升级至 29 个平台）以及加入跨平台桥接平台池",
                "彻底修复发送到 FlowUs 仅创建空白子页面无正文的问题：增强 FlowUs 错误响应与空块结果识别，并在 MCP 代理层校验异常或回读为空时自动直连 FlowUs 官方 Blocks API（PATCH /v1/blocks/{id}/children）补写全部富文本格式与图片块",
            ),
        ),
        ReleaseChangelog(
            version = "0.43.8",
            date = "2026-12-11",
            items = listOf(
                "修复发送到 FlowUs 写入正文报 validation_error：默认按 FlowUs Blocks API 规范在每个块携带 object=\"block\" 与完整 6 字段 annotations（bold/italic/strikethrough/underline/code/color），并在首批写入失败时自动探测 object 与 data 块壳组合，确保全部标题、列表、富文本格式与图片块正常渲染且不再触发 Schema 校验失败",
            ),
        ),
        ReleaseChangelog(
            version = "0.43.7",
            date = "2026-12-11",
            items = listOf(
                "彻底修复发送到 FlowUs 时各类 Markdown 格式与图片未渲染的问题：新增行内富文本解析（加粗、斜体、删除线、行内代码、高亮、超链接）与完整块级转换（多级标题、无序/有序列表、待办、引用、围栏代码块、分隔线及各类图片语法），并改用二分隔离单块容错写入，彻底避免因单个块校验失败导致整批正文被降级为纯文本段落；图片块支持 external / url / embed / bookmark 多级自动适配",
            ),
        ),
        ReleaseChangelog(
            version = "0.43.6",
            date = "2026-12-11",
            items = listOf(
                "生态互联新增 EdgeEver（开源自托管知识库）双向同步：支持 Remote MCP 接入并可直接粘贴官方 mcpServers JSON 一键解析地址与 Bearer Token，支持笔记本扫描、手动单向拉取、创建双向同步规则、单笔记发送（发送菜单更新为 28 个平台），并已加入跨平台桥接平台池",
                "修复发送到 FlowUs 时正文中的图床链接图片未渲染的问题：将 Markdown 图片语法（![](https://...)）、HTML <img> 标签与独立图床直链解析为 FlowUs 原生 image 块（type=image, data.external.url，并支持直链回退），同时在推送前自动展开图集并上传本地图片至已配置图床",
            ),
        ),
        ReleaseChangelog(
            version = "0.43.5",
            date = "2026-12-11",
            items = listOf(
                "修复发送到 FlowUs 时 flowus_create_page 报 validation_error（required=[body]）：全面兼容 OpenAPI 风格 MCP 工具的顶层 body 请求体包裹结构，将 parent 与 properties.title 正确嵌套写入 body 对象内，不再误将请求体容器 body 判定为必填纯文本正文",
                "生态互联新增 Memos（自托管开源轻笔记）双向同步：支持填写服务器地址与 Access Token，兼容 Memos API v1（自动降级兼容 v0），支持标签扫描、手动单向拉取、创建双向同步规则、单笔记发送（发送菜单更新为 27 个平台），并已加入跨平台桥接平台池",
            ),
        ),
        ReleaseChangelog(
            version = "0.43.4",
            date = "2026-12-11",
            items = listOf(
                "修复发送到 FlowUs 时 flowus_append_block_children 写入正文失败报错：兼容嵌套 body.children 对象参数格式（不再误将 body 当成空对象或纯字符串），块写入工具优先传入 block_id，并自动轮试带/不带 object 字段的 FlowUs data 与 Notion paragraph 块结构；同时优化 MCP 错误信息解析，直接显示可读原因",
            ),
        ),
        ReleaseChangelog(
            version = "0.43.3",
            date = "2026-12-11",
            items = listOf(
                "彻底加固单删笔记链路防闪退：将单条删除从菜单内嵌子页拆回独立确认弹窗（与稳定的批量删除路径完全对齐），隔离 NoteDeleteTaskManager 状态订阅避免触发全局根节点高频重组，单删不再发送中间状态更新，弹窗容器去除 Miuix Surface 依赖，并在「设置 → 关于」新增最近崩溃日志查看与一键复制入口",
                "按 FlowUs 官方 Developer API 规范修复发送到 FlowUs 无内容与看不到子页面：parent 对象仅传 page_id（非必填时不附带多余 type），改为先建子页面再显式写入正文两步法并默认采用 FlowUs 原生 data 块结构，写入后支持自动回读校验并在块结构不匹配时自动切换重试",
            ),
        ),
        ReleaseChangelog(
            version = "0.43.2",
            date = "2026-12-10",
            items = listOf(
                "修复发送到 FlowUs 提示成功但远端无内容的问题：在用户选定页面下创建子页面时递归解析返回的真实页面 ID，不再静默吞掉正文写入异常，并支持分批写入与段落块自动降级重试；发送目标列表优先展示已扫描的授权页面",
                "重点修复多选删除最后一条笔记后闪退及单笔记删除偶发闪退：移除删除进度横幅的退出动画与 AGSL 着色器依赖，多选删除弹窗关闭与退出多选分帧执行，首页 Room 流增加 conflate + catch 保护，列表滚动加载监听改为稳定状态引用，并延后孤儿媒体磁盘清理避免与离场卡片竞争",
            ),
        ),
        ReleaseChangelog(
            version = "0.43.1",
            date = "2026-12-10",
            items = listOf(
                "修复单笔记发送到 FlowUs 时 flowus_create_page 触发 validation_error 参数校验报错：改为严格按 MCP 工具的 inputSchema 动态构造父页面、标题/属性与正文块结构，支持默认位置自动匹配已授权父页面并在必要时回退为先建页再追加正文",
                "修复发送到 FlowUs 弹窗内点击「刷新页面」时参数顺序错误的问题",
                "修正 FlowUs 配置界面指引文案为「创建应用插件」完整流程（开发者中心创建应用插件 → 复制应用插件密钥 → 页面右上角添加应用插件授权）",
            ),
        ),
        ReleaseChangelog(
            version = "0.43.0",
            date = "2026-12-10",
            items = listOf(
                "生态互联新增 FlowUs（息流）双向同步：采用官方 MCP + 密钥方式接入（https://mcp.flowus.cn/message?token=密钥），支持手动单向拉取到指定或新建卡片盒、自定义拉取/推送/双向同步规则，并同步加入跨平台桥接平台池与卡片长按「发送到 FlowUs」",
                "修正首页卡片长按「发送到…」菜单的平台数量文案，准确显示当前已支持的 26 个平台",
            ),
        ),
        ReleaseChangelog(
            version = "0.42.9",
            date = "2026-12-10",
            items = listOf(
                "生态互联新增 Seeds（与 Flomo 相同 Webhook API URL 协议）：支持按卡片盒单向推送（想记 → Seeds）、主页卡片长按「发送到 Seeds」及接入跨平台「桥接互联」平台池",
                "生态互联新增 CatNote（与 Flomo 相同 Webhook API URL 协议）：支持按卡片盒单向推送（想记 → CatNote）、主页卡片长按「发送到 CatNote」及接入跨平台「桥接互联」平台池",
            ),
        ),
        ReleaseChangelog(
            version = "0.42.8",
            date = "2026-12-10",
            items = listOf(
                "生态互联「桥接互联」平台池正式接入 Dinox 与写拉松 Writeathon，支持与其他任意平台建立单向或双向跨平台桥接规则",
                "Dinox 桥接支持选择「全部卡片盒」或指定卡片盒，写拉松桥接支持持久化并选择已加载空间，全链路自动去重防回环且不干扰原有单平台同步映射",
            ),
        ),
        ReleaseChangelog(
            version = "0.42.7",
            date = "2026-12-10",
            items = listOf(
                "紧急修复连续单条删除笔记（删完一条紧接着删第二条）闪退：将 WantAlertDialog 底层由条件渲染的 Miuix WindowDialog(show = true) 切换为稳定无状态的原生 Compose Dialog（保留一致的 Miuix 圆角卡片样式），彻底消除连续开关弹窗时的动画与 NavigationEventHandler 卸载竞态",
                "同步移除主页操作菜单弹窗中的嵌套 verticalScroll，并修复 NoteDeleteTaskManager 在连续单条删除排队时误触发顶部悬浮条瞬态闪烁的问题",
            ),
        ),
        ReleaseChangelog(
            version = "0.42.6",
            date = "2026-12-10",
            items = listOf(
                "修复腾讯文档与金山文档拉取到想记只有文字没有图片：新增通用 OOXML (.docx) 图文编解码器，腾讯文档拉取优先通过 manage.export_file 导出 .docx 提取内嵌图片并持久化到本地，金山文档在 read_file 无图时自动通过 download_file / wps.export 导出 .docx 或 html 模式还原图片",
                "升级含图（普通图片/图集）笔记推送到腾讯文档与话袋：腾讯文档新建含图笔记优先通过官方 manage.pre_import → COS PUT → manage.async_import 通道直接导入内嵌图片 .docx（并升级 upload_image 支持 Base64 二进制上传与 create_smartcanvas_by_mdx）；话袋扩展图片上传端点探测并补齐 html / markdown / content_type / pic_urls 等图片元数据",
                "彻底修复删除某些含图笔记后闪退（但删除已成功）：重构孤儿附件清理为精准 SQL COUNT(*) 查询（消除删除含图笔记时全表加载导致 CursorWindow/OOM 闪退），单条删除取消顶部全局悬浮条动画竞态，同步加固列表去重、底纹组件与 Bitmap 尺寸防崩溃保护",
            ),
        ),
        ReleaseChangelog(
            version = "0.42.5",
            date = "2026-12-10",
            items = listOf(
                "修复金山文档拉取到想记标题被转义为 \\# / \\#\\# 导致无法渲染：自动还原正文中的 Markdown 标题、列表、引用、分割线与加粗转义符号（保留代码块原样）",
                "网页剪藏全平台支持抓取发布者头像与昵称（覆盖微信公众号、小红书、知乎、抖音、视频号、X/Twitter、小宇宙、微博及通用网页），本地持久化头像并在朋友圈视图卡片顶部自动展示发布者头像和昵称",
                "修复发送到 Workflowy 选择非根目录节点时远端无法显示：过滤已完成（隐藏）节点、自动解析镜像节点 origin_id 并取消已完成父节点的完成状态、不再静默回退到根目录，同时弹窗打开时自动拉取最新节点列表",
            ),
        ),
        ReleaseChangelog(
            version = "0.42.4",
            date = "2026-12-10",
            items = listOf(
                "修复含无法显示图片的笔记删除闪退：将单笔记删除确认内联至同一操作菜单避免双弹窗切换竞态，延迟释放删除任务，并为 MediaStorage 图片解码、所有缩略图/正文图片组件及 NoteRepository 媒体扫描加装全链路防崩溃保护",
                "修复金山文档 MCP 连接成功但获取不到目录：从 258+ 工具中优先精准匹配官方 search_folders / list_my_files / list_files / search_files / read_file / create_file_with_content 工具并自动传入根目录 parent_id=0",
                "修复腾讯文档手动拉取新增 0：优先扫描个人云盘 manage.folder_list 与 manage.recent_online_file 并补齐 manage.search_file 及多工具读取回退，支持按 docs.qq.com 在线文档链接与数值型 pad_type 自动识别",
                "修复发送到 Workflowy 提示成功但远端无笔记：默认目标改为根目录（Home / parent_id=None），强制校验返回 item_id、Inbox 失败自动回退根目录，并展开图集与上传本地图片",
                "增强腾讯文档与话袋含图（普通图片/图集）推送：独立段落规范化图片语法，腾讯文档新增 MCP upload_image 转存与图片导入参数探测，话袋扩展多路图片上传端点探测与全量附件元数据字段",
            ),
        ),
        ReleaseChangelog(
            version = "0.42.3",
            date = "2026-12-10",
            items = listOf(
                "紧急修复单笔记删除与多选删除闪退：删除任务状态升级为原子更新并加装异常保护，优化删除确认弹窗与全局进度条动画时序，同时加固时间戳视图分组索引读取",
                "重新启用金山文档并升级为官方云端 MCP（Streamable HTTP）连接，同步恢复生态互联、桥接平台池与「发送到金山文档」入口，内置网页获取 Token 与官方接入指南超链接",
                "修复腾讯文档手动拉取获取不到笔记：放宽在线文档节点类型识别（兼容 wiki_file / 数值型 / 中文文档类型），修复 rawText 文本/链接文件解析，补充根目录回退与 search_space_file 的 pattern 参数探测",
                "全平台「手动拉取到想记」统一新增自定义卡片盒输入框：所有支持单向拉取的生态平台在想记卡片盒下拉框下方均支持直接输入任意新名称并自动创建卡片盒",
                "持续增强话袋图文同步：拉取端新增单条笔记详情接口探测、签名接口负缓存与 COS/OSS 节点扩展；推送端新增文件上传接口探测并补齐 file_list / attachments 图片元数据",
            ),
        ),
        ReleaseChangelog(
            version = "0.42.2",
            date = "2026-12-10",
            items = listOf(
                "修复含图集 gallery 的笔记发送到一木笔记只显示单个感叹号：展开图集与规范化远程图片时统一补齐非空描述 ![图片](url)，避免空描述 ![](url) 在一木笔记 Markdown 解析中折叠为单个感叹号",
                "修复一木笔记连接时无法获取文件夹：解除标签非空时跳过目录提取的限制，并发探测全部文件夹/笔记本查询工具并支持嵌套 folder 对象与 rawText 目录解析",
                "修复发送到话袋显示 Quill Delta JSON 源码：恢复以干净可读的 Markdown 文本与公网图片链接提交 upload-block / update-block，彻底消除源码展示",
                "增强话袋拉取图片解析：支持从笔记结构化附件原地匹配回填 styled-image 签名 URL，并扩展 imiaoban.com 与上海 OSS 节点探测",
            ),
        ),
        ReleaseChangelog(
            version = "0.42.1",
            date = "2026-12-10",
            items = listOf(
                "生态互联与桥接平台池中隐藏 OneNote、Google Keep 与金山文档入口，保持界面精简聚焦",
                "首页卡片长按「发送到」菜单同步隐藏 OneNote、Google Keep 与金山文档三个平台入口",
            ),
        ),
        ReleaseChangelog(
            version = "0.42.0",
            date = "2026-12-10",
            items = listOf(
                "修复含 gallery 图集组件的笔记发送到一木笔记及其他全部生态平台时显示为代码块源码：推送前自动提取图集代码块内的全部图片链接并展开为标准 Markdown 图片语法，全平台同步与单篇发送均已统一接入",
                "修复含图床链接的笔记发送到话袋时不显示图片：推送含公网图片的笔记到话袋时自动编码为 Quill Delta 富文本图片节点（Quill Delta image 节点）并附带 images/img_urls 字段，确保图片在话袋内正常展示",
                "修复从话袋拉取到想记的笔记图片显示 JSON 源码乱码：全面解析话袋 Quill 内嵌与纯文本中的 styled-image 富文本图片对象，自动通过 Open API 与 CDN 节点解析并下载图片到本地 MediaStorage，彻底消除乱码",
                "修复腾讯文档 MCP 连接成功但未获取到目录：修正 query_space_node 的 0 起始分页参数（num=0），并发兼容 manage.folder_list / query_space_node / query_space_list 多工具目录聚合与 rawText 兜底解析",
            ),
        ),
        ReleaseChangelog(
            version = "0.41.9",
            date = "2026-12-10",
            items = listOf(
                "腾讯文档生态互联全面切换为官方云端 MCP 协议（https://docs.qq.com/openapi/mcp）：支持直接粘贴个人 MCP Token 或完整 mcpServers JSON 配置片段一键连接，严格仅同步在线文档/智能文档（smartcanvas / doc），支持目录扫描、手动单向拉取、单向/双向同步规则与跨平台桥接",
                "OneNote、Google Keep、腾讯文档与金山文档配置页面全面新增「获取 Token」可点击超链接入口，点击即可跳转对应官方授权页或开发者控制台快速获取令牌",
            ),
        ),
        ReleaseChangelog(
            version = "0.41.8",
            date = "2026-12-10",
            items = listOf(
                "修复发送到一木笔记与话袋时图片无法显示：新增生态互联通用图片桥接器，推送前自动将笔记中的本地图片通过已配置图床上传为公网 HTTPS 链接并规范化 Markdown/HTML 图片语法，同时为话袋附带 images/img_urls 字段；若含本地图片且未配置图床，发送时给出明确提示",
                "修复一木笔记手动单向拉取未拉取到任何笔记：增强 MCP 响应解析，支持递归提取嵌套 JSON 数组与 Markdown/纯文本列表（rawText）中的笔记 ID 与全文，参数不兼容时自动降级重试，并信任服务端目录/标签过滤结果",
                "修复话袋手动单向拉取图片缺失：扩展解析 Quill Delta 嵌套图片对象及 images/files/attachments/children 等全部结构化图片字段，并自动附带 Referer 与鉴权头将远端图片下载持久化到本地 MediaStorage",
                "主页多选底部操作胶囊移除「发送到flomo」与「发送到Dinox」按钮，保持多选操作栏精简聚焦（单篇卡片长按菜单入口保留）",
            ),
        ),
        ReleaseChangelog(
            version = "0.41.7",
            date = "2026-12-10",
            items = listOf(
                "生态互联新增 OneNote（Microsoft Graph v1.0）双向同步：支持按分区手动单向拉取、HTML/Markdown 双向格式转换、创建单向/双向同步规则、接入跨平台桥接平台池与首页卡片长按「发送到 OneNote」",
                "生态互联新增 Google Keep（REST API v1）双向同步：支持文本记事与嵌套待办清单双向转换、手动单向拉取、创建同步规则、接入桥接平台池与首页卡片长按「发送到 Google Keep」",
                "生态互联新增腾讯文档（仅在线文档 doc）双向同步：严格过滤非在线文档品类（自动跳过表格/幻灯片/收集表/脑图/PDF），支持三元组 OpenAPI 鉴权、结构化文档与 Markdown 互转、同步规则及桥接平台池",
                "生态互联新增金山文档（仅在线文档/文字文档）双向同步：严格过滤表格/演示/PDF/表单，支持 .docx（OOXML）/ HTML 与 Markdown 双向格式转换、同步规则及桥接平台池",
            ),
        ),
        ReleaseChangelog(
            version = "0.41.6",
            date = "2026-12-10",
            items = listOf(
                "修复一木笔记拉取报错「没有给 noteIds」：严格按照官方 MCP 工具命名优先调用 note_recent / note_search 获取笔记列表，再按每批 10 篇传入 noteIds 调用 note_get 批量拉取全文，并兼容 tag_list / folder_list 层级目录与 note_create / note_update 写入",
                "生态互联新增「话袋（Huadai）」Open API 双向同步：配置页面内嵌话袋 API Key 获取超链接（https://ihuadai.cn/desktop/openai），支持按文件夹手动单向拉取、创建单向/双向同步规则、Quill Delta/Markdown 自动转换与后台全局进度 Toast",
                "将话袋正式加入跨平台「桥接互联」双向平台池与首页卡片长按「发送到话袋」快捷入口",
            ),
        ),
        ReleaseChangelog(
            version = "0.41.5",
            date = "2026-12-09",
            items = listOf(
                "彻底修复印象笔记拉取无格式、图片堆在末尾的问题：新增 EDAM Thrift 二进制协议直连 NoteStore.getNoteContent / getResourceByHash，直接拉取原始 ENML 富文本与原位图片（不再被 ai-chat-note 接口剥离标签），完整保留标题、粗斜体、列表、待办、表格与图片原有排版位置",
                "生态互联新增「一木笔记（Yimu Note）」云端 MCP 双向同步：支持粘贴 Bearer 令牌或 JSON/TOML 配置片段一键连接（默认 https://yimunote.com/mcp），支持手动单向拉取、创建单向/双向同步规则、后台全局进度 Toast 与同步历史记录",
                "将一木笔记正式加入跨平台「桥接互联」平台池与卡片长按「发送到一木笔记」快捷入口",
            ),
        ),
        ReleaseChangelog(
            version = "0.41.4",
            date = "2026-12-09",
            items = listOf(
                "升级印象笔记富文本转 Markdown 与图文混排引擎：同时注册元数据 bodyHash（兼容 Hex/Base64/字节数组）、实测字节 MD5 与资源 GUID，并对 <en-media>/<img> 原位匹配（含顺序兜底），确保图片保留在原文位置不再集中堆到底部，完整还原标题、分段、粗斜体、列表、待办与引用格式",
                "单条删除与主页多选批量删除全部升级为全局后台任务队列（NoteDeleteTaskManager），并在全局顶部悬浮 Toast 实时展示删除进度与完成提醒",
                "优化伴生笔记查询为按标记定向 SQL 检索（消除删除单条笔记时的全库读盘卡顿），并在提交多选删除时立即退出多选态与页面解耦，彻底修复笔记快删除完毕时的闪退问题",
            ),
        ),
        ReleaseChangelog(
            version = "0.41.3",
            date = "2026-12-09",
            items = listOf(
                "紧急修复主页多选笔记删除时闪退的问题：将批量删除进度回调统一切换至主线程并改为每批 10 篇分批事务提交，消除后台线程更新 Compose 状态与高频重组冲突",
                "修复主页只能加载前 50 篇笔记、继续上滑无法加载后续笔记的问题：分页扩容时保留已加载列表不再瞬间置空重建滚动容器，确保卡片/瀑布流/极简/时间戳/朋友圈五种视图均可流畅连续上滑加载全部笔记",
            ),
        ),
        ReleaseChangelog(
            version = "0.41.2",
            date = "2026-12-09",
            items = listOf(
                "彻底修复印象笔记拉取无图无格式：拉取笔记时始终优先请求 getNoteDetail 完整富文本与附件，自动解析转义 ENML/视觉大字号标题/段落空行，并支持通过印象笔记 Shard 资源地址与外链图床自动下载本地化图片",
                "突破印象笔记单文件夹 100 篇拉取上限：基于官方 startTime/endTime 时间窗口自动二分分页扫描并去重合并，完整拉取超过 100 篇的笔记本内容",
                "生态互联后台任务进度条升级为全局顶部悬浮 Toast（参考剪藏进度条样式），跨任意页面实时显示进度与阶段文案，任务完成/失败自动弹出全局 Toast 提醒",
                "修复主页长按多选笔记批量删除失败与卡顿问题：底层改用 Dispatchers.IO 单次索引批量删除并消除重复全表扫描，同时在主页顶部新增实时删除进度条",
            ),
        ),
        ReleaseChangelog(
            version = "0.41.1",
            date = "2026-12-09",
            items = listOf(
                "生态互联全平台同步任务升级为全局后台任务（支持手动单向拉取、单向/双向同步规则、单向/双向桥接规则与批量执行），离开页面不中断并在首页及各平台顶部实时展示进度条",
                "生态互联新增「同步任务与历史记录」页面，持久化记录每次任务的同步方向、同步内容、执行状态、结果统计、报错信息（支持一键复制）与耗时，支持按状态筛选与清空",
                "修复从印象笔记拉取的笔记只有纯文字、无图片和无格式的问题：拉取详情时开启附件资源与内容（includeResources/includeResourceContent），自动将 ENML/HTML 转换为完整 Markdown（标题/粗斜体/删除线/代码块/引用/列表/待办/表格/链接），并将 <en-media> 与 Base64/图床图片本地化保存与渲染",
            ),
        ),
        ReleaseChangelog(
            version = "0.41.0",
            date = "2026-12-09",
            items = listOf(
                "修复单笔记发送到 WPS笔记时报错 4008002105（content must be valid XML）：保护链接 URL 免受行内格式正则污染、按官方规范修正待办/列表 XML 属性（listLevel/checked=0|1）、过滤非法 XML 控制字符，并加入本地 XML 合法性预检与服务端 4008002105 自动纯段落降级重试",
                "修复印象笔记手动单向拉取失败、无法获取笔记的问题：按印象笔记官方 Skill v1.0.4 接口规范在所有请求体补充 source=skill，移除 searchNotesByFilter 未声明分页字段并以 includeContent=false 拉取列表后再逐篇拉取详情正文，且不再静默吞掉接口错误",
            ),
        ),
        ReleaseChangelog(
            version = "0.40.9",
            date = "2026-12-09",
            items = listOf(
                "修复闪念贝壳手动单向拉取新增 0 的问题：升级笔记列表解析器，全面兼容 Markdown 表格/列表/32 位十六进制 ID、代码块围栏 JSON 及嵌套对象，并自动拉取完整正文",
                "修复印象笔记手动单向拉取新增 0 的问题：完善 searchNotesByFilter 分页与按笔记本筛选多格式回退（notebookGuid / noteFilter / words），兼容多种返回数组与包裹字段",
                "修复含图床图片的笔记发送到 WPS笔记后显示源码的问题：自动拆分 Markdown/HTML 图床图片并调用云端 MCP 专用 insert_image 接口真正渲染图片块，同时支持粗体/斜体/链接/列表与 codeblock 语义排版",
            ),
        ),
        ReleaseChangelog(
            version = "0.40.8",
            date = "2026-12-09",
            items = listOf(
                "生态互联 Workflowy 配置页新增可点击的 API Key 申请超链接（https://workflowy.com/login/?next=/api-key/），点击直接跳转浏览器打开",
                "修复闪念笔记手动单向拉取报超时错误：提升请求超时至 120s 并加入瞬时超时自动重试，缩小单批拉取粒度并关闭冗余属性/OCR 载荷，同时展示分页检索与详情拉取实时进度",
                "修复 WPS笔记手动单向拉取提示新增 0 的问题：修正 get_notes_by_tag 必填参数名为 tag_id（优先使用缓存 tag_id 并支持分页续拉），适配 read_note pagination 分页与 intro 正文兜底，并兼容带 Markdown 代码围栏的 MCP JSON 返回",
            ),
        ),
        ReleaseChangelog(
            version = "0.40.7",
            date = "2026-12-09",
            items = listOf(
                "修复 WPS笔记云端 MCP 连接报 HTTP 415（Content-Type must be 'application/json'）：改用字节数组构造严格无 charset 后缀的 application/json 请求体",
                "修复生态互联闪念笔记配置页删除清空 HTTP 服务地址输入框时闪退的问题，并移除冗余的独立端口输入框（支持直接在地址中携带端口，未写端口时默认补全 31090）",
                "增强闪念笔记标签树解析与多级兜底：兼容包裹结构、数组结构、camelCase/别名字段及 parent_uuid 扁平树，并在 tag_tree 返回空时自动回退 tag_search 与近期笔记标签汇总",
            ),
        ),
        ReleaseChangelog(
            version = "0.40.6",
            date = "2026-12-09",
            items = listOf(
                "修复 WPS笔记云端 MCP 配置 API Key 后测试连接报 HTTP 401 的问题：移除与云端 X-API-Key 冲突的重复 Authorization Bearer 请求头（仅在 X-API-Key 401 时兼容回退 Bearer），完善 JSON/Header 粘贴清洗与服务端错误提示解析，并适配云端 MCP 2.0 标签与 cursor 分页接口",
                "恢复显示「闪念笔记（SnapNote）」入口：重新开放生态互联「双向同步」、「桥接互联」平台池以及卡片长按「发送到…（19 个平台）」中的闪念笔记选项",
            ),
        ),
        ReleaseChangelog(
            version = "0.40.5",
            date = "2026-12-09",
            items = listOf(
                "生态互联「双向同步」新增「WPS笔记」：采用云端 MCP 方案（ainote.kdocs.cn/mcp-svc/mcp），无需桌面客户端常驻即可验证连接、拉取标签、手动拉取与创建双向同步规则",
                "生态互联「双向同步」新增「有道云笔记」：接入有道官方 MCP over SSE 端点（open.mail.163.com），支持 API Key 验证、目录拉取、手动拉取与创建双向同步规则",
                "生态互联「单向同步」新增「Workflowy」：支持 API Key 连接、Targets 与顶层节点拉取及想记 → Workflowy 单向推送与去重更新",
                "「桥接互联」平台池与卡片长按「发送到…（18 个平台）」菜单同步接入 WPS笔记、有道云笔记与 Workflowy",
            ),
        ),
        ReleaseChangelog(
            version = "0.40.4",
            date = "2026-12-09",
            items = listOf(
                "因闪念笔记（SnapNote）与虎鲸笔记（Orca Note）MCP 服务目前仅支持本机访问、不支持局域网跨设备调用，暂时在「生态互联」、「桥接互联」与卡片长按「发送到…（15 个平台）」中隐藏这两个平台入口（底层实现保留，待后续官方支持局域网访问后可随时重新开放）",
            ),
        ),
        ReleaseChangelog(
            version = "0.40.3",
            date = "2026-12-09",
            items = listOf(
                "修复闪念贝壳刷新文件夹列表为空的问题，兼容解析 MCP structuredContent、嵌套 JSON 及 Markdown/文本格式文件夹响应",
                "修复 WantTextField 并排布局遮挡问题，优化闪念笔记与虎鲸笔记配置页：补齐显眼的 HTTP 服务地址、可选端口号与仓库 ID（repoId）全宽输入框，并实时预览最终请求地址",
                "修复虎鲸笔记 URL 构造与 Bearer 前缀处理，支持 IP、IP:端口 及完整 Streamable HTTP URL（自动兼容默认端口 18672）",
                "修复发送到缪斯记（Muses）选择「不指定空间（默认）」时仍误传默认空间导致提示空间不存在的问题",
            ),
        ),
        ReleaseChangelog(
            version = "0.40.2",
            date = "2026-12-09",
            items = listOf(
                "生态互联「双向同步」新增「虎鲸笔记（Orca Note）」：支持 MCP Streamable HTTP（默认端口 18672 + Bearer Token + repoId）连接、拉取标签、按标签手动拉取与创建自定义同步规则",
                "生态互联「单向同步」新增「缪斯记（Muses）」：支持按官方 Muses API 规范将想记笔记单向推送到指定空间（space）与标签，并支持自定义推送规则与去重",
                "「桥接互联」与卡片长按「发送到…」菜单（17 个平台）同步接入虎鲸笔记与缪斯记（Muses）",
                "设置菜单调整：原「数据管理」更名为「导入导出」，「生态互联」提升为独立一级设置菜单，与「导入导出」同级",
            ),
        ),
        ReleaseChangelog(
            version = "0.40.1",
            date = "2026-12-08",
            items = listOf(
                "修复印象笔记填入 Token 拉取文件夹时因接口返回成功码 code=8200 被误判报错的问题，兼容识别 0 / 200 / 8200 成功状态码",
                "生态互联「双向同步」新增「闪念笔记（SnapNote）」：支持本地/局域网 HTTP Data Source（端口 31090 + Bearer Token）连接、拉取标签树、手动拉取与创建自定义双向同步规则，并接入统一去重机制",
                "「桥接互联」与卡片长按「发送到…」菜单（15 个平台）同步接入闪念笔记（SnapNote），支持与其他平台互转与单篇推送",
            ),
        ),
        ReleaseChangelog(
            version = "0.40.0",
            date = "2026-12-09",
            items = listOf(
                "修复卡片长按「发送到闪念贝壳」未归档模式误传 UNFILED 哨兵值导致 folder id not found 报错",
                "修复卡片长按「发送到腾讯 IMA」默认笔记本误传 DEFAULT 哨兵值导致接口错误（code=310001 文件夹不存在）",
                "修复桥接互联（如得到大脑 → 腾讯 IMA）因空间哨兵值不匹配及已映射笔记被跳过导致同步为空的问题，自动补全源平台已同步笔记至中继盒并统一规范各平台哨兵值",
                "桥接规则新增「同步完自动删除中继卡片盒及盒内笔记」勾选项（默认勾选），清理时同步修剪临时映射，保持想记本地整洁且下次同步不重复",
            ),
        ),
        ReleaseChangelog(
            version = "0.39.3",
            date = "2026-12-08",
            items = listOf(
                "补全卡片长按「发送到…」菜单全部 14 个可写入生态平台（微信读书与 Readwise 除外）：新增发送到 Notion、Obsidian、Atomd、思源笔记、腾讯 IMA、印象笔记、闪念贝壳，支持目标目录/笔记本选择、本地图片附件随行导出与长按菜单滚动适配",
                "生态互联新增「桥接」分组 →「桥接互联」：支持创建、编辑、启停与执行跨平台桥接规则，通过想记中转卡片盒将任意 A 平台与 B 平台打通实现单向（A → B / B → A）或双向（A ↔ B）互通，全链路自动去重防回环",
            ),
        ),
        ReleaseChangelog(
            version = "0.39.2",
            date = "2026-12-08",
            items = listOf(
                "生态互联新增「印象笔记」双向同步：对接印象笔记官方 Skill 授权接口（S=s... Token，Keystore 加密存储），支持拉取笔记本、手动拉取与创建多条自定义双向同步规则（接入统一去重）",
                "生态互联新增「闪念贝壳」双向同步：对接闪念贝壳官方 Streamable HTTP MCP 与 OAuth 2.1 PKCE 授权（支持中国大陆与国际版区域、自动刷新 Token 及手动粘贴 Token），支持文件夹拉取与自定义双向同步规则（接入统一去重）",
            ),
        ),
        ReleaseChangelog(
            version = "0.39.1",
            date = "2026-12-08",
            items = listOf(
                "生态互联全面优化卡片盒与知识库/笔记本/专辑/目录选择体验：所有手动拉取页与同步规则弹窗统一改为紧凑下拉列表，告别平铺占屏",
                "所有单向与双向同步（Readwise、微信读书、Notion、写拉松、语雀、得到大脑、新枝、Obsidian、Atomd、思源笔记、腾讯 IMA）全面接入统一去重引擎，拉取与推送均自动识别重复内容或同名文档并避免重复创建",
                "Obsidian 与 Atomd 推送同步新增本地图片附件导出：自动将笔记引用的本地图片复制到目标仓库 attachments/ 目录（按文件名去重）并改写 Markdown 图片路径，双向拉取时自动还原本地引用",
            ),
        ),
        ReleaseChangelog(
            version = "0.39.0",
            date = "2026-12-08",
            items = listOf(
                "生态互联新增「腾讯 IMA」双向同步：支持配置 IMA OpenAPI 的 Client ID 与 API Key（本机 Keystore 加密保存），验证并拉取 IMA 笔记本列表",
                "支持自定义 IMA 同步规则（仅拉取 / 仅推送 / 双向同步）与按笔记本手动拉取，自动过滤伴生笔记并记录双向映射与冲突防覆盖",
            ),
        ),
        ReleaseChangelog(
            version = "0.38.9",
            date = "2026-12-08",
            items = listOf(
                "修复 Notion 同步中的图床图片链接无法渲染问题：自动将 Markdown 图片、HTML <img> 及裸图床链接转换为 Notion 原生 external image 图片块，支持图注与行内图文混排。",
                "生态互联新增「Atomd」本地仓库双向同步：采用与 Obsidian 相同的本地目录授权与 YAML Frontmatter 方案，支持子目录扫描与自定义双向同步规则。",
                "生态互联新增「思源笔记」双向同步：支持配置网络地址、端口号（默认 6806）、API token 及可选子笔记本路径，支持拉取笔记本、手动拉取与自定义双向同步规则。",
                "生态互联主页重新分组为「双向同步」与「单向同步」两个清晰分组，查找与配置更直观。",
            ),
        ),
        ReleaseChangelog(
            version = "0.38.8",
            date = "2026-12-08",
            items = listOf(
                "生态互联「新枝」升级为双向同步：参考语雀双向同步方案，新增自定义同步规则（支持单向拉取 / 单向推送 / 双向同步、按专辑与卡片盒映射、可选标签过滤与防重映射），并保留快速推送与手动拉取。",
                "生态互联新增「Notion」单向同步：支持绑定 Integration Token 与目标总页面，自动在总页面下按卡片盒创建子页面并在每个子页面内生成专属笔记数据库（标题、标签、卡片盒、创建/更新时间及 Markdown 正文块），支持增量更新。",
                "生态互联新增「Obsidian」双向同步：支持通过系统目录选择器关联手机本地 Obsidian 仓库，扫描仓库子目录并创建自定义拉取/推送/双向同步规则，自动通过 YAML Frontmatter 互通标签与防重映射。",
            ),
        ),
        ReleaseChangelog(
            version = "0.38.7",
            date = "2026-12-08",
            items = listOf(
                "生态互联新增「新枝」单向同步：支持粘贴 CLI AccessToken（Android Keystore 加密保存），校验账号并拉取新枝专辑列表，支持选择笔记范围与目标专辑单向同步到新枝（支持增量去重，再发一次只发新的）及样张预览。",
                "主页卡片菜单「发送到…」子菜单新增「发送到新枝」，支持弹出目标专辑选择器并将单篇笔记连同标签直接发送到指定新枝专辑。",
            ),
        ),
        ReleaseChangelog(
            version = "0.38.6",
            date = "2026-12-08",
            items = listOf(
                "笔记详情页「脑图」画布新增双指捏合缩放手势（支持 45%～250% 缩放与双指同步平移），并与顶部放大/缩小/重置按钮保持联动。",
                "笔记详情页中的「笔记」Tab 更名为「双链」，语义更清晰直观。",
            ),
        ),
        ReleaseChangelog(
            version = "0.38.5",
            date = "2026-12-08",
            items = listOf(
                "笔记详情页将「转录&笔记」拆分为「转录」与「笔记」两个独立 Tab：不含音视频且无历史转录的笔记自动隐藏「转录」Tab；「转录」Tab 格式化全文展示全部转录内容并支持手工编辑，「笔记」Tab 专注展示双链关联笔记。",
                "主页卡片列表自动隐藏所有伴生 Tab 笔记（转录、总结、脑图、洞察），同时完整保留数据库记录与 .md 文件，知识图谱中仍可查看原文与所有伴生笔记的双链关系。",
                "升级 AI 生成（总结、脑图、洞察）原材料策略：不含音视频的笔记以原文为原材料；含音视频的笔记优先以「转录」全文为原材料，无转录时自动回退使用原文。",
                "升级详情页多 Tab 导航栏为高对比度立体胶囊分段样式，选中态与未选中态层次分明。",
            ),
        ),
        ReleaseChangelog(
            version = "0.38.4",
            date = "2026-12-08",
            items = listOf(
                "修复开启图床后剪藏小宇宙音频、小红书视频时自动与手动语音转录提示「音频文件不存在或为空」的问题：自动转录复用刚上传的本地临时副本，手动转录支持自动拉取图床远程音视频文件并转录后自动清理缓存；同时自动转录结果直接保存为「转录&笔记」伴生双链 MD 笔记。",
                "新增冷启动按需后台迁移历史音视频笔记转录内容能力：仅在检测到历史笔记原文仍内嵌语音转录段落时触发，前台顶部展示实时迁移进度条，自动将转录段落剥离并迁移为「转录&笔记」Tab 下的双链 MD 笔记。",
                "笔记详情页升级为五 Tab 结构（原文 / 转录&笔记 / 总结 / 脑图 / 洞察），新增「洞察」Tab 沿用 AI 商业洞察提示词，支持居中「生成洞察」、多次编辑与底部「重新生成洞察」替换，并同步移除主页卡片长按菜单中的「AI 商业洞察」入口。",
            ),
        ),
        ReleaseChangelog(
            version = "0.38.3",
            date = "2026-12-08",
            items = listOf(
                "笔记详情页升级为四 Tab 结构（原文 / 转录&笔记 / 总结 / 脑图）：按需切换展示，默认展示原文，所有 Tab 内容均以独立双链 Markdown 文件持久化存储",
                "「转录&笔记」Tab 以列表集中展示语音/视频转录与所有双链笔记，支持点击进入详情多次编辑及一键新建关联笔记；「总结」Tab 支持 AI 生成摘要总结、二次编辑与重新生成替换；「脑图」Tab 支持 AI 梳理原文逻辑生成 Mermaid 脑图并离线原生渲染（支持缩放与源码查看/复制）与重新生成替换",
                "主页删除笔记时自动级联删除该原文关联的所有伴生 Tab MD 文件（转录/总结/脑图）及其所引用的未共享附件",
            ),
        ),
        ReleaseChangelog(
            version = "0.38.2",
            date = "2026-12-08",
            items = listOf(
                "修复剪藏微信小绿书时首张图片因原始链接为明文 http://mmbiz.qpic.cn 被拦截而未上传图床、导致首图无法渲染的问题：自动升级微信图片链接为 https:// 并增加下载失败重试",
                "主页卡片、瀑布流、极简、时间线与动态流全视图支持点击任意缩略图直接全屏查看大图，支持左右滑动切换同篇笔记全部图片与双击缩放",
            ),
        ),
        ReleaseChangelog(
            version = "0.38.1",
            date = "2026-12-07",
            items = listOf(
                "启用全新想记正式 Logo，全面替换 Android 桌面自适应图标（含全分辨率 mipmap 兼容图标）与「设置 → 关于」页面品牌图标",
            ),
        ),
        ReleaseChangelog(
            version = "0.38.0",
            date = "2026-12-07",
            items = listOf(
                "修复卡片、瀑布流、极简、时间线与动态流视图下置顶/星标图标与右上角「…」更多操作按钮重叠的问题，将置顶与星标图标统一调整至「…」按钮左侧",
                "新增首次启动新用户引导页（4 页滑动卡片：编辑器使用指南、AI 设置与生图/OCR、第三方云同步与图床备份、生态互联与全平台剪藏），支持右上角一键「跳过」，首次打开应用自动弹出且完成后不再重复弹出（设置 → 关于中可随时重新查看）",
            ),
        ),
        ReleaseChangelog(
            version = "0.37.9",
            date = "2026-12-07",
            items = listOf(
                "重构首页卡片操作弹窗为精简两级分类菜单（一级仅保留 7 项：编辑笔记、快捷标记…、外观与附件…、重新生成…、AI 工具…、发送到…、删除笔记），将 6 个外部发送平台、3 项重新生成、3 项 AI 工具等按功能收纳进二级子菜单，显著降低决策负担",
                "主页笔记卡片右上角新增显性「…」更多操作按钮（全视图通用），单击即可直接唤出操作弹窗，与长按手势保持一致",
            ),
        ),
        ReleaseChangelog(
            version = "0.37.8",
            date = "2026-12-07",
            items = listOf(
                "首页卡片长按菜单新增「发送到语雀」，弹出目标知识库选择器（支持实时刷新语雀知识库列表），一键将笔记发布为对应知识库文档",
                "首页卡片长按菜单新增「发送到得到大脑」，弹出目标知识库选择器（支持保存到全部笔记或任意自有知识库，自动过滤只读订阅知识库并附带笔记标签）",
            ),
        ),
        ReleaseChangelog(
            version = "0.37.7",
            date = "2026-12-07",
            items = listOf(
                "设置 → 生态互联新增「语雀」双向同步：支持 Token 验证与知识库列表拉取、手动从指定语雀知识库单向拉取到想记卡片盒，以及参考 Dinox 同步规则创建/编辑/启停/执行多条自定义拉取/推送/双向同步规则",
                "设置 → 生态互联新增「得到大脑（Get 笔记）」双向同步：支持 OpenAPI Key + Client ID 验证与我的/订阅知识库列表拉取、手动单向拉取到想记卡片盒，以及自定义拉取/推送/双向同步规则管理",
            ),
        ),
        ReleaseChangelog(
            version = "0.37.6",
            date = "2026-12-04",
            items = listOf(
                "设置 → 生态互联新增「inBox 笔记」API 配置（Keystore 加密存储，支持完整 API 地址或 Token），首页卡片长按弹窗新增「发送到 inBox 笔记」",
                "设置 → 生态互联新增「写拉松 Writeathon」集成配置与双向同步（支持集成 Token 自动验证获取用户 ID 与空间列表、目标卡片盒双向增量同步、429 限流退避），首页卡片长按弹窗新增「发送到写拉松 Writeathon」",
            ),
        ),
        ReleaseChangelog(
            version = "0.37.5",
            date = "2026-12-04",
            items = listOf(
                "网页剪藏新增对豆瓣（书影音条目/小组/长评/日记/广播）、知乎（专栏/回答/想法）、微信视频号（含 /sph/ 短链）与抖音（短链重定向、无水印视频及抖音图文）的完整支持",
                "修复 YouTube 剪藏无法下载视频的问题：新增 YouTube InnerTube 多客户端直链 MP4 解析与清晰度降级下载，并新增支持 YouTube Shorts 短视频剪藏",
            ),
        ),
        ReleaseChangelog(
            version = "0.37.4",
            date = "2026-12-04",
            items = listOf(
                "AI 生成插图与编辑器 AI 生图界面展示已通过连通性测试提供商的全部生图模型，支持一键切换",
                "硅基流动内置生图模型后两项替换为当前在架可用的 Tongyi-MAI/Z-Image-Turbo 与 OpenMOSS-Team/MOSS-Image，并自动适配 Qwen-Image 推荐分辨率",
                "统一 AI 生图弹窗底部按钮、笔记详情页 OCR 识别结果弹窗按钮，以及语音转录/OCR/生图设置页操作按钮为主题色样式，消除主题色与白色混排问题",
                "AI 生成插图新增「+ 自定义风格」功能，支持用户追加并管理多个自定义风格（自定义名称、提示词、宽高比与附加风格标签），生图时自动附带笔记正文",
            ),
        ),
        ReleaseChangelog(
            version = "0.37.3",
            date = "2026-12-04",
            items = listOf(
                "设置 → AI 设置 → AI 能力选择新增「语音转录」「OCR识别」「AI生图」三项独立开关（默认开启），关闭后在对应入口使用时明确提示用户前往开启",
                "语音转录提供商配置、OCR 方案设置、图像生成模型设置三项配置页均新增「保存并测试连通性」与「测试连通性」实时连通性校验与状态反馈",
                "AI 生图界面（卡片插图与编辑器生图）仅展示已通过连通性测试的提供商，隐藏未配置或未验证厂商",
                "AI 生成插图内置「日系漫画插图」与「通用风格」两套可选风格，无论选择哪种风格均自动将笔记完整文字内容作为提示词发给 AI",
            ),
        ),
        ReleaseChangelog(
            version = "0.37.2",
            date = "2026-12-03",
            items = listOf(
                "AI 设置新增「图像生成模型设置」，内置硅基流动、豆包（火山方舟）、千问/通义万相、智谱 CogView、OpenAI 及自定义兼容接口，仅需填入 API Key（本机 Keystore AES-256-GCM 加密存储），内置日系治愈手账插画默认提示词并附免责声明",
                "首页卡片长按菜单新增「AI 生成插图」，支持实时生成进度条、图片预览，以及「插入到文首」「插入到文尾」「保存到本地」「保存成笔记」「重新生成」「取消」六项快捷操作",
                "编辑器工具栏新增「AI生图」工具（同步支持拖拽排序），可自由设置提示词、图片比例、艺术风格并切换多个已配置生图厂商与模型，生成预览后支持「插入到文首」「插入到文尾」「插入到当前光标处」「保存成新笔记」「重新生成」「取消」",
                "编辑器多选模式操作栏新增「AI生图」入口，支持选中多段笔记文本一键带入提示词生成插图",
            ),
        ),
        ReleaseChangelog(
            version = "0.37.1",
            date = "2026-12-03",
            items = listOf(
                "修复编辑器打开 Markdown GamePad 时与输入法键盘同时弹出重叠的问题：打开 GamePad 时自动隐藏输入法，收起 GamePad 时自动唤回输入法",
                "修复「设置 → 编辑器设置 → 工具栏排序」拖拽只能移动一次的问题：改用 SnapshotStateList + 稳定 key + 连续位移循环，支持单次长拖跨多行连续调整顺序",
                "修复架构评审 P0 安全风险：关闭 AndroidManifest allowBackup、图床凭据接入 Keystore AES-256-GCM 加密存储、WebDAV 图床 Basic Auth 改为严格 URI 同源与路径边界校验（阻断相似域名与 @ 欺骗）、未加密本地备份 ZIP 与云同步 manifest 不再导出明文密钥/密码、补齐自定义字体与导出附件路径穿越防护",
                "修复架构评审 P1 同步与跨端护栏：新增空本地防误删云端增量上传保护、远端 AI Provider 合并保留本机已有 Key 与 BaseUrl、Windows 端上传保留 Android 清单字段并强制公网 HTTPS、latestLocalChangeAt 改为 SQL MAX() 查询且 deleteIfBlank 同步清理 FTS",
            ),
        ),
        ReleaseChangelog(
            version = "0.37.0",
            date = "2026-12-03",
            items = listOf(
                "修复图片裁剪界面「取消」「旋转 90°」等按钮在浅色主题下白底白字看不清的问题，统一改用高对比度深色胶囊按钮",
                "修复硅基流动 OCR 识别异常与重复指令输出问题：默认切换为 Qwen/Qwen2.5-VL-72B-Instruct，并对 DeepSeek-OCR 自动适配官方简洁提示词；新增 OCR 全程进度条与精准错误分类提示（Token 无效、余额不足、模型拒绝、模型不存在、网络超时、退化复读）",
                "升级笔记详情页图片 OCR 与编辑器 OCR 体验：识别过程展示实时进度条，详情页识别结果弹窗支持二次编辑修正并提供「插入到原文（图片下方）」「复制文字」「另存为新笔记」「退出」四个按钮",
                "新增「设置 → 编辑器设置 → 工具栏排序」：支持拖拽手柄与上下微调对全部编辑器工具栏按钮自定义排序并一键恢复默认",
                "编辑器工具栏新增 Markdown GamePad 交互手柄：左侧十字方向键支持光标移动、文本选区、行移动与缩进，右侧支持一键插入 Callout、代码块、数学公式、双链、表格与脚注，且光标进入表格时自动切换为表格行列/对齐控制面板",
            ),
        ),
        ReleaseChangelog(
            version = "0.36.9",
            date = "2026-12-03",
            items = listOf(
                "新增图片裁剪功能：内置交互式自由/比例（1:1、4:3、16:9、3:4）与 90° 旋转裁剪弹窗，上传头像与编辑器插入图片均支持裁剪或一键使用原图",
                "新增「设置 → AI 设置 → OCR 方案设置」：默认使用硅基流动 OCR 模型（DeepSeek-OCR），填入 API Key 即可使用，同时内置阿里云通义千问 VL、智谱 GLM-4V、OpenAI Vision、Google Gemini Vision 与自定义 OpenAI 兼容接口",
                "笔记详情页点击图片支持全屏双指缩放查看，右上角提供「裁剪」「OCR识别」「删除」「取消全屏」四个快捷按钮，识别结果支持一键复制或写入笔记",
                "编辑器工具栏新增「OCR」工具：选图并裁剪/原图后自动调用 OCR 识别，将图片与识别文字一并插入编辑器（图片在上，文字内容在下）",
            ),
        ),
        ReleaseChangelog(
            version = "0.36.8",
            date = "2026-12-03",
            items = listOf(
                "紧急修复 Dinox「卡片盒同步 → 新建规则」弹窗点击闪退问题（移除 WantAlertDialog 内多余的嵌套 verticalScroll）",
                "全链路统一字体大小默认选择「小」（含新装数据库初始化种子与默认配置回退）",
                "网页剪藏新增支持 YouTube（自动提取标题、频道、时长、封面、简介与字幕）与 X / Twitter（同时支持普通推文、长推文、引用推文、图片/视频以及 X Articles 长文章）",
            ),
        ),
        ReleaseChangelog(
            version = "0.36.7",
            date = "2026-12-02",
            items = listOf(
                "紧急修复「图床设置」点击切换独立图床类型时因弹窗内嵌套 verticalScroll 导致的闪退问题，并移除 Dong img 图床类型",
                "新增图床保护性约束：未配置可用图床（且未复用云同步 S3/WebDAV）时，笔记附件与剪藏图片/音频/视频仅允许选择「本地」存储并自动回退",
                "长按笔记卡片菜单「发送到 Dinox」新增本地附件检测：若当前笔记包含本地附件，弹出提示告知直接发送将导致图片无法显示，支持一键「转换为在线图床后再发送」或确认后直接发送",
            ),
        ),
        ReleaseChangelog(
            version = "0.36.6",
            date = "2026-12-02",
            items = listOf(
                "新增「设置 → 内容管理 → 图床设置」：支持 Dong img、GitHub、S3、码云(Gitee)、S.EE、阿里云 OSS、又拍云、七牛云、腾讯云 COS 及 WebDAV 共 10 种主流图床与测试上传",
                "支持分别配置「笔记里的附件」以及「剪藏里的图片、音频、视频」默认存储到本地或自动上传到图床",
                "主页长按笔记弹出菜单新增「附件来源」状态展示与切换器（本地 ↔ 图床），支持一键将单篇笔记的全部本地附件上传到图床并替换链接，或将图床附件下载到本地替换引用",
                "云同步设置页的 S3 与 WebDAV 配置区新增「作为图床使用」开关及可选自定义公开域名，勾选后可直接复用云同步凭据作为图床（WebDAV 直链支持本机自动鉴权预览）",
            ),
        ),
        ReleaseChangelog(
            version = "0.30.6",
            date = "2026-12-02",
            items = listOf(
                "修复删除笔记后云同步历史仅显示「变更 0 条笔记、0 个附件」且未删除云端对应附件的问题：SyncIncrementalPlanner 新增 deletedNoteCount 与 attachmentsToDelete/fontsToDelete 精确统计，S3 与 WebDAV 均接入远端文件删除，历史记录与提示如实展示删除笔记数与清理云端附件数",
                "修复在「附件管理」清理未引用附件后点主页云同步图标提示「云端已是最新」未同步清理云端孤儿附件的问题：清理未引用附件后自动标记待清理云端，S3 新增 ListObjectsV2 目录列举并与 WebDAV 统一在同步时比对并清理云端未引用附件",
            ),
        ),
        ReleaseChangelog(
            version = "0.30.5",
            date = "2026-12-02",
            items = listOf(
                "修复本机删除笔记后点击主页云同步图标提示「云端与本地已是最新」未上传的问题：deleteNote 删除笔记时同步写入 deleted_notes 删除墓碑，并将删除时间戳纳入本地变更检测（latestLocalChangeAt），删除后点主页同步可立即增量上传并同步到其他设备",
                "修复删除笔记后媒体附件遗留本地的问题：删除笔记时自动扫描该笔记及块内引用的图片、视频、音频、图库、自定义底纹及实况照片伴生文件，若不再被其他笔记/卡片盒/头像引用则安全清理本地孤儿附件",
            ),
        ),
        ReleaseChangelog(
            version = "0.30.4",
            date = "2026-12-02",
            items = listOf(
                "紧急修复 S3/WebDAV 大库（数千篇笔记）增量上传与下载时整包读取 manifest.json 触发 150MB+ OOM 内存溢出的问题：改用流式落盘 + 零依赖 StreamingJsonReader 逐条流式解析，增量上传比对时跳过 blocks 数组再省一半内存",
                "优化云端变更时间戳探测（fetchRemoteManifestTimestamp）：仅读取 manifest.json 前 4KB 头部字节即解析 exportedAt 并立即断开连接，避免每次点击主页云同步图标都整包下载数十 MB 清单",
            ),
        ),
        ReleaseChangelog(
            version = "0.30.3",
            date = "2026-12-02",
            items = listOf(
                "修复云同步「上传（增量）」在拉取远端 manifest.json 遇到限流或网络波动时被静默吞错误判为「云端为空」并触发全量上传的问题：仅 HTTP 404 才判定云端为空，403/429/503 自动退避重试，其余异常明确报错",
                "修复点击主页云同步图标或手动上传下载后页面切换触发 rememberCoroutineScope left the composition 导致同步中断报错的问题：云同步任务统一托管至应用级协程作用域（SupervisorJob），页面切换不中断且进度跨页面同步",
                "手动上传/下载成功后同步更新本地已知远端快照时间戳，避免刚手动上传完再点主页同步图标又重复全量下载",
                "补齐云同步快照对笔记与卡片盒 backgroundPattern 字段的序列化与反序列化，避免增量比对误判变更",
            ),
        ),
        ReleaseChangelog(
            version = "0.30.2",
            date = "2026-12-02",
            items = listOf(
                "P0 安全加固：默认全局禁止明文 HTTP（仅保留本机回环例外），公网 WebDAV 强制校验 HTTPS；新增 MediaStorage 规范化路径穿越校验防止远端清单越界读写",
                "P1 云同步一致性修复：附件上传与下载真正按 SHA-256 比对（修复同尺寸修改漏传）；新增统一媒体引用扫描器完整同步图集、自定义底纹、头像与实况伴生视频；补齐 NoteDao.updateColumns 遗漏的 reviewed 字段；设置写入加锁串行化并保护本地已配置 MCP 端点不被远端无条件覆盖；手动与自动云同步统一受互斥锁保护",
                "性能与体验优化：真正接通 SQLite FTS4 全文检索并自动维护/回填索引；NoteRepository 文件读写下沉至 IO 线程并按 noteId 加锁串行保存；修复增量同步比对 O(n×m) 热点",
            ),
        ),
        ReleaseChangelog(
            version = "0.30.1",
            date = "2026-12-01",
            items = listOf(
                "QMUI 风格支持全主题实时切换，选择 QMUI 时默认配套「蔚蓝」主题配色，并可随时切换至任意其他主题",
                "自定义 UI 风格全面升级可视化配置界面：新增顶部实时组件组合预览面板及卡片/按钮/顶底栏/弹窗/标签 5 大组件微缩图预览卡片",
                "推进 Windows 四段式桌面客户端 0.30.1 真实功能：支持 WebDAV 云同步配置与双向拉取/上传、卡片盒新建、标签筛选、日历归档与数据统计视图",
            ),
        ),
        ReleaseChangelog(
            version = "0.30.0",
            date = "2026-12-01",
            items = listOf(
                "UI 风格新增「QMUI」（参考 Tencent/QMUI_Android 清爽浅灰底、QMUI 品牌蓝与利落微圆角规范）",
                "UI 风格新增「自定义风格」（参考 awesome-github-android-ui），支持按卡片、按钮、顶底栏、弹窗与标签 5 大组件自由搭配样式并即时生效",
                "全局默认字体大小调整为「小（0.85x）」",
                "Windows 四段式桌面客户端 0.30.0 首次完成编译并产出 Windows x64 便携运行包",
            ),
        ),
        ReleaseChangelog(
            version = "0.29.4",
            date = "2026-12-01",
            items = listOf(
                "编辑器与阅读界面字号新增「超小」档位（0.72x 缩放），满足更紧凑高效的阅读与编辑排版需求",
                "正式启动 Windows 桌面端四段式界面开发（windows/ 模块）：实现顶栏浏览器式多标签、可一键缩小的左侧导航边栏、纯白卡片列表区域、分段切换正文编辑与悬浮工具区、以及可关闭的右侧属性与摘要边栏",
            ),
        ),
        ReleaseChangelog(
            version = "0.29.3",
            date = "2026-12-01",
            items = listOf(
                "新增 12 套浅色调多花样底纹样式（内置底纹扩充至 35 套）：青海波、麻叶纹、樱花信笺、古典欧花、水彩花环、金箔云母、竹叶清风、中式回纹、和纸胶带、蕾丝花边、星月夜笺、邮票齿孔",
                "搭建 Windows 桌面端基础架构（windows/ 独立 Compose Desktop 工程骨架、与 Android 互通的数据与云同步契约、Windows 目录规范及架构文档 docs/WINDOWS_ARCHITECTURE.md），为后续 Windows 版本迭代做好准备",
            ),
        ),
        ReleaseChangelog(
            version = "0.29.2",
            date = "2026-12-01",
            items = listOf(
                "修复 WebDAV 上传时提示服务器拒绝写入 manifest.json：修复目录列举正则导致重复全量传附件触发限流的问题，改用通用二进制 Content-Type 并增加无 Overwrite 头重试及先删后写兜底策略",
                "全面升级 WebDAV 与 S3 云同步为增量同步：手动上传/下载、首页同步图标与下拉刷新均先比对差异仅同步变更内容（仅云端或本地为空时自动全量同步），并新增「强制上传到云端」与「强制下载到本地」按钮",
                "修复剪贴板自动监听弹窗重复弹出问题：无论用户点击取消、后台剪藏、开始后台剪藏或忽略，同一链接均严格只弹一次",
            ),
        ),
        ReleaseChangelog(
            version = "0.29.1",
            date = "2026-12-01",
            items = listOf(
                "重点修复视频转录闪退问题：重写音频/视频音轨解码为全流式低内存落盘模式，不再将大视频文件整包读入内存，兼容 32-bit Float/8-bit/16-bit PCM 输出并补全异常兜底",
                "完善本地备份与恢复：同步备份与恢复全部云备份设置项（WebDAV/S3 接入地址、Keystore 加密密码/Secret Key、同步方式、定时自动同步与变更检测自动同步开关及周期）与剪藏设置",
                "剪藏管理新增「自动监听剪贴板链接」开关：检测到支持剪藏的链接时自动弹窗提示；点击取消/忽略或已剪藏过的链接均不再重复提示",
                "优化桌面 App Shortcuts 联动：当剪藏总开关关闭时，自动从长按桌面图标快捷菜单中移除「剪藏」入口",
            ),
        ),
        ReleaseChangelog(
            version = "0.29.0",
            date = "2026-12-01",
            items = listOf(
                "优化主页下拉刷新交互：移除下拉刷新时与右上角云同步图标同时出现的多余刷新转圈图标",
                "设置页「内容管理」新增「剪藏管理」：支持剪藏总开关（关闭后禁用剪藏、置灰子选项并隐藏长按加号悬浮菜单中的剪藏入口）、图片/视频/音频内容控制（默认全选）及音频/视频自动转录开关",
                "新增长按桌面图标 App Shortcuts 快捷菜单：支持一键直达「速记」「剪藏」「录音」",
                "重构网页剪藏为后台异步任务队列：提交链接即可关闭弹窗无需等待，前台顶部实时显示剪藏进度，支持小宇宙合集自动拆解为任务队列依次剪藏",
            ),
        ),
        ReleaseChangelog(
            version = "0.28.2",
            date = "2026-12-01",
            items = listOf(
                "编辑器多行选择操作栏改用双行紧凑布局，完整展示「全选」「取消全选」「复制」「删除」按钮，长按菜单同步补齐「取消全选」",
                "优化底纹样式设置弹窗顶部操作区，将「上传图片」与底纹快捷按钮改为精致紧凑的胶囊小按钮",
            ),
        ),
        ReleaseChangelog(
            version = "0.28.1",
            date = "2026-12-01",
            items = listOf(
                "云同步新增「同步历史记录」：记录每次同步的开始时间、同步方向、内容统计、同步结果与耗时，支持查看全部与清空",
                "首页点击云同步图标及下拉刷新时增加实时同步过程提示与百分比进度条",
                "修复首页长按「重新生成标题」「重新生成标签」在原笔记已有内容时仍被拦截提示未自动生成的问题，现强制调用 AI 重新生成覆盖",
                "修复编辑器空行按删除键光标跳到下一行的问题，现准确跳回上一行末尾；编辑器新增多行选择模式，支持长按多行进行复制与批量删除",
            ),
        ),
        ReleaseChangelog(
            version = "0.28.0",
            date = "2026-11-30",
            items = listOf(
                "紧急修复本地备份 OOM 崩溃：notes.json 与 blocks.json 等全部表数据改用流式逐条写入 ZIP，避免大笔记库一次性分配数十 MB 内存导致 Failed to allocate 崩溃",
                "彻底修复 WebDAV 上传报 HTTP 403 问题：缓存目录校验避免重复 PROPFIND 触发限流，改回零拷贝流式文件上传，并通过单次 Depth:1 列表实现增量跳过远端已有附件及单文件 403 容错",
            ),
        ),
        ReleaseChangelog(
            version = "0.27.4",
            date = "2026-11-30",
            items = listOf(
                "紧急修复 WebDAV 云同步上传报 HTTP 403 的问题：创建目录前先 PROPFIND 查重避免已有目录 MKCOL 返回 403，对含中文/空格的附件路径做 RFC 3986 编码，上传自动确保父目录存在、携带 Overwrite: T 并对 403/423/429 自动重试",
            ),
        ),
        ReleaseChangelog(
            version = "0.27.3",
            date = "2026-11-30",
            items = listOf(
                "修复长按笔记卡片设置底纹样式未持久化生效的问题（NoteDao 补齐 backgroundPattern 列更新与直接更新语句），并补齐极简视图底纹渲染，同时消除弹窗内网格嵌套滚动冲突",
            ),
        ),
        ReleaseChangelog(
            version = "0.27.2",
            date = "2026-11-30",
            items = listOf(
                "长按笔记卡片弹出菜单新增「设置底纹样式」，支持单篇笔记独立设置底纹或强制无底纹，不受所属卡片盒底纹约束",
                "内置底纹新增「压纹纸」「羊皮纸」「木纹纸」共 23 款，并优化前 20 款底纹：保留四周轮廓装饰，去除中间点与线，改为极淡单色微纹理",
                "附件管理统计未引用文件时自动保护 Gallery 照片图集图片、自定义底纹图片与实况伴生视频，防止清理未引用附件时被误删",
            ),
        ),
        ReleaseChangelog(
            version = "0.27.1",
            date = "2026-11-30",
            items = listOf(
                "紧急修复笔记详情页因外层底纹容器括号提前闭合导致标题、标签与正文段落错位倒序的问题，恢复正常自上而下阅读排版",
            ),
        ),
        ReleaseChangelog(
            version = "0.27.0",
            date = "2026-11-30",
            items = listOf(
                "优化网页剪藏来源链接展示：不再呈现冗长链接源码，改为带下划线的平台名称超链接（如「小红书」「微信公众号」等），点击即可跳转原平台",
                "回顾页面默认背景色调整为「跟随主题」",
                "新增卡片盒底纹设置功能：内置 20 款淡色调底纹并支持用户上传自定义底纹图片；所属笔记在主页 5 种视图、搜索页、详情页和编辑器中均自动展示底纹，并采用四周轮廓优先的自适应裁剪算法适配不同尺寸卡片",
                "优化笔记卡片长按菜单：改名为「重新生成标题」「重新生成标签」「重新分配卡片盒」，无论笔记原字段是否为空均调用 AI 重新生成",
            ),
        ),
        ReleaseChangelog(
            version = "0.26.4",
            date = "2026-11-30",
            items = listOf(
                "修复小绿书多图剪藏因数组内嵌套方括号导致截取失败、进而触发全局匹配变成 21 张图（首图重复+带水印图混入）的问题，确保 10 张图严格去重为 10 张无水印原图",
                "升级小红书多图去水印逻辑：去重后优先尝试下载无水印直链（去除 wlteh 水印样式 / sns-img-bd 原图），彻底剔除图片中间带“小红书”三字的水印版本",
            ),
        ),
        ReleaseChangelog(
            version = "0.26.3",
            date = "2026-11-30",
            items = listOf(
                "彻底重构小绿书与小红书多图去重及去水印逻辑：小绿书按大括号深度仅提取顶层无水印主图（跳过多层嵌套 watermark_info 水印图），小红书优先剔除含 wlteh/watermark 标识的水印副本，每张图仅保留 1 份无水印原图",
            ),
        ),
        ReleaseChangelog(
            version = "0.26.2",
            date = "2026-11-30",
            items = listOf(
                "修复小红书多图去水印逻辑反置的问题：删除带小红书水印的 nd_prv 副本，仅保留无水印原图（nd_dft）放入 Gallery 组件",
                "优化实况照片（Live Photo）选择与解析：改用系统相册原图直选并支持全字节扫描视频 ftyp 盒（兼容 VIVO 等机型大间距私有头部），长按实况图可原地播放",
            ),
        ),
        ReleaseChangelog(
            version = "0.26.1",
            date = "2026-11-30",
            items = listOf(
                "修复小红书与小绿书多图剪藏每张图片重复出现带水印与无水印两份的问题，自动去重并仅保留无水印图片放入 Gallery 组件",
                "编辑器新增「实况」Live Photo 上传入口，支持解析与渲染实况照片（显示 LIVE 标识），长按图片即可原地播放动态画面",
            ),
        ),
        ReleaseChangelog(
            version = "0.26.0",
            date = "2026-11-30",
            items = listOf(
                "照片图集 SVG 组件支持点击全屏最大化查看，全屏下支持左右滑动切换图片并同步页码",
                "剪藏音频或视频时自动将音视频置顶到笔记正文最上方，便于直接播放与转录",
                "包含 0.25.8 照片图集置顶展示及五视图（朋友圈/时间戳/卡片/瀑布流九宫格，极简视图首图）适配",
            ),
        ),
        ReleaseChangelog(
            version = "0.25.8",
            date = "2026-11-30",
            items = listOf(
                "照片图集 SVG 滑动组件置顶展示在整篇笔记的最上方（新剪藏自动置顶，历史含图集笔记预览亦自动置顶）",
                "含照片图集的笔记在朋友圈、时间戳、卡片、瀑布流 4 种视图下自动以九宫格形式展示图集图片，在极简视图下展示首图缩略图",
            ),
        ),
        ReleaseChangelog(
            version = "0.25.7",
            date = "2026-11-30",
            items = listOf(
                "修复小绿书和小红书多图剪藏后照片图集 SVG 组件未生效、图片未渲染的问题（MarkdownCodec 完整保留 gallery 代码块，图集内图片自适应完整显示）",
                "修复搜索界面在朋友圈视图下无法显示用户头像和昵称的问题",
            ),
        ),
        ReleaseChangelog(
            version = "0.25.6",
            date = "2026-11-30",
            items = listOf(
                "剪藏小红书多图文章（xiaohongshu.com / xhslink.com）自动采用照片图集 SVG 风格滑动组件，支持左右滑动切换图片",
            ),
        ),
        ReleaseChangelog(
            version = "0.25.5",
            date = "2026-11-30",
            items = listOf(
                "笔记内视频播放支持全屏（最大化）与横竖屏翻转，附件管理视频点击默认全屏播放并支持横竖屏翻转",
                "主页 5 种视图（卡片、瀑布流、极简、时间轴、朋友圈）全面支持视频与音频缩略图外露",
                "剪藏小绿书（微信图文贴图）采用照片图集 SVG 风格滑动组件，支持左右滑动切换图片",
                "云同步新增「自动云同步」：定时自动同步与变更检测自动同步（本地更新自动上传、云端更新自动下载）可独立开关并存",
                "主页新增下拉刷新：同步检测云端变更并触发云同步，同时检查新版本并弹出更新弹窗；右上角新增旋转云同步动态图标（下拉刷新与定时/自动同步时实时旋转）",
            ),
        ),
        ReleaseChangelog(
            version = "0.25.4",
            date = "2026-11-30",
            items = listOf(
                "设置页子菜单重构为 5 组独立圆角卡片分组：账号与概览（账号管理、数据统计）、外观与编辑（通用设置、编辑器设置）、内容管理（卡片盒管理、标签管理、附件管理）、数据与智能（备份与同步、数据管理、AI设置）、其他（关于）。",
            ),
        ),
        ReleaseChangelog(
            version = "0.25.3",
            date = "2026-11-30",
            items = listOf(
                "笔记内的视频（含剪藏与本地导入视频）升级为内嵌视频播放器（支持首帧缩略图与笔记内直接播放/暂停/进度拖动），不再跳转系统播放器。",
                "视频播放器旁的转录按钮名称统一改为「视频转录」。",
            ),
        ),
        ReleaseChangelog(
            version = "0.25.2",
            date = "2026-11-30",
            items = listOf(
                "遇到微信视频号链接（如 https://weixin.qq.com/sph/...）时直接拦截并提示「暂不支持剪藏微信视频号链接」。",
                "优化小红书视频剪藏：支持解码 \\u002F 转义、提取无水印 originVideoKey、masterUrl（兼容无 .mp4 后缀直链）及 backupUrls 备用地址，自动依次尝试下载直到成功。",
                "修复小宇宙播客正文出现 \\u003c / \\u003e 乱码的问题：完整解码 Next.js JSON 中的全部 Unicode 转义并将时间戳锚点格式化为加粗时间戳（如 **23:00** | 段落描述）。",
            ),
        ),
        ReleaseChangelog(
            version = "0.25.1",
            date = "2026-11-30",
            items = listOf(
                "修复微信公众号语音剪藏失败问题：同时解析跨行 <mpvoice>/<mp-common-mpaudio> 标签与 JS voice_in_appmsg 中的 voice_encode_fileid，并通过流式下载将语音落盘内嵌。",
                "新增支持小宇宙播客音频与微信视频号视频剪藏，并为视频卡片新增手动「语音转录」按钮；转录时若服务商为硅基流动会提示单个音频最长支持 1 小时，阿里云 NLS 则支持自动分片、不受 1 小时时长限制。",
                "新增已剪藏链接历史记录：进入剪藏界面时自动过滤已剪藏过的剪贴板链接，不再重复弹出提醒。",
            ),
        ),
        ReleaseChangelog(
            version = "0.25.0",
            date = "2026-11-30",
            items = listOf(
                "多平台网页剪藏全面升级：支持微信公众号文章与贴图（小绿书）、小红书、知乎、微博、今日头条、百度百家号、搜狐、酷安、豆瓣、少数派（自动携带对应防盗链 Referer 抓取图片），并支持自动抓取网页中的音频（含微信语音）与视频附件。",
                "附件管理页面升级为 4 个 Tab（文件、图片、音频、视频）：每个文件均支持调用系统默认工具打开；图片 Tab 不再显示文件名，改为缩略图网格并支持点击查看大图；音频与视频 Tab 展示缩略图卡片并支持点击直接播放。",
                "附件管理「清理未引用附件」新增用户头像保护：不再将用户上传的头像统计为未引用文件，清理时绝不误删头像。",
            ),
        ),
        ReleaseChangelog(
            version = "0.24.4",
            date = "2026-11-30",
            items = listOf(
                "语音转录新增 2 套免费方案：硅基流动 SiliconFlow（FunAudioLLM/SenseVoiceSmall，免费、国内直连）与 Groq Whisper（whisper-large-v3-turbo，免费层每日 2,000 次），并在配置页顶部内置 Notion 配置说明超链接。",
                "修复阿里云 NLS 报错 40000010（FREE_TRIAL_EXPIRED）：遇到 40000010 时自动跨上海/北京/深圳地域网关探测回退，并将「测试连接」升级为真实探测一句话识别权限，避免只测 Token 通过但实际转录报错。",
                "主页筛选下拉菜单与搜索页同步新增 3 个媒体筛选维度：含图片的笔记、含音频的笔记、含视频的笔记。",
            ),
        ),
        ReleaseChangelog(
            version = "0.24.2",
            date = "2026-11-30",
            items = listOf(
                "剪藏弹窗中的目标卡片盒选择改为下拉列表样式（默认「剪藏」，不存在时自动新建）。",
                "语音转录完成后自动清除占位提示并将转录文本直接追加写入当前笔记正文。",
                "录音弹窗新增 24 段实时音频频谱跳动动画，随麦克风音量实时响应。",
                "修复剪藏微信公众号文章（mp.weixin.qq.com）抓不到图片的问题：支持解析 #js_content 与 data-src 懒加载图片，并携带 Referer 自动下载保存为本机媒体附件。",
            ),
        ),
        ReleaseChangelog(
            version = "0.24.1",
            date = "2026-11-30",
            items = listOf(
                "重做长按主页底部「+」号快捷菜单：改为悬浮在底部胶囊上方的 4 按钮横向图标栏（速记/笔、录音/麦克风、剪藏/剪刀、上传文件/上传按钮），弹出时底部胶囊保持显示。",
                "彻底修复阿里云 NLS 语音转录报 HTTP 400 的问题：录音升级为标准 16kHz 单声道 WAV，并在转录前将所有音频（WAV/MP3/AAC/M4A 等）端侧统一解码重采样为 16kHz 16-bit 单声道 PCM 且按 50 秒自动分片发送。",
                "修复点击「剪藏」时因弹窗内嵌套 verticalScroll 导致的立即闪退问题。",
            ),
        ),
        ReleaseChangelog(
            version = "0.24.0",
            date = "2026-11-30",
            items = listOf(
                "长按主页底部「+」号新增快捷菜单：速记、录音、剪藏、上传本地文件（短按保持原有速记创建）。",
                "新增语音录音功能（支持开始、暂停、继续、停止与取消），录音后自动生成笔记并内嵌可播放音频卡片；支持一键语音转录，默认使用阿里云 NLS，并在「设置 → AI设置」新增语音转录提供商配置页（密钥经 Keystore 加密存储）。",
                "新增上传本地文件功能，支持 PDF/MD/DOC/DOCX/TXT 等文档及 MP3/WAV/AAC 等音频文件，上传后自动创建笔记并以附件双链（[[file:...]]）内嵌，音频文件同步支持内嵌播放与语音转录。",
                "新增网页剪藏功能，打开时自动检测剪贴板中的链接并提示是否剪藏，支持选择目标卡片盒，默认存入「剪藏」卡片盒（不存在时自动创建）。",
            ),
        ),
        ReleaseChangelog(
            version = "0.23.3",
            date = "2026-11-30",
            items = listOf(
                "将设置页的「主题定制」合并进「通用设置」，移除独立主题定制入口，在同一页面即可切换内置/自建主题并展开定制 11 项配色、另存为新主题或一键重置。",
                "修复自定义内置主题配色时二次保存会覆盖原有自定义色值的问题。",
            ),
        ),
        ReleaseChangelog(
            version = "0.23.2",
            date = "2026-11-30",
            items = listOf(
                "主页加载与渲染大幅提速：升级为 SQLite 数据库级 50 条真分页查询（冷启动不再一次性拉取全部 2000+ 笔记与块），并缓存预览文本与双链查询消除重组卡顿。",
                "修复检查更新弹窗更新日志展示：自动清洗 Markdown 标记并以独立可滚动卡片呈现新版本更新说明。",
            ),
        ),
        ReleaseChangelog(
            version = "0.23.1",
            date = "2026-11-30",
            items = listOf(
                "修复「设置 → 通用设置」主题列表单行溢出导致新增的 5 套主题（天真蓝、梦幻紫、清新绿、复古红、高级灰）无法显示的问题，改为多行流式排布。",
                "检查更新弹窗（主页与关于页）同步展示新版本的更新日志内容。",
            ),
        ),
        ReleaseChangelog(
            version = "0.23.0",
            date = "2026-11-30",
            items = listOf(
                "正式版签名升级：沿用既有固定证书指纹正式升格为永久正式签名，全量代码合入 main 主干。",
                "新增 5 套日夜双态主题：天真蓝、梦幻紫、清新绿、复古红、高级灰。",
                "P0 安全与减包：正式开启 R8 混淆与资源压缩；WebDAV 密码与 S3 Secret Key 统一迁入 Android Keystore 加密存储。",
                "P0/P1 架构与数据升级：引入 ViewModel 状态管理并拆分超长文件；开启 Room Schema 导出（v19）、新增 Tombstone 多端同步删除传播、FTS4 中文分词全文检索与 GitHub Actions CI。",
            ),
        ),
        ReleaseChangelog(
            version = "0.22.0",
            date = "2026-11-28",
            items = listOf(
                "回顾卡片升级为折扇式 3D 扇形堆叠：缩小卡片尺寸并强化多层立体阴影，视觉层次更分明。",
                "左右滑动加入物理阻尼与 1/3 阈值弹性回弹（滑动满 1/3 切换，不足 1/3 弹性弹回原位）。",
                "回顾页新增自动轮播功能，支持 3 秒、5 秒、10 秒、20 秒四档间隔及随时暂停/恢复。",
            ),
        ),
        ReleaseChangelog(
            version = "0.21.2",
            date = "2026-11-28",
            items = listOf(
                "修复 WebDAV 上传完成阶段序列化大清单触发 OOM（150MB 分配失败）的问题，改为 O(1) 低内存流式写入临时文件上传。",
                "洞察回顾新增独立全屏回顾页面，支持 3D 堆叠卡片、左右滑动动态飞出/飞入效果，以及朋友圈/标准卡片样式与沉浸式背景色切换。",
            ),
        ),
        ReleaseChangelog(
            version = "0.21.1",
            date = "2026-11-28",
            items = listOf(
                "AI 总结与 AI 商业洞察保存为新笔记时，正文自动引用原笔记并建立双向链接（[[note:id]]）。",
                "关于 → 更新日志详情页支持长按任意版本卡片一键复制该版本更新日志。",
            ),
        ),
        ReleaseChangelog(
            version = "0.21.0",
            date = "2026-11-28",
            items = listOf(
                "生态互联 → Dinox「从 Dinox 导入到本机」新增实时导入进度条与百分比提示。",
                "主页卡片长按菜单新增「AI 总结」与「AI 商业洞察」两项能力，支持一键保存为新笔记或复制。",
                "关于菜单新增「更新日志」按钮，可查看历代版本更新记录，并建立打包前自动写入更新日志的专用接口与脚本。",
            ),
        ),
        ReleaseChangelog(
            version = "0.20.1",
            date = "2026-11-27",
            items = listOf(
                "紧急修复 0.20.0 数据库 MIGRATION_17_18 表名误写（app_settings → settings）导致的覆盖升级启动闪退。",
            ),
        ),
        ReleaseChangelog(
            version = "0.20.0",
            date = "2026-11-27",
            items = listOf(
                "主页下拉筛选器新增「置顶」「星标」，5 种视图升级为 50 条懒加载分页，多选胶囊新增「取消」按钮。",
                "导入（5 入口）、生态互联（Dinox/Readwise/微信读书）与备份恢复云同步全面接入进度条。",
                "修复微信读书 API Key 同步为官方 Agent 网关；Readwise 支持沿用分类名建盒及按分类设置标签（默认 #Readwise）。",
                "洞察页升级：总结支持保存为笔记与 AI 日报/周报；回顾改为 20 条左右滑动卡片图集（含已回顾属性与再来一批）；图谱新增 3D 立体星云视图。",
            ),
        ),
        ReleaseChangelog(
            version = "0.19.0",
            date = "2026-11-27",
            items = listOf(
                "数据管理导入改为两级菜单（通用、flomo、得到大脑、喵记多、Seeds 5 入口），均支持选择目标卡片盒。",
                "生态互联移除得到大脑，Flomo 仅保留 API URL 并新增卡片「发送到flomo」，新增 Readwise 与微信读书单向同步。",
                "新增卡片置顶与星标、搜索页星标筛选、主页多选模式与底部操作胶囊（含 Flomo/Dinox 队列发送进度）。",
            ),
        ),
        ReleaseChangelog(
            version = "0.18.2",
            date = "2026-11-26",
            items = listOf(
                "彻底修复位置弹窗搜索与自动定位（解决 IPv6 定位空坐标），顶部支持直接选用当前位置。",
                "生态互联升级为两级子菜单（Dinox / Flomo / 得到大脑）。",
            ),
        ),
        ReleaseChangelog(
            version = "0.18.1",
            date = "2026-11-26",
            items = listOf(
                "修复位置弹窗输入高德 Key 后无法搜索与自动定位问题，新增 WGS-84→GCJ-02 坐标转换与逆地理编码。",
                "新增内置默认主题「蔚蓝」（COUI 经典凝光蓝配色）。",
            ),
        ),
        ReleaseChangelog(
            version = "0.18.0",
            date = "2026-11-25",
            items = listOf(
                "修复 COUI 风格下切换主题失效的问题。",
                "编辑器新增「位置」工具与高德/腾讯地图 POI 选择弹窗，朋友圈视图展示笔记位置。",
            ),
        ),
        ReleaseChangelog(
            version = "0.17.3",
            date = "2026-11-25",
            items = listOf(
                "修复账号管理保存用户名后重新进入输入框显示为空的问题。",
                "新增 COUI 与 MiuiX 两套 UI 风格一键热切换。",
            ),
        ),
        ReleaseChangelog(
            version = "0.17.2",
            date = "2026-11-24",
            items = listOf(
                "修复列表内使用加粗/斜体/高亮后回车光标不跟随到新行的问题。",
                "新增账号管理（昵称与头像）、主页「朋友圈」视图（九宫格图片）与数据统计/创作热力图。",
            ),
        ),
        ReleaseChangelog(
            version = "0.17.1",
            date = "2026-11-24",
            items = listOf(
                "验证版本：用于真机测试冷启动静默更新检测与主页左上角蓝色更新提示图标。",
            ),
        ),
        ReleaseChangelog(
            version = "0.17.0",
            date = "2026-11-24",
            items = listOf(
                "新增冷启动自动检查更新与关于页「自动检查更新」开关。",
                "修复编辑器加粗/斜体/高亮光标错位问题，并支持平滑拖拽光标。",
            ),
        ),
        ReleaseChangelog(
            version = "0.16.5",
            date = "2026-11-23",
            items = listOf(
                "彻底修复空笔记返回退出应用问题；AI 设置升级为两级菜单并新增 5 项 AI 能力开关。",
                "Markdown 新增 HTML <img>、Mermaid 流程图与 LaTeX 公式渲染；工具栏新增引用与多级标题。",
            ),
        ),
        ReleaseChangelog(
            version = "0.16.0",
            date = "2026-11-22",
            items = listOf(
                "优化设置页标题与描述字号层级（描述小 2sp）；修复空笔记直接返回退出应用问题。",
                "编辑器顶栏 AI 图标升级为可点击命令按钮，一键生成标题、标签并分配卡片盒。",
            ),
        ),
        ReleaseChangelog(
            version = "0.15.0",
            date = "2026-11-21",
            items = listOf(
                "修复悬浮液态玻璃底部导航栏 inset 重复叠加导致的偏上对齐问题。",
            ),
        ),
        ReleaseChangelog(
            version = "0.14.0",
            date = "2026-11-20",
            items = listOf(
                "修复 Miuix WindowDialog 弹窗闪退；新增全套液态玻璃立体层次与全量配置备份/云同步。",
            ),
        ),
        ReleaseChangelog(
            version = "0.13.0",
            date = "2026-11-19",
            items = listOf(
                "界面整体升级为 Miuix 0.9.4；阅读态详情页支持直接搜索/新建卡片盒与维护标签。",
            ),
        ),
        ReleaseChangelog(
            version = "0.12.0",
            date = "2026-11-18",
            items = listOf(
                "修复 Dinox 卡片盒加载阻塞问题，改用轻量接口并支持两小时本地缓存；修复主页图片叠加预览。",
            ),
        ),
        ReleaseChangelog(
            version = "0.11.0",
            date = "2026-11-17",
            items = listOf(
                "新增 Dinox 卡片盒同步规则与后台定时同步；主页点击笔记默认进入只读阅读态。",
            ),
        ),
        ReleaseChangelog(
            version = "0.10.0",
            date = "2026-11-16",
            items = listOf(
                "上线卡片盒一级概念与默认「暂存箱」；修复 Markdown 远程与本地图片渲染。",
            ),
        ),
        ReleaseChangelog(
            version = "0.9.0",
            date = "2026-11-15",
            items = listOf(
                "编辑器升级为所见即所得/源码双模式 Markdown，新增 GFM 表格、主题定制与 Dinox 双向同步。",
            ),
        ),
        ReleaseChangelog(
            version = "0.8.0",
            date = "2026-11-14",
            items = listOf(
                "上线 @ 双链与洞察图谱，主页卡片新增入链/出链脚注与长按 AI 补空位菜单。",
            ),
        ),
        ReleaseChangelog(
            version = "0.7.0",
            date = "2026-11-13",
            items = listOf(
                "新增本地一键 ZIP 备份/恢复与 Markdown/HTML 导入导出，修复坚果云 WebDAV 兼容性。",
            ),
        ),
        ReleaseChangelog(
            version = "0.6.0",
            date = "2026-11-12",
            items = listOf(
                "支持 Documents/WantNote 可见存储目录与卸载重装恢复，修复标签持久化。",
            ),
        ),
        ReleaseChangelog(
            version = "0.5.0",
            date = "2026-11-11",
            items = listOf(
                "洞察拆分为回顾与总结两页，优化编辑器保存时 AI 只补空位逻辑。",
            ),
        ),
        ReleaseChangelog(
            version = "0.4.0",
            date = "2026-11-10",
            items = listOf(
                "设置升级为两级菜单，新增 WebDAV/S3 云同步、自定义字体、附件管理与检查更新。",
            ),
        ),
        ReleaseChangelog(
            version = "0.3.0",
            date = "2026-11-09",
            items = listOf(
                "接入多家 AI 模型服务商、多级标签与主页多维度搜索。",
            ),
        ),
        ReleaseChangelog(
            version = "0.2.0",
            date = "2026-11-08",
            items = listOf(
                "底栏五页与大纲编辑器上线，支持任务、列表、媒体附件与本地离线存储。",
            ),
        ),
        // CHANGELOG_ENTRIES_END
    )

    override fun recordRelease(version: String, date: String, items: List<String>): ReleaseChangelog {
        val cleanVersion = version.trim()
        val cleanDate = date.trim()
        val cleanItems = items.map { it.trim() }.filter { it.isNotEmpty() }
        require(cleanVersion.isNotEmpty()) { "版本号不能为空" }
        require(cleanItems.isNotEmpty()) { "更新日志条目不能为空" }
        val entry = ReleaseChangelog(cleanVersion, cleanDate, cleanItems)
        dynamicEntries.removeAll { it.version == cleanVersion }
        dynamicEntries.add(0, entry)
        return entry
    }

    override fun allReleases(): List<ReleaseChangelog> {
        val seen = HashSet<String>()
        val result = ArrayList<ReleaseChangelog>(dynamicEntries.size + builtInEntries.size)
        dynamicEntries.forEach { if (seen.add(it.version)) result += it }
        builtInEntries.forEach { if (seen.add(it.version)) result += it }
        return result
    }

    override fun formatMarkdown(entry: ReleaseChangelog): String = buildString {
        append("## ").append(entry.version)
        if (entry.date.isNotBlank()) append(" (").append(entry.date).append(")")
        append("\n")
        entry.items.forEach { item ->
            append("- ").append(item).append("\n")
        }
    }
}
