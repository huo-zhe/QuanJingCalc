package com.rshock.quanjing.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PointF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.rshock.quanjing.auto.ScreenSampler
import com.rshock.quanjing.util.BattleStore
import com.rshock.quanjing.util.ConfigStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 战斗校准（6 点）：
 *  - 前 5 点：5 张角色卡牌位置，只记坐标，不取颜色
 *  - 第 6 点：回合检测点（固定 UI 元素），自动取色保存
 *
 * 校准第 6 点时请处于“我方回合”，之后代打用该点颜色是否为原色判断我方回合。
 */
object BattleCalibrationScreen {

    fun show(ctx: Context, onDone: () -> Unit) {
        val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val metrics = android.util.DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(metrics)
        val screenW = metrics.widthPixels
        val screenH = metrics.heightPixels
        val density = ctx.resources.displayMetrics.density

        fun dp(v: Float): Float = v * density

        val g = BattleStore.load(ctx)
        val points = mutableListOf<PointF>()
        g.cardPoints.take(5).forEach { points.add(PointF(it.x, it.y)) }
        g.turnPoint?.let { points.add(PointF(it.x, it.y)) }

        // 校准时隐藏悬浮球等其它浮层，避免遮挡
        val restoreBall = try { FloatWindow.get(ctx).isVisible() } catch (_: Exception) { false }
        if (restoreBall) {
            try { FloatWindow.get(ctx).hide() } catch (_: Exception) {}
        }

        var selected = -1
        var dragging = false
        var busy = false
        var dpad: MicroAdjustPanel? = null
        var onAdjustRelease: (() -> Unit)? = null
        lateinit var overlay: View
        lateinit var bar: LinearLayout

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

        fun hideDpad() {
            dpad?.hide()
            dpad = null
        }

        fun showDpad() {
            if (dpad == null) {
                dpad = MicroAdjustPanel(
                    ctx, wm,
                    onStep = { dx, dy ->
                        if (selected in points.indices) {
                            val p = points[selected]
                            p.x = (p.x + dx).coerceIn(0f, screenW.toFloat())
                            p.y = (p.y + dy).coerceIn(0f, screenH.toFloat())
                            overlay.invalidate()
                        }
                    },
                    onRelease = { onAdjustRelease?.invoke() },
                    targetProvider = {
                        if (selected in points.indices) points[selected].x to points[selected].y else null
                    },
                    beforeCapture = {
                        try { overlay.alpha = 0f } catch (_: Exception) {}
                        try { bar.alpha = 0f } catch (_: Exception) {}
                    },
                    afterCapture = {
                        try { overlay.alpha = 1f } catch (_: Exception) {}
                        try { bar.alpha = 1f } catch (_: Exception) {}
                    }
                )
            }
            dpad?.show()
            dpad?.updateTarget()
        }

        fun removeAll() {
            hideDpad()
            try { wm.removeView(overlay) } catch (_: Exception) {}
            try { wm.removeView(bar) } catch (_: Exception) {}
            if (restoreBall) {
                try { FloatWindow.get(ctx).show(ConfigStore.load(ctx)) } catch (_: Exception) {}
            }
        }

        fun toast(msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()

        fun restoreViews() {
            try { overlay.visibility = View.VISIBLE } catch (_: Exception) {}
            try { bar.visibility = View.VISIBLE } catch (_: Exception) {}
            if (selected in points.indices) showDpad()
        }

        var turnColorState: Boolean? = null
        var checkingTurnColor = false

        /** 第 6 点松手后检查是否为我方回合白色 */
        fun checkTurnPointColor() {
            if (checkingTurnColor || busy || points.size < 6) return
            checkingTurnColor = true
            val p = points[5]
            try { overlay.visibility = View.INVISIBLE } catch (_: Exception) {}
            try { bar.visibility = View.INVISIBLE } catch (_: Exception) {}
            dpad?.setVisible(false)
            Handler(Looper.getMainLooper()).postDelayed({
                CoroutineScope(Dispatchers.Default).launch {
                    val color = try {
                        ScreenSampler.samplePoints(listOf(p))?.firstOrNull() ?: 0
                    } catch (_: Exception) {
                        0
                    }
                    withContext(Dispatchers.Main) {
                        checkingTurnColor = false
                        try { overlay.visibility = View.VISIBLE } catch (_: Exception) {}
                        try { bar.visibility = View.VISIBLE } catch (_: Exception) {}
                        dpad?.setVisible(true)
                        if (color == 0) {
                            turnColorState = null
                            toast("第 6 点取色失败，请确认截屏服务已启动")
                        } else {
                            val ok = com.rshock.quanjing.core.BattleColor.distance(
                                color,
                                com.rshock.quanjing.core.BattleColor.PLAYER_TURN
                            ) <= com.rshock.quanjing.core.BattleColor.TURN_TOL
                            turnColorState = ok
                            toast(
                                if (ok) "第 6 点颜色正确（我方回合白色）"
                                else "第 6 点颜色不对，请在我方回合重新取点"
                            )
                        }
                        overlay.invalidate()
                    }
                }
            }, 150L)
        }
        onAdjustRelease = { if (selected == 5) checkTurnPointColor() }

        fun confirm() {
            if (busy) return
            if (points.size < 6) {
                toast("请点满 6 个点：先 5 个卡牌位置，再 1 个回合检测点")
                return
            }
            busy = true
            hideDpad()
            try { overlay.visibility = View.INVISIBLE } catch (_: Exception) {}
            try { bar.visibility = View.INVISIBLE } catch (_: Exception) {}
            val turnPoint = points[5]
            Handler(Looper.getMainLooper()).postDelayed({
                CoroutineScope(Dispatchers.Default).launch {
                    val color = try {
                        ScreenSampler.samplePoints(listOf(turnPoint))?.firstOrNull() ?: 0
                    } catch (_: Exception) {
                        0
                    }
                    withContext(Dispatchers.Main) {
                        if (color == 0) {
                            busy = false
                            restoreViews()
                            toast("取色失败，请确认截屏服务已启动")
                        } else if (com.rshock.quanjing.core.BattleColor.distance(
                                color,
                                com.rshock.quanjing.core.BattleColor.PLAYER_TURN
                            ) > com.rshock.quanjing.core.BattleColor.TURN_TOL
                        ) {
                            busy = false
                            restoreViews()
                            toast("第 6 点当前不是我方回合白色(#FFFFFFFF)，请在我方回合重新取点")
                        } else {
                            val gg = BattleStore.load(ctx)
                            gg.cardPoints = points.take(5).map { PointF(it.x, it.y) }.toMutableList()
                            gg.turnPoint = PointF(turnPoint.x, turnPoint.y)
                            gg.turnColor = com.rshock.quanjing.core.BattleColor.PLAYER_TURN
                            gg.enemyColor = com.rshock.quanjing.core.BattleColor.ENEMY_TURN
                            BattleStore.save(ctx, gg)
                            removeAll()
                            toast("已保存：第 6 点比对为白色(#FFFFFFFF)")
                            onDone()
                        }
                    }
                }
            }, 150L)
        }

        overlay = object : View(ctx) {
            private val cardFill = Paint().apply {
                color = 0x8800FFFF.toInt(); style = Paint.Style.FILL; isAntiAlias = true
            }
            private val turnFill = Paint().apply {
                color = 0xCCFFAA00.toInt(); style = Paint.Style.STROKE
                strokeWidth = dp(8.5f); isAntiAlias = true
            }
            private val dotFill = Paint().apply {
                color = 0xFFFFFFFF.toInt(); style = Paint.Style.FILL; isAntiAlias = true
            }
            private val dotStroke = Paint().apply {
                color = 0xFF000000.toInt(); style = Paint.Style.STROKE
                strokeWidth = dp(1.5f); isAntiAlias = true
            }
            private val stroke = Paint().apply { color = 0xFFFFFFFF.toInt(); style = Paint.Style.STROKE; strokeWidth = dp(2f); isAntiAlias = true }
            private val selStroke = Paint().apply { color = 0xFFFFFF00.toInt(); style = Paint.Style.STROKE; strokeWidth = dp(4f); isAntiAlias = true }
            private val textPaint = Paint().apply {
                color = Color.YELLOW
                textSize = dp(16f)
                isAntiAlias = true
                setShadowLayer(8f, 0f, 0f, Color.BLACK)
            }

            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                if (points.size >= 6) {
                    val status = when (turnColorState) {
                        true -> "第6点：颜色正确（我方回合白色）"
                        false -> "第6点：颜色不对，请在我方回合重取"
                        null -> "第6点：颜色检查中…"
                    }
                    canvas.drawText(status, dp(14f), dp(34f), textPaint)
                }

                points.forEachIndexed { i, p ->
                    if (i == 5) {
                        // 只有第 6 点用“颜色环+准心”
                        canvas.drawCircle(p.x, p.y, dp(10.75f), turnFill)
                        canvas.drawCircle(p.x, p.y, dp(16f), stroke)
                        canvas.drawCircle(p.x, p.y, dp(3.5f), dotFill)
                        canvas.drawCircle(p.x, p.y, dp(3.5f), dotStroke)
                        if (i == selected) canvas.drawCircle(p.x, p.y, dp(21f), selStroke)
                    } else {
                        // 前 5 个卡牌点保持普通圆点并编号
                        canvas.drawCircle(p.x, p.y, dp(14f), cardFill)
                        canvas.drawCircle(p.x, p.y, dp(14f), stroke)
                        val lp = Paint(textPaint).apply {
                            color = Color.BLACK; textSize = dp(13f)
                        }
                        canvas.drawText("${i + 1}", p.x - dp(6f), p.y + dp(5f), lp)
                        if (i == selected) canvas.drawCircle(p.x, p.y, dp(22f), selStroke)
                    }
                }
            }

            override fun onTouchEvent(e: MotionEvent): Boolean {
                if (busy) return true
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> {
                        var hit = -1
                        var min = Float.MAX_VALUE
                        points.forEachIndexed { i, p ->
                            val d = Math.hypot((e.x - p.x).toDouble(), (e.y - p.y).toDouble()).toFloat()
                            if (d < min && d < dp(40f)) { min = d; hit = i }
                        }
                        if (hit >= 0) {
                            selected = hit
                            dragging = true
                            showDpad()
                        } else if (points.size < 6) {
                            // 新增点位时不要弹放大镜，避免挡住画面
                            hideDpad()
                            points.add(PointF(e.x, e.y))
                            selected = points.size - 1
                            dragging = true
                        } else {
                            selected = -1
                            hideDpad()
                        }
                        invalidate()
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (dragging && selected in 0 until points.size) {
                            points[selected].x = e.x.coerceIn(0f, screenW.toFloat())
                            points[selected].y = e.y.coerceIn(0f, screenH.toFloat())
                            invalidate()
                            dpad?.updateTarget()
                            dpad?.refreshPosition()
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        val wasTurnPoint = selected == 5
                        dragging = false
                        if (wasTurnPoint) checkTurnPointColor()
                        return true
                    }
                }
                return true
            }
        }

        val btnBg = android.graphics.drawable.GradientDrawable().apply {
            setColor(0x88000000.toInt()); setStroke(2, 0x88FFFFFF.toInt()); cornerRadius = 30f
        }
        fun mkBtn(text: String): Button = Button(ctx).apply {
            this.text = text
            setTextColor(0xFFFFFFFF.toInt())
            background = btnBg
            stateListAnimator = null
            layoutParams = LinearLayout.LayoutParams((82 * density).toInt(), (42 * density).toInt()).apply {
                bottomMargin = (6 * density).toInt()
            }
        }

        val okBtn = mkBtn("确定")
        val clearBtn = mkBtn("清空")
        val cancelBtn = mkBtn("退出")

        val tip = TextView(ctx).apply {
            setTextColor(0xFFFFEB3B.toInt())
            textSize = 12f
            setPadding(0, 0, 0, (6 * density).toInt())
        }

        // 和图4类似的左侧竖排按钮，放在屏幕中部偏上，不挡底部游戏按钮
        bar = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((8 * density).toInt(), (8 * density).toInt(), (8 * density).toInt(), (8 * density).toInt())
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xE61E1E2E.toInt())
                cornerRadius = (12 * density)
                setStroke(2, 0x88FFFFFF.toInt())
            }
            addView(tip)
            addView(okBtn); addView(clearBtn); addView(cancelBtn)
        }

        okBtn.setOnClickListener { confirm() }
        clearBtn.setOnClickListener {
            if (busy) return@setOnClickListener
            points.clear(); selected = -1; overlay.invalidate()
        }
        cancelBtn.setOnClickListener {
            if (busy) return@setOnClickListener
            removeAll()
        }

        val overlayLp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_FULLSCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0; y = 0
        }.ignoreSafeArea()

        val barLp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            x = (8 * density).toInt()
            y = -(40 * density).toInt()
        }.ignoreSafeArea()

        try { wm.addView(overlay, overlayLp) } catch (_: Exception) {}
        try { wm.addView(bar, barLp) } catch (_: Exception) {}
    }
}
