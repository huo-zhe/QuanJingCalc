package com.rshock.quanjing.ui

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.rshock.quanjing.auto.BattleRunner
import com.rshock.quanjing.util.BattleStore
import com.rshock.quanjing.auto.AutoRunner
import com.rshock.quanjing.core.Advice
import com.rshock.quanjing.core.Suggestion
import com.rshock.quanjing.util.ConfigStore
import com.rshock.quanjing.util.HistoryStore
import com.rshock.quanjing.util.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import com.rshock.quanjing.auto.ClickAccessibilityService

class FloatWindow private constructor(private val ctx: Context) {

    companion object {
        private const val PREF = "qj_ball"
        private const val KEY_SHOWING = "showing"
        private const val KEY_MODE = "ball_mode"

        @Volatile private var instance: FloatWindow? = null

        fun get(ctx: Context): FloatWindow =
            instance ?: synchronized(this) {
                instance ?: FloatWindow(ctx.applicationContext).also { instance = it }
            }

        fun reset() {
            synchronized(this) { instance = null }
        }
    }

    @Volatile private var isFullAutoRunning = false
    private var fullAutoJob: kotlinx.coroutines.Job? = null

    private fun startFullAuto() {
        val r = rois
        if (r?.full == null || r.auto == null) {
            showToast("请先完成两套校准")
            return
        }
        isFullAutoRunning = true
        // 悬浮球变红 + 显示"停"
        (ball as? TextView)?.apply {
            text = "停"
            val sizeDp = SettingsStore.ballSizeDp
            val alpha = SettingsStore.ballAlpha
            val shape = SettingsStore.ballShape
            val sizePx = (sizeDp * ctx.resources.displayMetrics.density).toInt()
            val alphaInt = (alpha * 255).toInt().coerceIn(0, 255)
            // 红色的半透明底色
            val redColor = (alphaInt shl 24) or 0xFF4444

            background = android.graphics.drawable.GradientDrawable().apply {
                if (shape == "circle") {
                    this.shape = android.graphics.drawable.GradientDrawable.OVAL
                } else {
                    this.shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                    cornerRadius = sizePx * 0.15f
                }
                setColor(redColor)
            }
        }
        fullAutoJob = CoroutineScope(Dispatchers.Default).launch {
            try {
                AutoRunner.runFullAuto(
                    roiSet = r,
                    onProgress = { msg ->
                        mainHandler.post { showToast(msg) }
                    },
                    shouldStop = { !isFullAutoRunning },
                    onLeaderFound = { report ->
                        mainHandler.post {
                            // 弹领袖面板
                            showResultPanel(report)
                        }
                    }
                )
            } catch (e: Exception) {
                mainHandler.post { showToast("全自动已停止") }
            } finally {
                mainHandler.post { resetBall() }
            }
        }
    }

    private fun stopFullAuto() {
        isFullAutoRunning = false
        fullAutoJob?.cancel()
        fullAutoJob = null
        resetBall()
    }

    private fun resetBall() {
        isFullAutoRunning = false
        applyModeAppearance()
    }

    // ==================== 悬浮球两模式：全 / 战 ====================

    private fun prefs() = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    private fun ballMode(): String {
        val m = prefs().getString(KEY_MODE, "recruit") ?: "recruit"
        return if (m == "battle") "battle" else "recruit"
    }

    private fun setBallMode(mode: String) {
        prefs().edit().putString(KEY_MODE, mode).apply()
        applyModeAppearance()
    }

    private fun modeLabel(mode: String): String = when (mode) {
        "battle" -> "战"
        else -> "全"
    }

    private fun modeName(mode: String): String = when (mode) {
        "battle" -> "战斗代打"
        else -> "征才"
    }

    private fun modeColor(mode: String): Int = when (mode) {
        "battle" -> 0xD9822B
        else -> 0x4A90D9
    }

    private fun nextMode(): String = when (ballMode()) {
        "recruit" -> "battle"
        else -> "recruit"
    }

    /** 按当前模式和外观设置重绘悬浮球 */
    private fun renderBall(label: String, rgb: Int) {
        val tv = ball as? TextView ?: return
        tv.text = label
        tv.textSize = SettingsStore.ballSizeDp * 0.36f
        val sizeDp = SettingsStore.ballSizeDp
        val alpha = SettingsStore.ballAlpha
        val shape = SettingsStore.ballShape
        val sizePx = (sizeDp * ctx.resources.displayMetrics.density).toInt()
        val alphaInt = (alpha * 255).toInt().coerceIn(0, 255)
        val color = (alphaInt shl 24) or (rgb and 0xFFFFFF)
        tv.background = android.graphics.drawable.GradientDrawable().apply {
            if (shape == "circle") {
                this.shape = android.graphics.drawable.GradientDrawable.OVAL
            } else {
                this.shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                cornerRadius = sizePx * 0.15f
            }
            setColor(color)
        }
    }

    private fun applyModeAppearance() {
        if (isFullAutoRunning || BattleRunner.isRunning()) return
        renderBall(modeLabel(ballMode()), modeColor(ballMode()))
    }

    // ==================== 战斗启动 ====================

    private fun startBattleFromBall(fromBeginning: Boolean) {
        val bg = BattleStore.load(ctx)
        if (bg.cardPoints.size < 5 || bg.turnPoint == null) {
            // 未校准：先进入战斗校准，保存后自动继续启动代打
            android.util.Log.d("QJ_Battle", "未校准，先打开战斗校准")
            com.rshock.quanjing.ui.BattleCalibrationScreen.show(ctx) {
                mainHandler.postDelayed({
                    startBattleFromBall(fromBeginning)
                }, 300L)
            }
            return
        }

        val ok = BattleRunner.start(
            ctx,
            fromBeginning,
            onProgress = { msg -> android.util.Log.d("QJ_Battle", msg) },
            onFinish = { msg ->
                mainHandler.post {
                    android.util.Log.d("QJ_Battle", msg)
                    hideBattlePanel()
                    ball?.visibility = View.VISIBLE
                    resetBall()
                }
            }
        )
        if (ok) {
            if (BattleRunner.isRunning()) {
                // 不再显示红色“停”，改为代打小面板
                ball?.visibility = View.GONE
                showBattlePanel()
            }
        } else {
            android.util.Log.d("QJ_Battle", "代打条件不足，请先在战斗设置里检查")
        }
    }

    private var battlePanel: View? = null
    private var battlePanelBody: LinearLayout? = null
    private var battleTurnLabel: TextView? = null
    private var battlePauseBtn: Button? = null
    private var battlePanelCollapsed = false
    private var battlePanelTicker: Runnable? = null
    private var battlePanelLp: WindowManager.LayoutParams? = null
    private var ballX = 12
    private var ballY = 200

    private fun hideBattlePanel() {
        battlePanelTicker?.let { mainHandler.removeCallbacks(it) }
        battlePanelTicker = null
        try { battlePanel?.let { wm.removeView(it) } } catch (_: Exception) {}
        battlePanel = null
        battlePanelBody = null
        battleTurnLabel = null
        battlePauseBtn = null
        battlePanelLp = null
    }

    private fun clampBattlePanel() {
        val panel = battlePanel ?: return
        val lp = battlePanelLp ?: return
        if (panel.width <= 0 || panel.height <= 0) return
        val metrics = android.util.DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(metrics)
        lp.x = lp.x.coerceIn(0, (metrics.widthPixels - panel.width).coerceAtLeast(0))
        lp.y = lp.y.coerceIn(0, (metrics.heightPixels - panel.height).coerceAtLeast(0))
        try { wm.updateViewLayout(panel, lp) } catch (_: Exception) {}
    }

    private fun updateBattlePanelState() {
        val paused = BattleRunner.isPaused()
        battlePauseBtn?.text = if (paused) "继续" else "暂停"
        battleTurnLabel?.text = "第${BattleStore.load(ctx).currentTurn}回合"
        battleTurnLabel?.setTextColor(
            if (paused) 0xFFFFD54F.toInt() else 0xFFFFFFFF.toInt()
        )
    }

    private fun showBattlePanel() {
        hideBattlePanel()
        battlePanelCollapsed = true
        val density = ctx.resources.displayMetrics.density
        val panel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xEE1E1E2E.toInt())
                cornerRadius = 14 * density
                setStroke((1 * density).toInt(), 0xAAFFFFFF.toInt())
            }
            setPadding(
                (10 * density).toInt(), (8 * density).toInt(),
                (10 * density).toInt(), (8 * density).toInt()
            )
        }

        fun smallBtn(text: String, onClick: () -> Unit): Button = Button(ctx).apply {
            this.text = text
            textSize = 12f
            setTextColor(0xFFFFFFFF.toInt())
            setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
            stateListAnimator = null
            setPadding(0, 0, 0, 0)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xFF3A4150.toInt())
                cornerRadius = (6 * density).toFloat()
                setStroke((1 * density).toInt(), 0xFF5A6478.toInt())
            }
            setOnClickListener { onClick() }
        }

        val header = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val dragHandle = TextView(ctx).apply {
            text = "≡"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(0xFF9CD0FF.toInt())
        }
        dragHandle.setOnTouchListener(object : View.OnTouchListener {
            var downX = 0f
            var downY = 0f
            var startX = 0
            var startY = 0
            override fun onTouch(v: View?, e: MotionEvent): Boolean {
                val lp = battlePanelLp ?: return false
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = e.rawX; downY = e.rawY
                        startX = lp.x; startY = lp.y
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dm = ctx.resources.displayMetrics
                        val maxX = (dm.widthPixels - panel.width).coerceAtLeast(0)
                        val maxY = (dm.heightPixels - panel.height).coerceAtLeast(0)
                        lp.x = (startX + (e.rawX - downX).toInt()).coerceIn(0, maxX)
                        lp.y = (startY + (e.rawY - downY).toInt()).coerceIn(0, maxY)
                        try { wm.updateViewLayout(panel, lp) } catch (_: Exception) {}
                        return true
                    }
                    else -> return true
                }
            }
        })
        header.addView(dragHandle, LinearLayout.LayoutParams((24 * density).toInt(), (34 * density).toInt()))
        val pauseBtn = smallBtn("暂停") {
            if (BattleRunner.isPaused()) BattleRunner.resume() else BattleRunner.pause()
            updateBattlePanelState()
        }
        battlePauseBtn = pauseBtn
        header.addView(pauseBtn, LinearLayout.LayoutParams(0, (34 * density).toInt(), 1f).apply {
            marginStart = (4 * density).toInt()
        })
        header.addView(smallBtn("重打") {
            BattleRunner.stop()
            hideBattlePanel()
            ball?.visibility = View.VISIBLE
            mainHandler.postDelayed({ startBattleFromBall(true) }, 500L)
        }, LinearLayout.LayoutParams(0, (34 * density).toInt(), 1f).apply {
            marginStart = (4 * density).toInt()
        })
        panel.addView(header)

        val secondRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (4 * density).toInt(), 0, 0)
        }
        val stopDot = smallBtn("停") {
            BattleRunner.stop()
            hideBattlePanel()
            ball?.visibility = View.VISIBLE
        }.apply {
            textSize = 12f
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xFFD32F2F.toInt())
                shape = android.graphics.drawable.GradientDrawable.OVAL
            }
        }
        secondRow.addView(stopDot, LinearLayout.LayoutParams((26 * density).toInt(), (30 * density).toInt()))
        val collapseBtn = smallBtn("展开") {
            battlePanelCollapsed = !battlePanelCollapsed
            battlePanelBody?.visibility = if (battlePanelCollapsed) View.GONE else View.VISIBLE
            (secondRow.getChildAt(1) as? Button)?.text = if (battlePanelCollapsed) "展开" else "收起"
            panel.post { clampBattlePanel() }
        }.apply { text = if (battlePanelCollapsed) "展开" else "收起" }
        secondRow.addView(collapseBtn, LinearLayout.LayoutParams(0, (30 * density).toInt(), 1f).apply {
            marginStart = (4 * density).toInt()
        })
        val turnLabel = TextView(ctx).apply {
            text = "第${BattleStore.load(ctx).currentTurn}回合"
            textSize = 12f
            gravity = Gravity.CENTER
            setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
            setTextColor(0xFFFFFFFF.toInt())
        }
        battleTurnLabel = turnLabel
        turnLabel.setOnClickListener { showTurnInputDialog() }
        secondRow.addView(turnLabel, LinearLayout.LayoutParams(0, (30 * density).toInt(), 1f).apply {
            marginStart = (4 * density).toInt()
        })
        panel.addView(secondRow)

        val body = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (6 * density).toInt(), 0, 0)
            visibility = View.GONE
        }
        battlePanelBody = body

        val row1 = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (4 * density).toInt(), 0, 0)
        }
        row1.addView(smallBtn("异常") {
            BattleRunner.pause(); updateBattlePanelState(); showAbnormalPanel()
        }, LinearLayout.LayoutParams(0, (32 * density).toInt(), 1f))
        row1.addView(smallBtn("队伍") {
            BattleRunner.pause(); updateBattlePanelState(); showTeamPicker()
        }, LinearLayout.LayoutParams(0, (32 * density).toInt(), 1f).apply {
            marginStart = (4 * density).toInt()
        })
        body.addView(row1)

        val row2 = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (4 * density).toInt(), 0, 0)
        }
        row2.addView(smallBtn("设置") {
            BattleRunner.pause(); updateBattlePanelState(); openMainPage("open_battle_settings")
        }, LinearLayout.LayoutParams(0, (32 * density).toInt(), 1f))
        row2.addView(smallBtn("校准") {
            BattleRunner.stop(); hideBattlePanel(); ball?.visibility = View.VISIBLE
            com.rshock.quanjing.ui.BattleCalibrationScreen.show(ctx) {}
        }, LinearLayout.LayoutParams(0, (32 * density).toInt(), 1f).apply {
            marginStart = (4 * density).toInt()
        })
        body.addView(row2)

        panel.addView(body)

        battlePanelLp = WindowManager.LayoutParams(
            (200 * density).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = ballX
            y = ballY
        }.ignoreSafeArea()
        val lp = battlePanelLp!!

        battlePanel = panel
        try { wm.addView(panel, lp) } catch (_: Exception) {
            battlePanel = null
            return
        }
        panel.post { clampBattlePanel() }
        updateBattlePanelState()
        battlePanelTicker = object : Runnable {
            override fun run() {
                if (!BattleRunner.isRunning()) {
                    hideBattlePanel()
                    ball?.visibility = View.VISIBLE
                    return
                }
                updateBattlePanelState()
                mainHandler.postDelayed(this, 1000L)
            }
        }
        mainHandler.postDelayed(battlePanelTicker!!, 1000L)
    }

    private var ball: View? = null
    private var trashView: View? = null
    private var roiOverlay: View? = null
    private lateinit var wm: WindowManager
    private var isRebuilding = false

    private var rois: ConfigStore.RoiSet? = null

    private val mainHandler = Handler(Looper.getMainLooper())

    private fun setShowing(v: Boolean) = prefs().edit().putBoolean(KEY_SHOWING, v).apply()

    fun show(rois: ConfigStore.RoiSet) {
        if (ball != null) return
        if (!isRebuilding && prefs().getBoolean(KEY_SHOWING, false)) return

        this.rois = rois
        wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager

        val sizeDp = SettingsStore.ballSizeDp
        val alpha = SettingsStore.ballAlpha
        val shape = SettingsStore.ballShape
        val sizePx = (sizeDp * ctx.resources.displayMetrics.density).toInt()
        val alphaInt = (alpha * 255).toInt().coerceIn(0, 255)
        val mode = ballMode()
        val bgColor = (alphaInt shl 24) or (modeColor(mode) and 0xFFFFFF)

        val ballView = TextView(ctx).apply {
            text = modeLabel(mode)
            textSize = (sizeDp * 0.36f)
            setTextColor(0xFFFFFFFF.toInt())
            gravity = Gravity.CENTER
            background = android.graphics.drawable.GradientDrawable().apply {
                if (shape == "circle") {
                    this.shape = android.graphics.drawable.GradientDrawable.OVAL
                } else {
                    this.shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                    cornerRadius = sizePx * 0.15f
                }
                setColor(bgColor)
            }
        }

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

        val lp = WindowManager.LayoutParams(
            sizePx, sizePx, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                    or WindowManager.LayoutParams.FLAG_FULLSCREEN, // ★ 全屏
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START

            // ★ 加上初始位置，比如距离左边 50，距离顶部 300
            x = 50
            y = 500

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                setFitInsetsTypes(0)
            }

            // ★ 关键：无视所有系统安全区
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                setFitInsetsTypes(0)
            }
        }

        ballView.setOnTouchListener(object : View.OnTouchListener {
            private var ix = 0; private var iy = 0
            private var tx = 0f; private var ty = 0f
            private var downT = 0L
            private var moved = false
            private var longTriggered = false

            private val longRunnable = Runnable {
                if (!moved && !longTriggered) {
                    longTriggered = true
                    showLongPressMenu()
                }
            }

            override fun onTouch(v: View?, e: MotionEvent): Boolean {
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> {
                        ix = lp.x; iy = lp.y
                        tx = e.rawX; ty = e.rawY
                        downT = System.currentTimeMillis()
                        moved = false
                        longTriggered = false
                        ballView.postDelayed(longRunnable, 500)
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = e.rawX - tx; val dy = e.rawY - ty
                        if (Math.abs(dx) > 10 || Math.abs(dy) > 10) {
                            moved = true
                            if (trashView == null) {
                                val tv = TextView(ctx).apply {
                                    text = "🗑 松手关闭"
                                    textSize = 16f
                                    setTextColor(0xFFFFFFFF.toInt())
                                    gravity = Gravity.CENTER
                                    setBackgroundColor(0xCCFF4444.toInt())
                                    setPadding(30, 20, 30, 20)
                                }
                                val tlp = WindowManager.LayoutParams(
                                    WindowManager.LayoutParams.WRAP_CONTENT,
                                    WindowManager.LayoutParams.WRAP_CONTENT,
                                    type, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                                    PixelFormat.TRANSLUCENT
                                ).apply {
                                    gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                                    y = 150
                                }
                                try { wm.addView(tv, tlp); trashView = tv } catch (_: Exception) {}
                            }
                        }

                        // ★ 强制获取绝对物理屏幕尺寸
                        val screenW = ctx.resources.displayMetrics.widthPixels
                        val wmMetrics = android.util.DisplayMetrics()
                        @Suppress("DEPRECATION")
                        wm.defaultDisplay.getRealMetrics(wmMetrics)
                        val screenH = wmMetrics.heightPixels

                        // ★ 用物理高度限制边界，让它能拖到最底下
                        lp.x = (ix + dx.toInt()).coerceIn(0, screenW - sizePx)
                        lp.y = (iy + dy.toInt()).coerceIn(0, screenH - sizePx)

                        wm.updateViewLayout(ballView, lp)
                        ballX = lp.x
                        ballY = lp.y
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        ballView.removeCallbacks(longRunnable)
                        trashView?.let { try { wm.removeView(it) } catch (_: Exception) {}; trashView = null }

                        // ★ 关闭按钮的判定区域也需要用真实物理高度
                        val screenW = ctx.resources.displayMetrics.widthPixels
                        val wmMetrics = android.util.DisplayMetrics()
                        @Suppress("DEPRECATION")
                        wm.defaultDisplay.getRealMetrics(wmMetrics)
                        val screenH = wmMetrics.heightPixels

                        val ballCenterX = lp.x + sizePx / 2f
                        val ballCenterY = lp.y + sizePx / 2f
                        val closeZoneTop = screenH - 250f // 底部 250 像素内算作关闭区

                        if (ballCenterY > closeZoneTop &&
                            Math.abs(ballCenterX - screenW / 2f) < screenW * 0.2f) {
                            try { wm.removeView(ballView) } catch (_: Exception) {}
                            ball = null
                            setShowing(false)
                            return true
                        }

                        if (!moved && !longTriggered && System.currentTimeMillis() - downT < 500) {
                            runOneClick()
                        }
                    }
                }
                return true
            }
        })

        try {
            wm.addView(ballView, lp)
            ball = ballView
            ballX = lp.x
            ballY = lp.y
            setShowing(true)
        } catch (_: Exception) {}
    }

    fun rebuild(newRois: ConfigStore.RoiSet? = null) {
        if (newRois != null) rois = newRois
        val r = rois ?: return
        isRebuilding = true
        try { ball?.let { wm.removeView(it) } } catch (_: Exception) {}
        ball = null
        show(r)
        isRebuilding = false
    }

    private fun runOneClick() {
        if (isFullAutoRunning) {
            stopFullAuto()
            return
        }
        if (BattleRunner.isRunning()) {
            BattleRunner.stop()
            showToast("已停止代打")
            return
        }
        // 按当前悬浮球模式分发
        when (ballMode()) {
            "battle" -> {
                startBattleFromBall(true)
                return
            }
        }
        val r = rois ?: return
        ball?.visibility = View.GONE

        val isPanelMode = SettingsStore.mode == "panel"

        CoroutineScope(Dispatchers.Default).launch {
            try {
                val report = AutoRunner.analyze(r)
                mainHandler.post {
                    ball?.visibility = View.VISIBLE

                    when (report) {
                        is AutoRunner.Report2.Failed -> {
                            if (SettingsStore.debugMode) showFailDebugPanel(report)
                            else showToast("识别失败：${report.reason}")
                        }
                        is AutoRunner.Report2.Success -> {
                            if (isPanelMode) {
                                showResultPanel(report) // 走面板模式：弹列表
                            } else {
                                when (val a = report.advice) {
                                    is Advice.NoMatch -> showToast("无匹配角色")
                                    is Advice.NoLeader -> {
                                        val best = a.allCombos.firstOrNull()
                                        if (best != null) {
                                            CoroutineScope(Dispatchers.Default).launch {
                                                try {
                                                    AutoRunner.autoPick(best, report.tagRects)

                                                    // ★ 点完词条后，去点时间
                                                    val full = r.full
                                                    if (full != null) {
                                                        val (tx, ty) = full.timePoint()
                                                        com.rshock.quanjing.auto.ClickAccessibilityService.instance?.tap(tx.toFloat(), ty.toFloat())
                                                    }

                                                } catch (_: Exception) {}
                                                mainHandler.post {
                                                    showToast("已选中：${best.tags.joinToString("/")}\n请手动点「开始招募」")
                                                }
                                            }
                                        }
                                    }
                                    is Advice.HasLeader -> showResultPanel(report)
                                }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                mainHandler.post {
                    ball?.visibility = View.VISIBLE
                    showToast("异常：${e.message}")
                }
            }
        }
    }
    private fun handleSuccess(report: AutoRunner.Report2.Success) {
        when (val a = report.advice) {
            is Advice.NoMatch -> showToast("无匹配角色")
            is Advice.NoLeader -> {
                val best = a.allCombos.firstOrNull() ?: return
                HistoryStore.add(
                    ctx,
                    report.tags.joinToString("\t"),
                    best.tags.joinToString("\t") + " → " + best.topLevel + "★"
                )
                CoroutineScope(Dispatchers.Default).launch {
                    try {
                        AutoRunner.autoPick(best, report.tagRects)
                    } catch (_: Exception) {}
                    mainHandler.post {
                        showToast("已选中：${best.tags.joinToString("/")}")
                    }
                }
            }
            is Advice.HasLeader -> showResultPanel(report)
        }
    }

    private fun showResultPanel(report: AutoRunner.Report2.Success) {
        val allSuggestions = when (val a = report.advice) {
            is Advice.HasLeader -> a.all3StarCombos
            is Advice.NoLeader -> a.allCombos
            else -> emptyList()
        }
        showResultPanelWithSuggestions(report, allSuggestions)
    }

    private fun showResultPanelWithSuggestions(
        report: AutoRunner.Report2.Success,
        allSuggestions: List<Suggestion>
    ) {
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xCC1E1E2E.toInt())
            setPadding(30, 30, 30, 30)
        }

        val isLeaderCase = report.advice is Advice.HasLeader
        val headerText = if (isLeaderCase) "⚠️ 检测到领袖（可出 3★）" else "结果"
        root.addView(TextView(ctx).apply {
            text = headerText
            setTextColor(if (isLeaderCase) 0xFFFFD700.toInt() else 0xFFFFFFFF.toInt())
            textSize = 15f
        })

        if (SettingsStore.debugMode) {
            val sb = StringBuilder()
            sb.append("OCR 每位置：\n")
            for (i in 1..5) {
                sb.append("  位置 $i: ${report.ocrAtPos.getOrNull(i) ?: "(未读到)"}\n")
            }
            sb.append("\n结果：${report.tags.joinToString("\t")}")
            root.addView(TextView(ctx).apply {
                text = sb.toString()
                setTextColor(0xFFAAAAAA.toInt())
                textSize = 11f
                setPadding(0, 8, 0, 8)
            })
        }

        val scroll = ScrollView(ctx)
        val inner = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

        allSuggestions.forEach { combo ->
            val levels = combo.heroes.map { it.level }.toSet()
            val (colors, textColor) = when {
                levels == setOf(3) -> intArrayOf(
                    0xFFFF00FF.toInt(), 0xFFFFFFFF.toInt(), 0xFFFFD700.toInt()
                ) to 0xFF000000.toInt()
                levels == setOf(2) -> intArrayOf(
                    0xFFFFFFFF.toInt(), 0xFFFFD700.toInt(), 0xFFFFFFFF.toInt()
                ) to 0xFF000000.toInt()
                else -> intArrayOf(
                    0xFF2A2A3A.toInt(), 0xFF1A1A2A.toInt()
                ) to 0xFFFFFFFF.toInt()
            }

            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(30, 20, 30, 20)
                val clp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                clp.bottomMargin = 15
                layoutParams = clp
                background = android.graphics.drawable.GradientDrawable(
                    android.graphics.drawable.GradientDrawable.Orientation.BL_TR,
                    colors
                ).apply { cornerRadius = 20f }
            }

            card.addView(TextView(ctx).apply {
                text = combo.tags.joinToString(" / ")
                setTextColor(textColor); textSize = 16f
            })
            card.addView(TextView(ctx).apply {
                text = combo.heroes.joinToString("、") { it.shortName }
                setTextColor(textColor); textSize = 13f
                setPadding(0, 8, 0, 0)
            })
            card.setOnClickListener {
                try { wm.removeView(root) } catch (_: Exception) {}
                if (combo.hasLeader) {
                    showConfirmOverlay(combo, report, allSuggestions)
                } else {
                    HistoryStore.add(
                        ctx,
                        report.tags.joinToString("\t"),
                        combo.tags.joinToString("\t") + " → " + combo.topLevel + "★"
                    )
                    CoroutineScope(Dispatchers.Default).launch {
                        try {
                            AutoRunner.autoPick(combo, report.tagRects)
                            val full = rois?.full
                            if (full != null) {
                                val (tx, ty) = full.timePoint()
                                com.rshock.quanjing.auto.ClickAccessibilityService.instance?.tap(tx.toFloat(), ty.toFloat())
                            }
                        } catch (_: Exception) {}
                        mainHandler.post {
                            showToast("已选中：${combo.tags.joinToString("/")}\n请手动点「开始招募」")
                        }
                    }
                }
            }
            inner.addView(card)
        }

        scroll.addView(inner)

        val screenH = ctx.resources.displayMetrics.heightPixels
        val maxPanelH = (screenH * 0.35f).toInt()
        root.addView(scroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            maxPanelH
        ))

        root.addView(Button(ctx).apply {
            text = "取消"
            setOnClickListener { try { wm.removeView(root) } catch (_: Exception) {} }
        })

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        )        .apply { gravity = Gravity.BOTTOM
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            // ★ 关键：无视所有系统安全区
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                setFitInsetsTypes(0)
            }
        }

        try { wm.addView(root, lp) } catch (_: Exception) {}
    }

    private fun showConfirmOverlay(
        combo: Suggestion,
        report: AutoRunner.Report2.Success,
        allSuggestions: List<Suggestion>
    ) {
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xEE1E1E2E.toInt())
            setPadding(40, 40, 40, 40)
        }

        root.addView(TextView(ctx).apply {
            text = "⚠️ 确认点击以下词条？"
            setTextColor(0xFFFFD700.toInt()); textSize = 18f
            setPadding(0, 0, 0, 20)
        })
        root.addView(TextView(ctx).apply {
            text = "组合：${combo.tags.joinToString(" / ")}"
            setTextColor(0xFFFFFFFF.toInt()); textSize = 16f
        })
        root.addView(TextView(ctx).apply {
            text = "会出：${combo.heroes.joinToString("、") { it.shortName }}"
            setTextColor(0xFF9CD0FF.toInt()); textSize = 14f
            setPadding(0, 10, 0, 30)
        })

        val btnRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }

        btnRow.addView(Button(ctx).apply {
            text = "确认点击"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                try { wm.removeView(root) } catch (_: Exception) {}
                // ★ 延迟 200ms 等弹窗彻底消失再点
                mainHandler.postDelayed({
                    HistoryStore.add(
                        ctx,
                        report.tags.joinToString("\t"),
                        combo.tags.joinToString("\t") + " → " + combo.topLevel + "★ (领袖)"
                    )
                    CoroutineScope(Dispatchers.Default).launch {
                        try {
                            AutoRunner.autoPick(combo, report.tagRects)
                            val full = rois?.full
                            if (full != null) {
                                val (tx, ty) = full.timePoint()
                                com.rshock.quanjing.auto.ClickAccessibilityService.instance?.tap(tx.toFloat(), ty.toFloat())
                            }
                        } catch (_: Exception) {}
                        mainHandler.post {
                            showToast("已选中：${combo.tags.joinToString("/")}\n请手动点「开始招募」")
                        }
                    }
                }, 200)
            }
        })

        btnRow.addView(Button(ctx).apply {
            text = "取消"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = 20
            }
            setOnClickListener {
                try { wm.removeView(root) } catch (_: Exception) {}
                showResultPanelWithSuggestions(report, allSuggestions)
            }
        })

        root.addView(btnRow)

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, // 或者 WRAP_CONTENT 保持原样
            WindowManager.LayoutParams.WRAP_CONTENT, // 或者 MATCH_PARENT 保持原样
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        )        .apply { gravity = Gravity.BOTTOM
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            // ★ 关键：无视所有系统安全区
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                setFitInsetsTypes(0)
            }
        }

        try { wm.addView(root, lp) } catch (_: Exception) {}
    }

    private fun showFailDebugPanel(report: AutoRunner.Report2.Failed) {
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xCC2A1E1E.toInt())
            setPadding(30, 30, 30, 30)
        }
        root.addView(TextView(ctx).apply {
            text = "❌ 识别失败：${report.reason}"
            setTextColor(0xFFFF8888.toInt()); textSize = 14f
        })
        val ocr = report.ocrAtPos
        if (ocr != null) {
            val sb = StringBuilder()
            sb.append("\nOCR 每位置：\n")
            for (i in 1..5) {
                sb.append("  位置 $i: ${ocr.getOrNull(i) ?: "(未读到)"}\n")
            }
            root.addView(TextView(ctx).apply {
                text = sb.toString()
                setTextColor(0xFFCCCCCC.toInt()); textSize = 12f
                setPadding(0, 8, 0, 8)
            })
        }
        root.addView(Button(ctx).apply {
            text = "关闭"
            setOnClickListener { try { wm.removeView(root) } catch (_: Exception) {} }
        })

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, // 或者 WRAP_CONTENT 保持原样
            WindowManager.LayoutParams.WRAP_CONTENT, // 或者 MATCH_PARENT 保持原样
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        )        .apply { gravity = Gravity.BOTTOM
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            // ★ 关键：无视所有系统安全区
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                setFitInsetsTypes(0)
            }
        }
        try { wm.addView(root, lp) } catch (_: Exception) {}
    }

    private var colorSamplerOverlay: android.view.View? = null
    private fun showLongPressMenu() {
        // 战斗模式不再弹长按菜单，直接切回征才
        if (ballMode() == "battle") {
            setBallMode("recruit")
            return
        }
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xEE1E1E2E.toInt())
            setPadding(40, 40, 40, 40)
        }

        fun closeMenu() {
            try { wm.removeView(root) } catch (_: Exception) {}
        }

        // 悬浮球切换功能：两个模式一次点到（全/战）
        root.addView(TextView(ctx).apply {
            text = "切换模式（点一次到位）"
            setTextColor(0xFF9CD0FF.toInt())
            textSize = 12f
            setPadding(0, 4, 0, 4)
        })
        val modeRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        listOf(
            "recruit" to "全",
            "battle" to "战"
        ).forEach { (mode, label) ->
            val selected = ballMode() == mode
            val b = Button(ctx).apply {
                text = label
                textSize = 13f
                setTextColor(if (selected) 0xFF102020.toInt() else 0xFFFFFFFF.toInt())
                setBackgroundColor(if (selected) 0xFF7FE0C0.toInt() else 0xCC44506A.toInt())
                stateListAnimator = null
                setOnClickListener {
                    closeMenu()
                    setBallMode(mode)
                    showToast("已切换到：${modeName(mode)}")
                }
            }
            modeRow.addView(b, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        root.addView(modeRow)

        root.addView(TextView(ctx).apply {
            text = "—— ${modeName(ballMode())} ——"
            setTextColor(0xFF9CD0FF.toInt())
            textSize = 12f
            setPadding(0, 8, 0, 4)
        })

        buildRecruitMenu(root) { closeMenu() }

        root.addView(Button(ctx).apply {
            text = "取消"
            setOnClickListener { closeMenu() }
        })

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
        // 找到原来的 val lp = ... 替换为：
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.CENTER }

        try { wm.addView(root, lp) } catch (_: Exception) {}
    }

    /** 原来的征才菜单，保持原样 */
    private fun buildRecruitMenu(root: LinearLayout, close: () -> Unit) {
        val modeBtn = Button(ctx).apply {
            val isPanel = SettingsStore.mode == "panel"
            text = if (isPanel) "当前：结果面板（点击切换）" else "当前：悬浮球（点击切换）"
            setOnClickListener {
                SettingsStore.mode = if (SettingsStore.mode == "panel") "ball" else "panel"
                val newIsPanel = SettingsStore.mode == "panel"
                text = if (newIsPanel) "当前：结果面板（点击切换）" else "当前：悬浮球（点击切换）"
            }
        }
        root.addView(modeBtn)

        root.addView(Button(ctx).apply {
            text = "全自动模式"
            setOnClickListener {
                close()
                startFullAuto()
            }
        })

        root.addView(Button(ctx).apply {
            text = "重新校准（招募条件）"
            setOnClickListener {
                close()
                val intent = Intent(ctx, com.rshock.quanjing.MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    putExtra("recalibrate_full", true)
                }
                ctx.startActivity(intent)
            }
        })

        root.addView(Button(ctx).apply {
            text = "重新校准（自动点位）"
            setOnClickListener {
                close()
                val intent = Intent(ctx, com.rshock.quanjing.MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    putExtra("recalibrate_auto", true)
                }
                ctx.startActivity(intent)
            }
        })

        root.addView(Button(ctx).apply {
            text = "OCR 视角"
            setOnClickListener {
                close()
                showOcrPreviewHere()
            }
        })

        root.addView(Button(ctx).apply {
            text = "打开设置"
            setOnClickListener {
                close()
                val intent = Intent(ctx, com.rshock.quanjing.MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    putExtra("open_settings", true)
                }
                ctx.startActivity(intent)
            }
        })
    }

    /** 战斗模式菜单 */
    private fun openMainPage(extra: String) {
        val intent = Intent(ctx, com.rshock.quanjing.MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(extra, true)
        }
        ctx.startActivity(intent)
    }

    // ==================== 战斗小面板 ====================

    /** 通用悬浮面板（避免用 AlertDialog，应用上下文没有窗口 token） */
    private fun showOverlayPanel(title: String, build: (LinearLayout, () -> Unit) -> Unit) {
        val dim = FrameLayout(ctx).apply { setBackgroundColor(0x88000000.toInt()) }
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xF01E1E2E.toInt())
                cornerRadius = 30f
                setStroke(2, 0xAAFFFFFF.toInt())
            }
            setPadding(40, 30, 40, 30)
        }
        card.addView(TextView(ctx).apply {
            text = title
            setTextColor(0xFFFFD700.toInt())
            textSize = 16f
            setPadding(0, 0, 0, 10)
        })
        val close = {
            try { wm.removeView(dim) } catch (_: Exception) {}
        }
        build(card, close)
        dim.addView(card, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply { gravity = Gravity.CENTER; leftMargin = 20; rightMargin = 20 })

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            WindowManager.LayoutParams.FLAG_DIM_BEHIND,
            PixelFormat.TRANSLUCENT
        ).apply { dimAmount = 0.5f }.ignoreSafeArea()
        try { wm.addView(dim, lp) } catch (_: Exception) {}
    }

    private fun showTurnInputDialog() {
        if (!BattleRunner.isPaused()) return
        val g = BattleStore.load(ctx)
        showOverlayPanel("调整回合") { card, close ->
            val input = android.widget.EditText(ctx).apply {
                setText(g.currentTurn.toString())
                setSelectAllOnFocus(true)
                inputType = android.text.InputType.TYPE_CLASS_NUMBER
                textSize = 18f
                setTextColor(0xFFFFFFFF.toInt())
                setHintTextColor(0xFFAAAAAA.toInt())
                setBackgroundColor(0xFF2A3040.toInt())
                setPadding(20, 12, 20, 12)
            }
            card.addView(input)
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(Button(ctx).apply {
                text = "确定"
                setOnClickListener {
                    val n = input.text.toString().toIntOrNull()
                    if (n != null && n >= 1) {
                        BattleRunner.setTurn(ctx, n)
                        updateBattlePanelState()
                    }
                    close()
                }
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(Button(ctx).apply {
                text = "取消"
                setOnClickListener { close() }
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            card.addView(row)
        }
    }

    private fun showTeamPicker() {
        val g = BattleStore.load(ctx)
        showOverlayPanel("切换队伍") { card, close ->
            if (g.teams.isEmpty()) {
                card.addView(TextView(ctx).apply {
                    text = "暂无队伍，请到战斗设置里添加"
                    setTextColor(0xFFAAAAAA.toInt())
                })
            }
            g.teams.forEach { t ->
                card.addView(Button(ctx).apply {
                    text = t.name + if (t.id == g.currentTeamId) "（当前）" else ""
                    setOnClickListener {
                        g.currentTeamId = t.id
                        BattleStore.save(ctx, g)
                        close()
                        showToast("当前队伍：${t.name}")
                    }
                })
            }
            card.addView(Button(ctx).apply {
                text = "关闭"
                setOnClickListener { close() }
            })
        }
    }

    private fun showAbnormalPanel() {
        val g = BattleStore.load(ctx)
        showOverlayPanel("角色异常状态") { card, close ->
            card.addView(TextView(ctx).apply {
                text = "沉默：不能放大招；麻痹/睡眠：不能行动"
                setTextColor(0xFFAAAAAA.toInt())
                textSize = 12f
            })
            for (hero in 1..5) {
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(0, 4, 0, 4)
                }
                row.addView(TextView(ctx).apply {
                    text = "角色$hero"
                    setTextColor(0xFFFFFFFF.toInt())
                    textSize = 13f
                    width = 150
                })
                listOf("沉默" to "silence", "麻痹" to "paralyze", "睡眠" to "sleep").forEach { (label, flag) ->
                    row.addView(CheckBox(ctx).apply {
                        text = label
                        textSize = 12f
                        setTextColor(0xFFDDDDDD.toInt())
                        isChecked = BattleStore.hasAbnormal(g, hero, flag)
                        setOnCheckedChangeListener { _, checked ->
                            BattleStore.setAbnormal(g, hero, flag, checked)
                            BattleStore.save(ctx, g)
                        }
                    })
                }
                card.addView(row)
            }
            card.addView(Button(ctx).apply {
                text = "关闭"
                setOnClickListener { close() }
            })
        }
    }

    private fun showFullScreenshot() {
        ball?.visibility = View.GONE
        mainHandler.postDelayed({
            CoroutineScope(Dispatchers.Default).launch {
                val bmp = com.rshock.quanjing.auto.ScreenCaptureService.instance?.capture()
                if (bmp == null) {
                    mainHandler.post {
                        ball?.visibility = View.VISIBLE
                        showToast("截屏失败")
                    }
                    return@launch
                }

                mainHandler.post {
                    ball?.visibility = View.VISIBLE
                    com.rshock.quanjing.ui.OcrPreview.showFullImage(ctx, bmp) { }
                }
            }
        }, 300)
    }
    private fun showOcrPreviewHere() {
        val r = rois ?: return
        val full = r.full ?: return
        ball?.visibility = View.GONE
        mainHandler.postDelayed({
            CoroutineScope(Dispatchers.Default).launch {
                val bmp: android.graphics.Bitmap? = com.rshock.quanjing.auto.ScreenCaptureService.instance?.capture()
                if (bmp == null) {
                    mainHandler.post {
                        ball?.visibility = View.VISIBLE
                        showToast("截屏失败")
                    }
                    return@launch
                }
                val rects = full.toPixelRects()
                val ocrResults = com.rshock.quanjing.auto.InputTagReader.readRawAtPositions(bmp, rects)
                mainHandler.post {
                    ball?.visibility = View.GONE
                    OcrPreview.show(ctx, bmp, rects, (1..5).map { ocrResults.getOrNull(it) }) {
                        ball?.visibility = View.VISIBLE
                    }
                }
            }
        }, 300)
    }

    private fun showToast(msg: String) {
        // 关掉 Toast，避免遮挡屏幕取色
        android.util.Log.d("QJ_Auto", msg)

        // 原来的代码注释掉：
         mainHandler.post {
            try { Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show() } catch (_: Exception) {}
         }
    }

    /** 悬浮球当前是否显示（供编辑器隐藏/恢复其它浮层） */
    fun isVisible(): Boolean = ball != null

    fun hide() {        try { trashView?.let { wm.removeView(it) } } catch (_: Exception) {}
        trashView = null
        try { roiOverlay?.let { wm.removeView(it) } } catch (_: Exception) {}
        roiOverlay = null
        try { ball?.let { wm.removeView(it) } } catch (_: Exception) {}
        ball = null
        setShowing(false)
    }
}