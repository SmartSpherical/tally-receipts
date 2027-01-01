package app.tally.receipts.core

import java.time.LocalDate
import kotlin.math.abs

data class OcrLine(val text: String, val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val height get() = bottom - top
    val midY get() = (top + bottom) / 2
}

/** Turns recognised text into a draft expense. Runs entirely on the phone. */
object ReceiptParser {
    private val amount = Regex("(?<![\\d.,])(\\d{1,3}(?:[ ,.]\\d{3})+|\\d{1,6})\\s?([.,])\\s?(\\d{2})(?![\\d%]|[.,]\\d)")
    private fun rx(s: String) = Regex(s, RegexOption.IGNORE_CASE)
    private val subtotal = rx("sub\\s?-?\\s?t[o0]tal|before tax")
    private val total = rx("\\bt[o0]tal\\b|amount (due|paid)|balance due|amount:|\\bt[o0]tal\\s*(due|cad|usd)")
    private val strongTotal = rx("grand t[o0]tal|amount (due|paid)|balance due|t[o0]tal (due|paid|amount)")
    private val notTotal = rx("sav(ed|ings)|items?\\b|discount|points|qty|t[o0]tal tax|tax t[o0]tal|number")
    private val tax = rx("\\b(hst|gst|pst|qst|tvq|tps|vat|(sales )?tax(es)?)\\b")
    private val tip = rx("\\b(tip|gratuity|service charge)\\b")
    private val cash = rx("\\b(cash|change|tender(ed)?|rounding|auth|approved)\\b")
    private val noise = rx("^(welcome|thank|receipt|invoice|order|table|server|guest|check|tel|phone|www|http|date|time|customer copy|merchant copy|store #|cashier)|\\.(com|ca)\\b|\\b(street|st|ave|avenue|road|rd|blvd|drive|dr|hwy|suite|unit)\\b\\.?|\\b[A-Z]\\d[A-Z]\\s?\\d[A-Z]\\d\\b|\\(?\\d{3}\\)?[ -.]\\d{3}[ -.]\\d{4}")
    private val greeting = rx("\\b(welcomes?|thanks?|you|copy|receipt)\\b")
    private val months = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")

    fun rows(lines: List<OcrLine>): List<List<OcrLine>> {
        val out = mutableListOf<MutableList<OcrLine>>()
        for (l in lines.sortedBy { it.midY }) {
            val row = out.lastOrNull()
            val ref = row?.last()
            if (ref != null && abs(l.midY - ref.midY) < 0.55 * minOf(l.height, ref.height).coerceAtLeast(1)) row += l else out += mutableListOf(l)
        }
        return out.map { r -> r.sortedBy { it.left } }
    }

    private fun amounts(s: String) = amount.findAll(s).map { m ->
        (m.groupValues[1].filter { it.isDigit() } + "." + m.groupValues[3]).toDouble()
    }.toList()

    fun parse(lines: List<OcrLine>, today: LocalDate = LocalDate.now(), dayFirst: Boolean = false): Draft {
        val rows = rows(lines)
        val text = rows.map { r -> r.joinToString("  ") { it.text } }
        // A label's value is on its own row, or alone on the next one.
        fun valueAt(i: Int) = amounts(text[i]).lastOrNull()
            ?: text.getOrNull(i + 1)?.takeIf { n -> n.none { it.isLetter() } }?.let { amounts(it).lastOrNull() }

        var sub: Double? = null; var tipV: Double? = null
        val taxes = mutableListOf<Double>(); val totals = mutableListOf<Double>(); val strong = mutableListOf<Double>()
        text.forEachIndexed { i, s ->
            when {
                subtotal.containsMatchIn(s) -> if (sub == null) sub = valueAt(i)
                notTotal.containsMatchIn(s) && total.containsMatchIn(s) -> Unit
                total.containsMatchIn(s) -> valueAt(i)?.let { totals += it; if (strongTotal.containsMatchIn(s)) strong += it }
                tip.containsMatchIn(s) -> if (tipV == null && !s.contains('%')) tipV = valueAt(i) else if (tipV == null) tipV = amounts(s.replace(Regex("\\d+([.,]\\d+)?\\s?%"), "")).singleOrNull()
                tax.containsMatchIn(s) && !rx("#|number|reg").containsMatchIn(s) -> amounts(s.replace(Regex("\\d+([.,]\\d+)?\\s?%"), "")).lastOrNull()?.let { taxes += it }
            }
        }
        val best = strong.maxOrNull() ?: totals.maxOrNull()
            ?: text.filterNot { cash.containsMatchIn(it) }.flatMap { amounts(it) }.maxOrNull()
        val joined = text.joinToString("\n")
        return Draft(
            date = date(joined, today, dayFirst), merchant = merchant(rows), total = best, subtotal = sub,
            tax = taxes.takeIf { it.isNotEmpty() }?.sum()?.let { money(it).toDouble() }?.takeIf { best == null || it < best },
            tip = tipV, currency = currency(joined), payment = payment(joined),
        )
    }

    private fun merchant(rows: List<List<OcrLine>>): String {
        val candidates = rows.take(7).map { r -> r.joinToString(" ") { it.text }.trim() to r.maxOf { it.height } }
            .filter { (t, _) -> t.count { it.isLetter() } >= 3 && t.count { it.isDigit() } <= t.length / 3 && !noise.containsMatchIn(t) && amounts(t).isEmpty() }
        val (biggest, _) = candidates.withIndex().maxByOrNull { (i, c) -> c.second * (1.0 - 0.08 * i) }?.value ?: return ""
        val name = printedName(biggest, candidates.map { it.first }) ?: biggest
        return if (name == name.uppercase()) name.lowercase().split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } } else name
    }

    /** Logos are often misread ("NonNa"), so prefer a plain printed line that repeats the name, such as "Nonna Pizzeria". */
    private fun printedName(logo: String, lines: List<String>): String? {
        val words = logo.lowercase().split(' ')
        return lines.firstOrNull { l ->
            val w = l.lowercase().split(' ')
            l != logo && w.size in words.size..words.size + 2 && w.take(words.size) == words &&
                l.none { it.isDigit() } && !greeting.containsMatchIn(l)
        }
    }

    private fun date(s: String, today: LocalDate, dayFirst: Boolean): LocalDate? {
        val found = mutableListOf<LocalDate>()
        fun add(y: Int, m: Int, d: Int) {
            val date = runCatching { LocalDate.of(if (y < 100) 2000 + y else y, m, d) }.getOrNull() ?: return
            if (date <= today.plusDays(1) && date > today.minusYears(10)) found += date
        }
        Regex("\\b(20\\d{2})[-/.](\\d{1,2})[-/.](\\d{1,2})\\b").findAll(s).forEach { m -> m.groupValues.drop(1).map { it.toInt() }.let { (y, a, b) -> add(y, a, b) } }
        if (found.isEmpty()) Regex("\\b(\\d{1,2})[-/.](\\d{1,2})[-/.](20\\d{2}|\\d{2})\\b").findAll(s).forEach { m ->
            val (a, b, y) = m.groupValues.drop(1).map { it.toInt() }
            val before = found.size
            if (dayFirst) add(y, b, a) else add(y, a, b)
            if (found.size == before) { if (dayFirst) add(y, a, b) else add(y, b, a) }
        }
        val mon = months.joinToString("|")
        Regex("\\b($mon)[a-z]*\\.?\\s+(\\d{1,2})(?:st|nd|rd|th)?,?\\s*'?(20\\d{2}|\\d{2})\\b", RegexOption.IGNORE_CASE).findAll(s).forEach { m ->
            add(m.groupValues[3].toInt(), months.indexOf(m.groupValues[1].lowercase()) + 1, m.groupValues[2].toInt()) }
        Regex("\\b(\\d{1,2})[ -]($mon)[a-z]*\\.?[ ,-]+'?(20\\d{2}|\\d{2})\\b", RegexOption.IGNORE_CASE).findAll(s).forEach { m ->
            add(m.groupValues[3].toInt(), months.indexOf(m.groupValues[2].lowercase()) + 1, m.groupValues[1].toInt()) }
        return found.firstOrNull()
    }

    private fun currency(s: String): String? =
        Regex("\\b(CAD|USD|EUR|GBP|MXN|AUD|NZD|JPY|CNY|HKD|INR|PEN|CHF|KRW)\\b").find(s)?.value
            ?: when { '€' in s -> "EUR"; '£' in s -> "GBP"; '¥' in s -> "JPY"; '₹' in s -> "INR"; rx("\\bhst\\b|\\bgst\\b|\\btvq\\b").containsMatchIn(s) -> "CAD"; else -> null }

    private fun payment(s: String): String =
        rx("\\b(visa|master\\s?card|amex|american express|interac|debit|discover|apple pay|google pay|cash)\\b").find(s)?.value
            ?.lowercase()?.split(' ')?.joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } } ?: ""
}
