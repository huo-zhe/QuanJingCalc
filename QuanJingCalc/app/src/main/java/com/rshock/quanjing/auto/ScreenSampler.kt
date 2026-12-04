package com.rshock.quanjing.auto

import android.graphics.Bitmap
import android.graphics.PointF

/**
 * 取色工具（新增）：
 * 封装“截屏 -> 按坐标取色 -> 回收”的重复逻辑。
 */
object ScreenSampler {

    fun capture(): Bitmap? = ScreenCaptureService.instance?.capture()

    fun sample(bmp: Bitmap, x: Float, y: Float): Int {
        val px = x.toInt().coerceIn(0, bmp.width - 1)
        val py = y.toInt().coerceIn(0, bmp.height - 1)
        return bmp.getPixel(px, py)
    }

    /** 抓一张新图，按点位取色（失败返回 null） */
    fun samplePoints(points: List<PointF>): MutableList<Int>? {
        if (points.isEmpty()) return null
        val bmp = capture() ?: return null
        return try {
            points.map { sample(bmp, it.x, it.y) }.toMutableList()
        } finally {
            bmp.recycle()
        }
    }

    /** 抓一张新图并按 5 个卡位取色 */
    fun sampleCards(points: List<PointF>): MutableList<Int>? {
        if (points.size < 5) return null
        return samplePoints(points.take(5))
    }
}
