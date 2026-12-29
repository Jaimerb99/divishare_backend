package com.jrb.routes

import com.jrb.support.api
import com.jrb.support.field
import com.jrb.support.newWorld
import com.jrb.support.runTestApp
import com.jrb.support.toJson
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import java.util.UUID
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class InputLimitsTest {

    private fun expense(group: String, member: String, amount: String = "10.0", name: String = "Dinner", receipt: String = "null", date: Long = 1_790_000_000_000) =
        """{"id":"${UUID.randomUUID()}","groupId":"$group","paidById":"$member","description":"$name","amount":$amount,"category":"food","receiptUrl":$receipt,"createdAt":$date,
            "somethingNew":true,"splits":[{"id":"${UUID.randomUUID()}","owedById":"$member","amount":$amount,"percentage":100.0}]}"""

    @Test
    fun `what cannot be kept or added up is refused and never fails`() = runTestApp {
        val w = newWorld()
        val refused = listOf(
            expense(w.groupId, w.ownerRef, amount = "10.001"),
            expense(w.groupId, w.ownerRef, name = "a\\u0000b"),
            expense(w.groupId, w.ownerRef, receipt = "\"https://somewhere.else/pixel.png\"")
        )
        refused.forEach { assertEquals(HttpStatusCode.BadRequest, api(HttpMethod.Post, "/expenses", w.owner, it).status, it) }
        val good = expense(w.groupId, w.ownerRef, receipt = "\"https://res.cloudinary.com/x/receipt.jpg\"")
        assertEquals(HttpStatusCode.Created, api(HttpMethod.Post, "/expenses", w.owner, good).status)
    }

    @Test
    fun `a phone with its clock wrong still gets its expense in, with the date of today`() = runTestApp {
        val w = newWorld()
        listOf(-1L, 253_402_300_799_000L).forEach { date ->
            val answer = api(HttpMethod.Post, "/expenses", w.owner, expense(w.groupId, w.ownerRef, date = date))
            assertEquals(HttpStatusCode.Created, answer.status)
            val kept = answer.bodyAsText().toJson().field("createdAt")!!.toLong()
            assertTrue(abs(kept - System.currentTimeMillis()) < 60_000)
        }
    }

    @Test
    fun `a null character anywhere is a bad request, not a failure`() = runTestApp {
        val w = newWorld()
        val login = """{"email":"a\u0000@test.com","password":"Passw0rd!","deviceId":"d"}"""
        assertEquals(HttpStatusCode.BadRequest, api(HttpMethod.Post, "/users/login", null, login).status)
        val group = """{"name":"a\u0000b","icon":"home"}"""
        assertEquals(HttpStatusCode.BadRequest, api(HttpMethod.Put, "/groups/${w.groupId}", w.owner, group).status)
    }
}
