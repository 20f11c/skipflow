package com.skipflow.capture

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

data class CollectorApp(val packageName: String, val label: String)

/** Explicit allowlist. Empty selection always means collect nothing. */
object CollectorPolicy {
    private const val PREFS = "collector_policy"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_PACKAGES = "selected_packages"

    fun enabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, false)
    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putInt("schema_version", 1).putBoolean(KEY_ENABLED, enabled)
            .putLong("updated_at", System.currentTimeMillis()).apply()
    }
    fun selected(context: Context): Set<String> = prefs(context).getStringSet(KEY_PACKAGES, emptySet())?.toSet().orEmpty()
    fun setSelected(context: Context, packages: Set<String>) {
        prefs(context).edit().putInt("schema_version", 1).putStringSet(KEY_PACKAGES, packages.toSet())
            .putLong("updated_at", System.currentTimeMillis()).apply()
    }
    fun allows(context: Context, packageName: String?): Boolean = enabled(context) &&
        !packageName.isNullOrBlank() && packageName in selected(context) && packageName != context.packageName

    fun launchableApps(context: Context): List<CollectorApp> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val matches = if (Build.VERSION.SDK_INT >= 33) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION") pm.queryIntentActivities(intent, 0)
        }
        return matches.mapNotNull { info ->
            val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
            if (pkg == context.packageName) return@mapNotNull null
            CollectorApp(pkg, info.loadLabel(pm)?.toString()?.ifBlank { pkg } ?: pkg)
        }.distinctBy { it.packageName }.sortedBy { it.label.lowercase() }
    }

    fun pruneUninstalled(context: Context) {
        val installed = launchableApps(context).mapTo(mutableSetOf()) { it.packageName }
        val old = selected(context)
        if (!installed.containsAll(old)) setSelected(context, old.intersect(installed))
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
