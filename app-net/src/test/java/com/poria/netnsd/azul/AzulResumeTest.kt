package com.poria.netnsd.azul

import com.poria.game.azul.AzulPhase
import com.poria.netnsd.link.LinkOut
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.JsonElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "有人掉线又连回来"时 `azul` 频道该干什么（不开 socket，用一个假的 [LinkOut] 记账）。
 *
 * 为什么单独一条：链路层只负责把 `onPeerResumed` 叫出来（见 `TcpLinkTest`），
 * 而"局面要不要补、怎么补"是频道自己的事——这里盯的就是它。
 */
class AzulResumeTest {

    private class CapturingOut : LinkOut {
        val broadcasts = LinkedBlockingQueue<JsonElement?>()
        val sent = LinkedBlockingQueue<Pair<String, JsonElement?>>()
        val commands = LinkedBlockingQueue<JsonElement?>()

        override fun sendTo(playerId: String, payload: JsonElement?): Boolean {
            sent += playerId to payload
            return true
        }

        override fun broadcast(payload: JsonElement?): Int {
            broadcasts += payload
            return 1
        }

        override fun broadcastEach(build: (playerId: String) -> JsonElement?): Int = 0

        override fun sendCommand(payload: JsonElement?): Boolean {
            commands += payload
            return true
        }

        override fun disconnect(playerId: String, reason: String): Boolean = false
    }

    @Test(timeout = 20_000)
    fun `服务器半边：掉线的人连回来会把当前局面整份补推一遍`() {
        val out = CapturingOut()
        val server = AzulChannel(seatOrder = listOf("p1", "p2"))
        server.attach(out) // 开局：推第一份
        assertNotNull("开局推了一份", out.broadcasts.poll(5, TimeUnit.SECONDS))
        out.broadcasts.clear()

        val current = server.state.value.snapshot!!
        assertEquals("开局就在出牌阶段", AzulPhase.RoundPlaying, current.phase)

        server.onPeerResumed("p2")

        val payload = out.broadcasts.poll(5, TimeUnit.SECONDS)
        assertNotNull("掉线的人连回来时没补推局面", payload)
        val event = AzulProtocol.decodeEvent(payload) as AzulProtocol.Event.Snapshot
        assertEquals("补的是当前这份", current, event.game)
        assertTrue("是整份广播，不是单发（客户端只认不带落款的帧）", out.sent.isEmpty())
    }

    @Test(timeout = 20_000)
    fun `客户端半边：收到 onPeerResumed 不会自己乱发`() {
        val out = CapturingOut()
        val client = AzulChannel() // seatOrder = null → 纯客户端
        client.attach(out)
        assertNotNull("客户端先要一份 sync", out.commands.poll(5, TimeUnit.SECONDS))

        client.onPeerResumed("p2")

        assertNull("客户端没有服务器半边，不该推任何东西", out.broadcasts.poll(200, TimeUnit.MILLISECONDS))
        assertTrue("也不该给人单发", out.sent.isEmpty())
    }
}
