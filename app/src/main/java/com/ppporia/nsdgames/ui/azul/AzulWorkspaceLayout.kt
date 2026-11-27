package com.ppporia.nsdgames.ui.azul

import android.content.Context
import android.util.AttributeSet
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import androidx.core.view.isVisible
import com.google.android.material.color.MaterialColors
import com.poria.base.ext.dp2px
import com.ppporia.nsdgames.R
import com.ppporia.nsdgames.databinding.AzulWorkspaceBinding

/**
 * 一个玩家的工作区（你说的 WorkspaceLayout）：
 *
 * ```
 * ┌──────────┬──────────┐
 * │ 预备区 ▶ │  墙面    │  ← 两个 AzulGridLayout + 中间一列方向三角形
 * ├──────────┴──────────┤
 * │ ◀ ▪▪▪▪▪▪▪▪▪▪… −5   │  ← 惩罚区 14 格横向滚动 + 右边"这一区一共扣多少"
 * └─────────────────────┘
 * ```
 *
 * 尺寸有**两种来源**，优先级从高到低：
 * 1. [tileSize] 被指定（对局页会把"盘子 / 中央区 / 我的棋盘"钉成同一个砖高）；
 * 2. 没指定就按自己的宽度算：两块网格各占一半，多出来的 0/1px 塞给中间那列三角形。
 *    如果这时父容器给了高度上限（比如"其他玩家"那一排只剩一条缝），**反过来把砖压小**，
 *    绝不让内容溢出去。
 *
 * 结构就是 [R.layout.azul_workspace]，这个类只做：涂 paint、按上述规则定尺寸、写惩罚区合计。
 * 它不认识 Tile，也不认识任何具体颜色（那是 Activity 的表）。
 */
class AzulWorkspaceLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : LinearLayout(context, attrs, defStyleAttr) {

    private val binding: AzulWorkspaceBinding

    private val gap = context.dp2px(GAP_DP)

    /** 惩罚区的 14 个格子：**初始化就建好，只改尺寸**，绝不因为宽度问题少建。 */
    private val punishmentCells = ArrayList<AzulTileCell>(MAX_PUNISHMENT)

    private var floorRows: List<Pair<AzulTilePaint, Int>?> = emptyList()
    private var wallCells: List<List<AzulTilePaint>> = emptyList()
    private var punishmentTiles: List<AzulTilePaint> = emptyList()
    private var emptyPaint: AzulTilePaint = AzulTilePaint(0x26000000)

    /** 当前惩罚区一格的边长；-1 = 还没定过。 */
    private var punishmentTile = -1

    /** 一格的边长（px）。测量后才有值。 */
    val tileSize: Int get() = binding.azulWorkspaceFloor.cellSize

    /**
     * 指定砖高（0 = 按自己的宽度算）。
     *
     * 对局页用它把三个大区域的砖钉成一样大：平板上这一整块可能比卡片窄（要留出高度给盘子），
     * 这时就不能再让宽度反过来把砖放大。
     */
    var tileSizeOverride: Int = 0
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    /**
     * 小号排版（其他玩家）：惩罚区里**不印格子上的 −1/−2**，只保留右边那个合计。
     * 小格子上印数字既看不清也吵。
     */
    var compact: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                paintPunishment()
            }
        }

    init {
        orientation = VERTICAL
        binding = AzulWorkspaceBinding.inflate(LayoutInflater.from(context), this)

        binding.azulWorkspaceFloor.gap = gap
        binding.azulWorkspaceWall.gap = gap
        // 预备区只有三角形上的那 15 格亮着（INVISIBLE：仍然占位，形状不会塌）
        binding.azulWorkspaceFloor.setVisibleOnly(AzulGridLayout.floorPos)

        repeat(MAX_PUNISHMENT) {
            val cell = AzulTileCell(binding.azulWorkspacePunishSlots)
            punishmentCells.add(cell)
            binding.azulWorkspacePunishSlots.addView(cell.view)
        }
    }

    // ── 尺寸 ────────────────────────────────────────────────────────────────

    /** 棋盘（两排 5×5 + 惩罚区）在给定砖高下要占多高。对局页排整页时用它。 */
    fun boardHeightForTile(tile: Int): Int =
        (tile * AzulGridLayout.SPAN + gap * (AzulGridLayout.SPAN + 1)) +
                punishmentMargin + penaltyLabelSize(tile)

    /**
     * 惩罚区右边那个扣分合计的方块边长：**一个砖高**，但不小于 [MIN_PENALTY_LABEL_DP]。
     *
     * 下限是给"其他玩家"那几块迷你盘留的：他们一格只有 7~9dp，硬套一个砖高的话
     * "−3" 会缩到看不清；给个 16dp 的方块反而读得出来。
     */
    private fun penaltyLabelSize(tile: Int): Int = maxOf(tile, minPenaltyLabelSize)

    /** 给定"棋盘那一行"的可用宽度时，中间那列三角形多宽。 */
    fun arrowWidthFor(totalWidth: Int): Int = nominalArrowWidth(totalWidth)

    /** 只按宽度算，能撑到多大的砖（不考虑高度限制）。 */
    fun tileForWidth(totalWidth: Int): Int = AzulGridLayout.cellSizeFor(
        ((totalWidth - nominalArrowWidth(totalWidth)) / 2).coerceAtLeast(1),
        gap,
    )

    private val punishmentMargin: Int
        get() = (binding.azulWorkspacePunishmentArea.layoutParams as? LayoutParams)?.topMargin ?: 0

    private val minPenaltyLabelSize: Int get() = context.dp2px(MIN_PENALTY_LABEL_DP)

    /** 惩罚区那一层"直接丢弃"的蒙版（默认不显示）。 */
    var onDiscardClick: (() -> Unit)? = null
        set(value) {
            field = value
            binding.azulWorkspaceDiscard.setOnClickListener(
                value?.let { callback -> View.OnClickListener { callback.invoke() } }
            )
        }

    /**
     * 惩罚区变成"直接丢弃"的落点。
     *
     * 选中一坨砖就打开它（**有没有位置放都开着**）：整条惩罚区盖一层淡彩蒙版 + 文字，
     * 点一下就调 [onDiscardClick]（引擎的 `DiscardFromPlate` / `DiscardFromRedundant`）。
     * 摊薄成 20% 的底色，底下那排格子和"合计扣多少"仍然读得出来——玩家可以边看代价边决定。
     *
     * @param count 这次会丢进去几块（写进文字里，让人知道代价）
     */
    fun setDiscardTarget(on: Boolean, count: Int) {
        val overlay = binding.azulWorkspaceDiscard
        overlay.isVisible = on
        if (on) {
            binding.azulWorkspaceDiscardText.text =
                context.getString(R.string.azul_discard_count, count)
        }
    }

    private fun nominalArrowWidth(totalWidth: Int): Int =
        (totalWidth * ARROW_RATIO).toInt()
            .coerceIn(context.dp2px(ARROW_MIN_DP), context.dp2px(ARROW_MAX_DP))
            .coerceAtLeast(1)

    // ── 数据 ────────────────────────────────────────────────────────────────

    /**
     * @param floor `AzulFloor.rows` 换成 paint 之后：第 i 行 (砖, 个数)，第 i 行最多 i+1 个
     * @param wall `AzulWall.grid[row][col]` 换成 paint 之后；**每格都要给**（空位的淡色也由调用方算好）
     * @param punishment `AzulPunishment.tiles` 换成 paint 之后
     * @param empty 空位的 paint。**必须给**：空位要能"擦回原样"
     */
    fun bind(
        floor: List<Pair<AzulTilePaint, Int>?>,
        wall: List<List<AzulTilePaint>>,
        punishment: List<AzulTilePaint>,
        empty: AzulTilePaint,
    ) {
        floorRows = floor
        wallCells = wall
        punishmentTiles = punishment
        emptyPaint = empty
        paintFloor()
        paintWall()
        paintPunishment()
    }

    // ── 交互 ────────────────────────────────────────────────────────────────

    /**
     * 点预备区某一行。**只有设了它，格子才能点**：其他玩家的盘不设，就点不动。
     */
    var onFloorRowClick: ((row: Int) -> Unit)? = null
        set(value) {
            field = value
            binding.azulWorkspaceFloor.onCellClick = value?.let { callback ->
                { _, row -> callback.invoke(row) }
            }
        }

    /**
     * 标出"能放的行"：能放的高亮，其余压暗（**不隐藏**——找不到行比点错更糟）。
     *
     * @param dimOthers 选着砖的时候传 true。一行都放不进时（[rows] 空）整块盘全压暗，
     *                  而惩罚区那边正好亮着"直接丢弃"的蒙版，玩家一眼就知道这次只能丢
     */
    fun setRowTargets(rows: List<Int>, dimOthers: Boolean = rows.isNotEmpty()) {
        val highlighted = ArrayList<Pair<Int, Int>>()
        for (row in 0..4) {
            val cells = (0 until row + 1).map { i -> (4 - row + i) to row }
            val isTarget = rows.contains(row)
            if (isTarget) highlighted.addAll(cells)
            binding.azulWorkspaceFloor.setDimmed(cells, dimOthers && !isTarget)
        }
        binding.azulWorkspaceFloor.setHighlightOnly(highlighted)
    }

    // ── 测量 ────────────────────────────────────────────────────────────────

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val arrow = nominalArrowWidth(width)
        val fixedTile = tileSizeOverride

        var tile = if (fixedTile > 0) {
            fixedTile
        } else {
            tileForWidth(width)
        }
        // 自己算的时候还要受"给我的高度"约束：其他玩家那一排有时只剩一条缝
        if (fixedTile <= 0 && MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            val available = MeasureSpec.getSize(heightMeasureSpec)
            val maxTile = ((available - punishmentMargin - gap * 6) / 6).coerceAtLeast(1)
            tile = minOf(tile, maxTile)
        }
        tile = tile.coerceAtLeast(1)

        val grid = tile * AzulGridLayout.SPAN + gap * (AzulGridLayout.SPAN + 1)
        gridWidth = grid
        // 按宽度自己算时，多出来的 0/1px 塞给中间那列；指定了砖高时它是固定宽度，棋盘居中
        arrowWidth = if (fixedTile > 0) arrow else (width - grid * 2).coerceAtLeast(arrow)

        binding.azulWorkspaceFloor.layoutParams = LayoutParams(grid, LayoutParams.WRAP_CONTENT)
        binding.azulWorkspaceArrow.layoutParams = LayoutParams(arrowWidth, LayoutParams.WRAP_CONTENT)
        binding.azulWorkspaceWall.layoutParams = LayoutParams(grid, LayoutParams.WRAP_CONTENT)

        applyPunishmentTile(tile)
        binding.azulWorkspaceArrow.setMetrics(tile, gap)

        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /** 一块棋盘的宽度（左墙各一份，严格相等）。 */
    private var gridWidth = 0

    /** 中间那列三角形的宽度。 */
    private var arrowWidth = -1

    private fun applyPunishmentTile(tile: Int) {
        if (tile <= 0 || tile == punishmentTile) return
        punishmentTile = tile
        val corner = tile * AzulTileCell.CELL_CORNER_RATIO
        punishmentCells.forEach { cell ->
            cell.view.layoutParams = LayoutParams(tile, tile).apply { marginEnd = gap }
            cell.cornerRadius = corner
        }

        // 右边那个扣分合计：一个砖高的方块，文字居中；字随方块大小缩放（夹在 9~20dp）
        val label = penaltyLabelSize(tile)
        binding.azulWorkspacePenalty.layoutParams = LayoutParams(label, label)
        binding.azulWorkspacePenalty.setTextSize(
            TypedValue.COMPLEX_UNIT_PX,
            (label * LABEL_TEXT_RATIO).coerceIn(
                context.dp2px(9).toFloat(),
                context.dp2px(20).toFloat(),
            ),
        )
    }

    // ── 画 ──────────────────────────────────────────────────────────────────

    /** 预备区：第 row 行占第 (4-row)..4 列，砖**从右往左**填（线下是贴着墙面那侧先满）。 */
    private fun paintFloor() {
        val grid = binding.azulWorkspaceFloor
        for (row in 0 until 5) {
            val entry = floorRows.getOrNull(row)
            val rowPaint = entry?.first
            val length = row + 1
            val quantity = (entry?.second ?: 0).coerceIn(0, length)
            for (i in 0 until length) {
                val col = 4 - row + i
                val paint = if (rowPaint != null && i >= length - quantity) rowPaint else emptyPaint
                grid.paintAt(col, row, paint)
            }
        }
    }

    private fun paintWall() {
        val grid = binding.azulWorkspaceWall
        for (row in 0 until 5) {
            for (col in 0 until 5) {
                grid.paintAt(col, row, wallCells.getOrNull(row)?.getOrNull(col) ?: emptyPaint)
            }
        }
    }

    /**
     * 惩罚区：14 格全部摆下（横向滚动），只有前面几格有砖。
     * 空位印自己的分值（−1 −1 −2 −2 −2 −3 …），[compact] 时不印。
     */
    private fun paintPunishment() {
        punishmentCells.forEachIndexed { index, cell ->
            val paint = punishmentTiles.getOrNull(index)
            if (paint != null) {
                cell.backgroundColor = paint.color
                cell.bitmap = paint.bitmap
                cell.text = paint.label
            } else {
                cell.backgroundColor = emptyPaint.color
                cell.bitmap = emptyPaint.bitmap
                cell.text = if (compact) null else
                    context.getString(R.string.azul_penalty, -AzulTiles.penaltyAt(index))
            }
        }
        paintPenaltyTotal()
    }

    /** 右边那个"这一区一共扣多少"：非正数（0 = 还没掉砖）。 */
    private fun paintPenaltyTotal() {
        val penalty = AzulTiles.penaltyOf(punishmentTiles.size)
        val label = binding.azulWorkspacePenalty
        label.text = if (penalty == 0) {
            context.getString(R.string.azul_penalty_zero)
        } else {
            context.getString(R.string.azul_penalty, -penalty)
        }
        label.setTextColor(
            MaterialColors.getColor(
                label,
                if (penalty == 0) android.R.attr.textColorSecondary else android.R.attr.textColorPrimary,
            )
        )
    }

    companion object {
        /** 惩罚区一共 14 格：引擎 `AzulPunishment.punishment` 那张表就是 14 个。 */
        const val MAX_PUNISHMENT = 14

        private const val GAP_DP = 2

        /** 惩罚区右边那个合计方块的下限（迷你盘上一格只有 7~9dp，不给下限就看不清）。 */
        private const val MIN_PENALTY_LABEL_DP = 16

        /** 合计方块里文字占方块的多少。 */
        private const val LABEL_TEXT_RATIO = 0.48f

        /** 中间那列三角形占整宽的比例，再夹在 [ARROW_MIN_DP] ~ [ARROW_MAX_DP] 之间。 */
        private const val ARROW_RATIO = 0.03f
        private const val ARROW_MIN_DP = 4
        private const val ARROW_MAX_DP = 12
    }
}
