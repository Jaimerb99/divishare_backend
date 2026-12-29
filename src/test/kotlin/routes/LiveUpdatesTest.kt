package com.jrb.routes

import com.jrb.support.api
import com.jrb.support.createExpense
import com.jrb.support.field
import com.jrb.support.newWorld
import com.jrb.support.runTestApp
import com.jrb.support.toJson
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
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
    fun `whoever is taken out of the group is told`() = runTestApp {
        val w = newWorld()
        val listener = createClient { install(WebSockets) }

        listener.webSocket("/live", request = { header(HttpHeaders.Authorization, w.member.bearer) }) {
            assertEquals(HttpStatusCode.NoContent, api(HttpMethod.Delete, "/groups/${w.groupId}/members/${w.memberRef}", w.owner).status)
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

    @Test
    fun `a browser listens with a ticket that works once`() = runTestApp {
        val w = newWorld()
        val listener = createClient { install(WebSockets) }
        val ticket = api(HttpMethod.Post, "/live/ticket", w.member).bodyAsText().toJson().field("ticket")!!

        listener.webSocket("/live/web?ticket=$ticket") {
            createExpense(w.owner, w.groupId, payer = w.owner, others = listOf(w.member))
            val notice = withTimeout(5_000.milliseconds) { (incoming.receive() as Frame.Text).readText() }
            assertTrue(notice.contains(w.groupId))
        }
        listOf(ticket, "made-up").forEach { used ->
            listener.webSocket("/live/web?ticket=$used") { assertNotNull(withTimeout(5_000.milliseconds) { closeReason.await() }) }
        }
        assertEquals(HttpStatusCode.Unauthorized, api(HttpMethod.Post, "/live/ticket").status)
    }
}
