package com.jrb.routes

import com.jrb.support.createExpense
import com.jrb.support.newWorld
import com.jrb.support.runTestApp
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class LiveUpdatesTest {

    @Test
    fun `a member is told when another member adds an expense`() = runTestApp {
        val w = newWorld()
        val listener = createClient { install(WebSockets) }

        listener.webSocket("/live", request = { header(HttpHeaders.Authorization, w.member.bearer) }) {
            createExpense(w.owner, w.groupId, payer = w.owner, others = listOf(w.member))
            val notice = withTimeout(5_000.milliseconds) { (incoming.receive() as Frame.Text).readText() }
            assertTrue(notice.contains(w.groupId), "The notice should name the group: $notice")
        }
    }

    @Test
    fun `an outsider is not told about a group that is not theirs`() = runTestApp {
        val w = newWorld()
        val listener = createClient { install(WebSockets) }

        listener.webSocket("/live", request = { header(HttpHeaders.Authorization, w.outsider.bearer) }) {
            createExpense(w.owner, w.groupId, payer = w.owner, others = listOf(w.member))
            val silent = withTimeoutOrNull(1_500.milliseconds) { incoming.receive() } == null
            assertTrue(silent, "An outsider must not receive notices of the group")
        }
    }
}
