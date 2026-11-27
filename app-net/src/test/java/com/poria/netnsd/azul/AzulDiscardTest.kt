package com.poria.netnsd.azul

import com.poria.game.azul.AzulEngine
import com.poria.game.azul.AzulPhase
import com.poria.game.azul.AzulPunishment
import com.poria.game.azul.Tile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "直接丢进惩罚区"（不占地板行）的引擎测试：不开 socket，只验规则。
 *
 * 丢砖和拿砖是同一套动作的两种落点——盘子照样被端走、这一色之外的砖照样进中央区、
 * 回合照样推进；区别只在"我这几块砖不进地板行，直接进惩罚区"。
 */
class AzulDiscardTest {

    private fun newEngine(players: List<String> = listOf("p1", "p2")) = AzulEngine().apply {
        prepareNewGame(players.toSet())
        startGame(players)
    }

    @Test
    fun `从盘里丢：砖进惩罚区、地板和墙都不动、回合交给下一个人`() {
        val engine = newEngine()
        val before = engine.state.value
        val player = before.actPlayer
        val plate = before.desktop.plates.first()
        val tile = plate.tiles.first()
        val count = plate.tiles.count { it == tile }

        engine.discardTilesFromPlate(tile, plate.tiles, player)

        val after = engine.state.value
        val was = before.desktop.workspaces.getValue(player)
        val now = after.desktop.workspaces.getValue(player)
        assertEquals("这一色的砖都进了惩罚区", count, now.punishment.tiles.count { it == tile })
        assertEquals("地板行没被动过", was.floor, now.floor)
        assertEquals("墙也没动", was.wall, now.wall)
        assertEquals("分数当场不变（结算时才扣）", was.score, now.score)
        assertEquals("盘子被端走", before.desktop.plates.size - 1, after.desktop.plates.size)
        assertEquals(
            "这一色之外的砖去了中央区",
            before.desktop.redundant + plate.tiles.filter { it != tile },
            after.desktop.redundant,
        )
        assertEquals("回合交给下一个人", "p2", after.actPlayer)
        assertEquals("回合数 +1", before.seq + 1, after.seq)
        assertEquals("阶段没变", AzulPhase.RoundPlaying, after.phase)
    }

    @Test
    fun `从中央区丢：先手砖跟着一起进惩罚区`() {
        val engine = newEngine()
        // 先让第一个人从一个盘里拿一块砖放行 0，盘里剩下的砖就落进了中央区
        val first = engine.state.value
        val plate = first.desktop.plates.first()
        engine.selectTilesFromPlateToRow(plate.tiles.first(), plate.tiles, first.actPlayer, 0)

        val second = engine.state.value
        val center = second.desktop.redundant
        assertTrue("中央区该有别人不要的砖：$center", center.isNotEmpty())

        val player = second.actPlayer
        val tile = center.first()
        val count = center.count { it == tile }
        engine.discardTilesFromRedundant(tile, player)

        val after = engine.state.value
        val mine = after.desktop.workspaces.getValue(player)
        assertEquals("这一色的砖都进了惩罚区", count, mine.punishment.tiles.count { it == tile })
        assertTrue("本轮第一个动中央区的人把先手砖也拿走了", mine.punishment.tiles.contains(Tile.FirstAct))
        assertTrue("中央区里这种砖被拿光了", after.desktop.redundant.none { it == tile })
        assertEquals("回合交给下一个人", first.actPlayer, after.actPlayer)
    }

    @Test
    fun `把这一轮的砖全丢光：该结算了，而且超过 14 块也不会炸`() {
        val engine = newEngine()
        var guard = 0
        while (!engine.nowCanFinishRound) {
            assertTrue("丢不完这一轮：${engine.state.value.desktop}", guard++ < 100)
            assertTrue("没得丢了：${engine.state.value.desktop}", engine.discardBiggest())
        }
        val punished = engine.state.value.desktop.workspaces.mapValues { it.value.punishment.tiles.size }

        engine.finishRound()

        val after = engine.state.value
        assertEquals("结算后进 RoundScore", AzulPhase.RoundScore, after.phase)
        after.desktop.workspaces.forEach { (player, ws) ->
            val n = punished.getValue(player)
            // 惩罚表只有 14 档：多出来的块数不再扣分（但照样回收，不会丢砖）
            val expected = AzulPunishment.punishment.take(minOf(n, AzulPunishment.punishment.size)).sum()
            assertEquals("$player 的扣分不对（惩罚区 $n 块）", expected, ws.score)
        }
    }

    @Test
    fun `丢掉不存在的东西会被挡下，局面一点没动`() {
        val engine = newEngine()
        val before = engine.state.value
        val player = before.actPlayer

        fun rejected(what: String, action: () -> Unit) {
            val failure = runCatching(action).exceptionOrNull()
            assertTrue("$what 应该被挡下", failure != null)
            assertEquals("局面不该动（$what）", before, engine.state.value)
        }

        rejected("盘子里没有那个）") {
            // 5 块砖的盘子不存在（每盘最多 4 块）
            engine.discardTilesFromPlate(Tile.Blue, List(5) { Tile.Blue }, player)
        }
        rejected("中央区还是空的") {
            engine.discardTilesFromRedundant(Tile.Blue, player)
        }
        rejected("先手砖不是砖") {
            engine.discardTilesFromRedundant(Tile.FirstAct, player)
        }
    }

    /** 当前该动的人随便丢一手：中央区里最多的那色，没有就丢盘里最多的那色。 */
    private fun AzulEngine.discardBiggest(): Boolean {
        val snapshot = state.value
        val player = snapshot.actPlayer
        val center = snapshot.desktop.redundant.filter { it != Tile.FirstAct }
        if (center.isNotEmpty()) {
            val tile = center.groupingBy { it }.eachCount().maxBy { it.value }.key
            return runCatching { discardTilesFromRedundant(tile, player) }.isSuccess
        }
        for (plate in snapshot.desktop.plates) {
            val tile = plate.tiles.groupingBy { it }.eachCount().maxBy { it.value }.key
            if (runCatching { discardTilesFromPlate(tile, plate.tiles, player) }.isSuccess) return true
        }
        return false
    }
}
