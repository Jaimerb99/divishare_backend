package com.jrb.notifications

import com.jrb.support.*
import com.jrb.utils.AppLanguage
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class NoticeTextTest {
    private fun NoticeCard.said() = "$title | $text".replace('\u00a0', ' ')
    private fun one(event: NoticeEvent, data: NoticeData, lang: AppLanguage = AppLanguage.ES) = NoticeText.cards(listOf(event to data), lang).single().said()
    private val dinner = NoticeData("Ana", "Cena", 86.4, "EUR", 43.2)

    @Test
    fun `the title says what has happened and the text what it means for me`() {
        assertEquals("Cena · 86,40 € | Lo ha añadido Ana. Te tocan 43,20 €.", one(NoticeEvent.EXPENSE, dinner))
        assertEquals("Cena · 86,40 € | Lo ha añadido Ana. No entras en el reparto.", one(NoticeEvent.EXPENSE, dinner.copy(share = null)))
        assertEquals("Cena · 86,40 € | Ana ha apuntado que lo pagaste tú.", one(NoticeEvent.EXPENSE, dinner.copy(mine = true)))
        assertEquals("Cena · 86,40 € | Se ha añadido solo, como cada mes. Te tocan 43,20 €.", one(NoticeEvent.REPEATED, dinner.copy(actor = "", period = "MONTHLY")))
        assertEquals("Cena · 86,40 € | Se ha añadido solo. Te tocan 43,20 €.", one(NoticeEvent.REPEATED, dinner.copy(actor = "")))
        assertEquals("Tienes 86,40 € pendientes con Ana | Ana te lo recuerda para saldar cuentas.", one(NoticeEvent.REMINDER, dinner))
        assertEquals("You owe Ana €86.40 | Ana is reminding you so you can settle up.", one(NoticeEvent.REMINDER, dinner, AppLanguage.EN))
        assertEquals("Did Ana pay you €86.40? | Confirm it to keep the balance right.", one(NoticeEvent.PAYMENT_TO_CONFIRM, dinner, AppLanguage.EN))
    }

    @Test
    fun `every notice has its words in both languages`() {
        AppLanguage.entries.forEach { lang ->
            NoticeEvent.entries.forEach { event ->
                (listOf(null, "WEEKLY", "MONTHLY", "YEARLY")).forEach { period ->
                    listOf(true, false).forEach { mine ->
                        val said = one(event, dinner.copy(period = period, mine = mine), lang)
                        assertFalse(said.contains("notice_") || said.contains("%") || said.contains("null"), said)
                    }
                }
            }
        }
    }

    @Test
    fun `several are summed up and a payment to answer goes on its own`() {
        val payment = NoticeEvent.PAYMENT_TO_CONFIRM to NoticeData("Luis", amount = 20.0, currency = "EUR", paymentId = "p1")
        val taxi = NoticeEvent.EXPENSE to NoticeData("Ana", "100% Taxi", 20.0, "EUR", 10.0)
        val (all, answer) = NoticeText.cards(listOf(NoticeEvent.EXPENSE to dinner, payment, taxi), AppLanguage.ES)
        assertEquals("2 gastos nuevos | Te tocan 53,20 € en total.", all.said())
        assertEquals(listOf("Cena · 86,40 €", "100% Taxi · 20,00 €"), all.lines.map { it.replace('\u00a0', ' ') })
        assertEquals("p1", answer.paymentId)
        val mixed = NoticeText.cards(listOf(taxi, NoticeEvent.JOINED to NoticeData("Marta")), AppLanguage.ES).single()
        assertEquals("2 novedades | Marta se ha unido", mixed.said())
    }

    @Test
    fun `the payment of the notice is the one that can be confirmed`() = runTestApp {
        val w = newWorld()
        api(HttpMethod.Put, "/groups/${w.groupId}/payment-review", w.owner, """{"reviewsPayments":true}""")
        createExpense(w.owner, w.groupId, w.owner, listOf(w.member))
        createSettlement(w.member, w.groupId, w.member, w.owner)
        val notice = api(HttpMethod.Get, "/notifications?after=0", w.owner, lang = "es").bodyAsText().toJson().arrayField("items").single()
        val card = notice.arrayField("cards").single()
        assertEquals("PAYMENT", card.field("kind"))
        assertEquals(HttpStatusCode.NoContent, api(HttpMethod.Post, "/settlements/${card.field("paymentId")}/confirm", w.owner).status)
    }
}
