package com.ppporia.nsdgames.ui.azul

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.sin

/**
 * 选中态的**流光**：一条斜向高光带从左扫到右，循环。
 *
 * 不只看位置，还给整条带子套了一条 alpha 包络（`sin(π·phase)`）：
 * 一轮里"渐入 → 最亮 → 渐出"，扫到头不会硬切回起点，观感上是一口气，而不是一段一段闪。
 *
 * 用法是贴在格子上的覆盖层（[AzulTileCell] 的 shimmer）：
 * [start] 之后才跑动画、[stop] 立刻停，所以**没被选中的格子一帧都不会要**。
 * 想换风格只改这里：带子宽度 [BAND_RATIO]、速度 [DURATION_MS]、颜色 [COLORS]。
 */
class AzulShimmerDrawable : Drawable() {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var phase = 0f
    private var baseAlpha = 0xFF

    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = DURATION_MS
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            invalidateSelf()
        }
    }

    fun start() {
        if (!animator.isStarted) animator.start()
    }

    fun stop() {
        if (animator.isStarted) animator.cancel()
        phase = 0f
        invalidateSelf()
    }

    override fun draw(canvas: Canvas) {
        val width = bounds.width().toFloat()
        val height = bounds.height().toFloat()
        if (width <= 0f || height <= 0f) return

        // 渐入渐出：0 → 1 → 0，扫到两头时本来就是透明的
        val envelope = sin(phase * PI).toFloat()
        paint.alpha = (baseAlpha * envelope).toInt().coerceIn(0, 0xFF)

        val band = width * BAND_RATIO
        // 从最左边扫到最右边，两头都多留一条带子，进出没有突变
        val x = -band + (width + band * 2f) * phase
        paint.shader = LinearGradient(
            x, 0f, x + band, height,
            COLORS, null, Shader.TileMode.CLAMP,
        )
        canvas.drawRect(bounds, paint)
    }

    override fun setAlpha(alpha: Int) {
        baseAlpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    private companion object {
        /** 一趟扫光多久（含渐入渐出）。 */
        const val DURATION_MS = 1_200L

        /** 高光带有多宽（占格子的比例）。 */
        const val BAND_RATIO = 0.55f

        /** 透明 → 高光 → 透明（alpha 还会被包络再乘一次）。 */
        val COLORS = intArrayOf(0x00FFFFFF.toInt(), 0x99FFFFFF.toInt(), 0x00FFFFFF.toInt())
    }
}
