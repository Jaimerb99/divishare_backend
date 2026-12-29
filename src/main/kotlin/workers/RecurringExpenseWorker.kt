package com.jrb.workers

import com.jrb.services.RecurringExpenseService
import com.jrb.utils.AppLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val EVERY_MS = 30 * 60_000L

class RecurringExpenseWorker(private val service: RecurringExpenseService) {
    fun start() {
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            while (true) {
                try {
                    service.addDue()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AppLogger.error("RecurringExpenseWorker", "The repeated expenses could not be looked at", e)
                }
                delay(EVERY_MS)
            }
        }
    }
}
