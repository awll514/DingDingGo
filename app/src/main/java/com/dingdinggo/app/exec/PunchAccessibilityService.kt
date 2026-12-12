package com.dingdinggo.app.exec

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicLong

/**
 * 无障碍执行通道。
 *
 * 职责：
 * 1. 提供一个"按文本/按 id 查找并点击"的能力给执行引擎；
 * 2. 缓存最近见到过的界面文本，供结果判定；
 * 3. 把"是否在线"暴露给 UI 做保活健康度展示。
 *
 * 设计约束：
 * - 本服务只服务钉钉包名（见 accessibility_service_config.xml），不去监听其它应用，
 *   既省电也避免隐私争议；
 * - 所有查找都返回第一个可点击的可见节点，找不到返回 null，由调用方决定重试或降级。
 */
class PunchAccessibilityService : AccessibilityService() {

    companion object {
        /** 历史事件缓存的容量上限（足够同时保留极速打卡连续两条顶部横幅及其后页面变化） */
        private const val MAX_RECENT = 80

        /** 高价值信号独立缓存上限（避免被每秒刷新的 UCWebView 时钟事件挤出） */
        private const val MAX_SIGNALS = 32

        private const val SNAPSHOT_MAX_DEPTH = 64
        private const val SNAPSHOT_MAX_NODES = 3000

        private val HIGH_VALUE_SIGNAL_KEYWORDS = listOf(
            "打卡",
            "签到",
            "打过卡",
            "外勤",
            "停留时间过长",
            "范围",
            "网络异常",
            "定位",
        )

        @Volatile
        private var instance: PunchAccessibilityService? = null

        /** 无障碍服务是否已连接 */
        fun isReady(): Boolean = instance != null

        /** 拿当前实例，未连接返回 null */
        fun get(): PunchAccessibilityService? = instance
    }

    /** 单次无障碍遍历采集到的完整页面快照与缓存事件快照 */
    data class ScreenSnapshot(
        val fullText: String,
        val lines: List<String>,
        val recentLines: List<String>,
        val signalLines: List<String>,
    ) {
        fun combinedBlob(): String = buildString {
            if (signalLines.isNotEmpty()) append(signalLines.joinToString("\n")).append('\n')
            if (recentLines.isNotEmpty()) append(recentLines.joinToString("\n")).append('\n')
            if (fullText.isNotEmpty()) append(fullText).append('\n')
            if (lines.isNotEmpty()) {
                for (line in lines) {
                    append(line).append('\n')
                }
            }
        }
    }

    @Volatile
    var lastClickDiagnostic: String = ""
        private set

    /** 执行期监控开关：仅在打卡会话内开启，空闲后台时零事件处理开销 */
    @Volatile
    private var activeMonitoring: Boolean = false

    /** 最近一次收到的钉钉 Activity 类名（辅助排除主界面/通知列表，过滤瞬态弹窗类名） */
    @Volatile
    private var currentDingTalkActivity: String? = null

    private val eventSeq = AtomicLong(0L)
    private val _eventVersion = MutableStateFlow(0L)

    /** 最近一次从钉钉界面读到的完整文本快照，用于结果判定 */
    private val _lastScreenText = MutableStateFlow("")
    val lastScreenText: StateFlow<String> = _lastScreenText.asStateFlow()

    /**
     * 最近捕获到的与应用相关的文本，环形保留一小段，便于判定"打卡成功"。
     *
     * ## 必须线程安全
     *
     * 写方是 onAccessibilityEvent（主线程），读方是 PunchEngine 的
     * verifyResult / readCurrentPageText（Dispatchers.IO 协程）。
     * 原来是裸 ArrayDeque，跨线程读写会 ConcurrentModificationException，
     * 而那个异常会被 PunchEngine 的 catch(Throwable) 吞成"执行异常"，
     * 表现为"莫名其妙打卡失败"。
     *
     * CopyOnWriteArrayList 在这个量级（<=32 条、写入频率是 UI 事件）
     * 完全够用，读路径零锁。
     */
    private val recentTexts = java.util.concurrent.CopyOnWriteArrayList<String>()

    /** 高价值通知/横幅/弹窗信号独立缓存，防止被每秒跳动的时钟文本挤掉 */
    private val signalTexts = java.util.concurrent.CopyOnWriteArrayList<String>()

    private val _currentPackage = MutableStateFlow<String?>(null)
    val currentPackage: StateFlow<String?> = _currentPackage.asStateFlow()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    override fun onInterrupt() {
        // 无需处理：每次交互都是主动拉取，不依赖中断回调
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return

        val pkg = event.packageName?.toString()
        if (pkg != null) _currentPackage.value = pkg

        if (pkg != DingTalkUi.PACKAGE) return

        // 后台零消耗红线：非打卡执行会话期间不处理事件、不读 source、不分配对象
        if (!activeMonitoring) return

        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val cls = event.className?.toString().orEmpty()
            if ((cls.startsWith("com.alibaba.") || cls.startsWith("com.dingtalk.")) &&
                !isTransientOverlayClassName(cls)
            ) {
                currentDingTalkActivity = cls
            }
        }

        // 汇总本事件里所有文本，作为"界面快照"（覆盖普通文本、Notification/Toast 横幅及弹窗容器子树）
        val builder = StringBuilder()
        for (i in 0 until event.text.size) {
            val t = event.text[i]?.toString().orEmpty()
            if (t.isNotBlank()) builder.append(t).append(' ')
        }
        event.contentDescription?.toString()?.let {
            if (it.isNotBlank()) builder.append(it).append(' ')
        }

        val isNotificationEvent = event.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED
        // 顶部横幅 / Toast / 系统通知事件（TYPE_NOTIFICATION_STATE_CHANGED）文本通常落在 Notification extras 里
        if (isNotificationEvent) {
            val notif = event.parcelableData as? android.app.Notification
            if (notif != null) {
                val extras = notif.extras
                listOf(
                    extras?.getCharSequence(android.app.Notification.EXTRA_TITLE),
                    extras?.getCharSequence(android.app.Notification.EXTRA_TEXT),
                    extras?.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT),
                    extras?.getCharSequence(android.app.Notification.EXTRA_SUB_TEXT),
                    notif.tickerText,
                ).forEach { cs ->
                    val s = cs?.toString().orEmpty().trim()
                    if (s.isNotEmpty()) builder.append(s).append(' ')
                }
            }
        }

        // 钉钉内顶部浮层横幅（第一条被第二条覆盖并分先后消失）触发窗口变化时，文本常在子 TextView 中
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        ) {
            val src = runCatching { event.source }.getOrNull()
            if (src != null) {
                val sub = collectBoundedSourceText(src, maxDepth = 6, maxNodes = 32)
                if (sub.isNotEmpty()) builder.append(sub).append(' ')
            }
        }

        val snapshot = builder.toString().trim()
        if (snapshot.isNotEmpty()) {
            _lastScreenText.value = snapshot
            if (AccessibilityWindowFilter.shouldCacheAccessibilityEvent(
                    isNotificationEvent = isNotificationEvent,
                    activityClassName = currentDingTalkActivity,
                    snapshot = snapshot,
                )
            ) {
                val last = recentTexts.lastOrNull()
                if (last != snapshot) {
                    recentTexts.add(snapshot)
                    while (recentTexts.size > MAX_RECENT) recentTexts.removeAt(0)
                }
                if (isNotificationEvent || isHighValueSignal(snapshot)) {
                    val lastSignal = signalTexts.lastOrNull()
                    if (lastSignal != snapshot) {
                        signalTexts.add(snapshot)
                        while (signalTexts.size > MAX_SIGNALS) signalTexts.removeAt(0)
                    }
                }
            }
        }
        _eventVersion.value = eventSeq.incrementAndGet()
    }

    private fun isHighValueSignal(text: String): Boolean =
        HIGH_VALUE_SIGNAL_KEYWORDS.any { text.contains(it) }

    private fun isTransientOverlayClassName(className: String): Boolean =
        className.contains("Dialog", ignoreCase = true) ||
            className.contains("Popup", ignoreCase = true) ||
            className.contains("Toast", ignoreCase = true) ||
            className.contains("Menu", ignoreCase = true) ||
            className.contains("Sheet", ignoreCase = true)

    /** 最近一次收到的钉钉 Activity 类名（仅用于辅助排除主界面/通知列表，过滤系统弹窗类名） */
    fun currentDingTalkActivityName(): String? = currentDingTalkActivity

    /** 有界收集事件源节点文本，避免遗漏顶部横幅容器子节点文案 */
    private fun collectBoundedSourceText(
        root: AccessibilityNodeInfo,
        maxDepth: Int,
        maxNodes: Int,
    ): String {
        val sb = StringBuilder()
        var visited = 0
        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > maxDepth || visited >= maxNodes) return
            visited++
            val own = nodeOwnLabel(node)
            if (own.isNotEmpty()) {
                if (sb.isNotEmpty()) sb.append(' ')
                sb.append(own)
            }
            for (i in 0 until node.childCount) {
                if (visited >= maxNodes) break
                walk(runCatching { node.getChild(i) }.getOrNull(), depth + 1)
            }
        }
        walk(root, 0)
        return sb.toString().trim()
    }

    /** 最近若干条高价值界面/通知信号文本（不被时钟刷新事件挤出） */
    fun signalTextLines(): List<String> = signalTexts.toList()

    /** 最近若干条界面/横幅文本快照列表（按时间先后） */
    fun recentTextLines(): List<String> = recentTexts.toList()

    /** 最近若干条界面文本，合并成一个字符串用于判定 */
    fun recentTextBlob(): String = recentTexts.joinToString(" ")

    /** 开始一次打卡执行会话：清空历史缓存并开启事件监听与即时唤醒 */
    fun beginPunchSession() {
        resetTextHistory()
        currentDingTalkActivity = null
        activeMonitoring = true
        _eventVersion.value = eventSeq.incrementAndGet()
    }

    /** 结束本次打卡执行会话：关闭事件处理以保证后台零消耗 */
    fun endPunchSession() {
        activeMonitoring = false
    }

    /** 当前事件版本号，配合 [awaitUiUpdateSince] 实现事件驱动等待 */
    fun currentEventVersion(): Long = _eventVersion.value

    /**
     * 事件驱动等待钉钉界面或通知更新；若在 [maxWaitMs] 内无新事件则超时返回 false。
     */
    suspend fun awaitUiUpdateSince(lastVersion: Long, maxWaitMs: Long): Boolean {
        if (_eventVersion.value != lastVersion) return true
        if (maxWaitMs <= 0L) return false
        return withTimeoutOrNull(maxWaitMs) {
            _eventVersion.first { it != lastVersion }
            true
        } ?: false
    }

    /** 清空历史快照，避免上一次打卡的"打卡成功"污染本次判定 */
    fun resetTextHistory() {
        recentTexts.clear()
        signalTexts.clear()
        _lastScreenText.value = ""
    }

    /**
     * 只清"历史事件缓存"，保留当前窗口文本。
     *
     * verifyResult 在点击之后调用它：点击之前的界面事件（可能是上一页残留的
     * "网络异常" / "打卡成功"）不该参与本次判定，但当前窗口仍然要能读到。
     */
    fun resetEventHistoryOnly() {
        recentTexts.clear()
        signalTexts.clear()
    }

    // ---------- 节点查找与操作 ----------

    /** 取当前窗口的根节点 */
    fun rootNodeOrNull(): AccessibilityNodeInfo? =
        runCatching { rootInActiveWindow }.getOrNull()

    /**
     * 按候选文本列表查找一个可点击节点。
     *
     * ## 匹配策略（重要，这里踩过大坑）
     *
     * findAccessibilityNodeInfosByText 是**包含匹配**，不是相等匹配。
     * 这意味着用 "工作" 去查，会命中"工作通知"、"工作台"、"汇报工作"
     * 等一大堆节点——而且返回顺序不确定。
     *
     * 之前就是因为这个，导航时先点到了消息列表里的"工作通知"，
     * 又点到了"汇报工作"，导致打卡流程点错地方。
     *
     * 现在的策略严格分两轮：
     *
     * **第一轮：精确相等**。只接受 text == candidate 的节点。
     * 这一轮能解决 99% 的情况，而且绝对不会误伤。
     *
     * **第二轮：包含匹配**，但只对**长度 >= 4 的候选**开放。
     * 理由：短词（"工作"、"打卡"、"打卡"）包含匹配的误伤率极高，
     * 长词（"考勤打卡"、"上班打卡"）则足够特异。
     *
     * 无论如何，返回前都会跳过明显不是目标的节点（见 isPlausibleTarget）。
     */
    fun findClickableByText(candidates: List<String>): AccessibilityNodeInfo? {
        val roots = dingTalkRoots()
        if (roots.isEmpty()) return null
        for (root in roots) {
            findClickableByTextInRoot(root, candidates)?.let { return it }
        }
        return null
    }

    /**
     * 先按顶层优先顺序在文本匹配 [rootPredicate] 的窗口内查找按钮（防止误点弹窗底层的背景页），
     * 若未找到再回退全窗口查找。
     */
    fun findClickableByTextInMatchingRoot(
        rootPredicate: (String) -> Boolean,
        candidates: List<String>,
    ): AccessibilityNodeInfo? {
        val matchingRoot = findRootMatching(rootPredicate)
        if (matchingRoot != null) {
            findClickableByTextInRoot(matchingRoot, candidates)?.let { return it }
        }
        return findClickableByText(candidates)
    }

    /** 按顶层优先顺序返回首个文本满足 [predicate] 的窗口根节点 */
    fun findRootMatching(predicate: (String) -> Boolean): AccessibilityNodeInfo? {
        val roots = dingTalkRoots()
        for (root in roots) {
            val sb = StringBuilder()
            collectText(root, sb, 0)
            if (predicate(sb.toString())) return root
        }
        return null
    }

    /** 读取节点屏幕中心坐标并校验处于可见屏幕范围内 */
    fun getNodeCenterInScreen(node: AccessibilityNodeInfo): Pair<Int, Int>? {
        val rect = android.graphics.Rect()
        val ok = runCatching { node.getBoundsInScreen(rect); true }.getOrDefault(false)
        if (!ok || rect.width() <= 0 || rect.height() <= 0) return null
        val cx = rect.centerX()
        val cy = rect.centerY()
        val dm = resources.displayMetrics
        return if (cx in 1 until dm.widthPixels && cy in 1 until dm.heightPixels) {
            cx to cy
        } else {
            null
        }
    }

    private fun findClickableByTextInRoot(
        root: AccessibilityNodeInfo,
        candidates: List<String>,
    ): AccessibilityNodeInfo? {
        // 第一轮 A（快路径）：先只查系统文本索引，命中即返回，跳过全树遍历
        for (candidate in candidates) {
            val found = runCatching {
                root.findAccessibilityNodeInfosByText(candidate)
            }.getOrNull() ?: emptyList()
            for (node in found) {
                if (!hasRenderableBounds(node)) continue
                val label = nodeOwnLabel(node)
                if (AccessibilityTextMatcher.matchesExactLabel(label, candidate)) {
                    clickableAncestorOrSelf(node)?.let { return it }
                }
            }
        }

        // 惰性全树收集（仅在系统索引未命中时构建，覆盖 contentDescription / UCWebView 虚拟节点）
        val allNodes = ArrayList<AccessibilityNodeInfo>()
        collectTreePreOrder(root, allNodes, depth = 0)

        // 第一轮 B：全树 DFS 精确相等
        for (candidate in candidates) {
            for (node in allNodes) {
                if (!hasRenderableBounds(node)) continue
                val label = nodeOwnLabel(node)
                if (AccessibilityTextMatcher.matchesExactLabel(label, candidate)) {
                    clickableAncestorOrSelf(node)?.let { return it }
                }
            }
        }

        // 第二轮：包含匹配（仅长候选，允许按钮内附带时间/日期/外勤副标题）
        for (candidate in candidates) {
            if (candidate.length < 4) continue
            val found = runCatching {
                root.findAccessibilityNodeInfosByText(candidate)
            }.getOrNull() ?: emptyList()
            for (node in found) {
                if (!hasRenderableBounds(node)) continue
                val text = nodeOwnLabel(node)
                if (!AccessibilityTextMatcher.matchesContainsLabel(text, candidate)) continue
                if (!isPlausibleTarget(text, candidate)) continue
                clickableAncestorOrSelf(node)?.let { return it }
            }
            for (node in allNodes) {
                if (!hasRenderableBounds(node)) continue
                val text = nodeOwnLabel(node)
                if (!AccessibilityTextMatcher.matchesContainsLabel(text, candidate)) continue
                if (!isPlausibleTarget(text, candidate)) continue
                clickableAncestorOrSelf(node)?.let { return it }
            }
        }

        // 第三轮：后序遍历容器的子树聚合文本（仅在前两轮均未命中时惰性构建 postOrder）
        val postOrder = ArrayList<AccessibilityNodeInfo>()
        collectTreePostOrder(root, postOrder, depth = 0)
        for (candidate in candidates) {
            if (candidate.length < 4) continue
            for (node in postOrder) {
                val eligibleContainer = node.isClickable || node.childCount in 1..6
                if (!eligibleContainer || !hasRenderableBounds(node) || isOversizedContainer(node)) continue
                val combined = collectSubtreeLabel(node, maxLen = 64)
                if (AccessibilityTextMatcher.matchesContainsLabel(combined, candidate) && isPlausibleTarget(combined, candidate)) {
                    clickableAncestorOrSelf(node)?.let { return it }
                }
            }
        }

        lastClickDiagnostic = "notFound(nodes=" + allNodes.size + ")"
        return null
    }

    /**
     * 过滤掉明显不是目标的包含匹配结果。
     *
     * 典型误伤：
     * - 查"打卡"命中"打卡记录"/"查看详情"/"打卡详情"；
     * - 查"考勤"命中"考勤统计"/"考勤小助手"。
     *
     * 规则：候选词如果出现在"明显是描述性/跳转性"的短语里，就跳过。
     * 同时放宽长度阈值到 48 字，允许 H5 按钮携带时间/日期/外勤副标题。
     */
    private fun isPlausibleTarget(nodeText: String, candidate: String): Boolean {
        val compact = nodeText.replace("\n", " ").trim()
        val maxLen = maxOf(48, candidate.length * 4)
        if (compact.length > maxLen) return false

        val rejectSuffixes = listOf(
            "记录", "详情", "统计", "设置", "小助手", "助手",
            "申请", "审批", "规则", "说明", "帮助", "更新打卡",
        )
        for (suffix in rejectSuffixes) {
            // 例："打卡记录" 含 "打卡" —— 但它是记录，不是按钮
            if (compact.contains(suffix) && !candidate.contains(suffix)) return false
        }
        return true
    }

    private fun nodeOwnLabel(node: AccessibilityNodeInfo?): String {
        if (node == null) return ""
        val text = runCatching { node.text?.toString() }.getOrNull().orEmpty().trim()
        if (text.isNotEmpty()) return text
        val desc = runCatching { node.contentDescription?.toString() }.getOrNull().orEmpty().trim()
        if (desc.isNotEmpty()) return desc
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            val hint = runCatching { node.hintText?.toString() }.getOrNull().orEmpty().trim()
            if (hint.isNotEmpty()) return hint
        }
        return ""
    }

    /** 安全读取节点文本（stale node 时不抛异常） */
    private fun safeText(node: AccessibilityNodeInfo?): String = nodeOwnLabel(node)

    /** 安全判断节点是否可见 */
    private fun safeVisible(node: AccessibilityNodeInfo?): Boolean =
        runCatching { node?.isVisibleToUser == true }.getOrDefault(false)

    private fun hasRenderableBounds(node: AccessibilityNodeInfo?): Boolean {
        if (node == null) return false
        val rect = android.graphics.Rect()
        val hasRect = runCatching { node.getBoundsInScreen(rect); true }.getOrDefault(false)
        if (safeVisible(node)) {
            return !hasRect || (rect.width() > 0 && rect.height() > 0)
        }
        // UCWebView 虚拟节点常返回 isVisibleToUser=false，但拥有屏幕内有效坐标
        return hasRect &&
            rect.width() > 4 &&
            rect.height() > 4 &&
            rect.right > 0 &&
            rect.bottom > 0 &&
            rect.top < 3600 &&
            rect.left < 2000
    }

    private fun isOversizedContainer(node: AccessibilityNodeInfo): Boolean {
        val cls = runCatching { node.className?.toString() }.getOrNull().orEmpty()
        if (cls.endsWith("WebView") || cls.endsWith("ScrollView") ||
            cls.endsWith("ListView") || cls.endsWith("RecyclerView")
        ) {
            return true
        }
        val rect = android.graphics.Rect()
        if (runCatching { node.getBoundsInScreen(rect); true }.getOrDefault(false)) {
            if (rect.width() > 1000 && rect.height() > 1400) return true
        }
        return false
    }

    private fun dingTalkRoots(): List<AccessibilityNodeInfo> {
        val result = ArrayList<AccessibilityNodeInfo>()
        val seen = LinkedHashSet<AccessibilityNodeInfo>()

        val dingTalkWinRoots = ArrayList<Pair<Int, AccessibilityNodeInfo>>()
        val allWindows = runCatching { windows }.getOrNull()
        if (allWindows != null) {
            for (win in allWindows) {
                val root = runCatching { win.root }.getOrNull() ?: continue
                if (root.packageName?.toString() == DingTalkUi.PACKAGE) {
                    val layer = runCatching { win.layer }.getOrDefault(0)
                    dingTalkWinRoots.add(layer to root)
                }
            }
        }
        // 顶层弹窗（高 layer）排在前面，确保先读取/点击弹窗而非底层考勤页
        dingTalkWinRoots.sortByDescending { it.first }

        val active = rootNodeOrNull()
        val activePkg = active?.packageName?.toString()
        if (active != null && (activePkg == DingTalkUi.PACKAGE ||
                AccessibilityWindowFilter.shouldIncludeAuxiliaryActiveRoot(
                    activePkg = activePkg,
                    selfPkg = packageName,
                    hasDingTalkWindow = dingTalkWinRoots.isNotEmpty(),
                ))
        ) {
            if (seen.add(active)) {
                result.add(active)
            }
        }

        for ((_, root) in dingTalkWinRoots) {
            if (seen.add(root)) {
                result.add(root)
            }
        }

        if (result.isEmpty() && active != null) {
            result.add(active)
        }
        return result
    }

    private fun collectTreePreOrder(
        node: AccessibilityNodeInfo?,
        out: MutableList<AccessibilityNodeInfo>,
        depth: Int,
    ) {
        if (node == null || depth > 64 || out.size >= 3000) return
        out.add(node)
        for (i in 0 until node.childCount) {
            collectTreePreOrder(node.getChild(i), out, depth + 1)
        }
    }

    private fun collectTreePostOrder(
        node: AccessibilityNodeInfo?,
        out: MutableList<AccessibilityNodeInfo>,
        depth: Int,
    ) {
        if (node == null || depth > 64 || out.size >= 3000) return
        for (i in 0 until node.childCount) {
            collectTreePostOrder(node.getChild(i), out, depth + 1)
        }
        out.add(node)
    }

    private fun collectSubtreeLabel(node: AccessibilityNodeInfo?, maxLen: Int): String {
        val sb = StringBuilder()
        fun walk(cur: AccessibilityNodeInfo?, depth: Int) {
            if (cur == null || depth > 6 || sb.length >= maxLen) return
            val own = nodeOwnLabel(cur)
            if (own.isNotEmpty()) {
                if (sb.isNotEmpty()) sb.append(' ')
                sb.append(own)
            }
            for (i in 0 until cur.childCount) {
                walk(cur.getChild(i), depth + 1)
            }
        }
        walk(node, 0)
        return sb.toString().trim()
    }

    /** 按 resourceId 查找可点击节点（辅助手段） */
    fun findClickableById(idSuffix: String): AccessibilityNodeInfo? {
        val root = rootNodeOrNull() ?: return null
        val full = if (idSuffix.startsWith(DingTalkUi.ID_PREFIX)) {
            idSuffix
        } else {
            DingTalkUi.ID_PREFIX + idSuffix
        }
        val found = root.findAccessibilityNodeInfosByViewId(full) ?: return null
        for (node in found) {
            if (hasRenderableBounds(node)) {
                clickableAncestorOrSelf(node)?.let { return it }
            }
        }
        return null
    }

    /** 节点自身不可点击时向上找可点击祖先（跳过 WebView 等超大滚动容器） */
    private fun clickableAncestorOrSelf(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        var cur = node
        var depth = 0
        while (cur != null && depth < 6) {
            if (cur.isClickable && hasRenderableBounds(cur) && !isOversizedContainer(cur)) return cur
            cur = cur.parent
            depth++
        }
        // 整条链都不可点击（或只有大容器可点击）时，返回原始节点按自身坐标点击
        return node?.takeIf { hasRenderableBounds(it) }
    }

    /** 点击节点；preferGesture=true 时优先按屏幕中心坐标派发手势点击，失败自动回退 ACTION_CLICK */
    fun clickNode(node: AccessibilityNodeInfo, preferGesture: Boolean = false): Boolean {
        val rect = android.graphics.Rect()
        node.getBoundsInScreen(rect)
        val hasBounds = rect.width() > 0 && rect.height() > 0

        if (!preferGesture && node.isClickable) {
            val ok = runCatching {
                node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }.getOrDefault(false)
            if (ok) {
                lastClickDiagnostic = "actionClick=true"
                return true
            }
        }

        if (hasBounds) {
            val cx = rect.centerX()
            val cy = rect.centerY()
            val dm = resources.displayMetrics
            val inScreen = cx in 1 until dm.widthPixels && cy in 1 until dm.heightPixels
            if (inScreen) {
                val tapped = GestureExecutor.tap(cx, cy)
                if (tapped) {
                    lastClickDiagnostic = "gestureTap(" + cx + "," + cy + ")=true"
                    return true
                }
                lastClickDiagnostic = "gestureTap(" + cx + "," + cy + ")=false"
            } else {
                lastClickDiagnostic = "outOfScreen(" + cx + "," + cy + ";bounds=" + rect.toShortString() + ")"
            }
        } else {
            lastClickDiagnostic = "emptyBounds"
        }

        if (node.isClickable) {
            val fallbackOk = runCatching {
                node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }.getOrDefault(false)
            lastClickDiagnostic += ",fallbackActionClick=" + fallbackOk
            return fallbackOk
        }
        return false
    }

    /** 按文本点击；找不到返回 false */
    fun clickByText(candidates: List<String>, preferGesture: Boolean = false): Boolean {
        val node = findClickableByText(candidates) ?: return false
        return clickNode(node, preferGesture)
    }

    /**
     * 单遍遍历当前所有钉钉窗口节点树，同时采集 fullText 与 lines，并附带缓存事件快照。
     * 避免单次判定循环内多次重复走树造成的 IPC 开销。
     */
    fun captureSnapshot(): ScreenSnapshot {
        val recent = recentTexts.toList()
        val signals = signalTexts.toList()
        val roots = dingTalkRoots()
        if (roots.isEmpty()) {
            return ScreenSnapshot(
                fullText = "",
                lines = emptyList(),
                recentLines = recent,
                signalLines = signals,
            )
        }
        val fullTextSb = StringBuilder()
        val linesOut = ArrayList<String>()
        val visited = intArrayOf(0)
        for (root in roots) {
            collectSnapshot(root, fullTextSb, linesOut, depth = 0, visited = visited)
        }
        return ScreenSnapshot(
            fullText = fullTextSb.toString(),
            lines = linesOut,
            recentLines = recent,
            signalLines = signals,
        )
    }

    private fun collectSnapshot(
        node: AccessibilityNodeInfo?,
        fullTextSb: StringBuilder,
        linesOut: MutableList<String>,
        depth: Int,
        visited: IntArray,
    ) {
        if (node == null || depth > SNAPSHOT_MAX_DEPTH || visited[0] >= SNAPSHOT_MAX_NODES) return
        visited[0]++

        val t = runCatching { node.text?.toString() }.getOrNull().orEmpty().trim()
        val d = runCatching { node.contentDescription?.toString() }.getOrNull().orEmpty().trim()
        if (t.isNotEmpty()) fullTextSb.append(t).append(' ')
        if (d.isNotEmpty() && d != t) fullTextSb.append(d).append(' ')

        val line = when {
            t.isNotEmpty() && d.isNotEmpty() && t != d -> "$t $d"
            t.isNotEmpty() -> t
            else -> d
        }
        if (line.isNotEmpty()) {
            linesOut.add(line)
        }

        val count = runCatching { node.childCount }.getOrDefault(0)
        for (i in 0 until count) {
            if (visited[0] >= SNAPSHOT_MAX_NODES) break
            collectSnapshot(runCatching { node.getChild(i) }.getOrNull(), fullTextSb, linesOut, depth + 1, visited)
        }
    }

    /** 读取当前所有钉钉窗口内的文本（兼容 H5 弹窗/浮层多窗口） */
    fun readAllText(): String {
        val roots = dingTalkRoots()
        if (roots.isEmpty()) return ""
        val sb = StringBuilder()
        for (root in roots) {
            collectText(root, sb, 0)
        }
        return sb.toString()
    }

    /**
     * 按**行**读取当前钉钉窗口文本（覆盖多窗口浮层与 WebView 虚拟树）：每一行节点单独成段，行内用空格连接。
     *
     * @return 每一行一个元素；行内文本用空格连接
     */
    fun readTextLines(): List<String> {
        val roots = dingTalkRoots()
        if (roots.isEmpty()) return emptyList()
        val lines = ArrayList<String>()
        for (root in roots) {
            collectLines(root, lines, 0)
        }
        return lines.filter { it.isNotBlank() }
    }

    /**
     * 收集文本行。
     *
     * 判定"一行"的口径：以**叶子容器**为单位 ——
     * 一个节点如果有子节点，就继续往下走；只有没有子节点的节点才贡献文本。
     */
    private fun collectLines(node: AccessibilityNodeInfo?, out: MutableList<String>, depth: Int) {
        if (node == null || depth > 64) return

        if (node.childCount == 0) {
            val t = runCatching { node.text?.toString() }.getOrNull().orEmpty().trim()
            val d = runCatching { node.contentDescription?.toString() }.getOrNull().orEmpty().trim()
            val merged = listOf(t, d).filter { it.isNotEmpty() }.distinct().joinToString(" ")
            if (merged.isNotEmpty()) out.add(merged)
            return
        }

        // 有子节点：把本节点自己可能带的 text/contentDescription 先记下来，再递归
        val selfT = runCatching { node.text?.toString() }.getOrNull().orEmpty().trim()
        val selfD = runCatching { node.contentDescription?.toString() }.getOrNull().orEmpty().trim()
        val self = listOf(selfT, selfD).filter { it.isNotEmpty() }.distinct().joinToString(" ")
        if (self.isNotEmpty()) out.add(self)
        for (i in 0 until node.childCount) {
            collectLines(node.getChild(i), out, depth + 1)
        }
    }

    private fun collectText(node: AccessibilityNodeInfo?, sb: StringBuilder, depth: Int) {
        if (node == null || depth > 64) return
        val t = node.text?.toString().orEmpty().trim()
        val d = node.contentDescription?.toString().orEmpty().trim()
        if (t.isNotEmpty()) sb.append(t).append(' ')
        if (d.isNotEmpty() && d != t) sb.append(d).append(' ')
        for (i in 0 until node.childCount) {
            collectText(node.getChild(i), sb, depth + 1)
        }
    }

    /** 当前前台包名（来自 root 节点） */
    fun foregroundPackage(): String? {
        val root = rootNodeOrNull() ?: return null
        return root.packageName?.toString()
    }

    /** 当前是否存在可见的钉钉窗口（兼容悬浮控制条、通知横幅叠加等场景，不回退到其他应用窗口） */
    fun hasDingTalkWindow(): Boolean {
        val active = rootNodeOrNull()
        if (active != null && active.packageName?.toString() == DingTalkUi.PACKAGE) {
            return true
        }
        val allWindows = runCatching { windows }.getOrNull() ?: return false
        return allWindows.any { win ->
            runCatching { win.root?.packageName?.toString() == DingTalkUi.PACKAGE }.getOrDefault(false)
        }
    }

    /** 上滑手势（用于解锁及列表滑动；起点避开屏下指纹区域 ~640,2100 与中部通知列表） */
    fun swipeUp(): Boolean = GestureExecutor.swipe(300f, 2350f, 300f, 1050f, 240)

    /** 返回键 */
    fun pressBack(): Boolean =
        runCatching { performGlobalAction(GLOBAL_ACTION_BACK) }.getOrDefault(false)
}

/** 纯 Kotlin 多窗口过滤辅助（供无障碍服务与 JVM 单元测试共用，不依赖 Android 类） */
internal object AccessibilityWindowFilter {
    fun shouldIncludeAuxiliaryActiveRoot(
        activePkg: String?,
        selfPkg: String,
        hasDingTalkWindow: Boolean,
    ): Boolean {
        if (!hasDingTalkWindow) return false
        if (activePkg == DingTalkUi.PACKAGE) return true
        if (activePkg == null) return true
        if (activePkg == selfPkg || activePkg == "com.android.systemui" || activePkg == "com.miui.home") {
            return false
        }
        val lower = activePkg.lowercase()
        if (lower.contains("inputmethod") || lower.contains(".ime") || lower.endsWith("ime")) {
            return false
        }
        return true
    }

    /**
     * 判断一条无障碍事件文本是否应写入 recentTexts / signalTexts 历史缓存。
     *
     * 真实系统通知（TYPE_NOTIFICATION_STATE_CHANGED）放行并交由上层时效校验把关；
     * 非通知类的主界面、工作通知列表及消息预览（如上午的「考勤打卡：09:30 极速打卡·成功」）
     * 严禁写入事件缓存，避免在下午进入考勤页后污染结果判定。
     */
    fun shouldCacheAccessibilityEvent(
        isNotificationEvent: Boolean,
        activityClassName: String?,
        snapshot: String,
    ): Boolean {
        if (snapshot.isBlank()) return false
        if (isNotificationEvent) return true
        if (PunchEngine.isDingTalkMainScreen(snapshot)) return false
        if (PunchEngine.isNonAttendanceActivity(activityClassName) &&
            !PunchEngine.hasStrongAttendanceStructure(snapshot)
        ) {
            return false
        }
        if (PunchEngine.isMessagePreviewOnly(snapshot)) return false
        return true
    }
}

/** 纯 Kotlin 文本匹配辅助（供无障碍服务与 JVM 单元测试共用，不依赖 Android 类） */
internal object AccessibilityTextMatcher {
    private val WHITESPACE_REGEX = Regex("\\s+")

    fun compactLabel(raw: String): String =
        raw.replace(WHITESPACE_REGEX, "").trim()

    fun matchesExactLabel(label: String, candidate: String): Boolean {
        if (label == candidate) return true
        val compactCandidate = compactLabel(candidate)
        return compactCandidate.isNotEmpty() && compactLabel(label) == compactCandidate
    }

    fun matchesContainsLabel(label: String, candidate: String): Boolean {
        if (label.contains(candidate)) return true
        val compactCandidate = compactLabel(candidate)
        return compactCandidate.isNotEmpty() && compactLabel(label).contains(compactCandidate)
    }
}