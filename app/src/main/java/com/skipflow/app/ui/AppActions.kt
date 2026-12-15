package com.skipflow.app.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.compose.ui.graphics.Color

/** 首页副标题。 */
internal fun buildSubtitle(enabledCount: Int, a11yConnected: Boolean): String {
    val tail = if (a11yConnected) "无障碍已连接" else "等待系统连接"
    return "$enabledCount 个规则源生效 · $tail"
}

internal val STAT_COLORS = listOf(
    Color(0xFFE8513C),
    Color(0xFF7A5AF8),
    Color(0xFF2F7DF6),
    Color(0xFF1B7F3B),
)

internal fun hostNameOf(url: String): String = try {
    java.net.URI(url).host ?: url
} catch (_: Throwable) {
    url
}

internal fun isIgnoringBattery(ctx: Context): Boolean {
    val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
    return pm.isIgnoringBatteryOptimizations(ctx.packageName)
}

internal fun isInstalled(ctx: Context, pkg: String): Boolean = try {
    ctx.packageManager.getPackageInfo(pkg, 0)
    true
} catch (_: Throwable) {
    false
}

internal fun requestIgnoreBattery(ctx: Context) = runCatching {
    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
        .setData(Uri.parse("package:${ctx.packageName}"))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    ctx.startActivity(intent)
}.onFailure { toast(ctx, "请在系统设置里手动允许后台运行") }

internal fun openNotificationSettings(ctx: Context) = runCatching {
    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    ctx.startActivity(intent)
}.onFailure {
    runCatching {
        ctx.startActivity(
            Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

internal fun openUrl(ctx: Context, url: String) = runCatching {
    ctx.startActivity(
        Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )
}.onFailure { toast(ctx, "打不开浏览器，请手动访问：$url") }

internal fun copyToClipboard(ctx: Context, text: String) {
    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
    cm.setPrimaryClip(android.content.ClipData.newPlainText("skipflow-diagnostics", text))
}

internal fun toast(ctx: Context, text: String) {
    Toast.makeText(ctx, text, Toast.LENGTH_SHORT).show()
}
