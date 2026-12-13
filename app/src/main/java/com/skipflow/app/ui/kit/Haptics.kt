package com.skipflow.app.ui.kit

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView

/**
 * 触感反馈。
 *
 * 直接走 View.performHapticFeedback 而不是 Compose 的 HapticFeedbackType：
 * 后者在不同 Compose 版本里常量名变过，而这个 App 的最低版本是 24，用平台常量最稳。
 * 开关、分段、危险操作各给一种，别到处都用同一个"哒"。
 */
class TapFeedback(private val view: View) {

    /** 普通点击 / 切换。 */
    fun tap() {
        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    }

    /** 有后果的动作：删除、清空、重置。 */
    fun strong() {
        val constant = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.CONFIRM
        } else {
            HapticFeedbackConstants.LONG_PRESS
        }
        view.performHapticFeedback(constant)
    }
}

@Composable
fun rememberTapFeedback(): TapFeedback {
    val view = LocalView.current
    return remember(view) { TapFeedback(view) }
}
