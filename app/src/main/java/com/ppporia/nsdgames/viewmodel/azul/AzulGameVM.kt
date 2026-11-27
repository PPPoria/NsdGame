package com.ppporia.nsdgames.viewmodel.azul

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.poria.game.azul.AzulPhase
import com.poria.game.azul.AzulSnapshot
import com.poria.game.azul.AzulWall
import com.poria.game.azul.AzulWorkspace
import com.poria.game.azul.Tile
import com.poria.netnsd.azul.AzulChannel
import com.poria.netnsd.azul.AzulGameState
import com.poria.netnsd.azul.discardFromPlate
import com.poria.netnsd.azul.discardFromRedundant
import com.poria.netnsd.azul.ensureAzul
import com.poria.netnsd.azul.takeFromPlate
import com.poria.netnsd.azul.takeFromRedundant
import com.poria.netnsd.blob.imageFile
import com.poria.netnsd.blob.requestImage
import com.poria.netnsd.profile.Profile
import com.ppporia.nsdgames.App
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * 对局页的 ViewModel：**注册 `azul` 频道 + 拼装 UI 状态 + 持有"我这个回合走到哪一步"**。
 *
 * - 连接还是那条（`App.session`），这里只多挂一个频道：
 *   **房主那台机器的实例带着引擎**（服务器半边），别人的是纯客户端半边；
 * - 频道在 `init` 里 `register`、`onCleared` 里 `unregister`——**绝不关链路**，
 *   退出对局页还能回大厅；
 * - 局面只有一份真相：服务器推的 `AzulSnapshot`；规则在 `:game-core` 的 `AzulEngine` 里，
 *   这个 VM **一行判定都不写**（[AzulGameUiState.canPick] / [AzulGameUiState.targets] 只是给 UI 的提示，
 *   真校验在服务器）；
 * - 两步选砖的阶段（[AzulAction]）也在这里：Activity 不再自己记"选中了哪一摞"。
 */
class AzulGameVM : ViewModel() {

    private val session = App.session
    private val connection = session.connection

    /**
     * 对局频道：**由 `Session` 持有**（`ensureAzul()` 幂等），页面只是订阅者。
     *
     * 页面退出**不会**关它——房主那台机子上的引擎就挂在这个实例上，关掉等于把全桌牌桌砸了。
     * `null` = 没连接 / 大厅还没切进对局阶段。
     */
    private val channel: AzulChannel? = session.ensureAzul()

    private val profiles: StateFlow<Map<String, Profile>> =
        connection?.profile?.profiles ?: MutableStateFlow(emptyMap())

    /** 图片可用性只是为了让"头像下完了"也触发一次 UI 更新（`state` 是 StateFlow，会按 equals 去重）。 */
    private val images: StateFlow<Set<String>> =
        connection?.blob?.available ?: MutableStateFlow(emptySet())

    private val gameState: StateFlow<AzulGameState> =
        channel?.state ?: MutableStateFlow(AzulGameState())

    /** 座次（座位号 = 出手顺序）：从大厅快照读，用来给玩家排序。 */
    private val seatIndex: Map<String, Int> =
        connection?.lobby?.state?.value?.snapshot?.players?.associate { it.id to it.seat }.orEmpty()

    /** 我这个回合走到哪一步。 */
    private val action = MutableStateFlow<AzulAction>(AzulAction.Idle)

    private var lastSeq = Int.MIN_VALUE
    private var lastNote: String? = null

    val state: StateFlow<AzulGameUiState> = combine(
        gameState,
        profiles,
        images,
        action,
    ) { game, known, _, act -> game.toUiState(known, act) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = gameState.value.toUiState(profiles.value, action.value),
        )

    init {
        viewModelScope.launch {
            profiles.collect { known -> requestImages(known) }
        }
        // 新局面 / 新提示 = 上一步已经落地（或者被拒了）：交互阶段回到 Idle。
        // 注意这是**异步**的，所以 toUiState 里还会再"消毒"一次（见 sanitize），
        // 免得某几毫秒里 UI 拿着已经不存在的那盘砖去高亮。
        viewModelScope.launch {
            gameState.collect { game ->
                val seq = game.snapshot?.seq ?: -1
                if (seq != lastSeq || game.note != lastNote) {
                    lastSeq = seq
                    lastNote = game.note
                    action.value = AzulAction.Idle
                }
            }
        }
    }

    // ── 两步选砖（状态都在这里，Activity 只调这几个方法）────────────────────

    /** 第一步 A：点工厂盘里的某一块砖。再次点同一块 = 取消。 */
    fun pickPlate(plateIndex: Int, tile: Tile) {
        if (!canPick()) return
        val plate = gameState.value.snapshot?.desktop?.plates?.getOrNull(plateIndex) ?: return
        if (tile !in plate.tiles) return
        togglePick(AzulSource.Plate(plateIndex, plate.tiles), tile)
    }

    /** 第一步 B：点中央区的某一种砖。 */
    fun pickCenter(tile: Tile) {
        if (!canPick()) return
        val redundant = gameState.value.snapshot?.desktop?.redundant ?: return
        if (tile !in redundant) return
        togglePick(AzulSource.Center, tile)
    }

    /** 取消选中。 */
    fun clearPick() {
        if (action.value !is AzulAction.Submitted) action.value = AzulAction.Idle
    }

    /**
     * 第二步：点预备区某一行。
     *
     * 只认"高亮着的行"（[AzulGameUiState.targets]），点到别处什么都不做；
     * 发出去之后进入 [AzulAction.Submitted]，等服务器推新局面再回到 Idle。
     */
    fun take(row: Int) {
        val picked = action.value as? AzulAction.Picked ?: return
        val game = gameState.value
        val snapshot = game.snapshot ?: return
        if (!canPick()) return
        if (row !in targetsOf(snapshot, game.myId, picked.tile)) return

        action.value = AzulAction.Submitted
        when (val source = picked.source) {
            is AzulSource.Plate -> session.takeFromPlate(row, picked.tile, source.tiles)
            AzulSource.Center -> session.takeFromRedundant(row, picked.tile)
        }
    }

    /**
     * 另一种落点：**直接丢进惩罚区**（不经过地板行）。
     *
     * 用在"这一色一行都放不进"的时候——UI 会在这时把惩罚区变成"直接丢弃"的按钮。
     * 和拿砖一样会推进回合，所以发出去之后同样是 [AzulAction.Submitted]。
     */
    fun discard() {
        val picked = action.value as? AzulAction.Picked ?: return
        if (!canPick()) return

        action.value = AzulAction.Submitted
        when (val source = picked.source) {
            is AzulSource.Plate -> session.discardFromPlate(picked.tile, source.tiles)
            AzulSource.Center -> session.discardFromRedundant(picked.tile)
        }
    }

    private fun togglePick(source: AzulSource, tile: Tile) {
        val next = AzulAction.Picked(source, tile)
        action.value = if (action.value == next) AzulAction.Idle else next
    }

    /** 现在能不能点砖（**提示用**，真校验在服务器）。 */
    private fun canPick(): Boolean = gameState.value.run {
        myTurn && phase == AzulPhase.RoundPlaying
    }

    override fun onCleared() {
        // **不注销频道、更不关链路**：对局频道跟着连接活（房间/引擎/局面都还要用），
        // 回首页时 `session.leave()` 才统一收摊。
        super.onCleared()
    }

    // ── 拼装 ────────────────────────────────────────────────────────────────

    /** 资料里带了头像 id 而本机还没有，就去要（拥有者就是资料表的 key）。 */
    private fun requestImages(known: Map<String, Profile>) {
        known.forEach { (ownerId, profile) ->
            if (profile.avatarId.isNotEmpty()) {
                session.requestImage(profile.avatarId, ownerId)
            }
        }
    }

    private fun AzulGameState.toUiState(
        known: Map<String, Profile>,
        rawAction: AzulAction,
    ): AzulGameUiState {
        val snapshot = snapshot
        // 局面变了的那几毫秒里，手里那摞砖可能已经不在了：认不出来就当作没选
        val effective = sanitize(rawAction, snapshot)
        val picking = effective is AzulAction.Picked && myTurn && phase == AzulPhase.RoundPlaying

        val pickedTiles = if (picking && snapshot != null) {
            val picked = effective as AzulAction.Picked
            when (val source = picked.source) {
                is AzulSource.Plate -> source.tiles.count { it == picked.tile }
                AzulSource.Center -> snapshot.desktop.redundant.count { it == picked.tile }
            }
        } else 0

        val targets = if (picking && snapshot != null) {
            targetsOf(snapshot, myId, (effective as AzulAction.Picked).tile)
        } else emptyList()

        return AzulGameUiState(
            online = online,
            myId = myId,
            myTurn = myTurn,
            phase = phase,
            note = note,
            snapshot = snapshot,
            players = snapshot?.desktop?.players
                ?.sortedBy { id -> seatIndex[id] ?: Int.MAX_VALUE }
                ?.map { id -> playerOf(snapshot, id, known) }
                .orEmpty(),
            // 开局的座位数：有局面就用局面的，还没到就用大厅记下的那份。
            // UI 用它**先把布局占出来**（其他玩家几格、盘子几个），免得快照一到整页重排。
            seats = snapshot?.desktop?.players?.size?.takeIf { it >= 2 } ?: seatIndex.size,
            action = effective,
            targets = targets,
            pickedCount = pickedTiles,
            // 选着砖就随时能丢（策略问题，不是退路）：有没有位置放不影响这个开关
            canDiscard = picking,
            canPick = myTurn && phase == AzulPhase.RoundPlaying,
        )
    }

    /** 选中的来源在当前局面里还成立吗。 */
    private fun sanitize(action: AzulAction, snapshot: AzulSnapshot?): AzulAction {
        if (action !is AzulAction.Picked) return action
        val desktop = snapshot?.desktop ?: return AzulAction.Idle
        return when (val source = action.source) {
            is AzulSource.Plate ->
                if (desktop.plates.any { it.tiles == source.tiles }) action else AzulAction.Idle
            AzulSource.Center ->
                if (desktop.redundant.contains(action.tile)) action else AzulAction.Idle
        }
    }

    /**
     * 这一色能放进哪几行：**只是给玩家的高亮提示**，真判定在引擎。
     *
     * 条件：这一行是空的或者同色、还没填满、而且墙面上这一行还没铺过这个颜色
     * （引擎的 `AzulWall.add` 会拒绝同一行出现重复颜色）。
     *
     * 一行都不合规就返回空表——这时 UI 会把惩罚区变成"直接丢弃"
     * （引擎的 `DiscardFromPlate` / `DiscardFromRedundant`），不再像以前那样
     * 硬塞进一个"装着别的颜色的行"里。
     */
    private fun targetsOf(snapshot: AzulSnapshot, playerId: String, tile: Tile): List<Int> {
        val workspace: AzulWorkspace = snapshot.desktop.workspaces[playerId] ?: return emptyList()
        val rows = workspace.floor.rows
        val grid = workspace.wall.grid

        return (0..4).filter { row ->
            val line = rows.getOrNull(row)
            val length = row + 1
            val quantity = line?.second ?: 0
            val sameColor = line?.first == null || line.first == tile
            val hasRoom = quantity < length
            // 直接读引擎那张"颜色 × 行 → 列"的表（:game-core 的 AzulWall.tileColIdx），
            // 不绕到 UI 层去拿，免得 VM 反过来依赖 ui 包
            val col = AzulWall.tileColIdx[tile]?.getOrNull(row) ?: -1
            val wallFree = col >= 0 && grid.getOrNull(row)?.getOrNull(col) == null
            sameColor && hasRoom && wallFree
        }
    }

    private fun playerOf(
        snapshot: AzulSnapshot,
        id: String,
        known: Map<String, Profile>,
    ): AzulPlayerUi {
        val profile = known[id]
        return AzulPlayerUi(
            id = id,
            name = profile?.name?.ifEmpty { null } ?: UNKNOWN_NAME,
            avatar = profile?.avatarId?.takeIf { it.isNotEmpty() }?.let(session::imageFile),
            score = snapshot.desktop.workspaces[id]?.score ?: 0,
            act = snapshot.actPlayer == id,
            mine = id == gameState.value.myId,
            // 棋盘原样带出来：UI 只读（floor.rows / wall.grid / punishment.tiles），
            // 规则和判定全在 :game-core，这里不做任何加工
            workspace = snapshot.desktop.workspaces[id],
        )
    }

    companion object {
        /** 人在、资料还没到时的占位（和房间页一致）。 */
        const val UNKNOWN_NAME = "…"
    }
}

/** 对局页要渲染的东西：服务器推来的局面 + 拼好的玩家条目 + 我这一步走到哪。 */
data class AzulGameUiState(
    /** 收到过局面才能操作。 */
    val online: Boolean = false,
    val myId: String = "",
    /** 是不是该我动（**只用于 UI 提示**，真正的校验在服务器）。 */
    val myTurn: Boolean = false,
    val phase: AzulPhase = AzulPhase.Preparing,
    /** 被拒绝的原因 / 连接断了。 */
    val note: String? = null,
    /** 整份局面：工厂盘、中央区、各家墙和地板都在里面（Activity 直接读它画）。 */
    val snapshot: AzulSnapshot? = null,
    /** 按座次排好的玩家：昵称、头像、分数、是不是该他动。 */
    val players: List<AzulPlayerUi> = emptyList(),
    /**
     * 本局座位数（2..4）。**局面还没到时也能用**（从大厅快照取），
     * 所以对局页可以在第一帧就把"几个对手、几个盘子"的位置占好，不会先塌一下再撑开。
     */
    val seats: Int = 0,
    /**
     * 我这个回合走到哪一步。界面（高亮、流光、能不能点）全部从它推出来，
     * Activity 不再自己维护"选中了哪一摞"。
     */
    val action: AzulAction = AzulAction.Idle,
    /** [action] 是 Picked 时，这一色能放进哪几行（**提示**，真校验在服务器）。 */
    val targets: List<Int> = emptyList(),
    /** [action] 是 Picked 时，这一色这次会拿到几块（"直接丢弃 N 块"用）。 */
    val pickedCount: Int = 0,
    /**
     * 选着砖 = 惩罚区随时可以当落点（**不管有没有位置放**）。
     *
     * 丢弃是策略而不是退路：宁可这几块不要了，也不去污染一行、把位置留给下一轮的砖。
     * UI 只负责把惩罚区显示成"直接丢弃 N 块"，什么时候用由玩家决定；
     * 真正的合法性（是不是该你动、盘里还有没有这一色）在 VM 和服务器两头都把着。
     */
    val canDiscard: Boolean = false,
    /** 现在能不能点砖（该我动 + 这一轮正在打）。 */
    val canPick: Boolean = false,
) {
    val canAct: Boolean get() = online && snapshot != null

    /** 选中的砖是从哪儿来的；没选就是 null。 */
    val pickedSource: AzulSource?
        get() = (action as? AzulAction.Picked)?.source
}

data class AzulPlayerUi(
    val id: String,
    val name: String,
    val avatar: File?,
    val score: Int,
    /** 当前该他动。 */
    val act: Boolean,
    val mine: Boolean,
    /**
     * 他的棋盘（预备区 / 墙面 / 惩罚区）。**只读**：UI 画它，不判定它。
     *
     * 带上它是因为对局页要一次画四个人的盘，而 `AzulWorkspace` 的构造器是 `internal`
     * （:app 造不出来、只能读），所以"由 VM 把手里已有的那份递给 UI"是最省事的形状。
     */
    val workspace: AzulWorkspace? = null,
)
