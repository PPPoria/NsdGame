package com.ppporia.nsdgames.viewmodel.azul

import com.poria.game.azul.Tile

/**
 * 我这个回合走到哪一步了。
 *
 * **纯 UI 状态**：它不影响任何判定（能不能拿、该谁动还是服务器说了算），
 * 只决定界面上"现在该亮什么、该点什么、该放哪段动画"。
 * 放在 VM 里而不是 Activity 里，是为了让 Activity 变成纯渲染：
 * `state.collect { render(it) }` 一句就够，转折/流光都从 [AzulAction] 推出来。
 */
sealed interface AzulAction {

    /** 还没选（也可能根本不该我动 / 这一轮在结算）。 */
    data object Idle : AzulAction

    /** 已经选好一坨砖，正等着点"放到哪一行"。 */
    data class Picked(val source: AzulSource, val tile: Tile) : AzulAction

    /** 命令发出去了，等服务器推新局面。这期间什么都不能点。 */
    data object Submitted : AzulAction
}

/** 选中的砖是从哪儿来的。 */
sealed interface AzulSource {

    /**
     * 工厂盘。
     *
     * [tiles] 是这一盘**全部**的砖：服务器的命令要靠它认盘子
     * （`AzulDesktop.selectTilesFromPlateToRow` 里是按砖的多重集去找盘的），所以不能只记 index。
     */
    data class Plate(val index: Int, val tiles: List<Tile>) : AzulSource

    /** 中央区（桌上剩下的那堆）。 */
    data object Center : AzulSource
}
