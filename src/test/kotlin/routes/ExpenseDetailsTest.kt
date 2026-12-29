package com.jrb.routes

import com.jrb.services.BalanceCalculator
import com.jrb.services.BalanceCalculator.ExpenseEntry
import com.jrb.services.ExpenseDetails
import com.jrb.services.ExpenseSettlement
import com.jrb.models.PayerShare
import com.jrb.support.Fixtures
import com.jrb.support.World
import com.jrb.support.api
import com.jrb.support.arrayField
import com.jrb.support.field
import com.jrb.support.items
import com.jrb.support.newWorld
import com.jrb.support.runTestApp
import com.jrb.support.toJson
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The day of an expense, several payers and the products of the ticket. */
class ExpenseDetailsTest {
    private val day = 86_400_000L

    private fun payers(vararg shares: Pair<String, Double>) = buildJsonArray {
        shares.forEach { (id, amount) -> add(buildJsonObject { put("memberId", id); put("amount", amount) }) }
    }

    private fun item(name: String, amount: Double, vararg people: String) = buildJsonObject {
        put("name", name); put("amount", amount); put("memberIds", buildJsonArray { people.forEach { add(JsonPrimitive(it)) } })
    }

    private fun items(vararg all: JsonObject) = buildJsonArray { all.forEach { add(it) } }

    private fun String.with(vararg more: Pair<String, JsonElement>): String = JsonObject(toJson().jsonObject + more).toString()
    private fun String.without(key: String): String = JsonObject(toJson().jsonObject - key).toString()

    private fun World.dinner(amount: Double = 100.0) =
        Fixtures.expenseBody(groupId, ownerRef, amount, "Dinner", mapOf(ownerRef to amount / 2, memberRef to amount / 2))

    private fun World.change(amount: Double = 100.0) =
        Fixtures.expenseBody(null, ownerRef, amount, "Dinner", mapOf(ownerRef to amount / 2, memberRef to amount / 2))

    private suspend fun ApplicationTestBuilder.create(w: World, body: String): String {
        val res = api(HttpMethod.Post, "/expenses", w.owner, body)
        assertEquals(HttpStatusCode.Created, res.status, res.bodyAsText())
        return body.toJson().field("id")!!
    }

    private suspend fun ApplicationTestBuilder.only(w: World): JsonElement =
        api(HttpMethod.Get, "/expenses/${w.groupId}", w.member).bodyAsText().toJson().items().single()

    private suspend fun ApplicationTestBuilder.balanceOf(w: World, ref: String): Double =
        api(HttpMethod.Get, "/groups/${w.groupId}/balance", w.owner).bodyAsText().toJson().arrayField("balances")
            .single { it.field("memberId") == ref }.field("amount")!!.toDouble()

    private fun JsonElement.payersOf() = arrayField("payers").associate { it.field("memberId")!! to it.field("amount")!!.toDouble() }

    @Test
    fun `the day of an expense can be changed and nothing else sends it`() = runTestApp {
        val w = newWorld()
        val yesterday = System.currentTimeMillis() - day
        val id = create(w, w.dinner().with("createdAt" to JsonPrimitive(yesterday)))
        assertEquals(yesterday, only(w).field("createdAt")!!.toLong())

        api(HttpMethod.Put, "/expenses/$id", w.owner, w.change())
        assertEquals(yesterday, only(w).field("createdAt")!!.toLong(), "An app that does not send the day leaves it")

        api(HttpMethod.Put, "/expenses/$id", w.owner, w.change().with("createdAt" to JsonPrimitive(yesterday - day)))
        assertEquals(yesterday - day, only(w).field("createdAt")!!.toLong())
    }

    @Test
    fun `several payers are kept and count in the balance`() = runTestApp {
        val w = newWorld()
        create(w, w.dinner().with("payers" to payers(w.ownerRef to 70.0, w.memberRef to 30.0)))

        assertEquals(mapOf(w.ownerRef to 70.0, w.memberRef to 30.0), only(w).payersOf())
        assertEquals(20.0, balanceOf(w, w.ownerRef))
        assertEquals(-20.0, balanceOf(w, w.memberRef))
    }

    @Test
    fun `payers that do not make sense are refused`() = runTestApp {
        val w = newWorld()
        listOf(
            payers(w.ownerRef to 100.0),
            payers(w.ownerRef to 70.0, w.memberRef to 20.0),
            payers(w.ownerRef to 70.0, w.memberRef to 30.01),
            payers(w.ownerRef to 50.0, w.ownerRef to 50.0),
            payers(w.ownerRef to 110.0, w.memberRef to -10.0),
            payers(w.ownerRef to 70.0, UUID.randomUUID().toString() to 30.0),
            payers(w.ownerRef to 70.0, "nobody" to 30.0),
        ).forEach { wrong ->
            assertEquals(HttpStatusCode.BadRequest, api(HttpMethod.Post, "/expenses", w.owner, w.dinner().with("payers" to wrong)).status, "$wrong")
        }
        // Who is said to have paid is one of them
        val body = Fixtures.expenseBody(w.groupId, w.outsiderRef, 100.0, "Dinner", mapOf(w.ownerRef to 100.0))
        assertEquals(HttpStatusCode.BadRequest, api(HttpMethod.Post, "/expenses", w.owner, body.with("payers" to payers(w.ownerRef to 70.0, w.memberRef to 30.0))).status)
    }

    @Test
    fun `an edit from an older app keeps the payers in proportion`() = runTestApp {
        val w = newWorld()
        val id = create(w, w.dinner().with("payers" to payers(w.ownerRef to 70.0, w.memberRef to 30.0)))

        assertEquals(HttpStatusCode.OK, api(HttpMethod.Put, "/expenses/$id", w.owner, w.change(50.0).without("paidById")).status)
        assertEquals(mapOf(w.ownerRef to 35.0, w.memberRef to 15.0), only(w).payersOf())
        assertEquals(10.0, balanceOf(w, w.ownerRef))
    }

    @Test
    fun `an expense can go back to one payer`() = runTestApp {
        val w = newWorld()
        val id = create(w, w.dinner().with("payers" to payers(w.ownerRef to 70.0, w.memberRef to 30.0)))

        val body = w.change().with("paidById" to JsonPrimitive(w.memberRef), "payers" to payers())
        assertEquals(HttpStatusCode.OK, api(HttpMethod.Put, "/expenses/$id", w.owner, body).status)
        assertEquals(emptyMap(), only(w).payersOf())
        assertEquals(50.0, balanceOf(w, w.memberRef))
    }

    @Test
    fun `the products of the ticket are kept and can be taken off`() = runTestApp {
        val w = newWorld()
        val id = create(w, w.dinner().with("items" to items(item("Wine", 60.0, w.ownerRef, w.memberRef), item("Fish", 40.0, w.memberRef))))
        assertEquals(listOf("Wine", "Fish"), only(w).arrayField("items").map { it.field("name") })

        api(HttpMethod.Put, "/expenses/$id", w.owner, w.change().with("items" to items()))
        assertEquals(0, only(w).arrayField("items").size)
    }

    @Test
    fun `products that do not make sense are refused`() = runTestApp {
        val w = newWorld()
        listOf(
            items(item("", 10.0, w.ownerRef)), items(item("Wine", 0.0, w.ownerRef)), items(item("Wine", 10.0)), items(item("Wine", 10.0, w.outsiderRef)),
            items(item("Wine", 10.0, w.ownerRef, w.ownerRef)), items(item("W".repeat(101), 10.0, w.ownerRef)),
            items(*Array(201) { item("Wine", 0.1, w.ownerRef) }),
        ).forEach { wrong ->
            assertEquals(HttpStatusCode.BadRequest, api(HttpMethod.Post, "/expenses", w.owner, w.dinner().with("items" to wrong)).status, "$wrong".take(80))
        }
    }

    @Test
    fun `an expense with several payers is deleted according to what has been paid`() = runTestApp {
        val w = newWorld()
        val id = create(w, w.dinner().with("payers" to payers(w.ownerRef to 70.0, w.memberRef to 30.0)))
        val payment = Fixtures.settlementBody(w.groupId, w.memberRef, w.ownerRef, 5.0)
        assertEquals(HttpStatusCode.Created, api(HttpMethod.Post, "/settlements", w.member, payment).status)
        assertEquals(HttpStatusCode.Conflict, api(HttpMethod.Delete, "/expenses/$id", w.owner).status, "Only a part has been paid")

        assertEquals(HttpStatusCode.Created, api(HttpMethod.Post, "/settlements", w.member, Fixtures.settlementBody(w.groupId, w.memberRef, w.ownerRef, 15.0)).status)
        assertEquals(HttpStatusCode.NoContent, api(HttpMethod.Delete, "/expenses/$id", w.owner).status)
        assertEquals(0.0, balanceOf(w, w.ownerRef), "It was paid: it goes on counting")
    }

    // ------------------------------------------------------------------ pure

    private fun id(n: Int) = UUID.fromString("00000000-0000-0000-0000-00000000000$n")

    @Test
    fun `with one payer who owes whom is each share`() {
        val debt = ExpenseSettlement.Debt(id(9), 1L, id(1), mapOf(id(1) to 100L, id(2) to 300L, id(3) to 200L))
        assertEquals(mapOf(id(2) to 300L, id(3) to 200L), debt.transfers.associate { it.fromId to it.cents })
        assertEquals(setOf(id(1)), debt.transfers.map { it.toId }.toSet())
    }

    @Test
    fun `whatever is paid and shared adds up to zero`() {
        val entry = ExpenseEntry(mapOf(id(1) to 6000L, id(2) to 4000L), mapOf(id(1) to 3334L, id(2) to 3333L, id(3) to 3333L))
        val result = BalanceCalculator.compute(listOf(entry), emptyList())
        assertEquals(mapOf(id(1) to 2666L, id(2) to 667L, id(3) to -3333L), result.balances)
        assertEquals(0L, result.balances.values.sum())
    }

    @Test
    fun `payers are rescaled to the cent`() {
        val two = listOf(PayerShare("a", 66.67), PayerShare("b", 33.33))
        assertEquals(10.0, ExpenseDetails.rescaled(two, 10.0).sumOf { it.amount }, 1e-9)
        assertEquals(emptyList(), ExpenseDetails.rescaled(two, 0.01), "One is left with nothing: it goes back to a single payer")
        assertNull(ExpenseDetails.writePayers(emptyList()))
    }
}
