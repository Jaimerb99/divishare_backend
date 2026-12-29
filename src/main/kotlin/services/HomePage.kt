package com.jrb.services

import com.jrb.utils.AppLanguage
import com.jrb.utils.Messages

/** What the address of the server shows in a browser: what the app is, where to get it and the legal pages. Google asks for it. */
object HomePage {
    /** [webApp] and [store] are addresses, or null when there is none yet. */
    fun of(lang: AppLanguage, webApp: String?, store: String?): String {
        fun text(key: String) = Messages.get(key, lang)
        val web = webApp?.let { """<a class="go" href="$it">${text("home_page_web")}</a>""" }.orEmpty()
        val get = store?.let { """<a class="go soft" href="$it">${text("home_page_store")}</a>""" }.orEmpty()
        val points = (1..5).joinToString("\n") { "<li>${text("home_page_point_$it")}</li>" }
        return """
            <!DOCTYPE html>
            <html lang="${lang.code}">
            <head>
            <meta charset="utf-8">
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <meta name="description" content="${text("home_page_text")}">
            <title>DiviShare</title>
            <style>
            body { margin: 0; font: 18px/1.6 system-ui, sans-serif; color: #1b2b26; background: #f3faf7 }
            main { max-width: 620px; margin: 0 auto; padding: 12vh 24px 64px }
            h1 { font-size: 40px; line-height: 1.15; margin: 0 0 12px; color: #0e4b40 }
            ul { padding-left: 22px; margin: 28px 0 }
            li { margin: 8px 0 }
            a { color: #14705b }
            a.go { display: inline-block; margin: 0 10px 10px 0; padding: 14px 22px; border-radius: 14px; background: #1f6f5c; color: #fff; font-weight: 600; text-decoration: none }
            a.soft { background: #d4f5e6; color: #0f5135 }
            footer { margin-top: 48px; font-size: 15px }
            footer a { display: inline-block; margin-right: 18px; padding: 6px 0 }
            @media (prefers-color-scheme: dark) { body { color: #e6f2ed; background: #101a17 } h1, footer a { color: #8fe0c4 } }
            </style>
            </head>
            <body>
            <main>
            <h1>DiviShare</h1>
            <p>${text("home_page_text")}</p>
            <ul>
            $points
            </ul>
            $web
            $get
            <p>${text("home_page_google")}</p>
            <footer>
            <a href="/legal/privacidad">${text("home_page_privacy")}</a>
            <a href="/legal/terminos">${text("home_page_terms")}</a>
            <a href="/legal/eliminar-cuenta">${text("home_page_delete")}</a>
            <a href="mailto:divishareapp@gmail.com">divishareapp@gmail.com</a>
            </footer>
            </main>
            </body>
            </html>
        """.trimIndent()
    }
}
