package app.lawnchair.ios.notifications

import java.util.Locale

/**
 * Finds a one-time verification code ("Your code is 482913", "G-482913 is your Google
 * verification code") in a notification's text, so Orchard can offer to copy it.
 *
 * Only text that says it is a code counts: a keyword like "code", "OTP" or "verification" has to
 * appear, and phone numbers, amounts, dates and times are skipped. Everything runs on the phone;
 * nothing is stored.
 */
object VerificationCodes {

    private val KEYWORDS = listOf(
        "code", "otp", "passcode", "pass code", "verification", "verify", "one-time", "one time",
        "2fa", "two-factor", "two factor", "security code", "login", "log in", "sign in", "sign-in",
        "pin", "token", "authentication", "confirm",
        // A few common languages, as written in SMS from banks and services.
        "código", "codigo", "kode", "kod", "verifizierung", "bestätigung", "vérification",
        "verificación", "verifica", "验证码", "認証", "인증",
    )

    /** A code: 4 to 8 digits (also written "482 913" or "482-913"), or a prefix like "G-482913". */
    private val CANDIDATE = Regex(
        "(?<![\\p{L}\\p{N}.,:/+\$€£¥#-])" +
            "(?:[A-Z]{1,3}-)?" +
            "(\\d{3,4}[ -]\\d{3,4}|\\d{4,8}|(?=[A-Z0-9]*\\d)(?=[A-Z0-9]*[A-Z])[A-Z0-9]{6,8})" +
            "(?![\\p{L}\\p{N}%]|[.,:/]\\d)",
    )

    /** Words just before a number that make it something other than a code. */
    private val NOT_A_CODE_BEFORE = Regex(
        "(?i)(\\$|€|£|¥|usd|aud|eur|gbp|rs\\.?|amount|total|balance|paid|price|order|invoice|ref(erence)?|" +
            "account|acct|a/c|card|ending|ending in|ext\\.?|phone|tel\\.?|call|flight|room|no\\.|#)\\s*$",
    )

    /** Finds the code in [texts] (title, text, big text...), or null when there is none. */
    @JvmStatic
    fun find(vararg texts: CharSequence?): String? {
        val joined = texts.filterNotNull().map { it.toString() }.filter { it.isNotBlank() }.distinct().joinToString("\n")
        if (joined.length < 4 || joined.length > 1200) return null
        val lower = joined.lowercase(Locale.ROOT)
        if (KEYWORDS.none { lower.contains(it) }) return null
        var best: String? = null
        var bestScore = Int.MIN_VALUE
        for (match in CANDIDATE.findAll(joined)) {
            val raw = match.groupValues[1]
            val code = raw.replace(" ", "").replace("-", "")
            if (code.length < 4 || code.length > 8) continue
            if (code.all { it.isDigit() } && looksLikeYearOrTime(joined, match.range, code)) continue
            val before = joined.substring(0, match.range.first).takeLast(16)
            if (NOT_A_CODE_BEFORE.containsMatchIn(before)) continue
            val score = score(lower, match.range, code)
            if (score > bestScore) {
                bestScore = score
                best = code
            }
        }
        return best
    }

    /** Closer to a keyword and digits-only scores higher; 6 digits is the most usual length. */
    private fun score(lower: String, range: IntRange, code: String): Int {
        var distance = Int.MAX_VALUE
        for (word in KEYWORDS) {
            var at = lower.indexOf(word)
            while (at >= 0) {
                val d = if (at > range.last) at - range.last else range.first - (at + word.length)
                distance = minOf(distance, maxOf(d, 0))
                at = lower.indexOf(word, at + 1)
            }
        }
        var score = -minOf(distance, 200)
        if (code.all { it.isDigit() }) score += 30
        if (code.length == 6) score += 10
        return score
    }

    private fun looksLikeYearOrTime(text: String, range: IntRange, code: String): Boolean {
        if (code.length == 4) {
            val n = code.toInt()
            // A year next to a month or a date, like "1 Dec 2026".
            if (n in 1990..2099) {
                val around = text.substring(maxOf(0, range.first - 12), minOf(text.length, range.last + 4)).lowercase(Locale.ROOT)
                if (MONTHS.any { around.contains(it) } || around.contains('/')) return true
            }
        }
        return false
    }

    private val MONTHS = listOf(
        "jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec",
    )
}
