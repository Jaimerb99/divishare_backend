package com.jrb.routes

import com.jrb.services.EmailService
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertTrue

// Sends ONE real message through the configured mail account, to the address in TEST_MAIL_TO.
// It does nothing unless both TEST_SEND_EMAILS=true and TEST_MAIL_TO are set, so the normal test runs stay silent.
class EmailDeliveryTest {

    @Test
    fun `the mail account can send a message`() {
        val to = System.getenv("TEST_MAIL_TO")
        if (System.getenv("TEST_SEND_EMAILS") != "true" || to.isNullOrBlank()) return

        EmailService.deliveryEnabled = true
        try {
            val sent = runBlocking { EmailService().sendEmail(to, "DiviShare test", "The mail service works.") }
            assertTrue(sent, "The message was not sent: check MAIL_SENDER, MAIL_PASSWORD and the log")
        } finally {
            EmailService.deliveryEnabled = false
        }
    }
}
