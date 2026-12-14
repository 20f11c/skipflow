package com.skipflow.app.ui.navigation

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import com.skipflow.app.ui.kit.AppTab
import java.util.Locale

/** 路由常量与映射：保持与旧 MainActivity 完全一致的字符串格式。 */
object Routes {
    const val HOME = "home"
    const val SOURCES = "sources"
    const val SETTINGS = "settings"
    const val DIAG = "diag"
    const val LOG = "log"
    const val DETAIL_PREFIX = "detail|"
    const val RULES_PREFIX = "rules|"

    fun forExtra(extra: String?): String = when (extra?.lowercase(Locale.US)) {
        "subscribe" -> SOURCES
        "settings" -> SETTINGS
        "a11y" -> DIAG
        "devlog" -> LOG
        else -> HOME
    }

    fun tabOf(route: String): AppTab = when {
        route == SOURCES || route.startsWith(DETAIL_PREFIX) || route.startsWith(RULES_PREFIX) ->
            AppTab.Sources
        // 日志是二级页面，从首页「最近活动」进入；归属首页 tab
        route == LOG -> AppTab.Home
        route == SETTINGS || route == DIAG -> AppTab.Settings
        else -> AppTab.Home
    }

    fun of(tab: AppTab): String = when (tab) {
        AppTab.Home -> HOME
        AppTab.Sources -> SOURCES
        AppTab.Settings -> SETTINGS
    }
}

/**
 * 显式路由栈。
 *
 * 原来的栈是 MainActivity 里的 `rememberSaveable { mutableStateOf(arrayListOf(route)) }`，
 * 这里抽出同样的入栈/出栈语义，并把栈序列化成 List<String> 以便配置变更后恢复。
 */
class NavState(initial: List<String>) {
    var stack by mutableStateOf(initial)
        private set

    val route: String get() = stack.last()

    val tab: AppTab get() = Routes.tabOf(route)

    fun navigateTo(target: String) {
        stack = arrayListOf(target)
    }

    fun push(target: String) {
        stack = ArrayList(stack) + target
    }

    /** 出栈；已经是根路由时返回 false。 */
    fun pop(): Boolean {
        if (stack.size <= 1) return false
        stack = stack.dropLast(1)
        return true
    }

    companion object {
        val Saver: Saver<NavState, Any> = listSaver(
            save = { it.stack },
            restore = { NavState(it) },
        )
    }
}

@Composable
fun rememberNavState(initialExtra: String?): NavState =
    rememberSaveable(saver = NavState.Saver) { NavState(listOf(Routes.forExtra(initialExtra))) }
