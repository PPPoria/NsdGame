package com.ppporia.nsdgames.ui.azul

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Build
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.google.android.material.color.MaterialColors
import com.poria.base.R as BaseR
import com.poria.base.ui.BaseActivity
import com.poria.game.azul.AzulPhase
import com.poria.game.azul.AzulPlate
import com.poria.game.azul.Tile
import com.ppporia.nsdgames.R
import com.ppporia.nsdgames.databinding.ActivityAzulGameBinding
import com.ppporia.nsdgames.service.SessionService
import com.ppporia.nsdgames.viewmodel.azul.AzulAction
import com.ppporia.nsdgames.viewmodel.azul.AzulGameUiState
import com.ppporia.nsdgames.viewmodel.azul.AzulGameVM
import com.ppporia.nsdgames.viewmodel.azul.AzulPlayerUi
import com.ppporia.nsdgames.viewmodel.azul.AzulSource
import java.io.File

/**
 * 花砖对局页（竖屏）。
 *
 * ```
 * ┌──────────────────────────────────────┐
 * │ [阿乐]  [老王]  [Mia]   ← 横向等分，每人一块 AzulPlayerLayout（compact）
 * ├──────────────────────────────────────┤
 * │    ◎    ◎    ◎    ← AzulPlatesLayout（瀑布布局，盘里 2×2）
 * │    ◎    ◎    ◎
 * │    ◎    ◎    ◎
 * │  ▪ ▪ ▪ ▪ ▪        −5  ← AzulRedundantLayout（一排砖 / 5 个统计块 + 先手砖）
 * ├──────────────────────────────────────┤
 * │ 小明                          27 分  │ ← AzulPlayerLayout（整屏宽）
 * │ ┌─────────┬─▶─┬─────────┐            │
 * │ │ 预备区  │ ▶ │  墙面   │            │
 * │ ├─────────┴───┴─────────┤            │
 * │ │ ▪▪▪▪▪▪▪▪▪▪▪…    −3     │            │
 * │ └───────────────────────┘            │
 * └──────────────────────────────────────┘
 * ```
 *
 * **交互是"两步选砖"**：
 * 1. 点一块砖（盘子里的、中央区的）→ 它亮起来，我的盘上"能放的行"高亮、其余压暗；
 * 2. 点其中一个高亮的行 → 立刻把命令发出去。
 *
 * 再点一次同一个来源 = 取消。规则判定一行都不在这层写：**能不能放**只是给的高亮提示，
 * 真校验在服务器的 `AzulEngine`；被拒了就把 `state.note` 弹出来。
 *
 * **颜色只有一张表**（[tilePaints] / [faintPaints] / [emptyPaint]）：各个自定义 View 不认识
 * Tile、也不认识任何具体颜色，只接收 [AzulTilePaint]。
 */
class AzulGameActivity : BaseActivity<ActivityAzulGameBinding>() {

    private val vm by viewModels<AzulGameVM>()

    /** 头像解码缓存：同一个文件只解一次（和房间页同一套写法）。 */
    private val avatarBitmaps = HashMap<String, Bitmap>()

    /** 1、砖的颜色表：**全对局页唯一一份**。 */
    /** 2、paint → Tile 的反查（点选回调是 paint 维度，发命令要 Tile）。 */
    /** 3、墙面空位的淡色版本：同一套颜色往背景上混，深浅主题都成立。 */
    /** 4、空位（预备区空格、惩罚区空格）的 paint。 */
    private lateinit var tilePaints: Map<Tile, AzulTilePaint>
    private lateinit var tileOfPaint: Map<AzulTilePaint, Tile>
    private lateinit var faintPaints: Map<Tile, AzulTilePaint>
    private lateinit var emptyPaint: AzulTilePaint

    /** 五种颜色的固定顺序（统计形态按这个顺序列，位置才不会跳）。 */
    private val palette: List<AzulTilePaint> get() = AzulTiles.colors.map(::paintOf)

    /** 上一次渲染的状态：只是为了在"点不动"的时候说得出原因，不放业务状态。 */
    private var lastSeq = -1
    private var lastNote: String? = null
    private var lastUi: AzulGameUiState? = null

    /**
     * 本局最多几个盘子（2/3/4 人 → 5/7/9）。
     *
     * 公共区一直按这个数排版：一轮里盘子被一个个拿走时，盘子大小、行列数、区域高度都不动，
     * 只多出空位；下一轮重新摆满也不会突然一缩一胀。
     */
    private var maxPlates = AzulPlate.plateCntForPlayerCnt.last()

    override fun onCreateBinding() = ActivityAzulGameBinding.inflate(layoutInflater)

    override fun onStart() {
        super.onStart()
        // 对局中更得保活（对面在等你走棋，掉线就散了）；幂等，重复调没事
        SessionService.start(this)
    }

    override fun initView() {
        buildPaints()
        makeSystemBarsTransparent()

        // 两个固定区的高度、盘子/中央区的砖高，都是"砖高 t"一个数算出来的；
        // 布局一有变化就重算（首帧量不到尺寸，等 layout 回调再来）
        binding.root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> applySizes() }

        // 两步选砖：这里只把"点了什么"翻译成 VM 的方法调用，
        // 阶段（选中/已提交/能不能点）全在 state.action 里，界面照着画就行
        binding.azulPlates.onTileClick = { plateIndex, paint ->
            val tile = tileOfPaint[paint]
            if (tile != null) {
                if (lastUi?.canPick == true) vm.pickPlate(plateIndex, tile) else hintWhyNot()
            }
        }
        binding.azulRedundant.onTileClick = { paint ->
            val tile = tileOfPaint[paint]
            if (tile != null) {
                if (lastUi?.canPick == true) vm.pickCenter(tile) else hintWhyNot()
            }
        }
        // 第二步：点预备区某一行（点空了 / 点不合法的行，VM 会自己忽略）
        binding.azulMe.workspace.onFloorRowClick = { row ->
            val ui = lastUi
            when {
                ui?.action is AzulAction.Picked && ui.targets.isNotEmpty() -> vm.take(row)
                ui?.action is AzulAction.Picked -> toast(getString(R.string.azul_discard_only))
                else -> toast(getString(R.string.azul_pick_first))
            }
        }
        // 另一种落点：惩罚区（只在"这一色一行都放不进"时亮起来）
        binding.azulMe.workspace.onDiscardClick = { vm.discard() }
    }

    /** 上一次算出来的版面；值没变就不动，避免布局来回抖。 */
    private var sizedTile = -1
    private var sizedMyZone = -1
    private var sizedCenter = -1

    /**
     * 整页尺寸只由**一个数**决定：砖高 [tile]。
     *
     * - 盘子里的砖、中央区的砖、我的棋盘上的砖 **一样大**（触屏体验优先）；
     * - 我的操作区、公共区：高度按砖高算死，任何时候都不会被挤；
     * - 其他玩家那一排：吃掉剩下的高度（它是 `weight=1`），卡片在里面垂直居中。
     *
     * 平板的问题就出在这：屏幕越宽，我的棋盘按宽度等比放大得越狠，把公共区挤成一条缝，
     * 盘子只能缩。所以这里的 tile 从"宽度允许的最大值"往下试，
     * 取第一个让**固定区 + 对手区自然高度**装得下的值——宽屏时宁可让我的棋盘窄一点居中，
     * 也要保证三处砖一样大。
     */
    private fun applySizes() {
        val root = binding.root
        val contentW = root.width - root.paddingLeft - root.paddingRight
        val contentH = root.height - root.paddingTop - root.paddingBottom
        if (contentW <= 0 || contentH <= 0) return

        val myCard = binding.azulMe
        val others = binding.azulOthers
        val myWorkspace = myCard.workspace
        val myHeader = myCard.headerHeight
        val compactHeader = (others.getChildAt(0) as? AzulPlayerLayout)?.headerHeight ?: 0
        if (myHeader <= 0 || compactHeader <= 0 || others.childCount == 0) return // 还没量出来

        val padV = myCard.paddingTop + myCard.paddingBottom
        val padH = myCard.paddingStart + myCard.paddingEnd
        val gainPadV = binding.azulGainTile.paddingTop + binding.azulGainTile.paddingBottom
        val gainPadH = binding.azulGainTile.paddingStart + binding.azulGainTile.paddingEnd
        val gainMargin = (binding.azulGainTile.layoutParams as LinearLayout.LayoutParams).topMargin
        val meMargin = (myCard.layoutParams as LinearLayout.LayoutParams).topMargin
        val redundantMargin =
            (binding.azulRedundant.layoutParams as LinearLayout.LayoutParams).topMargin

        // 其他玩家那张卡的"自然高度"：只跟它的宽度有关（他们按自己的宽度算砖），是个常量
        val stageGap = resources.getDimensionPixelSize(BaseR.dimen.space_s)
        val oppCardW = ((contentW - stageGap * (others.childCount - 1)) / others.childCount)
            .coerceAtLeast(1)
        val oppTile = myWorkspace.tileForWidth((oppCardW - padH).coerceAtLeast(1))
        val oppCardH = padV + compactHeader + myWorkspace.boardHeightForTile(oppTile)

        val platesW = (contentW - gainPadH).coerceAtLeast(1)
        fun myZoneHeight(tile: Int) = padV + myHeader + myWorkspace.boardHeightForTile(tile)
        fun centerHeight(tile: Int) =
            gainPadV + binding.azulPlates.gridHeightForTile(tile, platesW) + redundantMargin + tile

        // 从"宽度允许的最大砖高"往下试
        val maxTile = myWorkspace.tileForWidth((contentW - padH).coerceAtLeast(1))
        val minTile = resources.displayMetrics.density.let { (MIN_TILE_DP * it).toInt() }
        var tile = maxTile
        while (tile > minTile) {
            val needed = myZoneHeight(tile) + gainMargin + centerHeight(tile) + meMargin + oppCardH
            if (needed <= contentH) break
            tile--
        }

        val myZone = myZoneHeight(tile)
        val center = centerHeight(tile)
        if (tile == sizedTile && myZone == sizedMyZone && center == sizedCenter) return
        sizedTile = tile
        sizedMyZone = myZone
        sizedCenter = center

        // 三处砖统一成 tile：我的棋盘、盘子、中央区
        myWorkspace.tileSizeOverride = tile
        binding.azulPlates.tileSize = tile
        binding.azulRedundant.tileSize = tile

        // 两个固定区的高度；剩下的全归"其他玩家"（它是 weight=1）
        myCard.layoutParams = (myCard.layoutParams as LinearLayout.LayoutParams).apply {
            height = myZone
            weight = 0f
        }
        binding.azulGainTile.layoutParams =
            (binding.azulGainTile.layoutParams as LinearLayout.LayoutParams).apply {
                height = center
                weight = 0f
            }
    }

    override suspend fun bindUi() {
        vm.state.collect { render(it) }
    }

    /**
     * 底部系统栏（三键虚拟键 / 全面屏手势条）铺到桌面色上。
     *
     * 光把 `navigationBarColor` 设透明还不够：Android 10+ 会按内容亮度再给导航栏盖一层
     * **对比度白膜**（`isNavigationBarContrastEnforced`），在暖沙底色上就是一条很突兀的白边。
     * 所以两件事一起做：`enableEdgeToEdge` 用全透明 scrim，再显式关掉对比度强制。
     *
     * `detectDarkMode = { false }`：本应用锁了日间，系统图标（电量/时间/返回键）必须按
     * 浅色底来画成深色，否则系统开深色时白图标会糊在沙色上。
     */
    private fun makeSystemBarsTransparent() {
        val transparent = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { false }
        enableEdgeToEdge(statusBarStyle = transparent, navigationBarStyle = transparent)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
    }

    // ── 颜色表 ──────────────────────────────────────────────────────────────

    /**
     * 砖 → (颜色, 花纹, 小字)。现在没有纹理素材，bitmap 一律 null（纯色块）。
     *
     * 空位淡色 = 颜色按 [FAINT_RATIO] 往当前主题的背景上混：墙面要让人一眼看出
     * "这一格能放什么颜色"，但又不能跟已经铺好的砖抢注意力。
     */
    private fun buildPaints() {
        val colors = mapOf(
            Tile.Blue to ContextCompat.getColor(this, R.color.azul_tile_blue),
            Tile.Yellow to ContextCompat.getColor(this, R.color.azul_tile_yellow),
            Tile.Red to ContextCompat.getColor(this, R.color.azul_tile_red),
            Tile.Black to ContextCompat.getColor(this, R.color.azul_tile_black),
            Tile.White to ContextCompat.getColor(this, R.color.azul_tile_white),
            Tile.FirstAct to ContextCompat.getColor(this, R.color.azul_tile_first),
        )
        val surface = MaterialColors.getColor(binding.root, android.R.attr.colorBackground)
        val firstActLabel = getString(R.string.azul_first_act)

        tilePaints = colors.mapValues { (tile, color) ->
            AzulTilePaint(
                color = color,
                // 先手砖上的「先」字也归这张表：容器只管把 label 写到砖上
                label = if (tile == Tile.FirstAct) firstActLabel else null,
            )
        }
        tileOfPaint = tilePaints.entries.associate { (tile, paint) -> paint to tile }
        faintPaints = colors.mapValues { (_, color) ->
            AzulTilePaint(ColorUtils.blendARGB(color, surface, FAINT_RATIO))
        }
        emptyPaint = AzulTilePaint(ContextCompat.getColor(this, R.color.azul_slot))
    }

    private fun paintOf(tile: Tile): AzulTilePaint =
        tilePaints[tile] ?: AzulTilePaint(ColorUtils.setAlphaComponent(0x000000, 0x22))

    private fun faintOf(tile: Tile): AzulTilePaint = faintPaints[tile] ?: paintOf(tile)

    // ── 渲染 ────────────────────────────────────────────────────────────────

    private fun render(ui: AzulGameUiState) {
        val snapshot = ui.snapshot
        val seq = snapshot?.seq ?: -1
        if (seq != lastSeq) {
            // 局面变了：上一条拒绝提示可以重新弹了（选中态由 VM 自己清）
            lastSeq = seq
            lastNote = null
        }
        lastUi = ui

        val desktop = snapshot?.desktop
        val me = ui.players.firstOrNull { it.mine }
        val others = ui.players.filterNot { it.mine }

        // 座位数是开局定死的：用它**先把空位占出来**（局面还没到也不塌）。
        // 顺带把"本局最多几个盘子"也定下来。
        val seats = if (ui.seats >= 2) ui.seats else ui.players.size
        if (seats in 2..4) maxPlates = AzulPlate.plateCntForPlayerCnt[seats]
        val otherSlots = (seats - 1).coerceAtLeast(0)

        ensureOtherPlayers(maxOf(otherSlots, others.size))
        others.forEachIndexed { index, player ->
            bindPlayer(
                binding.azulOthers.getChildAt(index) as AzulPlayerLayout,
                player,
                compact = true,
            )
        }
        // 还空着的槽位（局面/资料还没到）也照常画，尺寸和真玩家一样，不会等会儿才撑开
        for (index in others.size until binding.azulOthers.childCount) {
            bindPlayer(
                binding.azulOthers.getChildAt(index) as AzulPlayerLayout,
                null,
                compact = true
            )
        }
        bindPlayer(binding.azulMe, me, compact = false)

        // 座位数是开局就定死的（引擎 prepareNewGame 里那份 players），
        // 所以"本局最多几个盘子"也只在这里算一次，之后一路用它排版。
        binding.azulPlates.bind(
            list = desktop?.plates?.map { plate -> plate.tiles.map(::paintOf) }.orEmpty(),
            maxSlots = maxPlates,
        )
        binding.azulRedundant.bind(
            tiles = desktop?.redundant?.map(::paintOf).orEmpty(),
            palette = palette,
            // 先手砖还在桌上 = 本轮还没人从中央拿过砖。引擎把标记记在"拿了中央的那个人"的
            // 惩罚区里，所以这里反着查一遍，不用给 :game-core 加新 API。
            firstAct = if (desktop != null && desktop.workspaces.values.none {
                    it.punishment.tiles.contains(Tile.FirstAct)
                }
            ) paintOf(Tile.FirstAct) else null,
        )

        // 人数/盘子数可能刚变，重新算一遍固定高度的两个区（没变就什么都不做）
        applySizes()

        applyAction(ui)
        showNoteOnce(ui.note)
    }

    private fun bindPlayer(layout: AzulPlayerLayout, player: AzulPlayerUi?, compact: Boolean) {
        layout.bind(
            name = player?.name ?: AzulGameVM.UNKNOWN_NAME,
            score = player?.score ?: 0,
            avatar = player?.avatar?.let(::avatarOf),
            act = player?.act == true,
            compact = compact,
        )
        val workspace = player?.workspace
        layout.bindWorkspace(
            floor = workspace?.floor?.rows
                ?.map { row -> row?.let { (tile, n) -> paintOf(tile) to n } }
                .orEmpty(),
            wall = wallPaints(workspace?.wall?.grid),
            punishment = workspace?.punishment?.tiles?.map(::paintOf).orEmpty(),
            empty = emptyPaint,
        )
    }

    /** 墙面：已铺的用实色，空位用该位置"应该出现的颜色"的淡色。 */
    private fun wallPaints(grid: List<List<Tile?>>?): List<List<AzulTilePaint>> =
        List(5) { row ->
            List(5) { col ->
                val tile = grid?.getOrNull(row)?.getOrNull(col)
                if (tile != null) paintOf(tile) else faintOf(AzulTiles.tileAt(row, col))
            }
        }

    private fun avatarOf(file: File): Bitmap? {
        avatarBitmaps[file.path]?.let { return it }
        val bitmap = runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
            ?: return null
        avatarBitmaps[file.path] = bitmap
        return bitmap
    }

    // ── 交互的"画"：状态全在 state.action 里，这里只负责照着画 ─────────────────

    /**
     * 按 [AzulGameUiState.action] 上色：
     * - `Picked`：来源那几块砖**流光**，我的盘上 [AzulGameUiState.targets] 那几行高亮、其余压暗；
     * - `Idle` / `Submitted`：全部清掉（等待期间什么都不能点，界面上也不该还有"可以点"的样子）。
     *
     * 想给别的阶段加动画（比如 `Submitted` 时来一条扫光），在这一处按 `when` 分支加就行——
     * 状态变化会自己走到这里，不需要 Activity 里另留一份变量。
     */
    private fun applyAction(ui: AzulGameUiState) {
        val picking = ui.action is AzulAction.Picked
        // 选着砖时：放不进的行压暗；同时惩罚区变成"直接丢弃"的落点（随时可以丢，是策略）
        binding.azulMe.workspace.setRowTargets(ui.targets, dimOthers = picking)
        binding.azulMe.workspace.setDiscardTarget(ui.canDiscard, ui.pickedCount)

        val picked = ui.action as? AzulAction.Picked
        val paint = picked?.let { paintOf(it.tile) }
        val plateIndex = when (val source = picked?.source) {
            is AzulSource.Plate -> source.index
            else -> -1
        }
        binding.azulPlates.setSelected(if (plateIndex >= 0) plateIndex else null, paint)
        binding.azulRedundant.setSelected(if (picked?.source == AzulSource.Center) paint else null)
    }

    /** 能点的时候点不动，给一句原因（真正拦下来的还是 VM 和服务器）。 */
    private fun hintWhyNot() {
        val ui = lastUi ?: return
        if (ui.myTurn && ui.phase != AzulPhase.RoundPlaying) {
            toast(getString(R.string.azul_settling))
        } else if (!ui.myTurn) {
            toast(getString(R.string.azul_not_my_turn))
        }
    }

    private fun showNoteOnce(note: String?) {
        if (note.isNullOrEmpty() || note == lastNote) return
        lastNote = note
        toast(note)
    }

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }

    // ── 其他玩家 ────────────────────────────────────────────────────────────

    /**
     * 其他玩家等分屏宽（不滑动）：`width = 0dp, weight = 1`。
     * 工作区的砖大小是从宽度推出来的，所以"人多棋盘就小"是自动的。
     */
    private fun ensureOtherPlayers(count: Int) {
        val container = binding.azulOthers
        while (container.childCount > count) {
            container.removeViewAt(container.childCount - 1)
        }
        val gap = resources.getDimensionPixelSize(BaseR.dimen.space_s)
        while (container.childCount < count) {
            container.addView(
                AzulPlayerLayout(this),
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
        }
        for (index in 0 until container.childCount) {
            val params = container.getChildAt(index).layoutParams as LinearLayout.LayoutParams
            params.marginEnd = if (index == container.childCount - 1) 0 else gap
            container.getChildAt(index).layoutParams = params
        }
    }

    private companion object {
        /** 空位淡色往背景上混多少（越大越淡）。0.55 在浅色底上还看得出颜色。 */
        private const val FAINT_RATIO = 0.55f

        /** 砖高的下限：再挤也不让棋盘小到点不动。 */
        private const val MIN_TILE_DP = 22
    }
}
