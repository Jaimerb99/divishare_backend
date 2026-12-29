package com.jrb.routes

import com.jrb.support.Fixtures
import com.jrb.support.Session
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
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The usual split, putting a group away, bringing back what was deleted and what each edit changed. */
class GroupHabitsTest {

    private suspend fun ApplicationTestBuilder.group(w: World, token: Session): JsonElement =
        api(HttpMethod.Get, "/groups", token).bodyAsText().toJson().items().single { it.field("id") == w.groupId }

    private suspend fun ApplicationTestBuilder.weights(w: World): Map<String?, Double> =
        group(w, w.owner).arrayField("members").associate { it.field("id") to it.field("weight")!!.toDouble() }

    private suspend fun ApplicationTestBuilder.weigh(w: World, vararg weights: Pair<String, Double>): HttpStatusCode {
        val body = buildJsonObject {
            put("name", "Trip"); put("icon", "general")
            putJsonObject("weights") { weights.forEach { (id, weight) -> put(id, weight) } }
        }.toString()
        return api(HttpMethod.Put, "/groups/${w.groupId}", w.owner, body).status
    }

    private fun World.dinner(amount: Double, name: String = "Dinner", isNew: Boolean = true) =
        Fixtures.expenseBody(groupId.takeIf { isNew }, ownerRef, amount, name, mapOf(ownerRef to amount / 2, memberRef to amount / 2))

    private suspend fun ApplicationTestBuilder.create(w: World, body: String): String {
        assertEquals(HttpStatusCode.Created, api(HttpMethod.Post, "/expenses", w.owner, body).status)
        return body.toJson().field("id")!!
    }

    private suspend fun ApplicationTestBuilder.list(w: World, path: String = ""): List<JsonElement> =
        api(HttpMethod.Get, "/expenses/${w.groupId}$path", w.member).bodyAsText().toJson().items()

    private suspend fun ApplicationTestBuilder.memberBalance(w: World): Double =
        api(HttpMethod.Get, "/groups/${w.groupId}/balance", w.owner).bodyAsText().toJson().arrayField("balances")
            .singleOrNull { it.field("memberId") == w.memberRef }?.field("amount")?.toDouble() ?: 0.0

    private suspend fun ApplicationTestBuilder.story(w: World, id: String): List<JsonElement> =
        api(HttpMethod.Get, "/activity-logs/${w.groupId}?entityId=$id", w.member).bodyAsText().toJson().items()

    @Test
    fun `the usual split is kept and an app that does not know about it leaves it`() = runTestApp {
        val w = newWorld()
        assertTrue(weights(w).values.all { it == 1.0 })
        assertEquals(HttpStatusCode.OK, weigh(w, w.ownerRef to 60.0, w.memberRef to 40.0))
        assertEquals(60.0, weights(w)[w.ownerRef])

        assertEquals(HttpStatusCode.OK, api(HttpMethod.Put, "/groups/${w.groupId}", w.owner, """{"name":"Other","icon":"general"}""").status)
        assertEquals(40.0, weights(w)[w.memberRef])
    }

    @Test
    fun `a usual split that makes no sense is refused`() = runTestApp {
        val w = newWorld()
        assertEquals(HttpStatusCode.BadRequest, weigh(w, w.ownerRef to 0.0, w.memberRef to 0.0))
        assertEquals(HttpStatusCode.BadRequest, weigh(w, w.ownerRef to -1.0, w.memberRef to 2.0))
        assertEquals(HttpStatusCode.BadRequest, weigh(w, w.ownerRef to 5000.0))
        assertEquals(HttpStatusCode.BadRequest, weigh(w, "nobody" to 1.0))
        assertTrue(weigh(w, java.util.UUID.randomUUID().toString() to 1.0).value in 400..499)
        assertTrue(weights(w).values.all { it == 1.0 })
    }

    @Test
    fun `somebody can come in with their part already chosen`() = runTestApp {
        val w = newWorld()
        val body = """{"members":[{"userId":null,"name":"Family","weight":2.0}]}"""
        assertEquals(HttpStatusCode.Created, api(HttpMethod.Post, "/groups/${w.groupId}/members", w.owner, body).status)
        assertEquals(listOf(1.0, 1.0, 2.0), weights(w).values.sorted())
        val wrong = """{"members":[{"userId":null,"name":"Family","weight":-2.0}]}"""
        assertEquals(HttpStatusCode.BadRequest, api(HttpMethod.Post, "/groups/${w.groupId}/members", w.owner, wrong).status)
    }

    @Test
    fun `whoever comes later has a part like the smallest one`() = runTestApp {
        val w = newWorld()
        weigh(w, w.ownerRef to 60.0, w.memberRef to 40.0)
        api(HttpMethod.Post, "/groups/${w.groupId}/members", w.owner, """{"members":[{"userId":null,"name":"Late"}]}""")
        assertEquals(listOf(40.0, 40.0, 60.0), weights(w).values.sorted())
    }

    @Test
    fun `putting a group away is only for whoever does it`() = runTestApp {
        val w = newWorld()
        fun JsonElement.isAway() = field("isArchived") == "true"
        assertEquals(HttpStatusCode.NoContent, api(HttpMethod.Put, "/groups/${w.groupId}/archived", w.member, """{"isArchived":true}""").status)
        assertTrue(group(w, w.member).isAway())
        assertTrue(!group(w, w.owner).isAway())
        assertEquals(HttpStatusCode.NoContent, api(HttpMethod.Put, "/groups/${w.groupId}/archived", w.member, """{"isArchived":false}""").status)
        assertTrue(!group(w, w.member).isAway())
        assertTrue(api(HttpMethod.Put, "/groups/${w.groupId}/archived", w.outsider, """{"isArchived":true}""").status.value in 400..499)
    }

    @Test
    fun `a deleted expense comes back as it was after its last edit`() = runTestApp {
        val w = newWorld()
        val id = create(w, w.dinner(100.0))
        api(HttpMethod.Put, "/expenses/$id", w.owner, w.dinner(60.0, isNew = false))
        api(HttpMethod.Put, "/expenses/$id", w.owner, w.dinner(80.0, isNew = false))
        assertEquals(-40.0, memberBalance(w))
        api(HttpMethod.Delete, "/expenses/$id", w.owner)
        assertEquals(0.0, memberBalance(w))
        assertEquals(2, list(w, "/deleted").single().arrayField("splits").size)

        assertEquals(HttpStatusCode.NoContent, api(HttpMethod.Post, "/expenses/$id/restore", w.member).status)
        assertEquals(-40.0, memberBalance(w))
        assertEquals(2, list(w).single().arrayField("splits").size)
        assertTrue(list(w, "/deleted").isEmpty())
        // Asking again changes nothing
        assertEquals(HttpStatusCode.NoContent, api(HttpMethod.Post, "/expenses/$id/restore", w.member).status)
        assertEquals(-40.0, memberBalance(w))
        assertEquals(listOf("RESTORE", "DELETE", "UPDATE", "UPDATE", "CREATE"), story(w, id).map { it.field("action") })
    }

    @Test
    fun `several people touching the same expense at once leave it whole`() = runTestApp {
        val w = newWorld()
        val id = create(w, w.dinner(100.0))
        suspend fun atOnce(ask: suspend (Session) -> Unit) = coroutineScope { List(8) { async { ask(if (it % 2 == 0) w.owner else w.member) } }.awaitAll() }

        atOnce { api(HttpMethod.Delete, "/expenses/$id", it) }
        assertEquals(1, story(w, id).count { it.field("action") == "DELETE" })
        atOnce { api(HttpMethod.Post, "/expenses/$id/restore", it) }
        assertEquals(-50.0, memberBalance(w))
        atOnce { api(HttpMethod.Put, "/expenses/$id", it, w.dinner(80.0, isNew = false)) }
        assertEquals(-40.0, memberBalance(w))
        assertEquals(2, list(w).single().arrayField("splits").size)
    }

    @Test
    fun `nobody from outside sees or brings back what was deleted`() = runTestApp {
        val w = newWorld()
        val id = create(w, w.dinner(100.0))
        api(HttpMethod.Delete, "/expenses/$id", w.owner)
        assertTrue(api(HttpMethod.Post, "/expenses/$id/restore", w.outsider).status.value in 400..499)
        assertTrue(api(HttpMethod.Get, "/expenses/${w.groupId}/deleted", w.outsider).status.value in 400..499)
        assertEquals(0.0, memberBalance(w))
    }

    @Test
    fun `the activity says what each edit changed`() = runTestApp {
        val w = newWorld()
        val id = create(w, w.dinner(100.0))
        create(w, w.dinner(10.0, "Other"))
        api(HttpMethod.Put, "/expenses/$id", w.owner, w.dinner(80.0, "Supper", isNew = false))
        val edit = story(w, id).first()
        assertEquals("Supper", edit.field("changesSummary"))
        val changes = edit.arrayField("changes").associateBy { it.field("field") }
        assertEquals(setOf<String?>("description", "amount"), changes.keys)
        assertEquals("100.0" to "80.0", changes["amount"]!!.let { it.field("before") to it.field("after") })

        val byTheOther = Fixtures.expenseBody(null, w.memberRef, 80.0, "Supper", mapOf(w.ownerRef to 80.0)).toJson() as JsonObject
        api(HttpMethod.Put, "/expenses/$id", w.owner, JsonObject(byTheOther + ("paidById" to JsonPrimitive(w.memberRef))).toString())
        assertEquals(setOf<String?>("payer", "shares"), story(w, id).first().arrayField("changes").map { it.field("field") }.toSet())
    }
}
