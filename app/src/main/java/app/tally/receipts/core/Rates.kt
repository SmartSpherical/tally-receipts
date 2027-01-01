package app.tally.receipts.core

import kotlin.math.abs
import kotlin.math.ln

/** Rates typed into Tally. They only mean something against the currency they were set for. */
data class OwnRates(val base: String, val rates: Map<String, Double>)

/** What one unit of each currency is worth in [base]. Rates set in Tally win over the sheet's. */
data class Rates(val base: String?, val sheet: Map<String, Double>, val own: Map<String, Double>,
    /** True when the sheet's rates had to be turned round, as they were per one unit of the main currency. */
    val turned: Boolean = false,
) {
    private val ours by lazy { own.mapKeys { Money.canon(it.key) } }
    private val theirs by lazy { sheet.mapKeys { Money.canon(it.key) } }

    /** An entry without a currency is taken to be in the main one. */
    fun of(code: String?): Double? = if (isBase(code)) 1.0 else ownOf(code!!) ?: sheetOf(code)
    fun isBase(code: String?) = code == null || code == base || (base != null && Money.canon(base).let { b -> Money.canon(code) == b || Money.covers(code, b) })
    fun ownOf(code: String) = look(ours, code)
    fun sheetOf(code: String) = look(theirs, code)
    /** A plain "$" means the only kind of dollar there's a rate for. */
    private fun look(all: Map<String, Double>, code: String) = all[Money.canon(code)] ?: all.entries.singleOrNull { Money.covers(code, it.key) }?.value
    fun value(e: Entry): Double? = e.total?.let { t -> of(e.currency)?.let { it * t } }

    companion object {
        /** [used] has the currency of every entry that gives one. [grid] is the tab with the entries, which may keep rates of its own. */
        fun find(others: List<Grid>, used: List<String>, own: OwnRates?, grid: Grid? = null, schema: Schema? = null): Rates {
            val codes = used.mapTo(linkedSetOf()) { Money.display(it) }; val wanted = codes.map(Money::canon).toSet()
            fun reach(q: Quotes.Found) = wanted.count { w -> w == Money.canon(q.base) || q.rates.keys.any { Money.canon(it) == w } || Money.covers(w, q.base) }
            val beside = if (grid != null && schema != null) schema.beside(grid, 320) else null
            val best = (listOfNotNull(beside) + others).mapNotNull { Quotes.find(it, codes) }.maxByOrNull(::reach)
            // Without a list of rates, the entries may show what they come to in the main currency.
            val shown = if (grid != null && schema != null && (best == null || reach(best) < wanted.size)) schema.impliedRates(grid) else null
            val base = best?.base ?: shown?.first ?: schema?.extra?.base ?: own?.base ?: used.map(Money::display).groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
            val sheet = (if (shown != null && Money.canon(shown.first) == Money.canon(base!!)) shown.second else emptyMap()) + (best?.rates ?: emptyMap())
            return Rates(base, sheet, own?.takeIf { base != null && Money.canon(it.base) == Money.canon(base) }?.rates.orEmpty(), best?.turned == true)
        }

        /** Rates can have many decimals, so unlike prices a lone comma or dot is always the decimal point. */
        fun parse(s: String): Double? = s.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 }
        fun plain(d: Double): String = java.math.BigDecimal(d).round(java.math.MathContext(8)).stripTrailingZeros().toPlainString()

        /** Whether rates into [base] only make sense the other way round. Close calls are left as they are. */
        fun isTurned(base: String, rates: Map<String, Double>): Boolean {
            val b = Money.rough[Money.canon(base)] ?: return false
            val known = rates.mapNotNull { (c, r) -> Money.rough[Money.canon(c)]?.takeIf { Money.canon(c) != Money.canon(base) }?.let { ln(r) to ln(it / b) } }
            if (known.isEmpty()) return false
            return known.sumOf { (r, want) -> abs(-r - want) } / known.size + 0.5 < known.sumOf { (r, want) -> abs(r - want) } / known.size
        }
    }
}

/** Finds exchange rates in a tab, however they're laid out. */
internal object Quotes {
    class Found(val base: String, val rates: Map<String, Double>, val turned: Boolean = false)
    private class Edge(val from: String, val to: String, val rate: Double)

    private fun rx(s: String) = Regex(s, RegexOption.IGNORE_CASE)
    private const val CUR = "([^\\d\\s=,;:]{1,5}(?: dollars?| pesos?| soles)?)"
    private val equation = rx("(\\d[\\d.,]*)?\\s*$CUR\\s*=\\s*(\\d[\\d.,]*)\\s*$CUR")
    private val pair = rx("([a-z]{3})\\s*(?:/|-|→|->|>|:|\\s(?:to|in)\\s)?\\s*([a-z]{3})")
    private val about = rx("\\b(rates?|fx|forex|exchange|conversions?|convert(ed)?|multiplier|worth|equals?|equivalent)\\b")
    private val notRates = rx("\\b(budget|spent|amounts?|balance|total|cost|price|limit|owed|owes|qty|quantity|paid|expensed?)\\b")

    private fun number(c: Cell): Double? {
        if (c.isDate || c.isBlank || '%' in c.text) return null
        return (c.number ?: Rates.parse(c.text) ?: c.text.trim().takeIf { Money.beside(it) != null || it.endsWith(",0") }?.let { t -> Rates.parse(t.filter { it.isDigit() || it == '.' || it == ',' }.trim('.')) })?.takeIf { it > 0 && it.isFinite() }
    }

    fun find(g: Grid, used: Set<String>): Found? {
        val rows = minOf(g.rows.size, 320); val width = minOf(g.width, 60)
        fun code(r: Int, c: Int) = g.cell(r, c).let { if (it.number != null || it.isDate) null else Money.known(it.text, used) }
        val edges = mutableListOf<Edge>()
        for (r in 0 until rows) for (c in 0 until minOf(width, g.rows[r].size)) {
            val cell = g.cell(r, c); val t = cell.text.trim(); if (t.length !in 3..60 || cell.number != null) continue
            fun next(from: Int, most: Int) = (from until from + most).firstNotNullOfOrNull { number(g.cell(r, it)) }
            if ('=' in t) equation.find(t)?.let { m ->
                val a = Money.known(m.groupValues[2], used); val b = Money.known(m.groupValues[4], used); val n = m.groupValues[1].ifEmpty { "1" }.let(Rates::parse); val k = Rates.parse(m.groupValues[3].trimEnd('.', ','))
                if (a != null && b != null && n != null && k != null && Money.canon(a) != Money.canon(b)) edges += Edge(a, b, k / n)
            }
            else if (t.length <= 12) pair.matchEntire(t)?.let { m ->
                val a = Money.known(m.groupValues[1].uppercase(), used); val b = Money.known(m.groupValues[2].uppercase(), used)
                if (a != null && b != null && a != b) next(c + 1, 2)?.let { edges += Edge(a, b, it) }
            }
            val a = code(r, c); val b = if (a == null) null else code(r, c + 1)
            if (a != null && b != null && Money.canon(a) != Money.canon(b) && code(r, c + 2) == null) next(c + 2, 1)?.let { edges += Edge(a, b, it) }
        }
        if (edges.isNotEmpty()) return joined(edges)
        return lists(g, rows, width, used, ::code, false).plus(lists(g, rows, width, used, ::code, true)).maxByOrNull { q -> used.count { u -> Money.canon(u) == Money.canon(q.base) || q.rates.keys.any { Money.canon(it) == Money.canon(u) } } }
    }

    /** Works everything out in the currency most pairs involve, going through others where needed. */
    private fun joined(edges: List<Edge>): Found {
        val base = edges.flatMap { listOf(it.to, it.from) }.groupingBy { it }.eachCount().maxByOrNull { it.value }!!.key
        val rates = linkedMapOf(base to 1.0)
        repeat(edges.size) { edges.forEach { e ->
            if (e.to in rates && e.from !in rates) rates[e.from] = e.rate * rates.getValue(e.to)
            if (e.from in rates && e.to !in rates) rates[e.to] = rates.getValue(e.from) / e.rate
        } }
        return Found(base, rates)
    }

    /** Currencies listed down a column, or [across] a row, with a number for each. */
    private fun lists(g: Grid, rows: Int, width: Int, used: Set<String>, code: (Int, Int) -> String?, across: Boolean): List<Found> {
        val out = mutableListOf<Found>(); val lines = if (across) rows else width; val length = if (across) width else rows
        fun at(line: Int, i: Int) = if (across) code(line, i) else code(i, line)
        fun cell(line: Int, i: Int) = if (line < 0 || i < 0) Cell.EMPTY else if (across) g.cell(line, i) else g.cell(i, line)
        for (line in 0 until lines) {
            var i = 0
            while (i < length) {
                if (at(line, i) == null) { i++; continue }
                val start = i; while (i < length && at(line, i) != null) i++
                val run = (start until i).associateWith { at(line, it)!! }
                // The numbers are usually just after, sometimes with a name in between, and sometimes before.
                val beside = listOf(1, 2, 3, 4, -1, -2).map { line + it }.firstOrNull { l -> l in 0 until lines && run.keys.all { number(cell(l, it)) != null } } ?: continue
                val words = (1..3).flatMap { listOf(cell(beside, start - it).text, cell(line, start - it).text) }.filter { it.isNotBlank() }
                val heading = cell(beside, start - 1).text.ifBlank { cell(beside, start - 2).text }
                val said = words.any { about.containsMatchIn(Words.corrected(it)) }
                if (!said && notRates.containsMatchIn(Words.corrected(heading))) continue
                val rates = linkedMapOf<String, Double>(); var twice = false
                run.forEach { (k, c) -> if (rates.put(c, number(cell(beside, k))!!) != null) twice = true }
                if (twice && !said) continue
                // "Rate to CAD" names the main currency. So does a rate of exactly 1.
                val named = heading.split(Regex("[^\\p{L}$€£¥₹]+")).firstNotNullOfOrNull { w -> w.takeIf { it.length == 3 && it == it.uppercase() || it in "€£" && it.isNotEmpty() }?.let { Money.known(it, used) } }
                val one = rates.entries.firstOrNull { it.value == 1.0 }?.key
                val base = named ?: one ?: if (said) used.firstOrNull { u -> rates.keys.none { Money.canon(it) == Money.canon(u) } } ?: continue else continue
                if (!said && named == null && rates.size < 2) continue
                val per = named != null && rx("\\bper (?:1 )?${Regex.escape(named)}\\b|^(?:1 )?${Regex.escape(named)}\\s*(?:=|to\\b)").containsMatchIn(heading.trim())
                val turned = !per && Rates.isTurned(base, rates)
                out += Found(base, (rates.mapValues { if (per || turned) 1 / it.value else it.value } + (base to 1.0)), turned)
            }
        }
        return out
    }
}
