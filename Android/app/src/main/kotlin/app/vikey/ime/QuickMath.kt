package app.vikey.ime

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode.HALF_UP
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** A tap replaces only [typed]. A final equals sign asks to keep the calculation instead. */
data class MathAnswer(val typed: String, val text: String, val detail: String = "") {
    val replace get() = if (typed.endsWith('=')) "" else typed
}

object QuickMath {
    // Bound the work even when the field contains a pasted document. Never start inside a word or URL.
    const val LIMIT = 80
    private val expression = Regex("""(?<!\S)[0-9(][0-9., ()+*/×÷%ktrđ₫-]*=?\z""", RegexOption.IGNORE_CASE)
    private val exchange = Regex("""(?<!\S)(?:([$€]) ?([0-9.,]+)|([0-9.,]+) ?(usd|eur|euro|[$€])) ?=?\z""", RegexOption.IGNORE_CASE)
    private val dateLabel = DateTimeFormatter.ofPattern("dd/MM", Locale.ROOT)
    private val ambiguous = Regex("""[0-9]+(-[0-9]+)+|[0-9]{1,2}/[0-9]{1,2}|[12][0-9]{3}/[0-9]{1,2}|[0-9]{1,2}/[12][0-9]{3}|[0-9]+/[0-9]+/[0-9]+""")
    private val grouped = Regex("""[1-9][0-9]{0,2}([.,])[0-9]{3}(?:\1[0-9]{3})*""")

    fun find(before: String, rates: ExchangeRates? = null, today: LocalDate? = null): MathAnswer? {
        val end = before.lastOrNull()?.lowercaseChar() ?: return null
        if (end !in "0123456789krđ₫%)=$€do" || (end in "krdo" && before.takeLast(6).none { it.isDigit() })) return null
        val tail = before.takeLast(LIMIT + 1)
        val fx = exchange.find(tail)
        val match = fx ?: expression.find(tail) ?: return null
        val typed = match.value
        val previous = tail.substring(0, match.range.first).trimEnd(' ').lastOrNull()
        if (typed.length > LIMIT || (previous != null && previous in "+-*/×÷=")) return null
        if (fx != null) {
            if (rates == null || !rates.current(today ?: LocalDate.now())) return null
            val amount = number(fx.groupValues[2] + fx.groupValues[3]) ?: return null
            val currency = fx.groupValues[1] + fx.groupValues[4]
            val usd = currency == "$" || currency.equals("usd", ignoreCase = true)
            val vnd = amount.divide(if (usd) rates.usd else rates.eur, 0, HALF_UP)
            val label = (if (usd) "USD" else "EUR") + "   " + rates.date.format(dateLabel)
            return MathAnswer(typed, "≈ " + dong(vnd), label).takeIf { vnd.precision() <= 15 }
        }
        val s = typed.removeSuffix("=").trimEnd().lowercase()
        if (!typed.endsWith('=') && ambiguous.matches(s.replace(" ", ""))) return null
        val parser = Parser(s)
        val result = parser.sum() ?: return null
        if (parser.pos != s.length || (!parser.operation && !result.money)) return null
        val rounded = result.value.setScale(if (result.money) 0 else 8, HALF_UP).stripTrailingZeros()
        if (rounded.precision() - rounded.scale() > 15 || (rounded.signum() == 0 && result.value.signum() != 0)) return null
        val text = if (result.money) dong(rounded) else rounded.toPlainString().replace('.', parser.decimalMark)
        return MathAnswer(typed, text).takeUnless { text == typed }
    }

    private fun dong(n: BigDecimal) = (if (n.signum() < 0) "-" else "") +
        n.abs().toPlainString().reversed().chunked(3).joinToString(".").reversed() + "đ"

    /** A single group of three could be a decimal in the other language. Don't guess. */
    private fun number(raw: String): BigDecimal? {
        val mark = raw.indexOfLast { it == '.' || it == ',' }
        val decimal = mark >= 0 && raw.length - mark in 2..3
        val whole = if (decimal) raw.take(mark) else raw
        if (whole.isEmpty() || (whole.startsWith('0') && whole.length > 1)) return null
        val digits = if (whole.all { it.isDigit() }) whole else {
            if (!grouped.matches(whole) || (decimal && raw[mark] in whole) || (!decimal && whole.count { !it.isDigit() } < 2)) return null
            whole.filter { it.isDigit() }
        }
        if (digits.length > 15) return null
        return (if (decimal) digits + "." + raw.drop(mark + 1) else digits).toBigDecimalOrNull()
    }

    private data class Value(val value: BigDecimal, val money: Boolean = false, val percent: Boolean = false)

    private class Parser(val s: String) {
        var pos = 0
        var operation = false
        var decimalMark = '.'
        private fun spaces() { while (s.getOrNull(pos) == ' ') pos++ }

        fun sum(): Value? {
            var a = product() ?: return null
            while (pos < s.length && s[pos] in "+-") {
                operation = true
                val add = s[pos++] == '+'
                val b = product() ?: return null
                // 350k - 10% subtracts 35k. In a product 10% is simply 0.1.
                val delta = if (b.percent) a.value * b.value else b.value
                a = Value(if (add) a.value + delta else a.value - delta, a.money || b.money)
            }
            return a
        }

        private fun product(): Value? {
            var a = atom() ?: return null
            while (pos < s.length && s[pos] in "*/×÷") {
                operation = true
                val multiply = s[pos++] in "*×"
                val b = atom() ?: return null
                if (multiply) {
                    if (a.money && b.money) return null
                    a = Value(a.value * b.value, a.money || b.money)
                } else {
                    if (b.value.signum() == 0 || (b.money && !a.money)) return null
                    a = Value(a.value.divide(b.value, MathContext.DECIMAL128), a.money && !b.money)
                }
            }
            return a
        }

        private fun atom(): Value? {
            spaces()
            if (s.getOrNull(pos) == '(') {
                pos++
                val inside = sum() ?: return null
                if (s.getOrNull(pos) != ')') return null
                pos++; spaces()
                return inside
            }
            val start = pos
            while (pos < s.length && s[pos] in "0123456789.,") pos++
            val raw = s.substring(start, pos)
            var n = number(raw) ?: return null
            if (n.scale() > 0) decimalMark = raw[raw.length - n.scale() - 1]
            val suffix = pos
            when {
                s.startsWith("tr", pos) -> {
                    pos += 2; n = n.movePointRight(6)
                    if (pos < s.length && s[pos].isDigit() && raw.all { it.isDigit() }) {
                        n += s[pos++].digitToInt().toBigDecimal().movePointRight(5)
                    }
                }
                s.getOrNull(pos) == 'k' -> { pos++; n = n.movePointRight(3) }
                s.getOrNull(pos) == 'đ' || s.getOrNull(pos) == '₫' -> pos++
            }
            val money = pos != suffix
            val percent = !money && s.getOrNull(pos) == '%'
            if (percent) { pos++; n = n.movePointLeft(2) }
            spaces()
            return Value(n, money, percent)
        }
    }
}
