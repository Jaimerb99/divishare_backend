package com.jrb.services

import com.jrb.utils.AppConfig
import com.jrb.utils.AppLogger
import com.jrb.utils.Constants
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Properties
import jakarta.activation.DataHandler
import jakarta.mail.Authenticator
import jakarta.mail.Message
import jakarta.mail.Part
import jakarta.mail.PasswordAuthentication
import jakarta.mail.Session
import jakarta.mail.Transport
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeBodyPart
import jakarta.mail.internet.MimeMessage
import jakarta.mail.internet.MimeMultipart
import jakarta.mail.util.ByteArrayDataSource

class EmailService {

    companion object {
        // Switched off by the tests, so running them never sends a real message from the mail account
        @Volatile
        var deliveryEnabled: Boolean = true
    }

    /** The text and, for whoever can see it, the drawn one, with its images inside. */
    internal fun MimeMessage.write(mail: Mail) {
        val drawn = MimeMultipart("related")
        drawn.addBodyPart(MimeBodyPart().apply { setText(mail.html, Charsets.UTF_8.name(), "html") })
        mail.images.forEach { name ->
            val bytes = checkNotNull(EmailService::class.java.getResourceAsStream("/mail/$name")) { "Missing image: $name" }.use { it.readBytes() }
            drawn.addBodyPart(MimeBodyPart().apply {
                dataHandler = DataHandler(ByteArrayDataSource(bytes, "image/${name.substringAfterLast('.')}"))
                fileName = name
                contentID = "<$name>"
                disposition = Part.INLINE
            })
        }
        // The last one is the one preferred
        setContent(MimeMultipart("alternative").apply {
            addBodyPart(MimeBodyPart().apply { setText(mail.text, Charsets.UTF_8.name()) })
            addBodyPart(MimeBodyPart().apply { setContent(drawn) })
        })
    }

    private val tag = Constants.Logging.EMAIL_SERVICE_TAG

    /** False while developing without a mail account (the message goes to the log) and in the tests. */
    val isConfigured: Boolean get() = deliveryEnabled && AppConfig.mailSender.isNotBlank()

    suspend fun send(toEmail: String, mail: Mail): Boolean {
        if (!isConfigured) {
            // Only outside production the body (it carries the code) goes to the log so development works without a mail account
            val message = if (AppConfig.isProduction) {
                Constants.Logging.LogMessages.EMAIL_NOT_CONFIGURED_HIDDEN.format(toEmail, mail.subject)
            } else {
                Constants.Logging.LogMessages.EMAIL_NOT_CONFIGURED.format(toEmail, mail.subject, mail.text)
            }
            AppLogger.warn(tag, message)
            return false
        }
        return withContext(Dispatchers.IO) {
            try {
                val props = Properties().apply {
                    put(Constants.Email.SMTP_AUTH_KEY, Constants.Email.TRUE_VALUE)
                    put(Constants.Email.SMTP_STARTTLS_KEY, Constants.Email.TRUE_VALUE)
                    put(Constants.Email.SMTP_STARTTLS_REQUIRED_KEY, Constants.Email.TRUE_VALUE)
                    Constants.Email.SMTP_TIMEOUT_KEYS.forEach { put(it, Constants.Email.SMTP_TIMEOUT_MS) }
                    put(Constants.Email.SMTP_HOST_KEY, AppConfig.mailHost)
                    put(Constants.Email.SMTP_PORT_KEY, AppConfig.mailPort)
                }

                val session = Session.getInstance(props, object : Authenticator() {
                    override fun getPasswordAuthentication(): PasswordAuthentication {
                        return PasswordAuthentication(AppConfig.mailSender, AppConfig.mailPassword)
                    }
                })

                val message = MimeMessage(session).apply {
                    setFrom(InternetAddress(AppConfig.mailSender, "DiviShare", Charsets.UTF_8.name()))
                    setRecipients(Message.RecipientType.TO, InternetAddress.parse(toEmail))
                    setSubject(mail.subject, Charsets.UTF_8.name())
                    write(mail)
                }

                Transport.send(message)
                AppLogger.info(tag, Constants.Logging.LogMessages.EMAIL_SENT_SUCCESS.format(toEmail))
                true
            } catch (e: Exception) {
                AppLogger.error(tag, Constants.Logging.LogMessages.EMAIL_SENT_ERROR.format(toEmail), e)
                false
            }
        }
    }
}