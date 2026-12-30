package com.jrb.services

import com.jrb.utils.AppConfig
import com.jrb.utils.AppLanguage
import com.jrb.utils.Constants
import com.jrb.utils.Messages

/** An email. [text] is for whoever does not see [html], and for the log while developing. [images] are files of resources/mail that travel inside. */
class Mail(val subject: String, val text: String, val html: String, val images: List<String>)

enum class CodeMail { VERIFY, RECOVER }

/**
 * What the emails look like: tables and styles in each piece, because the programs that read emails understand little more. What moves is a
 * GIF that plays once. The images go inside the email, so they are seen without asking anybody for them.
 */
object MailDesign {
    private const val SANS = "font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,Helvetica,Arial,sans-serif;"
    private const val PAPER = "#f3faf7"
    private const val INK = "#1b2b26"
    private const val SOFT = "#52675f"
    private const val DEEP = "#0e4b40"
    private const val BUTTON = "#1f6f5c"
    private const val LINE = "#52c7a4"
    private const val CONTACT = "divishareapp@gmail.com"
    private const val LOGO = "logo.png"

    fun code(kind: CodeMail, code: String, lang: AppLanguage): Mail {
        val name = kind.name.lowercase()
        val minutes = Constants.Security.PIN_TTL_MS / 60_000
        fun text(key: String, vararg args: Any) = Messages.get("mail_$key", lang, *args)
        val title = text("${name}_title")
        val lead = text("${name}_lead")
        val time = text("code_time", minutes)
        val notYou = text("${name}_not_you")
        val plain = listOf(title, lead, code, time, notYou, "DiviShare · ${AppConfig.publicUrl}").joinToString("\n\n")
        val html = """
            <!DOCTYPE html>
            <html lang="${lang.code}">
            <head>
            <meta charset="utf-8">
            <meta name="viewport" content="width=device-width,initial-scale=1">
            <meta name="color-scheme" content="light">
            <meta name="supported-color-schemes" content="light">
            <title>$title</title>
            </head>
            <body style="margin:0;padding:0;background:$PAPER;">
            <div style="display:none;max-height:0;overflow:hidden;">$time</div>
            <table role="presentation" width="100%" cellpadding="0" cellspacing="0" border="0" bgcolor="$PAPER"><tr><td align="center" style="padding:24px 12px 36px;">
            <table role="presentation" width="100%" cellpadding="0" cellspacing="0" border="0" style="max-width:520px;">
            <tr><td align="center" style="padding:0 0 18px;"><table role="presentation" cellpadding="0" cellspacing="0" border="0"><tr>
            <td valign="middle" style="font-size:0;line-height:0;padding-right:10px;"><img src="cid:$LOGO" width="34" height="34" alt="" style="display:block;border:0;"></td>
            <td valign="middle" style="${SANS}font-size:22px;font-weight:800;letter-spacing:-.01em;color:$DEEP;">DiviShare</td>
            </tr></table></td></tr>
            <tr><td bgcolor="#ffffff" style="background:#ffffff;border-radius:24px;">
            <table role="presentation" width="100%" cellpadding="0" cellspacing="0" border="0">
            <tr><td style="font-size:0;line-height:0;"><img src="cid:$name.gif" width="520" alt="" style="display:block;width:100%;height:auto;border:0;border-radius:24px 24px 0 0;"></td></tr>
            <tr><td align="center" style="${SANS}font-size:26px;line-height:1.2;font-weight:800;letter-spacing:-.01em;color:$INK;padding:28px 24px 0;">$title</td></tr>
            <tr><td align="center" style="${SANS}font-size:17px;line-height:1.5;color:$INK;padding:10px 28px 0;">$lead</td></tr>
            <tr><td align="center" style="padding:24px 16px 0;">
            <table role="presentation" cellpadding="0" cellspacing="0" border="0" bgcolor="$PAPER" style="background:$PAPER;border:2px dashed $LINE;border-radius:18px;border-collapse:separate;">
            <tr><td align="center" style="${SANS}font-size:14px;line-height:1.3;color:$SOFT;padding:16px 26px 0;">${text("code_label")}</td></tr>
            <tr><td align="center" style="${SANS}font-size:42px;line-height:1.2;font-weight:800;color:$DEEP;letter-spacing:7px;padding:4px 19px 16px 26px;white-space:nowrap;">$code</td></tr>
            </table></td></tr>
            <tr><td align="center" style="padding:16px 24px 0;"><table role="presentation" cellpadding="0" cellspacing="0" border="0"><tr><td align="center" bgcolor="$BUTTON" style="background:$BUTTON;border-radius:14px;">
            <a href="${AppConfig.publicUrl}${CopyPage.PATH}?lang=${lang.code}#$code" style="${SANS}display:inline-block;padding:14px 30px;font-size:17px;line-height:22px;font-weight:700;color:#ffffff;text-decoration:none;">${text("copy")}</a>
            </td></tr></table></td></tr>
            <tr><td align="center" style="${SANS}font-size:15px;line-height:1.5;color:$INK;padding:16px 28px 0;">$time</td></tr>
            <tr><td align="center" style="${SANS}font-size:15px;line-height:1.5;color:$SOFT;padding:14px 28px 32px;">$notYou</td></tr>
            </table></td></tr>
            <tr><td align="center" style="${SANS}font-size:13px;line-height:1.6;color:$SOFT;padding:20px 24px 0;">${text("foot")}<br>
            <a href="${AppConfig.publicUrl}/legal/privacidad" style="color:$SOFT;">${text("privacy")}</a> &nbsp;·&nbsp; <a href="mailto:$CONTACT" style="color:$SOFT;">$CONTACT</a></td></tr>
            </table></td></tr></table>
            </body>
            </html>
        """.trimIndent()
        return Mail(text("${name}_subject", code), plain, html, listOf(LOGO, "$name.gif"))
    }
}
