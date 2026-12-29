package com.jrb.routes

import com.jrb.models.RepeatPeriod
import com.jrb.services.RecurringExpenseService
import com.jrb.support.*
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RecurringExpenseTest {
    private val service = RecurringExpenseService()
    private fun day(text: String) = Instant.parse("${text}T10:00:00Z").toEpochMilli()

    private suspend fun ApplicationTestBuilder.rent(w: World, start: String, period: String = "MONTHLY"): String {
        val id = "${UUID.randomUUID()}"
        val body = """{"id":"$id","groupId":"${w.groupId}","paidById":"${w.ownerRef}","description":"Rent","amount":700.0,"category":"home","createdAt":${day(start)},"repeat":"$period",
            "splits":[{"id":"${UUID.randomUUID()}","owedById":"${w.ownerRef}","amount":350.0,"percentage":50.0},{"id":"${UUID.randomUUID()}","owedById":"${w.memberRef}","amount":350.0,"percentage":50.0}]}"""
        assertEquals(HttpStatusCode.Created, api(HttpMethod.Post, "/expenses", w.owner, body).status)
        return id
    }

    private suspend fun ApplicationTestBuilder.expenses(w: World) = api(HttpMethod.Get, "/expenses/${w.groupId}", w.owner).bodyAsText().toJson().items()

    @Test
    fun `the last day of the month comes back after a February`() {
        val dates = (1..3).map { Instant.ofEpochMilli(RecurringExpenseService.dateOf(day("2026-01-31"), RepeatPeriod.MONTHLY, it, ZoneId.of("UTC"))).toString().take(10) }
        assertEquals(listOf("2026-02-28", "2026-03-31", "2026-04-30"), dates)
    }

    @Test
    fun `the day is the one of whoever wrote it, also when the clocks change`() {
        val madrid = ZoneId.of("Europe/Madrid")
        // Half past midnight of the 1st of March there, still February in UTC
        val start = Instant.parse("2026-02-28T23:30:00Z").toEpochMilli()
        val dates = (1..2).map { Instant.ofEpochMilli(RecurringExpenseService.dateOf(start, RepeatPeriod.MONTHLY, it, madrid)).atZone(madrid).toLocalDateTime().toString() }
        assertEquals(listOf("2026-04-01T00:30", "2026-05-01T00:30"), dates)
    }

    @Test
    fun `it is added when its day comes, once, and what was missed is caught up`() = runTestApp {
        val w = newWorld()
        rent(w, "2026-01-05")
        service.addDue(day("2026-02-04"))
        assertEquals(1, expenses(w).size)
        repeat(2) { service.addDue(day("2026-02-06")) }
        assertEquals(2, expenses(w).size)
        service.addDue(day("2026-05-20"))
        assertEquals(5, expenses(w).size)
        val balance = api(HttpMethod.Get, "/groups/${w.groupId}/balance", w.owner).bodyAsText().toJson().arrayField("transfers").single()
        assertEquals("1750.0", balance.field("amount"))
        assertTrue(api(HttpMethod.Get, "/notifications?after=0", w.owner, lang = "es").bodyAsText().contains("novedades"))
    }

    @Test
    fun `it can be stopped by the group and by nobody else`() = runTestApp {
        val w = newWorld()
        val id = rent(w, "2026-01-05", "WEEKLY")
        val listed = api(HttpMethod.Get, "/groups/${w.groupId}/recurring", w.member).bodyAsText()
        assertTrue(listed.contains(id) && listed.contains("${day("2026-01-12")}"), listed)
        assertEquals(HttpStatusCode.Forbidden, api(HttpMethod.Get, "/groups/${w.groupId}/recurring", w.outsider).status)
        assertEquals(HttpStatusCode.Forbidden, api(HttpMethod.Delete, "/recurring/$id", w.outsider).status)
        repeat(2) { assertEquals(HttpStatusCode.NoContent, api(HttpMethod.Delete, "/recurring/$id", w.member).status) }
        service.addDue(day("2026-03-01"))
        assertEquals(1, expenses(w).size)
        assertEquals("[]", api(HttpMethod.Get, "/groups/${w.groupId}/recurring", w.member).bodyAsText())
    }

    @Test
    fun `it stops when somebody of the share has left`() = runTestApp {
        val w = newWorld()
        rent(w, "2026-01-05")
        assertEquals(HttpStatusCode.NoContent, api(HttpMethod.Post, "/groups/${w.groupId}/leave", w.member).status)
        service.addDue(day("2026-02-06"))
        assertEquals(1, expenses(w).size)
        // Whoever stays is told: otherwise nobody would notice that the rent is missing
        assertTrue(api(HttpMethod.Get, "/notifications?after=0", w.owner, lang = "es").bodyAsText().contains("«Rent» ha dejado de repetirse"))
    }

    @Test
    fun `who paid can be changed, and only to somebody of the group`() = runTestApp {
        val w = newWorld()
        val expense = createExpense(w.owner, w.groupId, w.owner, listOf(w.member))
        fun body(payer: String?) = """{${payer?.let { "\"paidById\":\"$it\"," }.orEmpty()}"description":"Dinner","amount":30.0,"category":"general",
            "splits":[{"id":"${UUID.randomUUID()}","owedById":"${w.ownerRef}","amount":30.0,"percentage":100.0}]}"""
        assertEquals(HttpStatusCode.BadRequest, api(HttpMethod.Put, "/expenses/$expense", w.owner, body("${UUID.randomUUID()}")).status)
        assertEquals(HttpStatusCode.OK, api(HttpMethod.Put, "/expenses/$expense", w.owner, body(w.memberRef)).status)
        assertEquals(w.memberRef, expenses(w).single().field("paidById"))
        // The version of the app that does not send it
        assertEquals(HttpStatusCode.OK, api(HttpMethod.Put, "/expenses/$expense", w.owner, body(null)).status)
        assertEquals(w.memberRef, expenses(w).single().field("paidById"))
    }
}
