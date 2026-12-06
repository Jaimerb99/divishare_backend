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

    private val tag = Constants.Logging.EMAIL_SERVICE_TAG

    suspend fun sendEmail(toEmail: String, subject: String, body: String): Boolean {
        if (AppConfig.mailSender.isBlank()) {
            // Development without a mail account: the message goes to the log so the code can still be read
            AppLogger.warn(tag, Constants.Logging.LogMessages.EMAIL_NOT_CONFIGURED.format(toEmail, subject, body))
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