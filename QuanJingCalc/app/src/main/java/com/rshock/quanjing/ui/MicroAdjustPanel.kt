package com.rshock.quanjing.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import com.rshock.quanjing.auto.ScreenCaptureService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.min

/**
 * 校准微调放大镜：
 *  - 圆形放大显示当前点位附近画面；
 *  - 在放大镜里拖动即可对点位做亚像素级微调；
 *  - 不再使用方向键面板。
 */
class MicroAdjustPanel(
    private val ctx: Context,
    private val wm: WindowManager,
    private val onStep: (Float, Float) -> Unit,
    private val onRelease: () -> Unit = {},
    private val targetProvider: (() -> Pair<Float, Float>?)? = null,
    private val beforeCapture: (() -> Unit)? = null,
    private val afterCapture: (() -> Unit)? = null
) {

    private val density = ctx.resources.displayMetrics.density
    private var root: FrameLayout? = null
    private var lp: WindowManager.LayoutParams? = null
    private var mag: MagView? = null
    private var captureJob: Job? = null
    private var panelSizePx = 0
    private var follower: MagnifierFollower? = null

    private fun dp(v: Float): Int = (v * density).toInt()
    private fun dpf(v: Float): Float = v * density

    private fun type(): Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    else @Suppress("DEPRECATION")
    WindowManager.LayoutParams.TYPE_PHONE

    fun isShowing(): Boolean = root != null

    fun show() {
        if (root != null) {
            root?.alpha = 1f
            updateTarget()
            followTarget(0f)
            refreshScreen()
            setVisible(true)
            return
        }
        panelSizePx = dp(160f)
        val panel = FrameLayout(ctx)
        val view = MagView()
        mag = view
        panel.addView(
            view,
            FrameLayout.LayoutParams(panelSizePx, panelSizePx)
        )

        val metrics = android.util.DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(metrics)
        follower = MagnifierFollower(
            panelSizePx, metrics.widthPixels, metrics.heightPixels, dp(18f), dp(12f)
        )
        targetProvider?.invoke()?.let { follower?.reset(it.first) }

        val params = WindowManager.LayoutParams(
            panelSizePx, panelSizePx, type(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }.ignoreSafeArea()

        root = panel
        lp = params
        try {
            wm.addView(panel, params)
        } catch (_: Exception) {
            root = null
            lp = null
            mag = null
            return
        }

        updateTarget()
        followTarget(0f)
        captureScreen()
    }

    fun hide() {
        captureJob?.cancel()
        captureJob = null
        try { afterCapture?.invoke() } catch (_: Exception) {}
        root?.alpha = 1f
        try { root?.let { wm.removeView(it) } } catch (_: Exception) {}
        root = null
        lp = null
        mag = null
    }

    /** 临时隐藏但仍保留位置，用于取色时避开点位 */
    fun setVisible(visible: Boolean) {
        try {
            root?.visibility = if (visible) View.VISIBLE else View.INVISIBLE
        } catch (_: Exception) {
        }
    }

    fun updateTarget() {
        val p = targetProvider?.invoke() ?: return
        mag?.setTarget(p.first, p.second)
    }

    /** 切换点位时刷新一次截图 */
    fun refreshScreen() {
        captureScreen()
    }

    /** 直接拖动点位时只跟随位置，不重新截图 */
    fun refreshPosition() {
        followTarget(0f)
    }

    private fun followTarget(moveDx: Float) {
        val p = targetProvider?.invoke() ?: return
        val params = lp ?: return
        val f = follower ?: return
        val (x, y) = f.update(p.first, p.second, moveDx)
        if (params.x != x || params.y != y) {
            params.x = x
            params.y = y
            try { wm.updateViewLayout(root, params) } catch (_: Exception) {}
        }
    }

    private fun captureScreen() {
        if (captureJob?.isActive == true) return
        captureJob = CoroutineScope(Dispatchers.Default).launch {
            // 只把 View 透明化，窗口保留：触摸仍可用，画面也不会被截进去
            withContext(Dispatchers.Main) {
                beforeCapture?.invoke()
                root?.alpha = 0f
            }
            delay(260L)
            try { ScreenCaptureService.instance?.capture()?.recycle() } catch (_: Exception) {}
            delay(60L)
            var bmp = try { ScreenCaptureService.instance?.capture() } catch (_: Exception) { null }
            var retry = 0
            while (bmp == null && retry < 3) {
                retry++
                delay(150L)
                bmp = try { ScreenCaptureService.instance?.capture() } catch (_: Exception) { null }
            }
            withContext(Dispatchers.Main) {
                if (root != null) {
                    root?.alpha = 1f
                    if (bmp != null) mag?.setBitmap(bmp)
                } else {
                    try { bmp?.recycle() } catch (_: Exception) {}
                }
                afterCapture?.invoke()
            }
        }
    }

    private inner class MagView : View(ctx) {

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val clipPath = Path()
        private val src = Rect()
        private val dst = RectF()
        private var bmp: Bitmap? = null
        private var targetX = 0f
        private var targetY = 0f
        private var lastRawX = 0f
        private var lastRawY = 0f
        private var dragging = false

        fun setTarget(x: Float, y: Float) {
            targetX = x
            targetY = y
            invalidate()
        }

        fun setBitmap(b: Bitmap?) {
            if (bmp === b) return
            try { bmp?.recycle() } catch (_: Exception) {}
            bmp = b
            invalidate()
        }

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            try { bmp?.recycle() } catch (_: Exception) {}
            bmp = null
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val size = min(width, height).toFloat()
            val cx = width / 2f
            val cy = height / 2f
            val r = size / 2f - dpf(2f)

            // 圆形底
            paint.style = Paint.Style.FILL
            paint.color = 0xEE11151F.toInt()
            canvas.drawCircle(cx, cy, r, paint)

            val b = bmp
            if (b != null && !b.isRecycled) {
                val half = 55
                val left = (targetX - half).toInt().coerceIn(0, (b.width - half * 2).coerceAtLeast(1))
                val top = (targetY - half).toInt().coerceIn(0, (b.height - half * 2).coerceAtLeast(1))
                val right = (left + half * 2).coerceAtMost(b.width)
                val bottom = (top + half * 2).coerceAtMost(b.height)
                src.set(left, top, right, bottom)

                canvas.save()
                clipPath.reset()
                clipPath.addCircle(cx, cy, r - dpf(4f), Path.Direction.CW)
                canvas.clipPath(clipPath)

                dst.set(cx - r, cy - r, cx + r, cy + r)
                paint.isFilterBitmap = false
                canvas.drawBitmap(b, src, dst, paint)
                paint.isFilterBitmap = true

                // 像素网格
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = dpf(0.6f)
                paint.color = 0x33FFFFFF
                val step = (dst.width() / 8f).coerceAtLeast(1f)
                var gx = dst.left + step
                while (gx < dst.right) {
                    canvas.drawLine(gx, dst.top, gx, dst.bottom, paint)
                    gx += step
                }
                var gy = dst.top + step
                while (gy < dst.bottom) {
                    canvas.drawLine(dst.left, gy, dst.right, gy, paint)
                    gy += step
                }
                canvas.restore()
            } else {
                paint.style = Paint.Style.FILL
                paint.color = 0xFF9AA4B2.toInt()
                paint.textAlign = Paint.Align.CENTER
                paint.textSize = dpf(13f)
                canvas.drawText("微调", cx, cy, paint)
            }

            // 十字准星
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dpf(1.2f)
            paint.color = 0xCCFFFFFF.toInt()
            canvas.drawLine(cx - dpf(18f), cy, cx + dpf(18f), cy, paint)
            canvas.drawLine(cx, cy - dpf(18f), cx, cy + dpf(18f), paint)
            paint.color = 0xAA000000.toInt()
            canvas.drawCircle(cx, cy, dpf(2.2f), paint)

            // 外圈
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dpf(2.5f)
            paint.color = 0xCCFFFFFF.toInt()
            canvas.drawCircle(cx, cy, r, paint)
            paint.strokeWidth = dpf(1f)
            paint.color = 0x99000000.toInt()
            canvas.drawCircle(cx, cy, r - dpf(2f), paint)

            // 底部提示
            paint.style = Paint.Style.FILL
            paint.color = 0xB3000000.toInt()
            val label = "拖动微调"
            paint.textSize = dpf(11f)
            paint.textAlign = Paint.Align.CENTER
            val tw = paint.measureText(label)
            val ty = cy + r - dpf(13f)
            canvas.drawRoundRect(
                RectF(cx - tw / 2f - dpf(7f), ty - dpf(9f), cx + tw / 2f + dpf(7f), ty + dpf(5f)),
                dpf(6f), dpf(6f), paint
            )
            paint.color = Color.WHITE
            canvas.drawText(label, cx, ty, paint)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    lastRawX = event.rawX
                    lastRawY = event.rawY
                    dragging = true
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging) return true
                    val dx = (event.rawX - lastRawX) * 0.05f
                    val dy = (event.rawY - lastRawY) * 0.05f
                    if (abs(dx) >= 0.25f || abs(dy) >= 0.25f) {
                        onStep(dx, dy)
                        updateTarget()
                        followTarget(dx)
                        lastRawX = event.rawX
                        lastRawY = event.rawY
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        dragging = false
                        onRelease()
                        followTarget(0f)
                    }
                    return true
                }
            }
            return true
        }
    }
}
