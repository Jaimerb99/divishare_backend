package com.jrb.services

import com.jrb.utils.AppLanguage
import com.jrb.utils.Messages
import java.security.MessageDigest
import java.util.Base64

/**
 * What the button of the emails opens, because no email can write in the clipboard. The code comes after the #, that the browser keeps for
 * itself: this server never sees it. Some browsers copy it on their own and others want a tap first.
 */
object CopyPage {
    const val PATH = "/copy"

    private val SCRIPT = """
        const code = location.hash.slice(1), button = document.querySelector("button"), said = document.querySelector("[aria-live]");
        history.replaceState(null, "", location.pathname + location.search);
        if (/^[0-9]{4,8}$/.test(code)) {
            document.querySelector("b").textContent = code;
            const copy = async (isTap) => {
                try { await navigator.clipboard.writeText(code); }
                catch (error) {
                    if (!isTap) return;
                    const range = document.createRange();
                    range.selectNodeContents(document.querySelector("b"));
                    getSelection().removeAllRanges();
                    getSelection().addRange(range);
                    if (!document.execCommand("copy")) return;
                }
                button.textContent = button.dataset.done;
                button.className = "done";
                said.textContent = said.dataset.done;
            };
            button.onclick = () => copy(true);
            copy(false);
        } else {
            document.querySelector("main").className = "empty";
        }
    """.trimIndent()

    val SECURITY_POLICY = "default-src 'none'; style-src 'unsafe-inline'; script-src 'sha256-" +
        Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(SCRIPT.toByteArray())) + "'; base-uri 'none'; frame-ancestors 'none'"

    fun of(lang: AppLanguage): String {
        fun text(key: String) = Messages.get("copy_page_$key", lang)
        return """
<!DOCTYPE html>
<html lang="${lang.code}">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="robots" content="noindex">
<title>DiviShare</title>
<style>
body { margin: 0; padding: 14vh 20px 40px; font: 18px/1.5 system-ui, sans-serif; text-align: center; color: #1b2b26; background: #f3faf7 }
h1 { font-size: 26px; margin: 0 0 20px }
b { display: inline-block; padding: 14px 20px 14px 28px; border: 2px dashed #52c7a4; border-radius: 18px; background: #fff; color: #0e4b40; font-size: 42px; line-height: 1.2; letter-spacing: 7px }
button { display: block; width: 100%; max-width: 320px; margin: 22px auto 0; padding: 17px 20px; border: 0; border-radius: 16px; background: #1f6f5c; color: #fff; font: inherit; font-weight: 700; cursor: pointer }
button.done { background: #d4f5e6; color: #0f5135 }
p { min-height: 3em; max-width: 340px; margin: 18px auto 0 }
.none, .empty :not(.none) { display: none }
.empty .none { display: block }
@media (prefers-color-scheme: dark) { body { color: #e6f2ed; background: #101a17 } }
</style>
</head>
<body>
<main>
<h1>${text("title")}</h1>
<b></b>
<button type="button" data-done="${text("done")}">${text("button")}</button>
<p aria-live="polite" data-done="${text("next")}"></p>
<p class="none">${text("none")}</p>
</main>
<script>$SCRIPT</script>
</body>
</html>
""".trimStart()
    }
}
