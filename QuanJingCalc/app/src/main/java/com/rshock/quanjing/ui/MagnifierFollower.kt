package com.rshock.quanjing.ui

/**
 * 放大镜跟随点位的布局器：
 *  - 放大镜与点位保持一段间距；
 *  - 点位朝放大镜移动时，放大镜同向后退；
 *  - 退到屏幕边缘时，闪到点位前进方向的反侧。
 */
class MagnifierFollower(
    private val panelSize: Int,
    private val screenW: Int,
    private val screenH: Int,
    private val gap: Int,
    private val margin: Int
) {
    private var side = 1 // 1 = 点位右侧，-1 = 点位左侧
    private var lastX = Float.NaN

    fun reset(targetX: Float) {
        side = if (targetX < screenW / 2f) 1 else -1
        lastX = targetX
    }

    fun update(targetX: Float, targetY: Float, moveDx: Float): Pair<Int, Int> {
        // 切换点位时按新位置重新选边，避免沿用上一个点的方向
        if (lastX.isNaN() || kotlin.math.abs(targetX - lastX) > screenW * 0.15f) {
            side = if (targetX < screenW / 2f) 1 else -1
        }
        lastX = targetX

        // 点向放大镜靠近且已经贴边：闪到反侧
        if (moveDx > 0.15f && side == 1 &&
            targetX + gap + panelSize > screenW - margin
        ) {
            side = -1
        } else if (moveDx < -0.15f && side == -1 &&
            targetX - gap - panelSize < margin
        ) {
            side = 1
        }

        var x = if (side == 1) targetX + gap else targetX - gap - panelSize

        // 同向跟随/后退时仍越界，翻到另一侧
        if (x + panelSize > screenW - margin) {
            if (side == 1) {
                side = -1
                x = targetX - gap - panelSize
            } else {
                x = (screenW - panelSize - margin).toFloat()
            }
        }
        if (x < margin) {
            if (side == -1) {
                side = 1
                x = targetX + gap
            } else {
                x = margin.toFloat()
            }
        }

        val maxX = (screenW - panelSize - margin).coerceAtLeast(margin)
        val maxY = (screenH - panelSize - margin).coerceAtLeast(margin)
        val px = x.toInt().coerceIn(margin, maxX)
        val py = (targetY - panelSize / 2f).toInt().coerceIn(margin, maxY)
        return px to py
    }
}
