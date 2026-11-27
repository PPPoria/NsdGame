package com.poria.game.azul

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import java.util.Random

class AzulEngine {
    private var seqPlayer: List<String> = emptyList()
    private val nextTileList: MutableList<Tile> = mutableListOf()
    private val _state = MutableStateFlow(AzulSnapshot())

    /** private function */

    private fun gainTile(cnt: Int = 4): List<Tile> {
        val res: MutableList<Tile> = mutableListOf()
        repeat(cnt) {
            if (nextTileList.size == 0) return@repeat
            res.add(nextTileList.removeAt(0))
        }
        return res
    }

    private fun recycleTiles(tiles: List<Tile>) {
        val random = Random()
        for (t in tiles) {
            if (t == Tile.FirstAct) continue
            nextTileList.add(random.nextInt(nextTileList.size + 1), t)
        }
    }

    private fun nextPlayer(cur: String): String =
        seqPlayer[(seqPlayer.indexOf(cur) + 1) % seqPlayer.size]

    private fun canFinishRound(snapshot: AzulSnapshot): Boolean = snapshot.desktop.run {
        plates.isEmpty() && redundant.isEmpty()
    } && snapshot.phase == AzulPhase.RoundPlaying

    private fun canFinishGame(snapshot: AzulSnapshot): Boolean {
        if (snapshot.phase != AzulPhase.RoundScore) return false
        if (snapshot.desktop.shouldFinishGame) return true
        val (_, tryList) = snapshot.desktop.finishRound()
        return tryList.isEmpty() && nextTileList.isEmpty()
    }

    /** Api */

    val state = _state.asStateFlow()
    //val availableTileCnt: Int get() = nextTileList.size
    val nowCanFinishRound: Boolean get() = canFinishRound(_state.value)
    //val nowNextRoundFirstActPlayer: String? get() = _state.value.desktop.nextRoundFirstActPlayer

    fun prepareNewGame(players: Set<String>) {
        check(players.size in 2..4) { "游戏玩家数量必须为 2 到 4 人" }
        nextTileList.clear()
        nextTileList.addAll(
            Tile.entries
                .filter { it != Tile.FirstAct }
                .flatMap { t -> List(20) { t } }
                .shuffled()
        )
        _state.update { _ ->
            val gameDesktop = AzulDesktop(
                players = players,
                plates = emptyList(),
                redundant = emptyList(),
                workspaces = players.associateWith { AzulWorkspace() }
            )
            AzulSnapshot(
                seq = 0,
                phase = AzulPhase.Preparing,
                actPlayer = "",
                desktop = gameDesktop
            )
        }
    }

    fun startGame(seqPlayers: List<String>) = _state.update { old ->
        check(old.phase == AzulPhase.Preparing) { "必须在准备阶段后才能开始游戏" }
        check(old.desktop.players.sorted() == seqPlayers.sorted()) { "和准备时的玩家不匹配" }
        this.seqPlayer = seqPlayers
        val (desktop, rt) = old.desktop.placePlates(dealPlates(seqPlayer.size))
        recycleTiles(rt)
        old.copy(
            seq = old.seq + 1,
            phase = AzulPhase.RoundPlaying,
            actPlayer = seqPlayer[0],
            desktop = desktop
        )
    }

    fun selectTilesFromPlateToRow(
        tile: Tile, plateTiles: List<Tile>,
        player: String, row: Int
    ) = _state.update { old ->
        check(old.phase == AzulPhase.RoundPlaying) { "必须在 RoundPlaying 执行" }
        check(!canFinishRound(old)) { "desktop 上没有可以拿的 tile" }
        val desktop = old.desktop.selectTilesFromPlateToRow(tile, plateTiles, player, row)
        old.copy(
            seq = old.seq + 1,
            actPlayer = nextPlayer(old.actPlayer),
            desktop = desktop
        )
    }

    fun selectTilesFromRedundantToRow(
        tile: Tile,
        player: String, row: Int
    ) = _state.update { old ->
        check(old.phase == AzulPhase.RoundPlaying) { "必须在 RoundPlaying 执行" }
        check(!canFinishRound(old)) { "desktop 上没有可以拿的 tile" }
        val desktop = old.desktop.selectTilesFromRedundantToRow(tile, player, row)
        old.copy(
            seq = old.seq + 1,
            actPlayer = nextPlayer(old.actPlayer),
            desktop = desktop
        )
    }

    /** 从工厂盘把 [tile] 这一色的砖直接丢进惩罚区（不经过地板行）。 */
    fun discardTilesFromPlate(
        tile: Tile, plateTiles: List<Tile>,
        player: String
    ) = _state.update { old ->
        check(old.phase == AzulPhase.RoundPlaying) { "必须在 RoundPlaying 执行" }
        check(!canFinishRound(old)) { "desktop 上没有可以拿的 tile" }
        val desktop = old.desktop.discardTilesFromPlate(tile, plateTiles, player)
        old.copy(
            seq = old.seq + 1,
            actPlayer = nextPlayer(old.actPlayer),
            desktop = desktop
        )
    }

    /** 从中央区把 [tile] 这一色的砖直接丢进惩罚区（先手砖照样跟着走）。 */
    fun discardTilesFromRedundant(tile: Tile, player: String) = _state.update { old ->
        check(old.phase == AzulPhase.RoundPlaying) { "必须在 RoundPlaying 执行" }
        check(!canFinishRound(old)) { "desktop 上没有可以拿的 tile" }
        val desktop = old.desktop.discardTilesFromRedundant(tile, player)
        old.copy(
            seq = old.seq + 1,
            actPlayer = nextPlayer(old.actPlayer),
            desktop = desktop
        )
    }

    fun finishRound() = _state.update { old ->
        check(old.phase == AzulPhase.RoundPlaying) { "必须在 RoundPlaying 执行" }
        check(canFinishRound(old)) { "还有可以拿的 tile" }
        val firstAct = old.desktop.nextRoundFirstActPlayer ?: seqPlayer[0]
        seqPlayer = ArrayList<String>().apply {
            val target = seqPlayer.indexOf(firstAct)
            for (i in target until seqPlayer.size) add(seqPlayer[i])
            for (i in 0 until target) add(seqPlayer[i])
        }
        val (desktop, rt) = old.desktop.finishRound()
        recycleTiles(rt)
        old.copy(
            seq = old.seq + 1,
            phase = AzulPhase.RoundScore,
            actPlayer = firstAct,
            desktop = desktop
        )
    }

    fun nextRoundOrFinishGame() = _state.update { old ->
        check(old.phase == AzulPhase.RoundScore) { "必须在 RoundScore 执行" }
        if (canFinishGame(old)) {
            return@update old.copy(
                seq = old.seq + 1,
                phase = AzulPhase.EndSpecialScore,
                desktop = old.desktop.finishGame()
            )
        }
        // 开下一轮：**必须重新摆工厂盘**。只把 phase 改回 RoundPlaying 会让牌桌空着，
        // 于是 nowCanFinishRound 立刻又是 true，回合会原地打转（牌永远发不出来）。
        val plates = dealPlates(old.desktop.players.size)
        if (plates.isEmpty()) {
            // 袋子空了：一块砖都发不出来 → 这一轮根本没法开始，直接进终局结算（否则会卡死）
            return@update old.copy(
                seq = old.seq + 1,
                phase = AzulPhase.EndSpecialScore,
                desktop = old.desktop.finishGame()
            )
        }
        val (desktop, rt) = old.desktop.placePlates(plates)
        recycleTiles(rt)
        old.copy(
            seq = old.seq + 1,
            phase = AzulPhase.RoundPlaying,
            desktop = desktop
        )
    }

    /** 按人数摆一轮的工厂盘；袋子空了就少摆几个盘（不补假牌）。 */
    private fun dealPlates(playerCount: Int): List<AzulPlate> =
        ArrayList<AzulPlate>().also { plates ->
            repeat(AzulPlate.plateCntForPlayerCnt[playerCount]) { _ ->
                if (nextTileList.isEmpty()) return@repeat
                plates.add(AzulPlate(gainTile()))
            }
        }
}

@Serializable
data class AzulSnapshot internal constructor(
    val seq: Int = 0,
    val phase: AzulPhase = AzulPhase.Preparing,
    val actPlayer: String = "",
    val desktop: AzulDesktop = AzulDesktop()
)

enum class AzulPhase {
    Preparing,
    RoundPlaying,
    RoundScore,
    EndSpecialScore,
}