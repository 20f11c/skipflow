package com.skipflow.app.util

import android.content.Context
import android.os.PowerManager
import androidx.core.app.NotificationManagerCompat

/** 电池优化白名单状态。 */
fun isIgnoringBattery(ctx: Context): Boolean {
    val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
    return pm.isIgnoringBatteryOptimizations(ctx.packageName)
}

/** 通知权限是否开启。 */
fun areNotificationsEnabled(ctx: Context): Boolean =
    NotificationManagerCompat.from(ctx).areNotificationsEnabled()

/** 包是否已安装（只做存在性判断）。 */
fun isPackageInstalled(ctx: Context, pkg: String): Boolean = try {
    ctx.packageManager.getPackageInfo(pkg, 0)
    true
} catch (_: Throwable) {
    false
}
