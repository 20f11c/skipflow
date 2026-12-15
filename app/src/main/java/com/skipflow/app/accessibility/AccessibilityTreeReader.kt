package com.skipflow.app.accessibility

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

/**
 * 无障碍窗口与节点树的只读访问：取前台包名/屏幕框、跨窗口收集可见节点、统一回收句柄。
 *
 * 从 DramaDetector 抽离的纯 IO 层；行为与原实现逐行一致（含回收与 400 节点上限）。
 */
internal object AccessibilityTreeReader {
    const val MAX_SCAN_NODES = 400

    private val NON_TARGET_PACKAGES = setOf(
        "com.skipflow.app",
        "com.skipflow.app.debug",   // 调试版自己
        "com.android.systemui",
        "miui.systemui.plugin",
    )

    fun isNonTarget(pkg: String): Boolean = pkg in NON_TARGET_PACKAGES

    fun foregroundPackage(service: AccessibilityService): String? {
        val windows = try { service.windows } catch (_: Throwable) { emptyList() }
        for (w in windows) {
            if (!w.isActive) continue
            val root = try { w.root } catch (_: Throwable) { null } ?: continue
            try {
                root.packageName?.toString()?.let { return it }
            } finally {
                recycleQuietly(root)
            }
        }
        return try {
            service.rootInActiveWindow?.packageName?.toString()
        } catch (_: Throwable) { null }
    }

    fun screenFrame(service: AccessibilityService): Rect? {
        val windows = try { service.windows } catch (_: Throwable) { emptyList() }
        for (w in windows) {
            if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION || !w.isActive) continue
            val root = w.root ?: continue
            try {
                val r = Rect()
                root.getBoundsInScreen(r)
                if (!r.isEmpty) return r
            } finally {
                @Suppress("DEPRECATION")
                try { root.recycle() } catch (_: Throwable) {}
            }
        }
        val dm = service.resources.displayMetrics
        return Rect(0, 0, dm.widthPixels, dm.heightPixels)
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
    ) {
        val windows = try { service.windows } catch (_: Throwable) { emptyList() }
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
            collectNodes(root, out, shouldStop, onNode)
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
                collectNodes(root, out, shouldStop, onNode)
                if (!containsIdentity(out, before, root)) recycleQuietly(root)
            }
        }
    }

    private fun collectNodes(
        root: AccessibilityNodeInfo,
        out: MutableList<AccessibilityNodeInfo>,
        shouldStop: () -> Boolean,
        onNode: (AccessibilityNodeInfo) -> Unit,
    ) {
        val stack = ArrayDeque<AccessibilityNodeInfo>()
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
            if (!node.text.isNullOrEmpty() ||
                !node.contentDescription.isNullOrEmpty() ||
                !node.viewIdResourceName.isNullOrEmpty() ||
                node.className?.toString()?.contains(DramaRules.AD_RENDER_VIEW_CLASS) == true
            ) {
                out.add(node)
                onNode(node)
            }
            for (i in 0 until node.childCount) {
                stack.add(node.getChild(i) ?: continue)
            }
        }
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
