package com.skipflow.app.accessibility

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.util.IdentityHashMap

/**
 * 无障碍窗口与节点树的只读访问：取前台包名/屏幕框、跨窗口收集可见节点、统一回收句柄。
 *
 * 从 DramaDetector 抽离的纯 IO 层；行为与原实现逐行一致（含回收与 400 节点上限）。
 */
internal object AccessibilityTreeReader {
    const val MAX_SCAN_NODES = 400
    /** 单节点文本上限、整页文本上限：防止长文本页在扫描热路径 GC 抖动（Kimi优化方案 B5）。 */
    private const val MAX_NODE_TEXT_CHARS = 256
    private const val MAX_PAGE_TEXT_CHARS = 8192

    private val NON_TARGET_PACKAGES = setOf(
        "com.skipflow.app",
        "com.skipflow.app.debug",   // 调试版自己
        "com.android.systemui",
        "miui.systemui.plugin",
    )

    fun isNonTarget(pkg: String): Boolean = pkg in NON_TARGET_PACKAGES

    /** 取窗口列表；整个扫描周期只取一次，避免反复跨进程枚举。 */
    fun windowsOf(service: AccessibilityService): List<AccessibilityWindowInfo> =
        try { service.windows } catch (_: Throwable) { emptyList() }

    data class ActiveWindow(
        val packageName: String?,
        val frame: Rect,
    )

    enum class ScanSkip {
        NONE,
        NO_WINDOW,
        NON_TARGET,
        UNSUPPORTED,
    }

    data class ScanResult(
        val packageName: String?,
        val frame: Rect,
        val skip: ScanSkip,
    )

    private fun displayFrame(service: AccessibilityService): Rect {
        val dm = service.resources.displayMetrics
        return Rect(0, 0, dm.widthPixels, dm.heightPixels)
    }

    private fun recyclePrefetched(
        prefetched: IdentityHashMap<AccessibilityWindowInfo, AccessibilityNodeInfo>,
        fallbackRoot: AccessibilityNodeInfo?,
    ) {
        for (root in prefetched.values) recycleQuietly(root)
        prefetched.clear()
        recycleQuietly(fallbackRoot)
    }

    /**
     * 一次扫描完成：取窗口、确定前台包名/屏幕框、按包名过滤、收集节点。
     *
     * 活动窗口的 root 在解析包名和屏幕框时先取一次，随后收集节点时直接复用，
     * 避免同一窗口在一次扫描里重复做 root IPC。
     */
    fun collectScan(
        service: AccessibilityService,
        out: MutableList<AccessibilityNodeInfo>,
        shouldStop: () -> Boolean = { false },
        onNode: (AccessibilityNodeInfo) -> Unit = {},
        pageText: StringBuilder? = null,
        supported: (String) -> Boolean = { true },
    ): ScanResult {
        val windows = windowsOf(service)
        val prefetched = IdentityHashMap<AccessibilityWindowInfo, AccessibilityNodeInfo>()
        var pkg: String? = null
        var frame: Rect? = null
        for (w in windows) {
            if (!w.isActive) continue
            val root = try { w.root } catch (_: Throwable) { null } ?: continue
            prefetched[w] = root
            if (pkg == null) {
                pkg = runCatching { root.packageName?.toString() }.getOrNull()
            }
            if (frame == null && w.type == AccessibilityWindowInfo.TYPE_APPLICATION) {
                val r = Rect()
                root.getBoundsInScreen(r)
                if (!r.isEmpty) frame = r
            }
        }
        var fallbackRoot: AccessibilityNodeInfo? = null
        if (pkg == null) {
            try {
                fallbackRoot = service.rootInActiveWindow
                pkg = fallbackRoot?.packageName?.toString()
            } catch (_: Throwable) {
                // 保持 null
            }
        }
        val resolvedPkg = pkg
        val resultFrame = frame ?: displayFrame(service)
        if (resolvedPkg == null) {
            recyclePrefetched(prefetched, fallbackRoot)
            return ScanResult(null, resultFrame, ScanSkip.NO_WINDOW)
        }
        if (isNonTarget(resolvedPkg)) {
            recyclePrefetched(prefetched, fallbackRoot)
            return ScanResult(resolvedPkg, resultFrame, ScanSkip.NON_TARGET)
        }
        if (!supported(resolvedPkg)) {
            recyclePrefetched(prefetched, fallbackRoot)
            return ScanResult(resolvedPkg, resultFrame, ScanSkip.UNSUPPORTED)
        }

        val stack = ArrayDeque<AccessibilityNodeInfo>()
        for (win in windows) {
            if (win.type != AccessibilityWindowInfo.TYPE_APPLICATION &&
                win.type != AccessibilityWindowInfo.TYPE_SYSTEM
            ) continue
            val cached = prefetched.remove(win)
            val root = cached ?: try { win.root } catch (_: Throwable) { null } ?: continue
            val winPkg = runCatching { root.packageName?.toString() }.getOrNull()
            if (winPkg == null || isNonTarget(winPkg) || (!win.isActive && winPkg != resolvedPkg)) {
                recycleQuietly(root)
                continue
            }
            val before = out.size
            collectNodes(root, out, shouldStop, onNode, pageText, stack)
            if (!containsIdentity(out, before, root)) recycleQuietly(root)
        }
        recyclePrefetched(prefetched, null)

        if (out.isEmpty()) {
            val root = fallbackRoot ?: try { service.rootInActiveWindow } catch (_: Throwable) { null }
            fallbackRoot = null
            if (root != null) {
                val before = out.size
                collectNodes(root, out, shouldStop, onNode, pageText, stack)
                if (!containsIdentity(out, before, root)) recycleQuietly(root)
            }
        }
        recycleQuietly(fallbackRoot)
        return ScanResult(resolvedPkg, resultFrame, ScanSkip.NONE)
    }

    /**
     * 一次遍历同时取「活动窗口包名」和「活动应用窗口的屏幕框」。
     *
     * 原来 foregroundPackage() 和 screenFrame() 各自枚举一次 windows，
     * 再加上 collectFromAllWindows() 的第三次枚举，一次扫描要做 3 次 IPC。
     */
    fun activeWindow(
        service: AccessibilityService,
        windows: List<AccessibilityWindowInfo>,
    ): ActiveWindow {
        var pkg: String? = null
        var frame: Rect? = null
        for (w in windows) {
            if (!w.isActive) continue
            val root = try { w.root } catch (_: Throwable) { null } ?: continue
            try {
                if (pkg == null) {
                    pkg = runCatching { root.packageName?.toString() }.getOrNull()
                }
                if (frame == null && w.type == AccessibilityWindowInfo.TYPE_APPLICATION) {
                    val r = Rect()
                    root.getBoundsInScreen(r)
                    if (!r.isEmpty) frame = r
                }
            } finally {
                recycleQuietly(root)
            }
        }
        if (pkg == null) {
            var fallbackRoot: AccessibilityNodeInfo? = null
            try {
                fallbackRoot = service.rootInActiveWindow
                pkg = fallbackRoot?.packageName?.toString()
            } catch (_: Throwable) {
                // 保持 null，由调用方按无障碍未就绪处理
            } finally {
                recycleQuietly(fallbackRoot)
            }
        }
        if (frame == null) {
            frame = displayFrame(service)
        }
        return ActiveWindow(pkg, frame!!)
    }

    fun foregroundPackage(service: AccessibilityService): String? {
        return activeWindow(service, windowsOf(service)).packageName
    }

    fun screenFrame(service: AccessibilityService): Rect? {
        return activeWindow(service, windowsOf(service)).frame
    }

    /**
     * 收集所有可见窗口节点。
     *
     * @param shouldStop 每个节点出栈前调用；为 true 时立即停止（检测被挂起时用）。
     * @param onNode 每加入一个节点回调，用于让调用方感知截断（检测器用它维护看门狗）。
     */
    fun collectFromAllWindows(
        service: AccessibilityService,
        out: MutableList<AccessibilityNodeInfo>,
        fgPkg: String,
        shouldStop: () -> Boolean = { false },
        onNode: (AccessibilityNodeInfo) -> Unit = {},
        pageText: StringBuilder? = null,
    ) {
        collectFromAllWindows(service, windowsOf(service), out, fgPkg, shouldStop, onNode, pageText)
    }

    /** 复用已取得的窗口列表收集节点。 */
    fun collectFromAllWindows(
        service: AccessibilityService,
        windows: List<AccessibilityWindowInfo>,
        out: MutableList<AccessibilityNodeInfo>,
        fgPkg: String,
        shouldStop: () -> Boolean = { false },
        onNode: (AccessibilityNodeInfo) -> Unit = {},
        pageText: StringBuilder? = null,
    ) {
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        for (win in windows) {
            if (win.type != AccessibilityWindowInfo.TYPE_APPLICATION &&
                win.type != AccessibilityWindowInfo.TYPE_SYSTEM
            ) continue
            val root = try { win.root } catch (_: Throwable) { null } ?: continue
            val pkg = runCatching { root.packageName?.toString() }.getOrNull()
            // 跳过的窗口要把 root 回收掉，否则句柄泄漏
            if (pkg == null || isNonTarget(pkg) || (!win.isActive && pkg != fgPkg)) {
                recycleQuietly(root)
                continue
            }
            val before = out.size
            collectNodes(root, out, shouldStop, onNode, pageText, stack)
            // 根节点通常没有文案、不会被加进 out，需要单独回收。
            // 原来用 out.none { it === root } 判断 —— 那是每处理一个窗口
            // 就把整个节点列表线性扫一遍（150 个节点 × N 个窗口）。
            // 改成只在「本窗口新增的区间」里找，代价与新增节点数成正比。
            if (!containsIdentity(out, before, root)) recycleQuietly(root)
        }
        if (out.isEmpty()) {
            val root = try { service.rootInActiveWindow } catch (_: Throwable) { null }
            if (root != null) {
                val before = out.size
                collectNodes(root, out, shouldStop, onNode, pageText, stack)
                if (!containsIdentity(out, before, root)) recycleQuietly(root)
            }
        }
    }

    private fun collectNodes(
        root: AccessibilityNodeInfo,
        out: MutableList<AccessibilityNodeInfo>,
        shouldStop: () -> Boolean,
        onNode: (AccessibilityNodeInfo) -> Unit,
        pageText: StringBuilder?,
        stack: ArrayDeque<AccessibilityNodeInfo>,
    ) {
        stack.clear()
        stack.add(root)
        var visited = 0
        while (stack.isNotEmpty()) {
            if (shouldStop()) {
                // 检测被挂起时扫描可能中途打断；栈里尚未出队的句柄也要回收。
                while (stack.isNotEmpty()) recycleQuietly(stack.removeLast())
                return
            }
            // 节点数保护：超出上限就收手，剩下的句柄统一回收。
            // 不设上限时，店铺商品列表这类页面会把单帧拖到几十毫秒。
            if (++visited > MAX_SCAN_NODES) {
                while (stack.isNotEmpty()) recycleQuietly(stack.removeLast())
                return
            }
            val node = stack.removeLast()
            val visible = try { node.isVisibleToUser } catch (_: Throwable) { false }
            if (!visible) {
                // 不可见子树整棵跳过，同时回收这一个句柄避免长时间运行后句柄泄漏
                recycleQuietly(node)
                continue
            }
            val text = node.text
            val desc = node.contentDescription
            val keep = !text.isNullOrEmpty() ||
                !desc.isNullOrEmpty() ||
                !node.viewIdResourceName.isNullOrEmpty() ||
                node.className?.contains(DramaRules.AD_RENDER_VIEW_CLASS) == true
            if (keep) {
                out.add(node)
                onNode(node)
                if (pageText != null) {
                    appendCapped(pageText, text)
                    appendCapped(pageText, desc)
                }
            }
            for (i in 0 until node.childCount) {
                stack.add(node.getChild(i) ?: continue)
            }
            // 可见但未被保留的节点（无文案/无 id 的布局容器）也要回收；
            // root 的回收由外层统一做，避免重复 recycle。
            if (!keep && node !== root) recycleQuietly(node)
        }
    }

    /**
     * 限长追加整页文本：单节点截断到 [MAX_NODE_TEXT_CHARS]，总量不超过 [MAX_PAGE_TEXT_CHARS]。
     * 上限远大于现有规则的所有 pageTextLen 阈值（最大 minPageTextLen=200）与正则输入上限（4096）。
     */
    private fun appendCapped(pageText: StringBuilder, value: CharSequence?) {
        if (value.isNullOrEmpty() || pageText.length >= MAX_PAGE_TEXT_CHARS) return
        val room = MAX_PAGE_TEXT_CHARS - pageText.length
        val take = minOf(value.length, MAX_NODE_TEXT_CHARS, room)
        if (take > 0) pageText.append(value, 0, take).append(' ')
    }

    /** 从 [from] 开始按引用查找，避免每次都扫整个列表。 */
    private fun containsIdentity(
        list: List<AccessibilityNodeInfo>,
        from: Int,
        target: AccessibilityNodeInfo,
    ): Boolean {
        for (i in from until list.size) {
            if (list[i] === target) return true
        }
        return false
    }

    @Suppress("DEPRECATION")
    fun recycleQuietly(node: AccessibilityNodeInfo?) {
        if (node == null) return
        try { node.recycle() } catch (_: Throwable) {}
    }

    @Suppress("DEPRECATION")
    fun recycleAll(nodes: List<AccessibilityNodeInfo>) {
        for (n in nodes) recycleQuietly(n)
    }
}
