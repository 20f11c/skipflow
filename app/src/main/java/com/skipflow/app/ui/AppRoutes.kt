package com.skipflow.app.ui

import com.skipflow.app.ui.kit.AppTab
import java.util.Locale

const val EXTRA_SCREEN = "screen"

/** 规则尚未加载时的兜底检查包名。真正适配哪些应用由规则包里的 packageName 决定。 */
const val FALLBACK_TARGET_PKG = "com.phoenix.read"

const val ROUTE_HOME = "home"
const val ROUTE_SOURCES = "sources"
const val ROUTE_SOURCES_ALL = "sources-all"
const val ROUTE_SETTINGS = "settings"
const val ROUTE_DIAG = "diag"
const val ROUTE_LOG = "log"
const val DETAIL_PREFIX = "detail|"
const val RULES_PREFIX = "rules|"

fun routeFor(extra: String?): String = when (extra?.lowercase(Locale.US)) {
    "subscribe" -> ROUTE_SOURCES
    "settings" -> ROUTE_SETTINGS
    "a11y" -> ROUTE_DIAG
    "devlog" -> ROUTE_LOG
    else -> ROUTE_HOME
}

fun tabOf(route: String): AppTab = when {
    route == ROUTE_SOURCES || route == ROUTE_SOURCES_ALL ||
        route.startsWith(DETAIL_PREFIX) || route.startsWith(RULES_PREFIX) -> AppTab.Sources
    // 日志是二级页面，从首页「最近活动」进入；归属首页 tab
    route == ROUTE_LOG -> AppTab.Home
    route == ROUTE_SETTINGS || route == ROUTE_DIAG -> AppTab.Settings
    else -> AppTab.Home
}

fun routeOf(tab: AppTab): String = when (tab) {
    AppTab.Home -> ROUTE_HOME
    AppTab.Sources -> ROUTE_SOURCES
    AppTab.Settings -> ROUTE_SETTINGS
}
