package com.jrb.services

import com.jrb.support.api
import com.jrb.support.runTestApp
import com.jrb.utils.AppLanguage
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.Base64
import java.util.Properties
import jakarta.mail.BodyPart
import jakarta.mail.Session
import jakarta.mail.internet.MimeMessage
import jakarta.mail.internet.MimeMultipart
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MailDesignTest {
    private fun MimeMultipart.parts(): List<BodyPart> = (0 until count).map(::getBodyPart)

    @Test
    fun `every email says the code and has all its words`() {
        AppLanguage.entries.forEach { lang ->
            CodeMail.entries.forEach { kind ->
                val mail = MailDesign.code(kind, "482913", lang)
                listOf(mail.html, mail.text).forEach { assertContains(it, "482913"); assertContains(it, "15 min"); assertFalse(it.contains("mail_"), it) }
                assertFalse(mail.subject.contains("mail_") || mail.subject.contains('%'))
                // The one of the password does not show it in the list of emails nor in the notification of the phone
                assertEquals(kind == CodeMail.VERIFY, mail.subject.contains("482913"))
                assertFalse(mail.html.substringBefore("<table").contains("482913"))
            }
        }
    }

    @Test
    fun `it arrives with a text for who cannot see it and its images inside`() {
        val mail = MailDesign.code(CodeMail.RECOVER, "482913", AppLanguage.ES)
        val session = Session.getInstance(Properties())
        val bytes = ByteArrayOutputStream().also { out ->
            with(EmailService()) { MimeMessage(session).apply { write(mail); saveChanges() }.writeTo(out) }
        }.toByteArray()
        val (plain, drawn) = (MimeMessage(session, ByteArrayInputStream(bytes)).content as MimeMultipart).parts()
        assertContains(plain.content as String, "contraseña")
        val pieces = (drawn.content as MimeMultipart).parts()
        assertContains(pieces.first().content as String, "contraseña nueva")
        val used = Regex("cid:([a-z.]+)").findAll(mail.html).map { "<${it.groupValues[1]}>" }.toSet()
        assertEquals(used, pieces.drop(1).map { it.getHeader("Content-ID").single() }.toSet())
        // Gmail cuts the text of an email at 102 KB, and a heavy one takes long to arrive
        assertTrue(mail.html.length < 20_000 && bytes.size < 200_000, "${mail.html.length} ${bytes.size}")
    }

    @Test
    fun `the page that copies the code never gets it`() = runTestApp {
        assertContains(MailDesign.code(CodeMail.VERIFY, "482913", AppLanguage.EN).html, "/copy?lang=en#482913\"")
        val page = api(HttpMethod.Get, "/copy?lang=es", lang = "en")
        assertContains(page.bodyAsText(), "Copiar código")
        assertFalse(page.bodyAsText().contains("copy_page_"))
        // Only its own script runs
        val script = page.bodyAsText().substringAfter("<script>").substringBefore("</script>")
        val hash = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(script.toByteArray()))
        assertContains(page.headers["Content-Security-Policy"].orEmpty(), "script-src 'sha256-$hash'")
    }
}
