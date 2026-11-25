package app.lawnchair.ios.spotlight

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale
import kotlin.math.E
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt

/** A calculation or unit conversion, shown as Spotlight's Top Hit (tap to copy). */
internal class SpotlightAnswer(
    val kind: Kind,
    /** The question, small and gray: "15 × 3", "10 kilometers". */
    val expression: String,
    /** The answer, big, without the "=": "45", "6.21 miles". */
    val result: String,
    /** What tapping the card copies to the clipboard. */
    val copyText: String,
) {
    enum class Kind { CALCULATION, CONVERSION }
}

/**
 * Spotlight's calculator: a small recursive-descent parser (no eval or scripting engine) for
 * queries like "15*3", "120/4+2", "15% of 80", "80 + 15%", "2^10", "sqrt 16", "5!", "2(3+4)".
 *
 * Grammar (lowest to highest precedence):
 * ```
 * expression := term (('+' | '-') term)*            80 + 15% = 92 (percent of the left side)
 * term       := unary (('*' | '/' | "of") unary | implicit-factor)*
 * unary      := ('+' | '-') unary | power
 * power      := postfix ('^' unary)?                right-associative, -2^2 = -4
 * postfix    := primary ('%' | '!')*
 * primary    := number | '(' expression ')'? | function unary | constant
 * ```
 * Functions: sqrt (√), ln, log (base 10), abs. Constants: pi (π), e. Word operators: plus, minus,
 * times, x, "divided by", over. A missing closing parenthesis at the end is accepted, so results
 * show while typing.
 *
 * Only queries with at least one operation (and one digit) count; "42" or "pi" alone are not
 * calculations, and phone numbers like "555-1234" are left to the contacts search.
 */
internal object SpotlightCalculator {

    private const val MAX_LENGTH = 160
    private const val MAX_DEPTH = 48
    private const val MAX_FACTORIAL = 170

    /** Significant digits kept before formatting (hides binary noise like 0.1 + 0.2). */
    private const val SIGNIFICANT_DIGITS = 12
    private const val MAX_FRACTION_DIGITS = 10

    private val PHONE_LIKE = Regex("^\\+?[0-9]+(?:-[0-9]+)+$")

    fun answer(query: String, locale: Locale = Locale.getDefault()): SpotlightAnswer? {
        val text = query.trim().removeSuffix("=").trim()
        val value = evaluate(text, locale, requireOperation = true) ?: return null
        return SpotlightAnswer(
            kind = SpotlightAnswer.Kind.CALCULATION,
            expression = prettyExpression(text),
            result = formatNumber(value, MAX_FRACTION_DIGITS, grouping = true, locale = locale),
            copyText = formatNumber(value, MAX_FRACTION_DIGITS, grouping = false, locale = locale),
        )
    }

    /**
     * The value of [text], or null when it isn't a valid expression (or, with [requireOperation],
     * when it is just a number). Also used for the amount of a unit conversion ("1/2 cup").
     */
    fun evaluate(text: String, locale: Locale, requireOperation: Boolean): Double? {
        if (text.isEmpty() || text.length > MAX_LENGTH || text.none { it.isDigit() }) return null
        if (requireOperation && looksLikePhoneNumber(text)) return null
        val tokens = tokenize(text, usesDecimalComma(locale)) ?: return null
        if (tokens.isEmpty()) return null
        val parser = Parser(tokens)
        val value = parser.parse() ?: return null
        if (requireOperation && !parser.hasOperation) return null
        if (value.isNaN() || value.isInfinite()) return null
        return value
    }

    /** "555-1234", "555-123-4567", "+1-555-123-4567": a number to search for, not to subtract. */
    private fun looksLikePhoneNumber(text: String): Boolean {
        val compact = text.replace(" ", "")
        if (!PHONE_LIKE.matches(compact)) return false
        val groups = compact.removePrefix("+").split('-')
        return compact.startsWith("+") || groups.size >= 3 || (groups[0].length == 3 && groups[1].length >= 4)
    }

    private fun prettyExpression(text: String): String = text
        .replace('*', '×')
        .replace('/', '÷')
        .replace(WHITESPACE, " ")

    private val WHITESPACE = Regex("\\s+")

    // ---------------------------------------------------------------------------------------------
    // Tokens
    // ---------------------------------------------------------------------------------------------

    private sealed interface Token
    private class Num(val value: Double) : Token
    private class Op(val c: Char) : Token
    private class Word(val name: String) : Token

    private val FUNCTIONS = setOf("sqrt", "ln", "log", "abs")
    private val CONSTANTS = setOf("pi", "e")

    private fun usesDecimalComma(locale: Locale): Boolean =
        runCatching { DecimalFormatSymbols.getInstance(locale).decimalSeparator == ',' }.getOrDefault(false)

    /** Splits [text] into tokens; null when it contains anything that isn't math. */
    private fun tokenize(text: String, decimalComma: Boolean): List<Token>? {
        val out = ArrayList<Token>()
        var i = 0
        val n = text.length
        while (i < n) {
            val c = text[i]
            when {
                c.isWhitespace() -> i++

                c.isDigit() || (c == '.' && i + 1 < n && text[i + 1].isDigit()) -> {
                    val end = scanNumber(text, i, decimalComma)
                    val value = parseNumber(text.substring(i, end), decimalComma) ?: return null
                    out.add(Num(value))
                    i = end
                }

                c in "+-*/^%!()" -> {
                    out.add(Op(c))
                    i++
                }

                c == '×' || c == '·' || c == '∙' || c == '✕' -> {
                    out.add(Op('*'))
                    i++
                }

                c == '÷' || c == '∕' -> {
                    out.add(Op('/'))
                    i++
                }

                c == '−' || c == '–' -> {
                    out.add(Op('-'))
                    i++
                }

                c == '√' -> {
                    out.add(Word("sqrt"))
                    i++
                }

                c == 'π' -> {
                    out.add(Word("pi"))
                    i++
                }

                c == '²' || c == '³' -> {
                    out.add(Op('^'))
                    out.add(Num(if (c == '²') 2.0 else 3.0))
                    i++
                }

                c.isLetter() -> {
                    var end = i
                    while (end < n && text[end].isLetter()) end++
                    val word = text.substring(i, end).lowercase(Locale.ROOT)
                    i = end
                    when (word) {
                        "x", "times" -> out.add(Op('*'))
                        "plus" -> out.add(Op('+'))
                        "minus" -> out.add(Op('-'))
                        "over" -> out.add(Op('/'))
                        "divided" -> {
                            // "divided by"
                            var j = i
                            while (j < n && text[j].isWhitespace()) j++
                            if (!text.regionMatches(j, "by", 0, 2, ignoreCase = true)) return null
                            val after = j + 2
                            if (after < n && text[after].isLetter()) return null
                            out.add(Op('/'))
                            i = after
                        }
                        "of", "root" -> out.add(Word(if (word == "root") "sqrt" else word))
                        in FUNCTIONS, in CONSTANTS -> out.add(Word(word))
                        else -> return null
                    }
                }

                else -> return null
            }
        }
        return out
    }

    /** End of the number starting at [start]: digits, one decimal separator, grouping commas. */
    private fun scanNumber(text: String, start: Int, decimalComma: Boolean): Int {
        var i = start
        var seenDecimal = false
        while (i < text.length) {
            val c = text[i]
            val nextIsDigit = i + 1 < text.length && text[i + 1].isDigit()
            i += when {
                c.isDigit() -> 1
                // "1.5" (also accepted in decimal comma locales, where people type it too).
                c == '.' && !seenDecimal && nextIsDigit -> {
                    seenDecimal = true
                    1
                }
                c == ',' && decimalComma && !seenDecimal && nextIsDigit -> {
                    seenDecimal = true
                    1
                }
                // "1,000" in decimal point locales.
                c == ',' && !decimalComma && !seenDecimal && isGroupOfThree(text, i + 1) -> 1
                else -> return i
            }
        }
        return i
    }

    private fun isGroupOfThree(text: String, from: Int): Boolean {
        if (from + 3 > text.length) return false
        for (k in from until from + 3) if (!text[k].isDigit()) return false
        return from + 3 == text.length || !text[from + 3].isDigit()
    }

    private fun parseNumber(raw: String, decimalComma: Boolean): Double? {
        val normalized = if (decimalComma) raw.replace(',', '.') else raw.replace(",", "")
        return normalized.toDoubleOrNull()
    }

    // ---------------------------------------------------------------------------------------------
    // Parser
    // ---------------------------------------------------------------------------------------------

    /** Thrown (without a stack trace) to abandon a query that isn't valid math. */
    private object Invalid : RuntimeException() {
        override fun fillInStackTrace(): Throwable = this
    }

    private class Value(val value: Double, val percent: Boolean = false)

    private class Parser(private val tokens: List<Token>) {
        private var pos = 0
        private var depth = 0

        /** Whether the expression does anything (an operator or function), beyond a lone number. */
        var hasOperation = false
            private set

        fun parse(): Double? = try {
            val result = expression()
            if (pos != tokens.size) null else result.value
        } catch (e: Invalid) {
            null
        } catch (e: ArithmeticException) {
            null
        }

        private fun peek(): Token? = tokens.getOrNull(pos)

        private fun isOp(token: Token?, c: Char) = token is Op && token.c == c

        private fun enter() {
            if (++depth > MAX_DEPTH) throw Invalid
        }

        private fun exit() {
            depth--
        }

        private fun expression(): Value {
            enter()
            var left = term()
            while (true) {
                val token = peek()
                val plus = isOp(token, '+')
                if (!plus && !isOp(token, '-')) break
                pos++
                val right = term()
                hasOperation = true
                // "80 + 15%" adds 15 % of 80, like a calculator.
                val amount = if (right.percent) left.value * right.value else right.value
                left = Value(if (plus) left.value + amount else left.value - amount)
            }
            exit()
            return left
        }

        private fun term(): Value {
            var left = unary()
            while (true) {
                val token = peek()
                left = when {
                    isOp(token, '*') || isOp(token, '/') -> {
                        pos++
                        val right = unary()
                        hasOperation = true
                        if (isOp(token, '*')) Value(left.value * right.value) else Value(left.value / right.value)
                    }

                    // "15% of 80"
                    token is Word && token.name == "of" -> {
                        if (!left.percent) throw Invalid
                        pos++
                        val right = unary()
                        hasOperation = true
                        Value(left.value * right.value)
                    }

                    // "2(3 + 4)", "2pi", "3 sqrt 16"
                    isOp(token, '(') || (token is Word && token.name != "of") -> {
                        val right = unary()
                        hasOperation = true
                        Value(left.value * right.value)
                    }

                    else -> return left
                }
            }
        }

        private fun unary(): Value {
            val token = peek()
            if (isOp(token, '-') || isOp(token, '+')) {
                pos++
                enter()
                val operand = unary()
                exit()
                return if (isOp(token, '-')) Value(-operand.value, operand.percent) else operand
            }
            return power()
        }

        private fun power(): Value {
            val base = postfix()
            if (isOp(peek(), '^')) {
                pos++
                enter()
                val exponent = unary()
                exit()
                hasOperation = true
                return Value(base.value.pow(exponent.value))
            }
            return base
        }

        private fun postfix(): Value {
            var value = primary()
            while (true) {
                val token = peek()
                value = when {
                    isOp(token, '%') -> {
                        pos++
                        hasOperation = true
                        Value(value.value / 100.0, percent = true)
                    }

                    isOp(token, '!') -> {
                        pos++
                        hasOperation = true
                        Value(factorial(value.value))
                    }

                    else -> return value
                }
            }
        }

        private fun primary(): Value {
            val token = peek() ?: throw Invalid
            pos++
            return when (token) {
                is Num -> Value(token.value)

                is Op -> {
                    if (token.c != '(') throw Invalid
                    val inner = expression()
                    when {
                        isOp(peek(), ')') -> pos++
                        // "sqrt(16" while typing.
                        pos == tokens.size -> Unit
                        else -> throw Invalid
                    }
                    Value(inner.value)
                }

                is Word -> when (token.name) {
                    "pi" -> Value(PI)
                    "e" -> Value(E)
                    in FUNCTIONS -> {
                        enter()
                        val argument = unary().value
                        exit()
                        hasOperation = true
                        Value(applyFunction(token.name, argument))
                    }
                    else -> throw Invalid
                }
            }
        }

        private fun applyFunction(name: String, x: Double): Double = when (name) {
            "sqrt" -> if (x < 0) throw Invalid else sqrt(x)
            "ln" -> if (x <= 0) throw Invalid else ln(x)
            "log" -> if (x <= 0) throw Invalid else log10(x)
            "abs" -> abs(x)
            else -> throw Invalid
        }

        private fun factorial(x: Double): Double {
            if (x < 0 || x > MAX_FACTORIAL || x != floor(x)) throw Invalid
            var result = 1.0
            for (k in 2..x.toInt()) result *= k
            return result
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Formatting
    // ---------------------------------------------------------------------------------------------

    /**
     * [value] for display: 12 significant digits at most, up to [maxFraction] decimals, grouped
     * ("1,024") if [grouping], scientific notation for huge or tiny values.
     */
    fun formatNumber(value: Double, maxFraction: Int, grouping: Boolean, locale: Locale = Locale.getDefault()): String {
        if (value == 0.0 || value.isNaN() || value.isInfinite()) return "0"
        val symbols = runCatching { DecimalFormatSymbols.getInstance(locale) }.getOrElse { DecimalFormatSymbols() }
        val magnitude = abs(value)
        if (magnitude >= 1e15 || magnitude < 1e-10) {
            return DecimalFormat("0.########E0", symbols).format(value)
        }
        val rounded = BigDecimal(value)
            .round(MathContext(SIGNIFICANT_DIGITS, RoundingMode.HALF_UP))
            .setScale(maxFraction, RoundingMode.HALF_UP)
            .stripTrailingZeros()
        if (rounded.signum() == 0) return "0"
        val format = DecimalFormat(if (grouping) "#,##0" else "0", symbols).apply {
            maximumFractionDigits = maxFraction
            minimumFractionDigits = 0
            roundingMode = RoundingMode.HALF_UP
        }
        return format.format(rounded)
    }

    /** Decimals for a converted value: 2 from 1 up, about 4 significant digits below 1. */
    fun conversionFractionDigits(value: Double): Int {
        val magnitude = abs(value)
        if (magnitude >= 1.0 || magnitude == 0.0) return 2
        return (ceil(-log10(magnitude)).toInt() + 3).coerceIn(2, MAX_FRACTION_DIGITS)
    }
}
