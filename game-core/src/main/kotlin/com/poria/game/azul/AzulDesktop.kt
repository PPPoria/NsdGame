package com.poria.game.azul

import kotlinx.serialization.Serializable

/** 五种瓷砖 */
enum class Tile {
    Blue, Yellow, Red, Black, White, FirstAct
}

@Serializable
data class AzulDesktop internal constructor(
    val players: Set<String> = emptySet(),
    val plates: List<AzulPlate> = emptyList(),
    val redundant: List<Tile> = emptyList(),
    val workspaces: Map<String, AzulWorkspace> = emptyMap(),
) {
    internal fun placePlates(list: List<AzulPlate>) =
        copy(plates = list) to plates.flatMap { it.tiles }

    internal fun selectTilesFromPlateToRow(
        tile: Tile, plateTiles: List<Tile>,
        player: String, row: Int
    ): AzulDesktop {
        val workspace = workspaces[player]
        check(workspace != null) { "没有这个玩家" }

        val sortedPlateTiles = plateTiles.sorted()
        val selectedPlate = plates.find { it.tiles.sorted() == sortedPlateTiles }
        check(selectedPlate != null) { "没有这个盘子" }
        check(selectedPlate.tiles.contains(tile)) { "盘子里没有匹配的 tile" }

        val newPlates = plates.filter { it !== selectedPlate }
        val newRedundant = redundant + selectedPlate.tiles.filter { it != tile }
        val quantity = selectedPlate.tiles.count { it == tile }
        return copy(
            plates = newPlates,
            redundant = newRedundant,
            workspaces = workspaces + (player to workspace.add(
                row, tile, quantity,
                false
            ))
        )
    }

    internal fun selectTilesFromRedundantToRow(
        tile: Tile,
        player: String, row: Int
    ): AzulDesktop {
        val workspace = workspaces[player]
        check(workspace != null) { "没有这个玩家" }
        // 起始玩家标记不是砖：跟着"从中枢拿的那一次"自动算进惩罚区（见 AzulWorkspace.add 的 isFirstAct）
        check(tile != Tile.FirstAct) { "起始玩家标记不能当砖拿" }

        val newRedundant = redundant.filter { it != tile }
        val quantity = redundant.count { it == tile }
        return copy(
            redundant = newRedundant,
            workspaces = workspaces + (player to workspace.add(
                row, tile, quantity,
                // 先手砖：本轮还没人从中央拿过砖（谁的惩罚区里都还没有它）→ 这次拿的人顺带拿走
                nextRoundFirstActPlayer == null
            ))
        )
    }

    /**
     * 从工厂盘把 [tile] 这一色的砖**直接丢进惩罚区**（不经过地板行）。
     *
     * 和 `selectTilesFromPlateToRow` 只差一个落点：盘子照样被端走、这一色之外的砖照样进中央区，
     * 好让"一轮的砖一定会被分完"这条不变量保持不变。
     */
    internal fun discardTilesFromPlate(
        tile: Tile, plateTiles: List<Tile>,
        player: String
    ): AzulDesktop {
        val workspace = workspaces[player]
        check(workspace != null) { "没有这个玩家" }

        val sortedPlateTiles = plateTiles.sorted()
        val selectedPlate = plates.find { it.tiles.sorted() == sortedPlateTiles }
        check(selectedPlate != null) { "没有这个盘子" }
        check(selectedPlate.tiles.contains(tile)) { "盘子里没有匹配的 tile" }

        val quantity = selectedPlate.tiles.count { it == tile }
        return copy(
            plates = plates.filter { it !== selectedPlate },
            redundant = redundant + selectedPlate.tiles.filter { it != tile },
            workspaces = workspaces + (player to workspace.discard(tile, quantity, false))
        )
    }

    /**
     * 从中央区把 [tile] 这一色的砖**直接丢进惩罚区**。
     *
     * 先手砖的老规矩不变：本轮第一个动中央区的人把它一起带走（丢也是动）。
     */
    internal fun discardTilesFromRedundant(tile: Tile, player: String): AzulDesktop {
        val workspace = workspaces[player]
        check(workspace != null) { "没有这个玩家" }
        check(tile != Tile.FirstAct) { "起始玩家标记不能当砖丢" }
        check(redundant.contains(tile)) { "中央区没有这种砖" }

        val quantity = redundant.count { it == tile }
        return copy(
            redundant = redundant.filter { it != tile },
            workspaces = workspaces + (player to workspace.discard(
                tile, quantity,
                nextRoundFirstActPlayer == null
            ))
        )
    }

    internal val nextRoundFirstActPlayer: String?
        get() = workspaces.entries.find { entry ->
            entry.value.punishment.tiles.contains(Tile.FirstAct)
        }?.key
    internal fun finishRound(): Pair<AzulDesktop, List<Tile>> {
        val rt = ArrayList<Tile>()
        rt.addAll(plates.flatMap { it.tiles })
        rt.addAll(redundant)
        val newWorkspaces = HashMap<String, AzulWorkspace>()
        workspaces.forEach { (player, ws) ->
            val (newWs, wsRt) = ws.finishRound()
            newWorkspaces[player] = newWs
            rt.addAll(wsRt)
        }
        return copy(
            plates = emptyList(),
            redundant = emptyList(),
            workspaces = newWorkspaces
        ) to rt
    }

    internal val shouldFinishGame: Boolean
        get() = workspaces.any { entry ->
            entry.value.wall.grid.any { list -> list.all { it != null } }
        }

    internal fun finishGame(): AzulDesktop = finishRound().first.let { nd ->
        nd.copy(
            workspaces = nd.workspaces.mapValues {
                it.value.finishGame()
            }
        )
    }

}

@Serializable
data class AzulPlate internal constructor(
    val tiles: List<Tile> = emptyList()
) {
    companion object {
        val plateCntForPlayerCnt = listOf(0, 0, 5, 7, 9)
    }
}

@Serializable
data class AzulWorkspace internal constructor(
    val floor: AzulFloor = AzulFloor(),
    val punishment: AzulPunishment = AzulPunishment(),
    val wall: AzulWall = AzulWall(),
    val score: Int = 0
) {
    internal fun add(row: Int, tile: Tile, quantity: Int, isFirstAct: Boolean): AzulWorkspace {
        check(row in 0..4) { "row 必须在 0 到 4 之间" }
        // 墙面上这一行已经有这个颜色了 → 放进去会在回合结算"嵌墙"时炸掉，必须当场拒绝
        check(wall.grid[row].none { it == tile }) { "第 ${row + 1} 行的墙上已经有这种颜色的砖了" }
        val (newFloor, punishmentTiles) = floor.add(row, tile, quantity)
        return copy(
            floor = newFloor,
            punishment = AzulPunishment(
                punishmentTiles + punishment.tiles +
                        if (isFirstAct) listOf(Tile.FirstAct)
                        else emptyList()
            )
        )
    }

    /**
     * 把 [quantity] 块 [tile] **直接丢进惩罚区**：不碰地板行，也就没有溢出/花色对不对的问题。
     *
     * 这是给"我这一手就是不要"用的（控牌手段）。惩罚按块数算，丢多少扣多少。
     */
    internal fun discard(tile: Tile, quantity: Int, isFirstAct: Boolean): AzulWorkspace {
        check(quantity > 0) { "quantity 必须为正数" }
        check(tile != Tile.FirstAct) { "起始玩家标记不能当砖丢" }
        return copy(
            punishment = AzulPunishment(
                List(quantity) { tile } + punishment.tiles +
                        if (isFirstAct) listOf(Tile.FirstAct)
                        else emptyList()
            )
        )
    }

    internal fun finishRound(): Pair<AzulWorkspace, List<Tile>> {
        val (newFloor, need, floorRt) = floor.finishRound()
        val (newPunishment, lostScore, punishmentRt) = punishment.finishRound()
        val (newWall, gainScore) = wall.add(need)
        return copy(
            floor = newFloor,
            punishment = newPunishment,
            wall = newWall,
            score = score + lostScore + gainScore
        ) to (floorRt + punishmentRt)
    }

    internal fun finishGame() = copy(
        score = score + wall.specialScore()
    )
}

@Serializable
data class AzulFloor internal constructor(
    val rows: List<Pair<Tile, Int>?> = List(5) { null }
) {
    companion object {
        val maxQuantity = List(5) { it + 1 }
    }

    /**
     * 往 row 行增加 quantity 个 tile
     * 多余的 tile 进入惩罚区
     * @return 新的本类实例，方便 flow 更新
     */
    internal fun add(
        row: Int, tile: Tile, quantity: Int
    ): Pair<AzulFloor, List<Tile>> {
        check(row in 0..4) { "row 必须在 0 到 4 之间" }
        check(quantity >= 0) { "quantity 必须为自然数" }
        val (oriTile, oriQuantity) = rows[row] ?: (tile to 0)
        val (curQuantity, redundant) = if (tile == oriTile) {
            val marge = quantity + oriQuantity
            if (marge > maxQuantity[row]) maxQuantity[row] to (marge - maxQuantity[row])
            else marge to 0
        } else oriQuantity to quantity
        val newRows = rows.toMutableList()
        newRows[row] = oriTile to curQuantity
        return AzulFloor(newRows) to List(redundant) { tile }
    }

    internal fun finishRound(): Triple<AzulFloor, List<Pair<Int, Tile>>, List<Tile>> {
        val need = ArrayList<Pair<Int, Tile>>()
        val rt = ArrayList<Tile>()
        val newRows = rows.toMutableList()
        for (i in rows.indices) {
            val (tile, quantity) = rows[i] ?: continue
            if (quantity != maxQuantity[i]) continue
            newRows[i] = null
            need.add(i to tile)
            rt.addAll(List(maxQuantity[i] - 1) { tile })
        }
        return Triple(copy(rows = newRows), need, rt)
    }
}

@Serializable
data class AzulPunishment internal constructor(
    val tiles: List<Tile> = emptyList()
) {
    companion object {
        val punishment = listOf(-1, -1, -2, -2, -2, -3, -3, -3, -3, -4, -4, -4, -4, -4)
    }

    internal fun finishRound(): Triple<AzulPunishment, Int, List<Tile>> {
        var p = 0
        // 惩罚表只有 14 档：一轮里被丢掉/溢出的砖可能超过它，多出来的不再扣分（但照样回收）
        for (i in 0 until minOf(tiles.size, punishment.size)) p += punishment[i]
        return Triple(AzulPunishment(), p, tiles)
    }
}

@Serializable
data class AzulWall internal constructor(
    val grid: List<List<Tile?>> = List(5) { List(5) { null } }
) {
    companion object {
        val tileColIdx = listOf( // 不使用 .entries 穷举是因为担心顺序改变
            Tile.Blue,
            Tile.Yellow,
            Tile.Red,
            Tile.Black,
            Tile.White
        ).mapIndexed { offset, tile ->
            tile to List(5) { (it + offset) % 5 }
        }.toMap()
    }

    internal fun specialScore(): Int {
        val sameCnt = HashMap<Tile, Int>()
        for (i in 0..4) {
            for (j in 0..4) {
                grid[i][j]?.let { tile ->
                    sameCnt[tile] = (sameCnt[tile] ?: 0) + 1
                }
            }
        }
        val rowFull = Array(5) { true }
        for (i in 0..4) {
            for (j in 0..4) {
                rowFull[i] = rowFull[i] and (grid[i][j] != null)
            }
        }
        val colFull = Array(5) { true }
        for (j in 0..4) {
            for (i in 0..4) {
                colFull[j] = colFull[j] and (grid[i][j] != null)
            }
        }
        return sameCnt.count { it.value == 5 } + rowFull.count { it } + colFull.count { it }
    }

    internal fun add(list: List<Pair<Int, Tile>>): Pair<AzulWall, Int> {
        var newWall = this
        var gainScore = 0
        list.sortedBy { it.first }.forEach {
            val (w, g) = newWall.add(it.first, it.second)
            newWall = w
            gainScore += g
        }
        return newWall to gainScore
    }

    /** 除了返回新实例，还会返回本次得分 */
    private fun add(row: Int, tile: Tile): Pair<AzulWall, Int> {
        check(row in 0..4) { "row 必须在 0 到 4 之间" }
        check(!grid[row].contains(tile)) { "不允许在同一行嵌入重复的砖块" }
        val col = tileColIdx[tile]!![row]
        val newGrid = grid.toMutableList()
        val newRow = newGrid[row].toMutableList()
        newRow[col] = tile
        newGrid[row] = newRow
        return copy(grid = newGrid) to calculateNewTile(row, col)
    }

    private fun calculateNewTile(row: Int, col: Int): Int {
        var rowScore = 1
        for (j in col + 1..4) if (grid[row][j] != null) rowScore++ else break
        for (j in col - 1 downTo 0) if (grid[row][j] != null) rowScore++ else break
        var colScore = 1
        for (i in row + 1..4) if (grid[i][col] != null) colScore++ else break
        for (i in row - 1 downTo 0) if (grid[i][col] != null) colScore++ else break
        return if (rowScore == 1 && colScore == 1) 1
        else if (rowScore > 1 && colScore > 1) rowScore + colScore
        else if (rowScore == 1) colScore
        else rowScore
    }
}