package com.jrb.services

import com.jrb.utils.AppLanguage
import com.jrb.utils.Constants
import com.jrb.utils.Messages

/** What an invitation link opens. It says nothing about the group: whoever finds the link knows no more than that it exists. */
object InvitePage {
    const val SECURITY_POLICY = "default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; frame-ancestors 'none'"

    private val CODE = Regex("[${Constants.Invitations.CODE_ALPHABET}]{${Constants.Invitations.CODE_LENGTH}}")

    /** The code as it is written, or null when it cannot be one. It ends up in the page, so nothing else goes through. */
    fun codeOf(raw: String): String? = raw.uppercase().takeIf { CODE.matches(it) }

    /** [webApp] and [store] are addresses, or null when there is none yet. */
    fun of(lang: AppLanguage, code: String, webApp: String?, store: String?): String {
        fun text(key: String) = Messages.get(key, lang)
        val web = webApp?.let { """<a class="soft" href="$it/?join=$code">${text("invite_page_web")}</a>""" }.orEmpty()
        val get = store?.let { """<p><a class="plain" href="$it">${text("invite_page_store")}</a></p>""" }.orEmpty()
        return """
            <!DOCTYPE html>
            <html lang="${lang.code}">
            <head>
            <meta charset="utf-8">
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <meta name="robots" content="noindex">
            <meta property="og:title" content="${text("invite_page_title")}">
            <meta property="og:description" content="${text("invite_page_text")}">
            <title>${text("invite_page_title")}</title>
            <style>
            body { margin: 0; padding: 14vh 24px 0; font: 18px/1.5 system-ui, sans-serif; text-align: center; color: #1b2b26; background: #f3faf7 }
            h1 { font-size: 26px; margin: 0 0 8px }
            a { display: block; max-width: 320px; margin: 14px auto 0; padding: 14px 20px; border-radius: 14px; background: #1f6f5c; color: #fff; font-weight: 600; text-decoration: none }
            a.soft { background: #d4f5e6; color: #0f5135 }
            a.plain { background: none; color: inherit; text-decoration: underline; font-weight: 400 }
            b { display: block; margin-top: 4px; font-size: 26px; letter-spacing: 3px }
            .code { margin-top: 32px }
            @media (prefers-color-scheme: dark) { body { color: #e6f2ed; background: #101a17 } }
            </style>
            </head>
            <body>
            <h1>${text("invite_page_title")}</h1>
            <p>${text("invite_page_text")}</p>
            <a href="divishare://join/$code">${text("invite_page_app")}</a>
            $web
            <p class="code">${text("invite_page_code")}<b>$code</b></p>
            $get
            </body>
            </html>
        """.trimIndent()
    }
}
