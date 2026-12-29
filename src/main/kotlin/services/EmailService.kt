package com.jrb.services

import com.jrb.utils.AppConfig
import com.jrb.utils.AppLogger
import com.jrb.utils.Constants
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Properties
import javax.mail.Authenticator
import javax.mail.Message
import javax.mail.PasswordAuthentication
import javax.mail.Session
import javax.mail.Transport
import javax.mail.internet.InternetAddress
import javax.mail.internet.MimeMessage

class EmailService {

    companion object {
        // Switched off by the tests, so running them never sends a real message from the mail account
        @Volatile
        var deliveryEnabled: Boolean = true
    }

    private val tag = Constants.Logging.EMAIL_SERVICE_TAG

    /** False while developing without a mail account (the message goes to the log) and in the tests. */
    val isConfigured: Boolean get() = deliveryEnabled && AppConfig.mailSender.isNotBlank()

    suspend fun sendEmail(toEmail: String, subject: String, body: String): Boolean {
        if (!isConfigured) {
            // Only outside production the body (it carries the code) goes to the log so development works without a mail account
            val message = if (AppConfig.isProduction) {
                Constants.Logging.LogMessages.EMAIL_NOT_CONFIGURED_HIDDEN.format(toEmail, subject)
            } else {
                Constants.Logging.LogMessages.EMAIL_NOT_CONFIGURED.format(toEmail, subject, body)
            }
            AppLogger.warn(tag, message)
            return false
        }
        return withContext(Dispatchers.IO) {
            try {
                val props = Properties().apply {
                    put(Constants.Email.SMTP_AUTH_KEY, Constants.Email.TRUE_VALUE)
                    put(Constants.Email.SMTP_STARTTLS_KEY, Constants.Email.TRUE_VALUE)
                    put(Constants.Email.SMTP_HOST_KEY, AppConfig.mailHost)
                    put(Constants.Email.SMTP_PORT_KEY, AppConfig.mailPort)
                }

                val session = Session.getInstance(props, object : Authenticator() {
                    override fun getPasswordAuthentication(): PasswordAuthentication {
                        return PasswordAuthentication(AppConfig.mailSender, AppConfig.mailPassword)
                    }
                })

                val message = MimeMessage(session).apply {
                    setFrom(InternetAddress(AppConfig.mailSender))
                    setRecipients(Message.RecipientType.TO, InternetAddress.parse(toEmail))
                    this.subject = subject
                    setText(body)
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