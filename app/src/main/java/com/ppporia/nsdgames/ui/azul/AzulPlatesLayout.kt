package com.ppporia.nsdgames.ui.azul

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import com.poria.base.ext.dp2px

/**
 * 工厂盘队列：**瀑布布局**（一行摆不下就换行），盘子是正圆、尺寸自适应。
 *
 * 算法很土但很对：把"分成几列"从 1 试到 n，每种分法算一下格子边长，
 * 取**边长最大**的那种。9 个盘子在 378×340 里会自己选 3 列 × 3 行，
 * 而横屏那种"很宽很矮"的区域会自己选 5 列 × 2 行——不用针对方向写两套。
 *
 * 被拿走的盘子只把 View 藏起来、**不重排**：盘子位置固定，手不会因为上一手少了两个盘子就点错。
 *
 * 两步选砖的第一步就发生在这里：点盘里的某一块砖（盘子本身不用点）。
 */
class AzulPlatesLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : ViewGroup(context, attrs, defStyleAttr) {

    private val gap = context.dp2px(GAP_DP)
    private val plates = ArrayList<AzulPlateLayout>()

    /** 一个盘子（外接正方形）的边长，测量后才有值。 */
    var plateSize: Int = 0
        private set

    /** 点某一盘里的某一块砖：`(盘号, 那块砖的 paint)`。 */
    var onTileClick: ((plateIndex: Int, paint: AzulTilePaint) -> Unit)? = null
        set(value) {
            field = value
            applyTileClick()
        }

    private var columns = 1
    private var rows = 1

    /** 本局的最大盘子数（5 / 7 / 9）：排版一直按它算，界面从开局到结束都不会跳。 */
    private var slotCount = 0

    /**
     * 指定盘里砖的大小（0 = 按剩余空间自动决定）。
     *
     * 对局页会把"盘子里 / 中央区 / 我的棋盘"三处的砖钉成同一个尺寸：
     * 盘子直径由砖高反推（[AzulPlateLayout.diameterForTile]），列数按宽度能摆几个算。
     */
    var tileSize: Int = 0
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    /** 给定砖高时，这一片盘子要占多高（列数按给定宽度能摆几个算）。 */
    fun gridHeightForTile(tile: Int, width: Int = this.width): Int = plan(tile, width).second

    /**
     * 排版计划：[tile] 固定时算出 (盘径, 需要的高度)。
     * 列数**优先一行多摆**（宽优先），所以平板那种宽屏会自然摊成 4~5 列两行。
     */
    private fun plan(tile: Int, width: Int): Pair<Int, Int> {
        val slots = maxOf(slotCount, 1)
        val diameter = AzulPlateLayout.diameterForTile(tile)
        val columns = ((width + gap) / (diameter + gap)).coerceIn(1, slots)
        val rows = (slots + columns - 1) / columns
        return diameter to (rows * diameter + (rows - 1).coerceAtLeast(0) * gap)
    }

    /**
     * **按本局最大盘子数排版**，而不是按"现在还剩几个"。
     *
     * 一轮里盘子会一个个被拿走（9 → 8 → … → 0），按剩余数量算的话每一手盘子都会变大，
     * 下一轮又突然变小——那在玩家眼里就是"布局在跳"。所以格子数钉死在最大值：
     * 少了的盘子留下空位，盘子大小、行列数、整块区域的高度都不动。
     */
    fun bind(list: List<List<AzulTilePaint>>, maxSlots: Int = list.size) {
        slotCount = maxOf(maxSlots, list.size)
        while (plates.size < list.size) {
            val plate = AzulPlateLayout(context)
            plates.add(plate)
            addView(plate)
        }
        plates.forEachIndexed { index, plate ->
            val tiles = list.getOrNull(index)
            plate.visibility = if (tiles == null) View.GONE else View.VISIBLE
            if (tiles != null) {
                plate.bind(tiles)
                plate.setSelectedTile(null)
            }
        }
        applyTileClick()
        requestLayout()
    }

    /** 高亮"被选中的那一盘里的那一块"，其他盘子恢复原样。 */
    fun setSelected(plateIndex: Int?, paint: AzulTilePaint?) {
        plates.forEachIndexed { index, plate ->
            plate.setSelectedTile(if (index == plateIndex) paint else null)
        }
    }

    private fun applyTileClick() {
        val callback = onTileClick
        plates.forEachIndexed { index, plate ->
            plate.onTileClick = callback?.let { cb ->
                { paint: AzulTilePaint -> cb.invoke(index, paint) }
            }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(width, height)

        val visible = visiblePlates()
        // 排版用"格子数"（本局最大盘子数），不是"还剩几个"
        val slots = maxOf(slotCount, visible.size)
        if (slots == 0 || width <= 0 || height <= 0) {
            plateSize = 0
            return
        }

        if (tileSize > 0) {
            // 砖高被钉死了：盘径由它反推，列数按宽度摊开；高度不够才压一压（兜底）
            val (diameter, needed) = plan(tileSize, width)
            val plannedColumns = ((width + gap) / (diameter + gap)).coerceIn(1, slots)
            val plannedRows = (slots + plannedColumns - 1) / plannedColumns
            columns = plannedColumns
            rows = plannedRows
            plateSize = if (needed <= height) {
                diameter
            } else {
                ((height - (plannedRows - 1).coerceAtLeast(0) * gap) / plannedRows).coerceAtLeast(1)
            }
        } else {
            // 没指定砖高：老规矩，挑"格子边长最大"的那种分法
            var bestColumns = 1
            var bestCell = 0
            for (c in 1..slots) {
                val r = (slots + c - 1) / c
                val cellWidth = (width - gap * (c - 1)) / c
                val cellHeight = (height - gap * (r - 1)) / r
                val cell = minOf(cellWidth, cellHeight)
                if (cell > bestCell) {
                    bestCell = cell
                    bestColumns = c
                }
            }
            columns = bestColumns
            rows = (slots + bestColumns - 1) / bestColumns
            plateSize = bestCell
        }

        val spec = MeasureSpec.makeMeasureSpec(plateSize, MeasureSpec.EXACTLY)
        visible.forEach { it.measure(spec, spec) }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val visible = visiblePlates()
        if (visible.isEmpty() || plateSize <= 0) return

        val totalWidth = columns * plateSize + (columns - 1) * gap
        val totalHeight = rows * plateSize + (rows - 1) * gap
        val startX = (width - totalWidth) / 2
        val startY = (height - totalHeight) / 2

        visible.forEachIndexed { index, plate ->
            val left = startX + (index % columns) * (plateSize + gap)
            val top = startY + (index / columns) * (plateSize + gap)
            plate.layout(left, top, left + plateSize, top + plateSize)
        }
    }

    private fun visiblePlates(): List<AzulPlateLayout> =
        plates.filter { it.visibility == View.VISIBLE }

    companion object {
        private const val GAP_DP = 6
    }
}
