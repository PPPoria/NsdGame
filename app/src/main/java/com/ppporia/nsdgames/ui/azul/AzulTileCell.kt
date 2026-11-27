package com.ppporia.nsdgames.ui.azul

import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import com.google.android.material.card.MaterialCardView
import com.poria.base.ext.dp2px
import com.ppporia.nsdgames.R
import com.ppporia.nsdgames.databinding.ItemAzulTileCellBinding

/**
 * 一个格子的封装（**已经 inflate 好的 View**，自己不会加进父容器）。
 *
 * 对局页里三种"砖"都是它：盘子里的砖、墙面/预备区的格子、惩罚区的格子。
 * 它只管"长什么样"，不管"摆在哪"——位置由 [AzulGridLayout] / [AzulPlatesLayout] 这些容器决定。
 *
 * 两种高亮，视觉上是分开的：
 * - [isHighlight]：**只描边**（可选的行用这个）。不盖住砖本身，还能一眼看出里面是什么颜色；
 * - [isShimmer]：描边 + **流光**（"已经选中的那几块砖"）。流光是一层扫光，不挡砖的颜色。
 *
 * 颜色走 [MaterialCardView.setCardBackgroundColor]（`backgroundTintList` 改不动 card 的底层 drawable）。
 */
class AzulTileCell(parent: ViewGroup) {
    private val binding = ItemAzulTileCellBinding.inflate(
        LayoutInflater.from(parent.context),
        parent, false
    )

    /** 格子默认的描边（勾缝），取消高亮时还原成它。 */
    private val defaultStrokeWidth: Int = binding.root.strokeWidth

    @Suppress("DEPRECATION")
    private val defaultStrokeColor: Int = binding.root.strokeColor

    private val accentColor: Int = ContextCompat.getColor(parent.context, R.color.azul_accent)
    private val accentStrokeWidth: Int = parent.context.dp2px(2)

    /** 每格一条扫光，只有真的被选中时才跑。 */
    private val shimmer = AzulShimmerDrawable()

    private var highlighted = false
    private var shimmering = false

    val view: ViewGroup get() = binding.root

    init {
        // 被移出窗口（换页、盘子被拿走）就停掉，别让动画空转
        binding.itemAzulTitleCellHighlight.addOnAttachStateChangeListener(
            object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    if (shimmering) shimmer.start()
                }

                override fun onViewDetachedFromWindow(v: View) {
                    shimmer.stop()
                }
            }
        )
    }

    /** 不可见但仍然占位（预备区那个三角形要靠它保持形状）。 */
    var isVisible: Boolean
        set(value) { binding.root.isVisible = value }
        get() = binding.root.isVisible

    private var cardColor: Int = 0

    /** 格子底色，也就是"这块砖是什么颜色"。值没变就不碰 card（一轮要刷 250 个格子）。 */
    var backgroundColor: Int
        set(value) {
            if (cardColor == value) return
            cardColor = value
            binding.root.setCardBackgroundColor(value)
        }
        get() = cardColor

    /** 只描边的高亮（"这一行能放"）。 */
    var isHighlight: Boolean
        set(value) {
            if (highlighted == value) return
            highlighted = value
            applyStroke()
        }
        get() = highlighted

    /** 描边 + 流光（"这块砖已经选中了"）。 */
    var isShimmer: Boolean
        set(value) {
            if (shimmering == value) return
            shimmering = value
            applyStroke()
            applyOverlay()
        }
        get() = shimmering

    /** 盖在砖上的小字：先手砖的「先」、惩罚区的「−1」。空串 = 不显示。 */
    var text: String?
        set(value) {
            if (value?.isNotEmpty() == true) {
                binding.itemAzulTitleCellText.text = value
                binding.itemAzulTitleCellText.isVisible = true
            } else binding.itemAzulTitleCellText.isVisible = false
        }
        get() = binding.itemAzulTitleCellText.text.toString()

    /**
     * 圆角（px）。**必须按边长给**：同一个格子在"我的棋盘"上 32dp、在对手区只有 9dp，
     * 固定 4dp 会让小格子变成圆点。
     */
    var cornerRadius: Float
        set(value) {
            if (binding.root.radius != value) binding.root.radius = value
        }
        get() = binding.root.radius

    /** 花纹层（`builtin:azul.*` 纹理到了之后往这里喂图；null = 纯色块）。 */
    var bitmap: Bitmap? = null
        set(value) {
            if (field === value) return
            binding.itemAzulTitleCellImage.setImageBitmap(value)
            binding.itemAzulTitleCellImage.isVisible = value != null
            field = value
        }

    /** 高亮 = 把格子自己的描边换成强调色（**不填充**，砖的颜色照样看得见）。 */
    private fun applyStroke() {
        val on = highlighted || shimmering
        binding.root.strokeWidth = if (on) accentStrokeWidth else defaultStrokeWidth
        binding.root.setStrokeColor(
            ColorStateList.valueOf(if (on) accentColor else defaultStrokeColor)
        )
    }

    /** 流光只跟着"选中"走，和可选行无关。 */
    private fun applyOverlay() {
        val overlay = binding.itemAzulTitleCellHighlight
        if (!shimmering) {
            overlay.isVisible = false
            shimmer.stop()
            return
        }
        if (overlay.background !== shimmer) overlay.background = shimmer
        overlay.isVisible = true
        shimmer.start()
    }

    companion object {
        /** 圆角 / 边长。0.18 时 32dp 的砖是 6dp 圆角、9dp 的迷你砖是 1.6dp，两边看起来是同一个东西。 */
        const val CELL_CORNER_RATIO = 0.18f
    }
}
