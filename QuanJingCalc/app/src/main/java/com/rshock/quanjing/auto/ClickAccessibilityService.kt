package com.rshock.quanjing.auto

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.util.DisplayMetrics
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class ClickAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile var instance: ClickAccessibilityService? = null
    }

    private fun screenSize(): Pair<Int, Int> {
        return try {
            val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val m = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(m)
            m.widthPixels to m.heightPixels
        } catch (_: Exception) {
            0 to 0
        }
    }

    private fun clampX(x: Float, w: Int): Float =
        if (w > 1) x.coerceIn(0f, (w - 1).toFloat()) else x.coerceAtLeast(0f)

    private fun clampY(y: Float, h: Int): Float =
        if (h > 1) y.coerceIn(0f, (h - 1).toFloat()) else y.coerceAtLeast(0f)

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    fun tap(x: Float, y: Float): Boolean {
        val (w, h) = screenSize()
        val tx = clampX(x, w)
        val ty = clampY(y, h)
        val path = Path().apply {
            moveTo(tx, ty)
            lineTo(clampX(tx + 1f, w), clampY(ty + 1f, h))
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, 50)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, null)
    }

    /** 新增：从 (x,y) 滑到 (x+dx, y+dy)，用于上拉大招 / 下拉防御 / 划动 */
    fun swipe(x: Float, y: Float, dx: Float, dy: Float, durationMs: Long = 400L): Boolean {
        val (w, h) = screenSize()
        val sx = clampX(x, w)
        val sy = clampY(y, h)
        var ex = clampX(x + dx, w)
        var ey = clampY(y + dy, h)
        if (ex == sx && ey == sy) {
            ex = clampX(sx + 1f, w)
            ey = clampY(sy + 1f, h)
        }
        val path = Path().apply {
            moveTo(sx, sy)
            lineTo(ex, ey)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()

        val done = AtomicBoolean(false)
        val latch = CountDownLatch(1)
        val callback = object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                done.set(true)
                latch.countDown()
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                done.set(false)
                latch.countDown()
            }
        }
        val dispatched = dispatchGesture(gesture, callback, null)
        if (dispatched) {
            // 等系统真正把整个滑动注入完，再做下一个动作
            try {
                latch.await(durationMs + 700L, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        return dispatched && done.get()
    }
}