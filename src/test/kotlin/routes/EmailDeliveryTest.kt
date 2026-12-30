package com.jrb.routes

import com.jrb.services.CodeMail
import com.jrb.services.EmailService
import com.jrb.services.MailDesign
import com.jrb.utils.AppLanguage
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertTrue

// Sends the two real messages that there are through the configured mail account
// to the address in TEST_MAIL_TO.
// It does nothing unless both TEST_SEND_EMAILS=true and TEST_MAIL_TO are set, so the normal test runs stay silent.
class EmailDeliveryTest {

    @Test
    fun `the mail account can send a message`() {
        val to = System.getenv("TEST_MAIL_TO")
        if (System.getenv("TEST_SEND_EMAILS") != "true" || to.isNullOrBlank()) return

        EmailService.deliveryEnabled = true
        try {
            CodeMail.entries.forEach { kind ->
                val sent = runBlocking { EmailService().send(to, MailDesign.code(kind, "482913", AppLanguage.ES)) }
                assertTrue(sent, "The message was not sent: check MAIL_SENDER, MAIL_PASSWORD and the log")
            }
        } finally {
            EmailService.deliveryEnabled = false
        }
    }
}
