package com.jrb.notifications

import com.jrb.utils.AppLanguage
import com.jrb.utils.Messages
import java.text.NumberFormat
import java.util.Currency
import java.util.Locale

/** What the picture of a notification says. */
enum class NoticeKind { EXPENSE, PAYMENT, REMINDER, PERSON }

/**
 * One notification: [title] says what has happened, with its amount, and [text] what it means for whoever reads it.
 * [lines] is what it sums up, when it is about several things. [paymentId] is the payment that they can answer from the notification itself.
 */
class NoticeCard(val title: String, val text: String, val kind: NoticeKind, val lines: List<String> = emptyList(), val paymentId: String? = null)

/** Notices in words. */
object NoticeText {
    // The rest is in the app
    private const val MOST_LINES = 6

    /** What has happened in one group: a single notification that sums it up, and one more for each payment that waits for an answer. */
    fun cards(notices: List<Pair<NoticeEvent, NoticeData>>, lang: AppLanguage): List<NoticeCard> {
        val (toAnswer, rest) = notices.partition { it.first == NoticeEvent.PAYMENT_TO_CONFIRM }
        val told = rest.map { (event, data) -> card(event, data, lang) }
        return listOfNotNull(if (told.size > 1) summary(rest, told, lang) else told.singleOrNull()) + toAnswer.map { (event, data) -> card(event, data, lang) }
    }

    /** All of it in one text, for the versions of the app that only show one. */
    fun plain(cards: List<NoticeCard>): String = cards.joinToString("\n") { card -> (listOf(card.title) + card.lines.ifEmpty { listOf(card.text) }).joinToString("\n") }

    private fun summary(notices: List<Pair<NoticeEvent, NoticeData>>, told: List<NoticeCard>, lang: AppLanguage): NoticeCard {
        val lines = told.takeLast(MOST_LINES).map { it.title }
        if (notices.any { !it.first.isNewExpense }) {
            val kind = told.map { it.kind }.distinct().singleOrNull() ?: NoticeKind.EXPENSE
            return NoticeCard(Messages.get("notice_many", lang, told.size), told.last().title, kind, lines)
        }
        val share = notices.sumOf { it.second.share ?: 0.0 }
        val text = if (share > 0) Messages.get("notice_many_share", lang, money(share, notices.first().second.currency, lang)) else Messages.get("notice_not_yours", lang)
        return NoticeCard(Messages.get("notice_many_expenses", lang, told.size), text, NoticeKind.EXPENSE, lines)
    }

    private val NoticeEvent.isNewExpense get() = this == NoticeEvent.EXPENSE || this == NoticeEvent.REPEATED

    private fun card(event: NoticeEvent, data: NoticeData, lang: AppLanguage): NoticeCard {
        val amount = money(data.amount, data.currency, lang)
        fun text(key: String, vararg args: Any) = Messages.get(key, lang, *args)
        val share = data.share?.let { " " + text("notice_your_share", money(it, data.currency, lang)) }
        return when (event) {
            NoticeEvent.EXPENSE -> NoticeCard(
                text("notice_expense", data.description, amount),
                if (data.mine) text("notice_expense_mine", data.actor) else text("notice_expense_by", data.actor) + (share ?: (" " + text("notice_not_yours"))),
                NoticeKind.EXPENSE
            )
            NoticeEvent.REPEATED -> NoticeCard(
                text("notice_expense", data.description, amount),
                // One written down by the version before does not say how often
                (data.period?.let { text("notice_repeated_${it.lowercase()}") } ?: text("notice_repeated")) + if (data.mine) " " + text("notice_repeated_mine") else share.orEmpty(),
                NoticeKind.EXPENSE
            )
            NoticeEvent.REPEAT_STOPPED -> NoticeCard(text("notice_repeat_stopped", data.description), text("notice_repeat_stopped_text"), NoticeKind.EXPENSE)
            NoticeEvent.PAID -> NoticeCard(text("notice_paid", data.actor, amount), text("notice_counted"), NoticeKind.PAYMENT)
            NoticeEvent.PAYMENT_NOTED -> NoticeCard(text("notice_payment_noted", data.actor, amount), text("notice_counted"), NoticeKind.PAYMENT)
            NoticeEvent.PAYMENT_TO_CONFIRM ->
                NoticeCard(text("notice_payment_to_confirm", data.actor, amount), text("notice_payment_to_confirm_text"), NoticeKind.PAYMENT, paymentId = data.paymentId)
            NoticeEvent.PAYMENT_CONFIRMED -> NoticeCard(text("notice_payment_confirmed", data.actor, amount), text("notice_payment_confirmed_text"), NoticeKind.PAYMENT)
            NoticeEvent.PAYMENT_REFUSED -> NoticeCard(text("notice_payment_refused", data.actor, amount), text("notice_payment_refused_text"), NoticeKind.PAYMENT)
            NoticeEvent.WAIVED -> NoticeCard(text("notice_waived", data.actor, amount), text("notice_waived_text"), NoticeKind.PAYMENT)
            NoticeEvent.JOINED -> NoticeCard(text("notice_joined", data.actor), text("notice_joined_text", data.actor), NoticeKind.PERSON)
            NoticeEvent.REMINDER -> NoticeCard(text("notice_reminder", data.actor, amount), text("notice_reminder_text", data.actor), NoticeKind.REMINDER)
        }
    }

    private fun money(amount: Double, currency: String, lang: AppLanguage): String {
        val locale = if (lang == AppLanguage.ES) Locale.of("es", "ES") else Locale.US
        val unit = runCatching { Currency.getInstance(currency) }.getOrNull() ?: return "$amount $currency".trim()
        return NumberFormat.getCurrencyInstance(locale).apply { this.currency = unit }.format(amount)
    }
}
