package com.jrb.routes

import com.jrb.notifications.NoticeDispatcher
import com.jrb.notifications.PushAddress
import com.jrb.notifications.PushMessage
import com.jrb.notifications.PushResult
import com.jrb.notifications.WebPushChannel
import com.jrb.support.*
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// The browser of the example of RFC 8291
private const val KEY = "BCVxsr7N_eNgVRqvHtD0zTZsEc6-VV-JvLexhqUzORcxaOzi6-AYWXvTBHm4bjyPjs7Vd8pZGH6SRpkNtoIAiw4"
private const val SECRET = "BTBZMqHH6r4Tts7J_aSIgg"

class NoticesTest {
    private val sent = mutableListOf<Pair<String, PushMessage>>()
    private var answer = PushResult.SENT
    private val dispatcher = NoticeDispatcher { com.jrb.notifications.PushChannel { to: PushAddress, message -> sent += to.address to message; answer } }

    private suspend fun ApplicationTestBuilder.turnOn(who: Session, device: String, address: String = "https://fcm.googleapis.com/$device", lang: String = "es") =
        api(HttpMethod.Put, "/notifications/device", who, """{"deviceId":"$device","address":"$address","publicKey":"$KEY","authSecret":"$SECRET"}""", lang).status

    private suspend fun ApplicationTestBuilder.news(who: Session, after: Long? = 0) =
        api(HttpMethod.Get, "/notifications" + (after?.let { "?after=$it" } ?: ""), who, lang = "es").bodyAsText()

    @Test
    fun `an expense is told to the others, with their share, and not to who adds it`() = runTestApp {
        val w = newWorld()
        assertEquals(HttpStatusCode.NoContent, turnOn(w.owner, "device-owner"))
        assertEquals(HttpStatusCode.NoContent, turnOn(w.member, "device-member"))
        createExpense(w.owner, w.groupId, w.owner, listOf(w.member), 86.4, "100% Cena")
        dispatcher.runOnce()
        dispatcher.runOnce()

        val (address, message) = sent.single()
        assertContains(address, "device-member")
        assertEquals("100% Cena · 86,40 €", message.title.replace('\u00a0', ' '))
        assertContains(message.body.replace('\u00a0', ' '), "Te tocan 43,20 €.\nTrip")
        assertEquals("./?group=${w.groupId}", message.url)
    }

    @Test
    fun `a payment is told only to the other person`() = runTestApp {
        val w = newWorld()
        val third = newUser("third")
        addMembers(w.owner, w.groupId, third)
        createExpense(w.owner, w.groupId, w.owner, listOf(w.member))
        createSettlement(w.member, w.groupId, w.member, w.owner)

        assertContains(news(w.owner), "te ha pagado")
        assertFalse(news(third).contains("pagado"))
        assertFalse(news(w.member).contains("pagado"))
    }

    @Test
    fun `whoever asks for the first time is not told what is old`() = runTestApp {
        val w = newWorld()
        createExpense(w.owner, w.groupId, w.owner, listOf(w.member))
        val first = news(w.member, null).toJson()
        assertEquals(0, first.arrayField("items").size)
        val from = first.field("lastId")!!.toLong()
        assertEquals(0, news(w.member, from).toJson().arrayField("items").size)
        createExpense(w.owner, w.groupId, w.owner, listOf(w.member), description = "Taxi")
        assertContains(news(w.member, from), "Taxi")
    }

    @Test
    fun `many changes are told in few words`() = runTestApp {
        val w = newWorld()
        repeat(6) { createExpense(w.owner, w.groupId, w.owner, listOf(w.member)) }
        assertContains(news(w.member), "6 gastos nuevos")
    }

    @Test
    fun `only the services of the browsers are written to`() = runTestApp {
        val w = newWorld()
        listOf("http://fcm.googleapis.com/x", "https://localhost/x", "https://10.0.0.1/x", "https://fcm.googleapis.com.evil.com/x", "https://a@fcm.googleapis.com/x")
            .forEach { assertFalse(WebPushChannel.isAllowed(it), it); assertEquals(HttpStatusCode.BadRequest, turnOn(w.owner, "d", it)) }
        assertTrue(WebPushChannel.isAllowed("https://updates.push.services.mozilla.com/wpush/v2/abc"))
    }

    @Test
    fun `a browser that is gone is forgotten and one without a session is not told`() = runTestApp {
        val w = newWorld()
        turnOn(w.member, "device-member")
        turnOn(w.member, "another-device")
        answer = PushResult.GONE
        createExpense(w.owner, w.groupId, w.owner, listOf(w.member))
        dispatcher.runOnce()
        assertEquals(1, sent.size)
        createExpense(w.owner, w.groupId, w.owner, listOf(w.member))
        dispatcher.runOnce()
        assertEquals(1, sent.size)
    }

    @Test
    fun `the keys are always the same`() = runTestApp {
        val w = newWorld()
        val key = api(HttpMethod.Get, "/notifications/key", w.owner).bodyAsText()
        assertEquals(key, api(HttpMethod.Get, "/notifications/key", w.member).bodyAsText())
        assertEquals(HttpStatusCode.Unauthorized, api(HttpMethod.Get, "/notifications/key").status)
    }

    @Test
    fun `a reminder says what is owed and cannot be repeated at once`() = runTestApp {
        val w = newWorld()
        suspend fun remind(who: Session, member: String) = api(HttpMethod.Post, "/groups/${w.groupId}/reminders", who, """{"memberId":"$member"}""").status
        assertEquals(HttpStatusCode.Conflict, remind(w.owner, w.memberRef))
        createExpense(w.owner, w.groupId, w.owner, listOf(w.member), 30.0)

        assertEquals(HttpStatusCode.Forbidden, remind(w.outsider, w.memberRef))
        assertEquals(HttpStatusCode.Conflict, remind(w.member, w.ownerRef))
        assertEquals(HttpStatusCode.NoContent, remind(w.owner, w.memberRef))
        assertEquals(HttpStatusCode.TooManyRequests, remind(w.owner, w.memberRef))
        assertContains(news(w.member).replace('\u00a0', ' '), "Tienes 15,00 € pendientes con")

        api(HttpMethod.Post, "/groups/${w.groupId}/members", w.owner, Fixtures.addGhostMembersBody("Marta"))
        val ghost = api(HttpMethod.Get, "/groups", w.owner).bodyAsText().toJson().items().single().arrayField("members").first { it.field("userId") == null }.field("id")!!
        assertEquals(HttpStatusCode.Conflict, remind(w.owner, ghost))
    }

    @Test
    fun `the page of an invitation does not carry anything but the code`() = runTestApp {
        val page = api(HttpMethod.Get, "/i/abcd2345", lang = "es")
        assertEquals(HttpStatusCode.OK, page.status)
        assertContains(page.bodyAsText(), "divishare://join/ABCD2345")
        assertContains(page.bodyAsText(), "http://localhost:8081/?join=ABCD2345")
        listOf("ABCD234", "ABCD23450", "ABCD<b>5", "%22onload").forEach { assertEquals(HttpStatusCode.NotFound, api(HttpMethod.Get, "/i/$it").status) }
    }
}
