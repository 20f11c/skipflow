package com.skipflow.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import com.skipflow.app.ui.RootApp
import com.skipflow.app.ui.theme.AppTheme
import com.skipflow.app.ui.theme.ThemeMode
import com.skipflow.app.ui.vm.AppViewModel

/**
 * 应用入口。
 *
 * 这里只做三件事：建立内容视图、把外观模式写入系统栏样式、交给 [RootApp] 导航。
 * 页面业务状态在各自的 ViewModel 里，页面组件只接收参数和回调。
 */
class MainActivity : ComponentActivity() {

    private val appVm: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val themeMode = appVm.themeMode
            val dark = when (themeMode) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.DARK -> true
                ThemeMode.LIGHT -> false
            }

            // 系统栏图标必须跟随 App 主题，而不是只跟系统。
            // 上一版就是因为没做这一步，选了深色但状态栏图标还是黑的。
            LaunchedEffect(dark) {
                enableEdgeToEdge(
                    statusBarStyle = if (dark) {
                        SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(
                            android.graphics.Color.TRANSPARENT,
                            android.graphics.Color.TRANSPARENT,
                        )
                    },
                    navigationBarStyle = if (dark) {
                        SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(
                            android.graphics.Color.TRANSPARENT,
                            android.graphics.Color.TRANSPARENT,
                        )
                    },
                )
            }

            AppTheme(themeMode = themeMode) {
                RootApp(
                    initialExtra = intent?.getStringExtra(EXTRA_SCREEN),
                    themeMode = themeMode,
                    onThemeModeChange = { mode -> appVm.onThemeModeChange(mode) },
                    appVm = appVm,
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // 悬浮日志是看红果时用的，回到自己界面立刻收掉
        DevLogOverlay.hide()
    }

    private companion object {
        const val EXTRA_SCREEN = "screen"
    }
}
