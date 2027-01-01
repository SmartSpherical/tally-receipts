package app.tally.receipts.core

import java.time.LocalDate
import kotlin.math.abs

/**
 * Everyone's running balance. Above zero means that person owes the group; below zero, they are owed.
 * [balances] has one value per entry in [days], each being the balance at the end of that day.
 */
data class DebtHistory(val days: List<LocalDate>, val balances: Map<String, List<Double>>, val currency: String?, val notes: List<String>,
    /** Payments marked as sent but not yet received, by sender and receiver. */
    val waiting: Map<Pair<String, String>, Double> = emptyMap(),
    /** True when entries had to be left out, so the balances may be wrong. */
    val incomplete: Boolean = false,
) {
    val now get() = balances.mapValues { it.value.last() }

    /** Largest balances first, then whoever's has swung the most. */
    val people = balances.keys.sortedWith(compareByDescending<String> { p -> abs(balances[p]!!.last()).let { if (it < SETTLED) 0.0 else it } }
        .thenByDescending { p -> balances[p]!!.maxOf { abs(it) } })

    /** The same balances seen from [start] on. Everything before it still counts towards where the lines begin. */
    fun since(start: LocalDate): DebtHistory {
        val from = days.indexOfLast { it <= start }
        if (from < 0 || from == days.lastIndex || (from == 0 && days[0] == start)) return this
        return copy(days = listOf(start) + days.drop(from + 1), balances = balances.mapValues { it.value.drop(from) })
    }

    companion object { const val SETTLED = 0.005 }
}

/** How far back the graph goes. */
enum class Range(val label: String, val spoken: String, private val back: (LocalDate) -> LocalDate?) {
    DAY("1D", "1 day", { it.minusDays(1) }), WEEK("1W", "1 week", { it.minusWeeks(1) }), MONTH("1M", "1 month", { it.minusMonths(1) }),
    QUARTER("3M", "3 months", { it.minusMonths(3) }), HALF("6M", "6 months", { it.minusMonths(6) }), YTD("YTD", "Year to date", { it.withDayOfYear(1).minusDays(1) }),
    YEAR("1Y", "1 year", { it.minusYears(1) }), FIVE("5Y", "5 years", { it.minusYears(5) }), ALL("All", "All time", { null });

    fun of(h: DebtHistory, today: LocalDate) = back(today)?.let(h::since) ?: h
}

object Debts {
    private class Repayment(val from: String, val to: String, val amount: Double, val date: LocalDate?, val arrived: Boolean)
    private fun rx(s: String) = Regex(s, RegexOption.IGNORE_CASE)
    private val sender = rx("\\b(payer|sender|from|paid by|who paid|debtor)\\b")
    private val receiver = rx("\\b(payee|receiver|recipient|to|creditor)\\b")
    private val amountHeader = rx("\\b(amount|total|paid|sum|value)\\b")
    private val done = rx("^(received|paid|done|complete|completed|settled|yes|true|y|x|✓|✔)\\b|^[✓✔]")
    private val onItsWay = rx("^(sent|pending)\\b")
    private val everyone = rx("^(all|everyone|everybody|whole group)$")

    fun meansEveryone(name: String) = everyone.matches(name)

    /** [others] are the sheet's remaining tabs, searched for repayments and exchange rates. */
    fun history(grid: Grid, schema: Schema, others: List<Grid>, today: LocalDate, own: OwnRates? = null): DebtHistory {
        val notes = mutableListOf<String>()
        val entries = (schema.headerRow + 1..grid.rows.lastIndex).filter { schema.isEntry(grid, it) }.map { schema.debtPart(grid, it) }
        val spelling = linkedMapOf<String, String>()
        val met = HashMap<String, String>() // the same few names come up thousands of times
        fun person(name: String) = met.getOrPut(name) { spelling.getOrPut(name.trim().lowercase()) { name.trim() } }
        entries.forEach { d -> d.payers.forEach { person(it.name) }; d.participants.filterNot { everyone.matches(it) }.forEach { person(it) } }
        val group = spelling.values.toList()

        fun code(d: Draft) = d.currency?.trim()?.uppercase()?.ifEmpty { null }
        val rates = Rates.find(others, entries.mapNotNull(::code), own); val base = rates.base

        val changes = mutableListOf<Triple<LocalDate, String, Double>>()
        // An undated entry happened around when the one above it did.
        val first = entries.firstNotNullOfOrNull { it.date } ?: today
        var date = first; var unsplit = 0; val unknown = sortedSetOf<String>()
        for (d in entries) {
            d.date?.let { date = it }
            val currency = code(d) ?: base
            val rate = rates.of(currency)
            if (rate == null) { unknown += currency!!; continue }
            val who = d.participants.flatMap { if (everyone.matches(it)) group else listOf(person(it)) }.distinct()
            val total = d.total ?: continue
            if (who.isEmpty() || d.payers.isEmpty()) { unsplit++; continue }
            val rest = (total - d.payers.sumOf { it.amount ?: 0.0 }) / d.payers.count { it.amount == null }.coerceAtLeast(1)
            d.payers.forEach { changes += Triple(date, person(it.name), -(it.amount ?: rest) * rate) }
            who.forEach { changes += Triple(date, it, total * rate / who.size) }
        }
        if (unsplit > 0) notes += if (unsplit == 1) "1 entry is left out because it doesn't say who paid or who it was for." else "$unsplit entries are left out because they don't say who paid or who they were for."
        if (unknown.isNotEmpty()) notes += "Entries in ${unknown.joinToString()} are left out because there's no exchange rate for them. Set one under Exchange rates."

        val repayments = others.firstNotNullOfOrNull { g -> repayments(g, spelling.keys).ifEmpty { null } }.orEmpty()
        var paidOn = first
        val undated = repayments.isNotEmpty() && repayments.all { it.date == null }
        val waiting = repayments.filter { !it.arrived }.groupBy { person(it.from) to person(it.to) }.mapValues { (_, l) -> l.sumOf { it.amount } }
        for (r in repayments.filter { it.arrived }) {
            r.date?.let { paidOn = it }
            val on = if (undated) today else paidOn
            changes += Triple(on, person(r.from), -r.amount); changes += Triple(on, person(r.to), r.amount)
        }
        if (undated) notes += "Repayments have no dates in the sheet, so they're all shown on today's date."
        val converted = entries.mapNotNull(::code).distinct().filter { it != base && rates.of(it) != null }
        if (converted.isNotEmpty()) notes += "Other currencies are converted to $base with " + when {
            converted.all { it in rates.own } -> "the rates you set in Tally."
            converted.none { it in rates.own } -> "the sheet's own rates."
            else -> "the sheet's own rates, except ${converted.filter { it in rates.own }.joinToString()}, which you set in Tally."
        }

        val byDay = changes.groupBy { it.first }
        val days = (byDay.keys + if (byDay.isEmpty()) emptySet() else setOf(maxOf(today, byDay.keys.max()))).sorted()
        val names = spelling.values.toList(); val at = names.withIndex().associate { it.value to it.index }
        val sums = DoubleArray(names.size); val lines = names.map { ArrayList<Double>(days.size) }
        for (day in days) { byDay[day]?.forEach { sums[at.getValue(it.second)] += it.third }; lines.forEachIndexed { i, l -> l += sums[i] } }
        val balances: Map<String, List<Double>> = names.indices.associate { names[it] to lines[it] }.filterValues { v -> v.any { abs(it) >= DebtHistory.SETTLED } }
        return DebtHistory(days, balances, base, notes, waiting, unsplit > 0 || unknown.isNotEmpty())
    }

    /** A table with sender, amount and receiver columns. Calculated ones are suggestions, not payments that happened. */
    private fun repayments(g: Grid, known: Set<String>): List<Repayment> {
        for (r in 0 until minOf(15, g.rows.size)) {
            fun header(c: Int) = g.cell(r, c).text.trim()
            val width = g.rows[r].size
            for (a in 0 until width) {
                if (!sender.containsMatchIn(header(a)) || receiver.containsMatchIn(header(a))) continue
                val end = (a + 1 until width).firstOrNull { sender.containsMatchIn(header(it)) && !receiver.containsMatchIn(header(it)) || header(it) == header(a) } ?: width
                val near = (a + 1 until minOf(end, a + 7)).toList()
                val to = near.firstOrNull { receiver.containsMatchIn(header(it)) } ?: continue
                val amount = near.firstOrNull { it != to && amountHeader.containsMatchIn(header(it)) } ?: continue
                val status = near.firstOrNull { rx("\\b(status|received|done|settled|complete)\\b").containsMatchIn(header(it)) && it != to && it != amount }
                val day = near.firstOrNull { rx("\\b(date|day|when)\\b").containsMatchIn(header(it)) } ?: (a - 1).takeIf { it >= 0 && rx("\\b(date|day|when)\\b").containsMatchIn(header(it)) }
                val rows = (r + 1..g.rows.lastIndex).mapNotNull { i ->
                    val from = g.cell(i, a); val paid = g.cell(i, amount); val who = g.cell(i, to)
                    if (from.isFormula || from.text.trim().lowercase() !in known || who.text.trim().lowercase() !in known) return@mapNotNull null
                    val state = status?.let { g.cell(i, it).text.trim() }
                    val arrived = state == null || done.containsMatchIn(state)
                    if (!arrived && !onItsWay.containsMatchIn(state!!)) return@mapNotNull null
                    Repayment(from.text, who.text, paid.number ?: parseMoney(paid.text) ?: return@mapNotNull null, day?.let { c -> g.cell(i, c).takeIf { it.isDate }?.let { runCatching { LocalDate.parse(it.text) }.getOrNull() } }, arrived)
                }
                if (rows.isNotEmpty()) return rows
            }
        }
        return emptyList()
    }
}
