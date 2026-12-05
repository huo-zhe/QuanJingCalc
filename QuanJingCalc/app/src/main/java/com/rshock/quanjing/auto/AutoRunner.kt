package com.rshock.quanjing.auto

import android.graphics.Bitmap
import android.graphics.Rect
import com.rshock.quanjing.core.Advice
import com.rshock.quanjing.core.Solver
import com.rshock.quanjing.core.Suggestion
import com.rshock.quanjing.core.TagCorrector
import com.rshock.quanjing.util.ConfigStore
import com.rshock.quanjing.util.SettingsStore
import kotlinx.coroutines.delay

object AutoRunner {

    class LeaderFoundException : Exception()

    sealed class Report2 {
        data class Success(
            val tags: List<String>,
            val advice: Advice,
            val tagRects: Map<String, Rect>,
            val ocrAtPos: Array<String?>
        ) : Report2()

        data class Failed(
            val reason: String,
            val ocrAtPos: Array<String?>? = null
        ) : Report2()
    }

    enum class InnerOutcome { NORMAL, FAST_RECRUITED, NO_MATCH }

    suspend fun analyze(roiSet: ConfigStore.RoiSet): Report2 {
        val cap = ScreenCaptureService.instance ?: return Report2.Failed("截屏服务未启动")
        val bmp = cap.capture() ?: return Report2.Failed("截屏失败")
        return try {
            val full = roiSet.full ?: return Report2.Failed("未校准")
            val rects = full.toPixelRects()
            val ocrAtPos = InputTagReader.readAtPositions(bmp, rects)

            when (val r = TagCorrector.match(ocrAtPos)) {
                is TagCorrector.Result.Failed -> return Report2.Failed(r.reason, ocrAtPos)
                is TagCorrector.Result.Success -> {
                    val tags = r.tags
                    val tagRects = mutableMapOf<String, Rect>()
                    val centers = listOf(
                        Pair(full.tagX1, full.tagY1),
                        Pair(full.tagX2, full.tagY2),
                        Pair(full.tagX3, full.tagY3),
                        Pair(full.tagX4, full.tagY4),
                        Pair(full.tagX5, full.tagY5)
                    )
                    for (i in 1..5) {
                        val cx = centers[i - 1].first
                        val cy = centers[i - 1].second
                        tagRects[tags[i - 1]] =
                            Rect(cx.toInt(), cy.toInt(), cx.toInt() + 1, cy.toInt() + 1)
                    }
                    val suggestions = Solver.solve(tags)
                    return Report2.Success(tags, Solver.getAdvice(suggestions), tagRects, ocrAtPos)
                }
            }
        } catch (e: Exception) {
            return Report2.Failed(e.message ?: "异常")
        } finally {
            bmp.recycle()
        }
    }

    suspend fun autoPick(suggestion: Suggestion, tagRects: Map<String, Rect>) {
        for (tag in suggestion.tags) {
            val r = tagRects[tag] ?: continue
            val clickX = r.left.toFloat()
            val clickY = r.top.toFloat()

            ClickAccessibilityService.instance?.tap(clickX, clickY)
            kotlinx.coroutines.delay(SettingsStore.delayTag.toLong())
        }
    }

    // ================= 全自动功能 =================

    suspend fun runFullAuto(
        roiSet: ConfigStore.RoiSet,
        onProgress: (String) -> Unit,
        shouldStop: () -> Boolean,
        onLeaderFound: (Report2.Success) -> Unit
    ) {
        val full = roiSet.full ?: return
        val auto = roiSet.auto ?: return
        val clicker = ClickAccessibilityService.instance ?: return
        val colorCfg = ConfigStore.buildColorCfg(full, auto)
        val star2Fast = SettingsStore.star2FastMode
        val BLUE = 0xFF2EBAF8.toInt() // 已完成/选中的蓝条色
        val START_COLOR = 0xFFA1C2FF.toInt() // 开始招募的颜色

        if (star2Fast && !auto.hasStar2Points) {
            onProgress("2星快速模式未校准停止招募五点")
            return
        }

        onProgress("准备启动…")
        delay(500)

        outer@ while (!shouldStop()) {
            // ============ 1. 预检：是否已处于招募条件界面？ ============
            val (startX, startY) = full.startPoint()
            val startRect = Rect(startX.toInt() - 50, startY.toInt() - 50, startX.toInt() + 50, startY.toInt() + 50)

            val inRecruitUI = StateDetector.hasColorInRect(startRect, START_COLOR, threshold = 60, ratio = 0.05f)
            val ranks = listOf(auto.rank1(), auto.rank2(), auto.rank3(), auto.rank4())

            if (inRecruitUI) {
                try {
                    val outcome = runInnerLoop(roiSet, onProgress, shouldStop, onLeaderFound, star2Fast)
                    if (outcome == InnerOutcome.FAST_RECRUITED) {
                        // 先等回到外层榜单，再按颜色确定当前是第几个榜单并停止
                        waitStartGone(startRect, shouldStop)
                        val idx = findActiveStopIndex(auto, shouldStop)
                        if (idx >= 0 && clickStopAt(auto, idx, shouldStop)) {
                            waitStopGone(auto, idx, shouldStop)
                            if (!clickStopConfirm(auto, shouldStop)) {
                                onProgress("停止后未找到确定按钮")
                            }
                            waitRankEmpty(ranks[idx], auto, idx, shouldStop)
                            delay(250)
                            onProgress("重新进入第${idx + 1}个榜单")
                            enterRank(ranks[idx], startRect, shouldStop)
                        } else {
                            onProgress("未找到停止招募按钮，等待外层刷新")
                        }
                        continue@outer
                    }
                    var missCount = 0
                    while (!shouldStop() && missCount < 3) {
                        val stillThere = StateDetector.hasColorInRect(startRect, START_COLOR, 60, 0.05f)
                        if (stillThere) {
                            missCount = 0
                        } else {
                            missCount++
                        }
                        delay(150)
                    }
                    if (shouldStop()) return
                } catch (e: LeaderFoundException) {
                    return
                }
            }

            // ============ 2. 智能外循环：点谁就检测谁 ============
            for ((idx, rank) in ranks.withIndex()) {
                if (shouldStop()) return

                val checkRect = Rect(
                    rank.first.toInt() - 50, rank.second.toInt() - 50,
                    rank.first.toInt() + 50, rank.second.toInt() + 50
                )

                val isCompleted = StateDetector.hasColorInRect(checkRect, BLUE, 60, 0.1f)
                val isRecruited = StateDetector.hasColorInRect(checkRect, ConfigStore.COLOR_URGENT, 40, 0.1f)

                if (isCompleted) {
                    continue
                } else if (isRecruited) {
                    continue
                } else if (star2Fast) {
                    var attempts = 0
                    while (!shouldStop()) {
                        attempts++
                        if (attempts > 1) onProgress("重新进入第${idx + 1}个榜单")
                        if (!enterRank(rank, startRect, shouldStop)) break

                        val outcome = try {
                            runInnerLoop(roiSet, onProgress, shouldStop, onLeaderFound, star2Fast)
                        } catch (e: LeaderFoundException) {
                            onProgress("遇领袖，终止全自动")
                            return
                        }

                        if (outcome == InnerOutcome.FAST_RECRUITED) {
                            // 必须先等回到外层，再按当前榜单的停止点取消
                            if (!waitStartGone(startRect, shouldStop)) {
                                onProgress("等待回到外层超时")
                                break
                            }
                            val stopIdx = idx
                            if (!clickStopAt(auto, stopIdx, shouldStop)) {
                                onProgress("第${idx + 1}个榜单未找到停止招募")
                                break
                            }
                            waitStopGone(auto, stopIdx, shouldStop)
                            delay(200)
                            if (!clickStopConfirm(auto, shouldStop)) {
                                onProgress("停止后未找到确定按钮")
                                break
                            }
                            if (!waitRankEmpty(rank, auto, stopIdx, shouldStop)) {
                                onProgress("等待第${idx + 1}个榜单变空超时")
                                break
                            }
                            delay(250)
                            // 停止后这个榜单变空，循环重新进入同一个榜单
                        } else if (outcome == InnerOutcome.NORMAL) {
                            var missCount = 0
                            while (!shouldStop() && missCount < 3) {
                                val stillThere = StateDetector.hasColorInRect(startRect, START_COLOR, 60, 0.05f)
                                if (stillThere) missCount = 0 else missCount++
                                delay(150)
                            }
                            break
                        } else {
                            break
                        }
                    }
                } else {
                    clicker.tap(rank.first, rank.second)
                    // 等进入内循环界面（检测开始招募按钮出现）
                    while (!shouldStop()) {
                        val entered = StateDetector.hasColorInRect(startRect, START_COLOR, threshold = 60, ratio = 0.05f)
                        if (entered) break
                        delay(150)
                    }
                    if (shouldStop()) return

                    try {
                        runInnerLoop(roiSet, onProgress, shouldStop, onLeaderFound, star2Fast)

                        // 退出内循环界面（连续 3 次未命中开始招募）
                        var missCount = 0
                        while (!shouldStop() && missCount < 3) {
                            val stillThere = StateDetector.hasColorInRect(startRect, START_COLOR, 60, 0.05f)
                            if (stillThere) {
                                missCount = 0
                            } else {
                                missCount++
                            }
                            delay(150)
                        }
                    } catch (e: LeaderFoundException) {
                        onProgress("遇领袖，终止全自动")
                        return
                    }
                }
            }

            // ============ 3. 统一确定 & 一键录取 & 跳过 & 关闭 ============
            if (shouldStop()) return

            // ★ 统一处理前面跳过的“已招募”榜单
            for ((idx, rank) in ranks.withIndex()) {
                val checkRect = Rect(rank.first.toInt() - 50, rank.second.toInt() - 50, rank.first.toInt() + 50, rank.second.toInt() + 50)
                if (StateDetector.hasColorInRect(checkRect, ConfigStore.COLOR_URGENT, 40, 0.1f)) {
                    clicker.tap(rank.first, rank.second)

                    val (cx, cy) = auto.confirm()
                    val confirmRect = Rect(cx.toInt() - 50, cy.toInt() - 50, cx.toInt() + 50, cy.toInt() + 50)
                    while (!shouldStop()) {
                        if (StateDetector.hasColorInRect(confirmRect, ConfigStore.COLOR_CONFIRM, 60, 0.05f)) break
                        delay(100)
                    }
                    if (shouldStop()) return
                    delay(150)
                    clicker.tap(cx, cy)

                    // 死等该位置出现蓝条，代表传输完成再点下一个
                    while (!shouldStop()) {
                        val ok = StateDetector.hasColorInRect(checkRect, BLUE, 60, 0.05f)
                        if (ok) break
                        delay(150)
                    }
                    if (shouldStop()) return
                }
            }

            // 接下来点一键录取
            val (rx, ry) = auto.recruit()
            clicker.tap(rx, ry)

            // 等黑屏
            val recruitRect = Rect(rx.toInt() - 50, ry.toInt() - 50, rx.toInt() + 50, ry.toInt() + 50)
            while (!shouldStop()) {
                val isBlack = StateDetector.hasColorInRect(recruitRect, 0xFF000000.toInt(), 50, 0.3f)
                if (isBlack) break
                delay(150)
            }
            if (shouldStop()) return

            // SKIP
            colorCfg.skipDone?.let { cp ->
                val skipRect = Rect(cp.x.toInt() - 50, cp.y.toInt() - 50, cp.x.toInt() + 50, cp.y.toInt() + 50)
                while (!shouldStop()) {
                    val ready = StateDetector.hasColorInRect(skipRect, cp.color, 60, 0.05f)
                    if (ready) {
                        clicker.tap(cp.x, cp.y)
                        delay(100)
                        clicker.tap(cp.x, cp.y)
                        break
                    }
                    delay(150)
                }
            }
            if (shouldStop()) return

            // 关闭
            var closeOk = false
            var retry = 0
            val (clx, cly) = auto.close()
            while (!shouldStop() && !closeOk && retry < 2) {
                clicker.tap(clx, cly)
                closeOk = colorCfg.closeDone?.let { cp ->
                    StateDetector.waitForColorStable(cp.x.toInt(), cp.y.toInt(), cp.color, 3, 1500, "关闭")
                } ?: true
                if (!closeOk) {
                    retry++
                    delay(300)
                }
            }
            if (!shouldStop()) delay(1000)
        }
    }

    // ================= 内循环 (极速重试) =================
    private fun stopRect(auto: ConfigStore.RoiAuto, index: Int): Rect? {
        val (x, y) = auto.stopPoint(index) ?: return null
        if (x <= 0f || y <= 0f) return null
        return Rect(x.toInt() - 45, y.toInt() - 45, x.toInt() + 45, y.toInt() + 45)
    }

    private suspend fun stopColorHere(auto: ConfigStore.RoiAuto, index: Int): Boolean {
        val r = stopRect(auto, index) ?: return false
        return StateDetector.hasColorInRect(r, ConfigStore.COLOR_STOP_RECRUIT, 60, 0.03f)
    }

    /** 回到外层后，等停止招募按钮出现，确定是第几个榜单 */
    private suspend fun findActiveStopIndex(
        auto: ConfigStore.RoiAuto,
        shouldStop: () -> Boolean,
        timeoutMs: Long = 6000
    ): Int {
        val start = System.currentTimeMillis()
        while (!shouldStop() && System.currentTimeMillis() - start < timeoutMs) {
            for (i in 0..3) if (stopColorHere(auto, i)) return i
            delay(150)
        }
        return -1
    }

    private suspend fun waitStartGone(
        startRect: Rect,
        shouldStop: () -> Boolean,
        timeoutMs: Long = 10000
    ): Boolean {
        val start = System.currentTimeMillis()
        var missCount = 0
        while (!shouldStop() && System.currentTimeMillis() - start < timeoutMs) {
            val stillThere = StateDetector.hasColorInRect(startRect, 0xFFA1C2FF.toInt(), 60, 0.05f)
            if (stillThere) {
                missCount = 0
            } else {
                missCount++
                // 和原流程一致：连续 3 次检测不到开始招募才算回到外层
                if (missCount >= 3) return true
            }
            delay(150)
        }
        return false
    }

    private suspend fun clickStopAt(
        auto: ConfigStore.RoiAuto,
        index: Int,
        shouldStop: () -> Boolean
    ): Boolean {
        val (x, y) = auto.stopPoint(index) ?: return false
        if (x <= 0f || y <= 0f) return false
        val start = System.currentTimeMillis()
        while (!shouldStop() && System.currentTimeMillis() - start < 6000) {
            if (stopColorHere(auto, index)) {
                ClickAccessibilityService.instance?.tap(x, y)
                return true
            }
            delay(150)
        }
        return false
    }

    private suspend fun waitStopGone(
        auto: ConfigStore.RoiAuto,
        index: Int,
        shouldStop: () -> Boolean
    ) {
        val start = System.currentTimeMillis()
        while (!shouldStop() && System.currentTimeMillis() - start < 3000) {
            if (!stopColorHere(auto, index)) break
            delay(100)
        }
    }

    private suspend fun stopConfirmColorHere(auto: ConfigStore.RoiAuto): Boolean {
        val (x, y) = auto.stopConfirm()
        if (x <= 0f || y <= 0f) return false
        val r = Rect(x.toInt() - 45, y.toInt() - 45, x.toInt() + 45, y.toInt() + 45)
        return StateDetector.hasColorInRect(r, ConfigStore.COLOR_CONFIRM, 60, 0.03f)
    }

    /** 停止招募后点“确定”，颜色同确定按钮 */
    private suspend fun clickStopConfirm(
        auto: ConfigStore.RoiAuto,
        shouldStop: () -> Boolean
    ): Boolean {
        val (x, y) = auto.stopConfirm()
        if (x <= 0f || y <= 0f) return false
        val start = System.currentTimeMillis()
        while (!shouldStop() && System.currentTimeMillis() - start < 6000) {
            if (stopConfirmColorHere(auto)) {
                ClickAccessibilityService.instance?.tap(x, y)
                return true
            }
            delay(150)
        }
        return false
    }

    /**
     * 点完停止后的确定，等对应榜单真正变成空榜单。
     * 判定“已变空”必须连续多帧都满足：
     * 停止招募按钮消失 + 榜单既不是完成蓝条也不是紧急招募黑条。
     * 单帧判定在真机上会被界面切换的过渡帧骗到（模拟器帧率稳定所以看不出来），
     * 另外画面静止时截屏可能取不到新帧，交由 peekFrame 回退上一帧，避免误判为空。
     */
    private suspend fun waitRankEmpty(
        rank: Pair<Float, Float>,
        auto: ConfigStore.RoiAuto,
        index: Int,
        shouldStop: () -> Boolean,
        timeoutMs: Long = 8000
    ): Boolean {
        val checkRect = Rect(
            rank.first.toInt() - 50, rank.second.toInt() - 50,
            rank.first.toInt() + 50, rank.second.toInt() + 50
        )
        val start = System.currentTimeMillis()
        var emptyStreak = 0
        val needStreak = 3
        while (!shouldStop() && System.currentTimeMillis() - start < timeoutMs) {
            if (!stopColorHere(auto, index)) {
                val completed = StateDetector.hasColorInRect(checkRect, 0xFF2EBAF8.toInt(), 60, 0.1f)
                val recruited = StateDetector.hasColorInRect(checkRect, ConfigStore.COLOR_URGENT, 40, 0.1f)
                if (!completed && !recruited) {
                    emptyStreak++
                    if (emptyStreak >= needStreak) {
                        android.util.Log.d("QJ_State", "第${index + 1}个榜单已变空（连续${emptyStreak}帧）")
                        return true
                    }
                } else {
                    emptyStreak = 0
                }
            } else {
                emptyStreak = 0
            }
            delay(150)
        }
        android.util.Log.w("QJ_State", "等待第${index + 1}个榜单变空超时（emptyStreak=$emptyStreak）")
        return false
    }

    private suspend fun enterRank(
        rank: Pair<Float, Float>,
        startRect: Rect,
        shouldStop: () -> Boolean
    ): Boolean {
        ClickAccessibilityService.instance?.tap(rank.first, rank.second)
        val start = System.currentTimeMillis()
        while (!shouldStop() && System.currentTimeMillis() - start < 10000) {
            if (StateDetector.hasColorInRect(startRect, 0xFFA1C2FF.toInt(), 60, 0.05f)) {
                return true
            }
            delay(150)
        }
        return false
    }

    private suspend fun runInnerLoop(
        roiSet: ConfigStore.RoiSet,
        onProgress: (String) -> Unit,
        shouldStop: () -> Boolean,
        onLeaderFound: (Report2.Success) -> Unit,
        star2Fast: Boolean
    ): InnerOutcome {
        val full = roiSet.full ?: return InnerOutcome.NO_MATCH
        val auto = roiSet.auto ?: return InnerOutcome.NO_MATCH
        val clicker = ClickAccessibilityService.instance ?: return InnerOutcome.NO_MATCH
        val BLUE = 0xFF2EBAF8.toInt()

        var ocrReport: Report2.Success? = null
        var ocrRetryCount = 0

        // 1. 获取 OCR 结果（最多重试 3 次）
        while (!shouldStop() && ocrRetryCount < 3) {
            onProgress("识别中")
            val report = analyze(roiSet)
            if (report is Report2.Success) {
                ocrReport = report
                break
            } else {
                onProgress("OCR 失败，重试")
                ocrRetryCount++
                delay(100)
            }
        }

        val report = ocrReport ?: return InnerOutcome.NO_MATCH
        val advice = report.advice

        if (advice is Advice.HasLeader) {
            onLeaderFound(report)
            throw LeaderFoundException()
        }
        if (advice is Advice.NoMatch) {
            onProgress("无匹配组合")
            return InnerOutcome.NO_MATCH
        }

        val best = (advice as Advice.NoLeader).allCombos.firstOrNull()
            ?: return InnerOutcome.NO_MATCH
        val tagsToPick = best.tags
        val pixelRects = full.toPixelRects()
        val guaranteed2 = best.heroes.isNotEmpty() && best.heroes.all { it.level == 2 }
        val fastPath = star2Fast && !guaranteed2

        if (!fastPath) {
            for (tag in tagsToPick) {
                val posIndex = report.tags.indexOf(tag)
                if (posIndex in 0..4) {
                    val r = report.tagRects[tag] ?: continue
                    clicker.tap(r.left.toFloat(), r.top.toFloat())
                    delay(SettingsStore.delayTag.toLong())
                }
            }

            onProgress("点时间")
            delay(50)
            val (tx, ty) = full.timePoint()
            clicker.tap(tx, ty)

            while (!shouldStop()) {
                var allSelected = true

                for (tag in tagsToPick) {
                    val posIndex = report.tags.indexOf(tag)
                    if (posIndex !in 0..4) continue
                    val r = pixelRects[posIndex]

                    // 每轮采样 4 次，任意一帧是蓝色就认为已选中
                    var isThisTagBlue = false
                    repeat(4) {
                        if (StateDetector.hasColorInRect(r, BLUE, 60, 0.1f)) {
                            isThisTagBlue = true
                        } else if (!isThisTagBlue) {
                            delay(120L)
                        }
                    }

                    if (!isThisTagBlue) {
                        allSelected = false
                        val rr = report.tagRects[tag] ?: continue
                        clicker.tap(rr.left.toFloat(), rr.top.toFloat())
                        delay(150L)
                    }
                }

                if (allSelected) break
            }
        } else {
            onProgress("非必出2星，不点词条、跳过时间")
        }

        if (shouldStop()) return InnerOutcome.NO_MATCH
        // 4. 点开始招募
        onProgress("点开始招募")
        val (sx, sy) = full.startPoint()
        delay(SettingsStore.delayStart.toLong())
        clicker.tap(sx, sy)

        if (fastPath) {
            // 先回到外层榜单，再由外层点击当前榜单的停止招募并重新进入
            return InnerOutcome.FAST_RECRUITED
        }

        return InnerOutcome.NORMAL
    }
}