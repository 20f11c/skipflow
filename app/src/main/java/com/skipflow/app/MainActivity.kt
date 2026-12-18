package com.skipflow.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.skipflow.app.ui.EXTRA_SCREEN
import com.skipflow.app.ui.RootApp
import com.skipflow.app.ui.theme.AppTheme
import com.skipflow.app.ui.theme.ThemeMode
import com.skipflow.app.ui.theme.currentThemeMode
import com.skipflow.app.ui.theme.saveThemeMode

/**
 * 应用唯一 Activity：只负责主题外壳与把 Intent 入口交给 [RootApp]。
 *
 * 导航、首页/订阅/设置等页面与业务状态都在 `ui` 包内；这里不承载页面逻辑。
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            // 读用户的外观选择（跟随系统 / 深色 / 浅色）。
            // AppSettings 是同步的 SharedPreferences 读，放在 setContent 外也行，
            // 但这里需要在切换时重组，所以用 remember 包一层。
            var themeMode by remember {
                mutableStateOf<ThemeMode>(currentThemeMode(this@MainActivity))
            }
            // 外观切换只重建 Compose，不碰无障碍服务（提案第 8 节明确要求）
            val dark = when (themeMode) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.DARK -> true
                ThemeMode.LIGHT -> false
            }

            // 系统栏图标必须跟随 App 主题，而不是只跟系统。
            // 上一版就是因为没做这一步，选了深色但状态栏图标还是黑的，
            // 于是把整个外观开关撤掉了。现在显式指定 SystemBarStyle 解决。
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
                    onThemeModeChange = { mode ->
                        saveThemeMode(this@MainActivity, mode)
                        themeMode = mode
                    },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // 悬浮日志是看红果时用的，回到自己界面立刻收掉
        DevLogOverlay.hide()
    }
}
