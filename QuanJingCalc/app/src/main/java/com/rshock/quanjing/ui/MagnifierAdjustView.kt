package com.rshock.quanjing.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import com.rshock.quanjing.auto.ScreenCaptureService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.min

/**
 * 校准用的圆形放大镜微调 View（参考 ScreenColorPicker 的放大镜思路）。
 * 拖动放大镜内部即可对当前点位做细调。
 */
class MagnifierAdjustView(
    context: Context,
    private val onStep: (Float, Float) -> Unit,
    private val onRelease: () -> Unit,
    private val targetProvider: (() -> Pair<Float, Float>?)? = null,
    private val positionRequest: ((Float, Float, Float) -> Unit)? = null,
    private val beforeCapture: (() -> Unit)? = null,
    private val afterCapture: (() -> Unit)? = null,
    private val removeFromWindow: (() -> Unit)? = null,
    private val addToWindow: (() -> Unit)? = null
) : View(context) {

    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val clipPath = Path()
    private val src = Rect()
    private val dst = RectF()

    private var bmp: Bitmap? = null
    private var lastRawX = 0f
    private var lastRawY = 0f
    private var lastMoveDx = 0f
    private var dragging = false
    private var captureJob: kotlinx.coroutines.Job? = null

    private fun dpf(v: Float): Float = v * density

    init {
        setBackgroundColor(Color.TRANSPARENT)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
    }

    /** 首次加入窗口后手动启动，截图时需要移出窗口再移回，不能靠 onAttached 自动触发 */
    fun start() {
        captureScreen()
    }

    /** 切换点位时调用：只刷这一次，不做定时刷新 */
    fun refreshScreen() {
        captureScreen()
    }

    private fun captureScreen() {
        if (captureJob?.isActive == true) return
        captureJob = CoroutineScope(Dispatchers.Default).launch {
            // 必须先等主线程真正隐藏点位/按钮，再开始计时
            withContext(Dispatchers.Main) {
                beforeCapture?.invoke()
                if (removeFromWindow != null) removeFromWindow.invoke()
                else visibility = INVISIBLE
            }
            delay(260L)
            // 丢弃隐藏前可能残留的一帧
            try { ScreenCaptureService.instance?.capture()?.recycle() } catch (_: Exception) {}
            delay(60L)
            var b = try { ScreenCaptureService.instance?.capture() } catch (_: Exception) { null }
            var retry = 0
            while (b == null && retry < 3) {
                retry++
                delay(150L)
                b = try { ScreenCaptureService.instance?.capture() } catch (_: Exception) { null }
            }
            withContext(Dispatchers.Main) {
                if (addToWindow != null) addToWindow.invoke()
                else visibility = VISIBLE
                if (isAttachedToWindow) {
                    if (b != null) setBitmap(b)
                } else {
                    try { b?.recycle() } catch (_: Exception) {}
                }
                afterCapture?.invoke()
            }
        }
    }

    private fun setBitmap(b: Bitmap?) {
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
        if (size <= 0f) return
        val cx = width / 2f
        val cy = height / 2f
        val r = size / 2f - dpf(2f)

        paint.style = Paint.Style.FILL
        paint.color = 0xEE11151F.toInt()
        canvas.drawCircle(cx, cy, r, paint)

        val target = targetProvider?.invoke()
        val b = bmp
        if (target != null && b != null && !b.isRecycled) {
            val half = 55
            val left = (target.first - half).toInt().coerceIn(0, (b.width - half * 2).coerceAtLeast(1))
            val top = (target.second - half).toInt().coerceIn(0, (b.height - half * 2).coerceAtLeast(1))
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

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dpf(1.2f)
        paint.color = 0xCCFFFFFF.toInt()
        canvas.drawLine(cx - dpf(18f), cy, cx + dpf(18f), cy, paint)
        canvas.drawLine(cx, cy - dpf(18f), cx, cy + dpf(18f), paint)
        paint.color = 0xAA000000.toInt()
        canvas.drawCircle(cx, cy, dpf(2.2f), paint)

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dpf(2.5f)
        paint.color = 0xCCFFFFFF.toInt()
        canvas.drawCircle(cx, cy, r, paint)
        paint.strokeWidth = dpf(1f)
        paint.color = 0x99000000.toInt()
        canvas.drawCircle(cx, cy, r - dpf(2f), paint)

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

        if (target != null) positionRequest?.invoke(target.first, target.second, lastMoveDx)
    }

    fun resetMove() {
        lastMoveDx = 0f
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
                    lastMoveDx = dx
                    lastRawX = event.rawX
                    lastRawY = event.rawY
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    dragging = false
                    onRelease()
                }
                return true
            }
        }
        return true
    }
}
