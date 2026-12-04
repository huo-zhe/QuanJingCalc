package com.rshock.quanjing.auto

import android.content.Context
import com.rshock.quanjing.core.BattleAction
import com.rshock.quanjing.core.BattleActionType
import com.rshock.quanjing.core.BattleColor
import com.rshock.quanjing.core.BattleTeam
import com.rshock.quanjing.util.BattleStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 战斗代打（新增功能）
 *
 * 回合判定改为“单点固定颜色”：
 *  - 校准时前 5 个点是角色卡牌位置（只记坐标，不取色）
 *  - 第 6 个点是回合检测点：固定 UI 元素，玩家回合时颜色固定，不受队伍影响
 *  - 采样颜色一致 = 我方回合；不一致 = 敌方回合
 *
 * 顺序来自三行数字表：1~5 表示动作顺序，所在行是大招/攻击/防御。
 * 每个动作按顺序执行，大招额外等待独立的大招动画延迟。
 */
object BattleRunner {

    @Volatile
    private var running = false
    @Volatile
    private var paused = false
    @Volatile
    private var abortTurn = false
    @Volatile
    private var turnOverride: Int? = null
    private var job: Job? = null

    fun isRunning(): Boolean = running
    fun isPaused(): Boolean = paused

    fun pause() {
        if (running) paused = true
    }

    fun resume() {
        paused = false
    }

    /** 只有暂停时才能调整回合；调整后中止当前回合剩余动作 */
    fun setTurn(ctx: Context, turn: Int): Boolean {
        if (!running || !paused) return false
        val g = BattleStore.load(ctx)
        val next = turn.coerceAtLeast(1)
        g.currentTurn = next
        BattleStore.save(ctx, g)
        turnOverride = next
        abortTurn = true
        return true
    }

    fun adjustTurn(ctx: Context, delta: Int): Boolean {
        if (!running || !paused) return false
        val g = BattleStore.load(ctx)
        return setTurn(ctx, g.currentTurn + delta)
    }

    fun stop() {
        running = false
        paused = false
        abortTurn = false
        turnOverride = null
        job?.cancel()
        job = null
    }

    /**
     * @param fromBeginning true = 从第 1 回合开始（点悬浮球）；false = 从存档记录的回合开始（长按菜单）
     */
    fun start(
        ctx: Context,
        fromBeginning: Boolean,
        onProgress: (String) -> Unit,
        onFinish: (String) -> Unit
    ): Boolean {
        if (running) return false
        if (ScreenCaptureService.instance == null) {
            onFinish("截屏服务未启动")
            return false
        }
        val g = BattleStore.load(ctx)
        val team = g.currentTeam()
        if (team == null) {
            onFinish("请先在战斗设置里添加队伍和操作顺序")
            return false
        }
        if (g.cardPoints.size < 5) {
            onFinish("请先校准 5 张角色卡牌位置")
            return false
        }
        if (g.turnPoint == null) {
            onFinish("请先校准回合检测点（第 6 个点）")
            return false
        }
        if (team.orders.isEmpty()) {
            onFinish("当前队伍还没有操作顺序")
            return false
        }

        if (fromBeginning) {
            val reset = BattleStore.load(ctx)
            reset.currentTurn = 1
            BattleStore.save(ctx, reset)
        }

        val baselineColors = sampleCardBaseline(g)
        paused = false
        abortTurn = false
        turnOverride = null
        running = true
        onProgress("代打启动：卡面全亮兜底 + 超时补行动")
        job = CoroutineScope(Dispatchers.Default).launch {
            var msg = "代打结束"
            try {
                msg = runLoop(ctx, onProgress, { !running }, baselineColors)
            } catch (_: CancellationException) {
                msg = "代打已停止"
            } catch (e: Exception) {
                msg = "代打异常：${e.message}"
            } finally {
                running = false
                paused = false
                abortTurn = false
                turnOverride = null
                job = null
                onFinish(msg)
            }
        }
        return true
    }

    private fun sampleCardBaseline(g: BattleStore.Global): IntArray {
        val out = IntArray(5)
        val cap = ScreenCaptureService.instance ?: return out
        val bmp = try { cap.capture() } catch (_: Exception) { null } ?: return out
        return try {
            for (i in 0 until minOf(5, g.cardPoints.size)) {
                out[i] = ScreenSampler.sample(bmp, g.cardPoints[i].x, g.cardPoints[i].y)
            }
            out
        } finally {
            bmp.recycle()
        }
    }

    // ==================== 主循环 ====================

    private suspend fun runLoop(
        ctx: Context,
        onProgress: (String) -> Unit,
        shouldStop: () -> Boolean,
        baselineColors: IntArray
    ): String {
        val cap = ScreenCaptureService.instance ?: return "截屏服务未启动"
        var retry = 0
        var executedTurn = -1

        while (!shouldStop()) {
            waitWhilePaused(shouldStop)
            if (shouldStop()) return "已停止"
            val g = BattleStore.load(ctx)
            val team = g.currentTeam() ?: return "没有可用队伍"
            if (g.cardPoints.size < 5 || g.turnPoint == null) {
                return "队伍卡位或回合检测点未校准"
            }
            if (team.orders.isEmpty()) return "队伍没有操作顺序"

            val turn = g.currentTurn.coerceAtLeast(1)
            // 已经读到调整后的回合，消费掉覆盖值，避免同一回合执行两次
            if (turnOverride == turn) turnOverride = null
            onProgress("等待我方回合…")
            if (!waitTurnColor(cap, g, wantMatch = true, timeoutMs = 15000, shouldStop = shouldStop)) {
                if (shouldStop()) return "已停止"
                retry++
                if (retry > 5) return "等待我方回合超时"
                onProgress("回合超时，重试本回合（$retry/5）")
                continue
            }

            // 检测到我方回合后，额外等一会再出招
            delay(g.turnDelay.coerceAtLeast(0L))

            val order = team.orders.getOrNull(turn - 1) ?: team.orders.lastOrNull()
            if (order == null || order.isEmpty()) return "第${turn}回合没有操作顺序"

            // 同一回合只实际出招一次；超时重试只重等状态，避免重复操作
            if (executedTurn != turn) {
                onProgress("第${turn}回合：${order.joinToString(" > ") { it.display() }}")
                val ok = executeActions(g, order, onProgress, shouldStop, baselineColors)
                if (abortTurn) {
                    abortTurn = false
                    executedTurn = -1
                    retry = 0
                    onProgress("回合已调整，重新读取回合")
                    continue
                }
                if (!ok) return "已停止"
                executedTurn = turn
            }

            onProgress("等待本回合结束…")
            if (!waitTurnEnd(cap, g, baselineColors, shouldStop)) {
                if (shouldStop()) return "已停止"

                // 只有确认不是下一回合后才补点
                val rescued = rescueBrightActions(
                    cap, g, order, baselineColors, onProgress, shouldStop
                )
                if (rescued > 0 && retry < 2) {
                    retry++
                    onProgress("已补 $rescued 个漏掉的动作，继续等待回合结束")
                    continue
                }
                retry++
                if (retry > 5) return "未检测到下一回合，已停止"
                onProgress("未检测到下一回合，重试本回合（$retry/5）")
                continue
            }

            // 已进入敌方回合：推进到下一回合
            val latest = BattleStore.load(ctx)
            val override = turnOverride
            if (override != null) {
                latest.currentTurn = override
                turnOverride = null
                abortTurn = false
            } else {
                latest.currentTurn = turn + 1
            }
            BattleStore.save(ctx, latest)
            executedTurn = -1
            retry = 0
            onProgress("第${turn}回合完成")
            delay(200)
        }
        return "已停止"
    }

    // ==================== 单点回合判定 ====================

    private suspend fun waitTurnColor(
        cap: ScreenCaptureService,
        g: BattleStore.Global,
        wantMatch: Boolean,
        timeoutMs: Long,
        shouldStop: () -> Boolean
    ): Boolean {
        val point = g.turnPoint ?: return false
        val tol = BattleColor.TURN_TOL
        val start = System.currentTimeMillis()
        var hits = 0
        while (!shouldStop() && System.currentTimeMillis() - start < timeoutMs) {
            val bmp = cap.capture()
            if (bmp != null) {
                val now = try {
                    ScreenSampler.sample(bmp, point.x, point.y)
                } finally {
                    bmp.recycle()
                }
                val dPlayer = BattleColor.distance(now, BattleColor.PLAYER_TURN)
                val dEnemy = BattleColor.distance(now, BattleColor.ENEMY_TURN)
                val playerNow = dPlayer <= tol && dPlayer <= dEnemy
                val enemyNow = dEnemy <= tol && dEnemy < dPlayer
                val ok = if (wantMatch) playerNow else enemyNow
                if (ok) {
                    hits++
                    if (wantMatch && hits < 2) {
                        // 继续采两帧，过滤过渡色
                    } else {
                        return true
                    }
                } else {
                    hits = 0
                }
            }
            delay(120)
        }
        return false
    }

    // ==================== 执行一回合 ====================

    private suspend fun waitWhilePaused(shouldStop: () -> Boolean) {
        while (!shouldStop() && paused) delay(100L)
    }

    private fun luminance(c: Int): Float {
        val r = (c shr 16) and 0xFF
        val g = (c shr 8) and 0xFF
        val b = c and 0xFF
        return 0.299f * r + 0.587f * g + 0.114f * b
    }

    private fun colorDiff(a: Int, b: Int): Int {
        val ar = (a shr 16) and 0xFF; val ag = (a shr 8) and 0xFF; val ab = a and 0xFF
        val br = (b shr 16) and 0xFF; val bg = (b shr 8) and 0xFF; val bb = b and 0xFF
        return maxOf(
            kotlin.math.abs(ar - br),
            kotlin.math.abs(ag - bg),
            kotlin.math.abs(ab - bb)
        )
    }

    private fun isDarkColor(now: Int, baseColor: Int, baseLum: Float): Boolean {
        val nowLum = luminance(now)
        val relativeDrop = if (baseLum > 0f) 1f - nowLum / baseLum else 0f
        val needDrop = when {
            baseLum >= 180f -> 0.25f
            baseLum >= 120f -> 0.28f
            else -> 0.32f
        }
        return relativeDrop >= needDrop || colorDiff(now, baseColor) >= 35
    }

    private suspend fun sampleCardColor(
        cap: ScreenCaptureService,
        point: android.graphics.PointF
    ): Int? {
        val bmp = try { cap.capture() } catch (_: Exception) { null } ?: return null
        return try {
            ScreenSampler.sample(bmp, point.x, point.y)
        } finally {
            bmp.recycle()
        }
    }

    /** 行动超时后确认卡面是否仍然是亮色；连续两次亮且接近才需要补 */
    private suspend fun isCardStillBright(
        cap: ScreenCaptureService,
        point: android.graphics.PointF,
        baseColor: Int,
        shouldStop: () -> Boolean
    ): Boolean {
        if (baseColor == 0) return false
        val baseLum = luminance(baseColor)
        val samples = mutableListOf<Int>()
        var attempts = 0
        while (!shouldStop() && samples.size < 2 && attempts < 4) {
            waitWhilePaused(shouldStop)
            attempts++
            sampleCardColor(cap, point)?.let { samples.add(it) }
            delay(100L)
        }
        if (samples.size < 2) return false
        return samples.all { !isDarkColor(it, baseColor, baseLum) } &&
                colorDiff(samples[0], samples[1]) <= 30
    }

    /**
     * 动作完成后同时等两个信号：
     *  - 敌方回合颜色出现；
     *  - 5 个卡位全部恢复亮色（说明已经到下一个我方回合）。
     * 谁先出现就立即推进，不再先固定等 3.5 秒。
     */
    private suspend fun waitTurnEnd(
        cap: ScreenCaptureService,
        g: BattleStore.Global,
        baselineColors: IntArray,
        shouldStop: () -> Boolean,
        timeoutMs: Long = 6000L
    ): Boolean {
        val point = g.turnPoint ?: return false
        val tol = BattleColor.TURN_TOL
        val start = System.currentTimeMillis()
        var enemyHits = 0
        var brightHits = 0

        while (!shouldStop() && System.currentTimeMillis() - start < timeoutMs) {
            waitWhilePaused(shouldStop)
            val bmp = try { cap.capture() } catch (_: Exception) { null }
            if (bmp != null) {
                try {
                    val now = ScreenSampler.sample(bmp, point.x, point.y)
                    val dPlayer = BattleColor.distance(now, BattleColor.PLAYER_TURN)
                    val dEnemy = BattleColor.distance(now, BattleColor.ENEMY_TURN)
                    val enemyNow = dEnemy <= tol && dEnemy < dPlayer
                    if (enemyNow) {
                        enemyHits++
                        if (enemyHits >= 2) return true
                    } else {
                        enemyHits = 0
                    }

                    var valid = 0
                    var bright = 0
                    for (i in 0 until minOf(5, g.cardPoints.size)) {
                        val base = baselineColors.getOrNull(i) ?: 0
                        if (base == 0) continue
                        valid++
                        val cardNow = ScreenSampler.sample(bmp, g.cardPoints[i].x, g.cardPoints[i].y)
                        if (!isDarkColor(cardNow, base, luminance(base))) bright++
                    }
                    if (valid > 0 && bright == valid) {
                        brightHits++
                        if (brightHits >= 2) return true
                    } else {
                        brightHits = 0
                    }
                } finally {
                    bmp.recycle()
                }
            }
            delay(120L)
        }
        return false
    }

    /**
     * 角色行动后卡面会变暗。
     * 一次取 5 帧，至少 3 帧判定为变暗且颜色互相接近就算行动结束，不要求连续。
     * 防御盾牌闪烁、卡面位移时，靠多数稳定帧过滤。
     */
    private suspend fun waitCardDarkened(
        cap: ScreenCaptureService,
        point: android.graphics.PointF,
        baseColor: Int,
        shouldStop: () -> Boolean,
        timeoutMs: Long = 6000L
    ): Boolean {
        if (baseColor == 0) return false
        val baseLum = luminance(baseColor)
        val start = System.currentTimeMillis()

        while (!shouldStop() && System.currentTimeMillis() - start < timeoutMs) {
            val samples = mutableListOf<Int>()
            var attempts = 0
            while (!shouldStop() && samples.size < 5 && attempts < 8) {
                waitWhilePaused(shouldStop)
                attempts++
                sampleCardColor(cap, point)?.let { samples.add(it) }
                delay(90L)
            }
            if (shouldStop()) return false

            val darkSamples = samples.filter { isDarkColor(it, baseColor, baseLum) }
            // 5 帧里至少 3 帧变暗，并且这 3 帧颜色接近
            if (darkSamples.size >= 3) {
                for (seed in darkSamples) {
                    val group = darkSamples.filter { colorDiff(it, seed) <= 30 }
                    if (group.size >= 3) return true
                }
            }
        }
        return false
    }

    private fun performAction(
        service: ClickAccessibilityService,
        act: BattleAction,
        point: android.graphics.PointF,
        swipeDistance: Float
    ) {
        when (act.type) {
            BattleActionType.ATTACK -> service.tap(point.x, point.y)
            BattleActionType.ULTIMATE -> service.swipe(point.x, point.y, 0f, -swipeDistance)
            BattleActionType.DEFEND -> service.swipe(point.x, point.y, 0f, swipeDistance)
        }
    }

    /** 只补仍然亮着的角色，不重打已经变暗的角色 */
    private suspend fun rescueBrightActions(
        cap: ScreenCaptureService,
        g: BattleStore.Global,
        order: List<BattleAction>,
        baselineColors: IntArray,
        onProgress: (String) -> Unit,
        shouldStop: () -> Boolean
    ): Int {
        val service = ClickAccessibilityService.instance ?: return 0
        delay(350L)
        var rescued = 0
        for (act in order) {
            waitWhilePaused(shouldStop)
            if (shouldStop() || abortTurn) break
            val idx = act.hero - 1
            if (idx !in 0..4) continue
            val point = g.cardPoints.getOrNull(idx) ?: continue
            val flags = g.abnormal[act.hero] ?: emptySet()
            if (flags.contains("sleep") || flags.contains("paralyze")) continue
            if (act.type == BattleActionType.ULTIMATE && flags.contains("silence")) continue

            val base = baselineColors.getOrNull(idx) ?: 0
            if (base == 0) continue
            if (!isCardStillBright(cap, point, base, shouldStop)) continue

            onProgress("角色${act.hero}似乎未行动，补一次")
            performAction(service, act, point, g.swipeDistance)
            delay(100L)
            waitCardDarkened(cap, point, base, shouldStop)
            rescued++
        }
        return rescued
    }

    private suspend fun executeActions(
        g: BattleStore.Global,
        order: List<BattleAction>,
        onProgress: (String) -> Unit,
        shouldStop: () -> Boolean,
        baselineColors: IntArray
    ): Boolean {
        val service = ClickAccessibilityService.instance ?: return false
        val cap = ScreenCaptureService.instance ?: return false
        var previousWasUltimate = false

        for (act in order) {
            waitWhilePaused(shouldStop)
            if (shouldStop() || abortTurn) return false
            val idx = act.hero - 1
            if (idx !in 0..4) continue
            val point = g.cardPoints.getOrNull(idx) ?: continue

            val flags = g.abnormal[act.hero] ?: emptySet()
            if (flags.contains("sleep") || flags.contains("paralyze")) {
                onProgress("角色${act.hero} 异常，跳过")
                continue
            }
            if (act.type == BattleActionType.ULTIMATE && flags.contains("silence")) {
                onProgress("角色${act.hero} 沉默，跳过大招")
                continue
            }

            val afterUltimate = previousWasUltimate
            val postUltimateAttack = afterUltimate && act.type == BattleActionType.ATTACK

            // 大招后接攻击：先正常点，点完加两次 450ms（共 900ms）
            performAction(service, act, point, g.swipeDistance)
            previousWasUltimate = act.type == BattleActionType.ULTIMATE

            val base = baselineColors.getOrNull(idx) ?: 0
            if (postUltimateAttack) {
                // 每次 450ms 都是一次完整查暗流程；第一次没查到就补攻击，再查一次
                for (attempt in 0 until 2) {
                    if (base == 0) break
                    val darkened = waitCardDarkened(
                        cap, point, base, shouldStop, timeoutMs = 450L
                    )
                    if (darkened) break
                    if (attempt == 0) {
                        onProgress("大招后攻击未生效，补点一次")
                        performAction(service, act, point, g.swipeDistance)
                    }
                }
            } else {
                delay(100L)
                var darkened = if (base != 0) {
                    waitCardDarkened(cap, point, base, shouldStop, timeoutMs = 1200L)
                } else {
                    false
                }
                if (!darkened && base != 0 &&
                    isCardStillBright(cap, point, base, shouldStop)
                ) {
                    onProgress("角色${act.hero} 动作未生效，补点一次")
                    performAction(service, act, point, g.swipeDistance)
                    delay(100L)
                    darkened = waitCardDarkened(cap, point, base, shouldStop, timeoutMs = 6000L)
                }
                if (!darkened) {
                    onProgress("角色${act.hero} 行动确认超时，继续")
                    delay(g.delayAction.coerceAtLeast(0L))
                }
            }
            if (act.type == BattleActionType.ULTIMATE) {
                delay(g.ultimateDelay.coerceAtLeast(0L))
            }
        }

        onProgress("本回合动作完成，等待回合点")
        return true
    }
}
