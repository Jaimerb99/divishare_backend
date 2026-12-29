package com.jrb.services

import com.jrb.utils.AppLanguage
import com.jrb.utils.Messages

/**
 * What the browser of a phone shows after choosing the Google account. The app usually opens by itself; if not, there is
 * the button.
 */
object GooglePage {

    /** No scripts, and nothing from outside: the address of the page carried a code. */
    const val SECURITY_POLICY = "default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; frame-ancestors 'none'"

    /** [address] opens the app. Null when nobody was waiting: too late, or the page was loaded again. */
    fun back(lang: AppLanguage, address: String?): String {
        fun text(key: String) = Messages.get(key, lang).escaped()
        val title = text(if (address == null) "google_page_over_title" else "google_page_title")
        val note = text(if (address == null) "google_page_over" else "google_page_text")
        val button = address?.let { """<a href="${it.escaped()}">${text("google_page_open")}</a>""" }.orEmpty()
        return """
            <!DOCTYPE html>
            <html lang="${lang.code}">
            <head>
            <meta charset="utf-8">
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <meta name="robots" content="noindex">
            <title>$title · DiviShare</title>
            <style>
            body { margin: 0; padding: 18vh 24px 0; font: 18px/1.5 system-ui, sans-serif; text-align: center; color: #1b2b26; background: #f3faf7 }
            h1 { font-size: 26px; margin: 0 0 8px }
            a { display: inline-block; margin-top: 20px; padding: 14px 28px; border-radius: 14px; background: #1f6f5c; color: #fff; font-weight: 600; text-decoration: none }
            @media (prefers-color-scheme: dark) { body { color: #e6f2ed; background: #101a17 } }
            </style>
            </head>
            <body><h1>$title</h1><p>$note</p>$button</body>
            </html>
        """.trimIndent()
    }

    private fun String.escaped() = replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}
