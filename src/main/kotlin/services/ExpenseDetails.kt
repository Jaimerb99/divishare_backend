package com.jrb.services

import com.jrb.models.ExpenseItem
import com.jrb.models.PayerShare
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** How the payers and the products of an expense are kept in their columns: as JSON, and null when there are none. */
object ExpenseDetails {
    private val json = Json { ignoreUnknownKeys = true }
    private val payerList = ListSerializer(PayerShare.serializer())
    private val itemList = ListSerializer(ExpenseItem.serializer())

    fun writePayers(payers: List<PayerShare>): String? = payers.ifEmpty { null }?.let { json.encodeToString(payerList, it) }
    fun readPayers(text: String?): List<PayerShare> = text?.let { json.decodeFromString(payerList, it) }.orEmpty()
    fun writeItems(items: List<ExpenseItem>): String? = items.ifEmpty { null }?.let { json.encodeToString(itemList, it) }
    fun readItems(text: String?): List<ExpenseItem> = text?.let { json.decodeFromString(itemList, it) }.orEmpty()

    /** The same payers in the same proportion for another total. The cents of the rounding go to the first one. */
    fun rescaled(payers: List<PayerShare>, total: Double): List<PayerShare> {
        val before = payers.sumOf { BalanceCalculator.toCents(it.amount) }
        val now = BalanceCalculator.toCents(total)
        if (payers.isEmpty() || before == now) return payers
        val cents = payers.map { BalanceCalculator.toCents(it.amount) * now / before }.toMutableList()
        cents[0] += now - cents.sum()
        return payers.zip(cents) { payer, own -> payer.copy(amount = own / 100.0) }.filter { it.amount > 0 }.takeIf { it.size > 1 }.orEmpty()
    }
}
