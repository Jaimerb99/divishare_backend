package com.jrb.notifications

import com.jrb.utils.AppLanguage
import com.jrb.utils.Messages
import java.text.NumberFormat
import java.util.Currency
import java.util.Locale

/** Notices in words. */
object NoticeText {
    // From here on they are counted instead of told one by one
    private const val MOST_LINES = 3

    /** The body of what has happened in one group. */
    fun of(notices: List<Pair<NoticeEvent, NoticeData>>, lang: AppLanguage): String {
        if (notices.size <= MOST_LINES) return notices.joinToString("\n") { (event, data) -> line(event, data, lang) }
        // What is about money of theirs is always said; the rest is counted
        val personal = notices.filter { it.first != NoticeEvent.EXPENSE && it.first != NoticeEvent.REPEATED }.takeLast(MOST_LINES - 1)
        val others = notices.size - personal.size
        return (personal.map { (event, data) -> line(event, data, lang) } + Messages.get("notice_many", lang, others)).joinToString("\n")
    }

    private fun line(event: NoticeEvent, data: NoticeData, lang: AppLanguage): String {
        val amount = money(data.amount, data.currency, lang)
        return when (event) {
            NoticeEvent.EXPENSE -> Messages.get("notice_expense", lang, data.actor, data.description, amount) + ending(data, lang)
            NoticeEvent.REPEATED -> Messages.get("notice_repeated", lang, data.description, amount) + ending(data, lang)
            NoticeEvent.REPEAT_STOPPED -> Messages.get("notice_repeat_stopped", lang, data.description)
            NoticeEvent.PAID -> Messages.get("notice_paid", lang, data.actor, amount)
            NoticeEvent.PAYMENT_NOTED -> Messages.get("notice_payment_noted", lang, data.actor, amount)
            NoticeEvent.PAYMENT_TO_CONFIRM -> Messages.get("notice_payment_to_confirm", lang, data.actor, amount)
            NoticeEvent.PAYMENT_CONFIRMED -> Messages.get("notice_payment_confirmed", lang, data.actor, amount)
            NoticeEvent.PAYMENT_REFUSED -> Messages.get("notice_payment_refused", lang, data.actor, amount)
            NoticeEvent.WAIVED -> Messages.get("notice_waived", lang, data.actor, amount)
            NoticeEvent.JOINED -> Messages.get("notice_joined", lang, data.actor)
            NoticeEvent.REMINDER -> Messages.get("notice_reminder", lang, data.actor, amount)
        }
    }

    private fun ending(data: NoticeData, lang: AppLanguage): String = when {
        data.mine -> " " + Messages.get("notice_you_paid", lang)
        data.share != null -> " " + Messages.get("notice_your_share", lang, money(data.share, data.currency, lang))
        else -> ""
    }

    private fun money(amount: Double, currency: String, lang: AppLanguage): String {
        val locale = if (lang == AppLanguage.ES) Locale.of("es", "ES") else Locale.US
        val unit = runCatching { Currency.getInstance(currency) }.getOrNull() ?: return "$amount $currency".trim()
        return NumberFormat.getCurrencyInstance(locale).apply { this.currency = unit }.format(amount)
    }
}
