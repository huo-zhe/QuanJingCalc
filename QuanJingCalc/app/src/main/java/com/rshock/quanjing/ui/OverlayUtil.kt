package com.rshock.quanjing.ui

import android.os.Build
import android.view.WindowManager

/**
 * 让悬浮窗/校准层覆盖整块物理屏幕（忽略状态栏、导航栏、刘海安全区）。
 * 所有需要按屏幕坐标取点/取色的窗口都应调用。
 */
fun WindowManager.LayoutParams.ignoreSafeArea(): WindowManager.LayoutParams {
    flags = flags or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        layoutInDisplayCutoutMode =
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        layoutInDisplayCutoutMode =
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        setFitInsetsTypes(0)
    }
    return this
}
