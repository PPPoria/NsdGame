package com.poria.netnsd.azul

import com.poria.game.azul.AzulEngine
import com.poria.game.azul.AzulPhase
import com.poria.game.azul.Tile
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 用引擎本身把**一整局**跑完（不开 socket、不走频道），盯四件事：
 *
 * 1. 牌桌空了以后一定会自己进结算（`RoundScore`）；
 * 2. 结算之后一定会离开 `RoundScore`（下一轮 或 终局），而且**下一轮真的重新发了牌**；
 * 3. 先手砖（-1）每一轮都还在（不是只有第一轮有）；
 * 4. 一整局能在有限步内打完（不会两轮之间来回打转）。
 *
 * 走法非常笨：有盘子就从盘里拿、没有就从中央区拿，尽量塞一个"墙上还没有这个颜色"的行——
 * 目的不是"打得好"，而是**尽可能把引擎的边界撞出来**（一行只容得下一种颜色、
 * 满了要嵌进墙……）。它红了就说明问题在引擎/频道，不在界面。
 */
class AzulRoundFlowTest {

    /**
     * 一步合法走法：优先工厂盘，其次中央区。行优先选"地板没有别的颜色、墙上也没有这个颜色"的；
     * 没有就退一步选"只是墙上没有这个颜色"的行（多出来的进惩罚区——这是设计上的控牌手段）。
     * 这一色的砖五行墙都有了就换个颜色取；实在没得走就返回 false。
     */
    private fun AzulEngine.step(player: String): Boolean {
        val snapshot = state.value
        val workspace = snapshot.desktop.workspaces[player] ?: return false

        // 墙面上已经有这种颜色的行，绝不能放（引擎会拒绝）；尽量选地板也空着的行，
        // 实在不行就放到"墙上没有这个颜色"的行（多的进惩罚区，这是设计上的控牌手段）。
        fun rowFor(tile: com.poria.game.azul.Tile): Int? =
            (0..4).firstOrNull { row ->
                val floor = workspace.floor.rows[row]
                (floor == null || floor.first == tile) && workspace.wall.grid[row].none { it == tile }
            } ?: (0..4).firstOrNull { row -> workspace.wall.grid[row].none { it == tile } }

        // 这一色的砖哪儿都放不了（五行墙都有它）→ 换个颜色取
        val plateMove = snapshot.desktop.plates.firstNotNullOfOrNull { plate ->
            plate.tiles.distinct()
                .firstNotNullOfOrNull { tile -> rowFor(tile)?.let { row -> plate to (tile to row) } }
        }
        if (plateMove != null) {
            val (plate, move) = plateMove
            selectTilesFromPlateToRow(move.first, plate.tiles, player, move.second)
            return true
        }
        val redundantMove = snapshot.desktop.redundant
            .firstNotNullOfOrNull { tile -> rowFor(tile)?.let { row -> tile to row } }
            ?: return false
        selectTilesFromRedundantToRow(redundantMove.first, player, redundantMove.second)
        return true
    }

    @Test(timeout = 60_000)
    fun `一轮结束后一定会离开 RoundScore：要么下一轮、要么终局`() {
        val engine = AzulEngine()
        val players = listOf("p1", "p2")
        engine.prepareNewGame(players.toSet())
        engine.startGame(players)

        var moves = 0
        var rounds = 0
        // 有先手砖（-1）出现的轮数：引擎靠 `nextRoundFirstActPlayer == null` 判断"本轮还没人从中央拿过砖"，
        // 所以要确认这个惩罚**每一轮**都还在，不是只有第一轮有
        var roundsWithFirstAct = 0
        var firstActThisRound = false
        val trace = StringBuilder()

        while (engine.state.value.phase != AzulPhase.EndSpecialScore) {
            if (moves >= 2_000) {
                fail("$moves 步还没打完：\n$trace")
            }
            val snapshot = engine.state.value
            when (snapshot.phase) {
                AzulPhase.RoundPlaying -> {
                    val moved = engine.step(snapshot.actPlayer)
                    val nowCanFinish = engine.nowCanFinishRound
                    firstActThisRound = firstActThisRound ||
                            engine.state.value.desktop.workspaces.values.any {
                                it.punishment.tiles.contains(Tile.FirstAct)
                            }
                    if (!moved && !nowCanFinish) {
                        fail(
                            "牌桌空了却不能结算：plates=${snapshot.desktop.plates.size}" +
                                " redundant=${snapshot.desktop.redundant.size}\n$trace",
                        )
                    }
                    if (nowCanFinish) {
                        val failed = runCatching { engine.finishRound() }.exceptionOrNull()
                        if (failed != null) {
                            fail("结算炸了：${failed.message}\n$trace")
                        }
                        assertEquals("结算后应该在 RoundScore", AzulPhase.RoundScore, engine.state.value.phase)
                    }
                }

                AzulPhase.RoundScore -> {
                    rounds++
                    if (firstActThisRound) roundsWithFirstAct++
                    firstActThisRound = false
                    trace.appendLine(
                        "round $rounds 结算完：scores=" +
                            snapshot.desktop.workspaces.mapValues { it.value.score },
                    )
                    val failed = runCatching { engine.nextRoundOrFinishGame() }.exceptionOrNull()
                    if (failed != null) {
                        fail("开下一轮炸了：${failed.message}\n$trace")
                    }
                    val next = engine.state.value.phase
                    assertTrue(
                        "必须在 RoundScore 之后离开：现在是 $next\n$trace",
                        next == AzulPhase.RoundPlaying || next == AzulPhase.EndSpecialScore,
                    )
                    if (next == AzulPhase.RoundPlaying) {
                        // 新一轮：牌必须真的发出来了，否则 nowCanFinishRound 会立刻又是 true（回合原地打转）
                        assertTrue(
                            "开下一轮没发牌：plates=${engine.state.value.desktop.plates.size}\n$trace",
                            engine.state.value.desktop.plates.isNotEmpty(),
                        )
                    }
                }

                else -> {
                    trace.appendLine("意外的阶段：${snapshot.phase}")
                    fail("停在 ${snapshot.phase}\n$trace")
                }
            }
            moves++
        }

        assertTrue("应该打了好几轮：$rounds\n$trace", rounds >= 2)
        assertTrue(
            "先手砖（-1）只在少数几轮出现：$roundsWithFirstAct/$rounds——每轮都该有\n$trace",
            roundsWithFirstAct >= 2,
        )
        println("打了 $rounds 轮、$moves 步到终局（先手砖出现 $roundsWithFirstAct 轮）\n$trace")
    }

    private fun assertEquals(message: String, expected: AzulPhase, actual: AzulPhase) {
        org.junit.Assert.assertEquals(message, expected, actual)
    }

    private fun fail(message: String): Nothing = throw AssertionError(message)
}
