package com.skipflow.app.accessibility

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

/**
 * 无障碍节点树采集。
 *
 * 职责边界：只负责「从当前所有窗口读出一棵过滤后的节点列表」，
 * 不做任何检测、判定或动作。检测逻辑（DramaDetector）通过本类拿到
 * 原始节点，避免采集细节与判定条件揉在一起。
 *
 * 采集规则与旧实现逐条一致：跳过不可见子树、只保留带文案/viewId/广告渲染视图类
 * 的节点、单帧最多 [MAX_SCAN_NODES] 个节点、跳过非目标窗口。
 */
class NodeTreeCollector(private val service: AccessibilityService) {

    companion object {
        val NON_TARGET_PACKAGES = setOf(
            "com.skipflow.app",
            "com.skipflow.app.debug",   // 调试版自己
            "com.android.systemui",
            "miui.systemui.plugin",
        )

        /** 单帧最多遍历多少个节点（原 MAX_SCAN_NODES = 400）。 */
        private const val MAX_SCAN_NODES = 400
    }

    /**
     * 采集当前前台应用的节点。
     *
     * @param fgPkg 前台包名，用于决定哪些窗口有资格参与采集
     * @param shouldStop 每处理一个节点回调一次，返回 true 立刻中断（用户拖动悬浮条时用）
     */
    fun collect(fgPkg: String, shouldStop: () -> Boolean): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>()
        collectFromAllWindows(out, fgPkg, shouldStop)
        return out
    }

    /** 当前前台窗口所属包名；拿不到返回 null。 */
    fun foregroundPackage(): String? {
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

    /** 当前前台应用窗口的屏幕矩形；读不到退回整个屏幕尺寸。 */
    fun screenFrame(): Rect? {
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

    @Suppress("DEPRECATION")
    fun recycleAll(nodes: List<AccessibilityNodeInfo>) {
        for (n in nodes) recycleQuietly(n)
    }

    private fun collectNodes(
        root: AccessibilityNodeInfo,
        out: MutableList<AccessibilityNodeInfo>,
        shouldStop: () -> Boolean,
    ) {
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.add(root)
        var visited = 0
        while (stack.isNotEmpty()) {
            if (shouldStop()) return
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
            }
            for (i in 0 until node.childCount) {
                stack.add(node.getChild(i) ?: continue)
            }
        }
    }

    private fun collectFromAllWindows(
        out: MutableList<AccessibilityNodeInfo>,
        fgPkg: String,
        shouldStop: () -> Boolean,
    ) {
        val windows = try { service.windows } catch (_: Throwable) { emptyList() }
        for (win in windows) {
            if (win.type != AccessibilityWindowInfo.TYPE_APPLICATION &&
                win.type != AccessibilityWindowInfo.TYPE_SYSTEM
            ) continue
            val root = try { win.root } catch (_: Throwable) { null } ?: continue
            val pkg = runCatching { root.packageName?.toString() }.getOrNull()
            // 跳过的窗口要把 root 回收掉，否则句柄泄漏
            if (pkg == null || pkg in NON_TARGET_PACKAGES || (!win.isActive && pkg != fgPkg)) {
                recycleQuietly(root)
                continue
            }
            val before = out.size
            collectNodes(root, out, shouldStop)
            // 根节点通常没有文案、不会被加进 out，需要单独回收。
            if (!containsIdentity(out, before, root)) recycleQuietly(root)
        }
        if (out.isEmpty()) {
            val root = try { service.rootInActiveWindow } catch (_: Throwable) { null }
            if (root != null) {
                val before = out.size
                collectNodes(root, out, shouldStop)
                if (!containsIdentity(out, before, root)) recycleQuietly(root)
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
    private fun recycleQuietly(node: AccessibilityNodeInfo?) {
        if (node == null) return
        try { node.recycle() } catch (_: Throwable) {}
    }
}
