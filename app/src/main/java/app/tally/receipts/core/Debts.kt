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
    /** Where the sheet lists repayments, if it has a table for them. */
    val repayments: RepaymentPlace? = null,
    /** The main currency the way this sheet's entries write it. */
    val wording: String? = currency,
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

/** The next free [row] of a repayments table, and its columns, all counted from 0. [received] is how it marks one that has arrived. */
data class RepaymentPlace(val tab: String, val row: Int, val from: Int, val amount: Int, val to: Int, val status: Int?, val received: String, val day: Int?, val styled: Boolean, val currency: Int? = null, val code: String? = null) {
    fun values(t: Transfer, on: LocalDate): Map<Int, Value> = buildMap {
        put(from, Value.Text(t.from)); put(amount, Value.Number(t.amount)); put(to, Value.Text(t.to))
        if (status != null) put(status, Value.Text(received)); if (day != null) put(day, Value.Date(on, styled))
        if (currency != null && code != null) put(currency, Value.Text(code))
    }
}

/** How far back the graph goes. */
enum class Range(val label: String, val spoken: String, private val back: (LocalDate) -> LocalDate?) {
    DAY("1D", "1 day", { it.minusDays(1) }), WEEK("1W", "1 week", { it.minusWeeks(1) }), MONTH("1M", "1 month", { it.minusMonths(1) }),
    QUARTER("3M", "3 months", { it.minusMonths(3) }), HALF("6M", "6 months", { it.minusMonths(6) }), YTD("YTD", "Year to date", { it.withDayOfYear(1).minusDays(1) }),
    YEAR("1Y", "1 year", { it.minusYears(1) }), FIVE("5Y", "5 years", { it.minusYears(5) }), ALL("All", "All time", { null });

    fun of(h: DebtHistory, today: LocalDate) = back(today)?.let(h::since) ?: h
}

object Debts {
    private class Repayment(val from: String, val to: String, val amount: Double, val currency: String?, val date: LocalDate?, val arrived: Boolean)
    private class Table(val rows: List<Repayment>, val next: RepaymentPlace?, val unmarked: Int, val strangers: Set<String>)
    private fun rx(s: String) = Regex(s, RegexOption.IGNORE_CASE)
    private val sender = rx("\\b(payer|sender|from|paid by|who paid|debtor)\\b")
    private val receiver = rx("\\b(payee|receiver|recipient|to|creditor)\\b")
    private val amountHeader = rx("\\b(amount|total|paid|sum|value|how much)\\b")
    private val suggested = rx("\\b(suggest(ed|ions?)?|still owed|outstanding|to settle|who owes)\\b")
    private val done = rx("^(received|paid|done|complete|completed|settled|yes|true|y|x|✓|✔|✅)\\b|^[✓✔✅]")
    private val onItsWay = rx("^(sent|pending)\\b")

    /** [others] are the sheet's remaining tabs, searched for repayments and exchange rates. */
    fun history(grid: Grid, schema: Schema, others: List<Grid>, today: LocalDate, own: OwnRates? = null): DebtHistory {
        val notes = mutableListOf<String>(); var incomplete = false
        fun leftOut(n: Int, one: String, many: String) { if (n > 0) { incomplete = true; notes += if (n == 1) "1 entry is left out because $one" else "%,d entries are left out because $many".format(n) } }
        val at = (schema.headerRow + 1..grid.rows.lastIndex).filter { schema.isRecord(grid, it) }; val entries = at.map { schema.debtPart(grid, it) }
        val spelling = linkedMapOf<String, String>(); val times = HashMap<String, Int>()
        val met = HashMap<String, String>() // the same few names come up thousands of times
        fun person(name: String) = met.getOrPut(name) { spelling.getOrPut(Names.key(name)) { name.trim() } }
        entries.forEach { d -> (d.payers.map { it.name } + d.participants).filterNot(Names::isGroup).forEach { n -> person(n).let { times[it] = (times[it] ?: 0) + 1 } } }
        val group = spelling.values.toList(); val keys = spelling.keys.toSet()
        val groups = HashMap<String, List<String>?>(); var everyone = false

        // Repayments can be in several tabs, and a copy of a tab shouldn't count twice.
        val tables = mutableListOf<Table>()
        for (t in others.mapNotNull { repayments(it, keys) } + listOfNotNull(if (schema.columns.any { it.role == Role.OTHER && sender.containsMatchIn(Words.corrected(it.header)) }) repayments(schema.beside(grid), keys) else null)) {
            fun sign(x: Repayment) = listOf(Names.key(x.from), Names.key(x.to), x.amount, x.currency, x.date, x.arrived)
            if (tables.none { o -> o.rows.map(::sign).let { l -> t.rows.all { sign(it) in l } } && t.rows.size > 1 }) tables += t
        }
        val used = entries.mapNotNull { it.currency?.trim()?.ifEmpty { null } }
        // If only the repayments name a currency, the entries must be in it too.
        val rates = Rates.find(others, used.ifEmpty { tables.flatMap { it.rows }.mapNotNull { it.currency }.distinctBy(Money::canon).takeIf { it.size == 1 }.orEmpty() }, own, grid, schema); val base = rates.base

        val changes = mutableListOf<Triple<LocalDate, String, Double>>()
        // An undated entry happened around when the one above it did.
        val first = entries.firstNotNullOfOrNull { it.date } ?: today
        var date = first; var unsplit = 0; var unread = 0; var uneven = 0; var vague = 0; val unknown = sortedSetOf<String>()
        for ((i, d) in entries.withIndex()) {
            d.date?.let { date = it }
            val total = d.total ?: run { if (d.unclear) unread++; null } ?: continue
            if (total == 0.0) continue
            val currency = d.currency?.let(Money::display)
            // The sheet's own conversion of this very entry is the best there is, unless a rate was set in Tally.
            val shown = if (currency == null || rates.isBase(currency) || rates.ownOf(currency) != null) null else schema.inBase(grid, at[i], total)?.takeIf { base != null && (schema.extra.base == null || Money.canon(schema.extra.base) == Money.canon(base)) }
            val rate = shown?.let { it / total } ?: rates.of(currency)
            if (rate == null) { unknown += currency!!; continue }
            if (d.participants.isEmpty() && !d.unclear || d.payers.isEmpty()) { unsplit++; continue }
            val who = LinkedHashMap<String, Double>()
            val lists = d.participants.map { n -> if (!Names.isGroup(n)) listOf(person(n)) else { everyone = true; groups.getOrPut(n) { Names.members(n, group, keys) } } }
            if (lists.any { it == null }) { vague++; continue }
            val plain = lists.flatMap { it!! }.distinct()
            val shares = if (d.unclear) null else Names.divide(total, if (d.parts.isEmpty()) List(plain.size) { null } else d.participants.map { d.parts[it] })
            val open = d.payers.count { it.amount == null }; val left = total - d.payers.sumOf { it.amount ?: 0.0 }
            if (shares == null || (d.parts.isNotEmpty() && plain.size != d.participants.size) || (open == 0 && abs(left) > 0.005 + 0.01 * d.payers.size)) { uneven++; continue }
            plain.zip(shares).forEach { (n, v) -> who[n] = (who[n] ?: 0.0) + v }
            d.payers.forEachIndexed { k, p -> changes += Triple(date, person(p.name), -((p.amount ?: (left / open)) + (if (open == 0 && k == 0) left else 0.0)) * rate) }
            who.forEach { (n, v) -> changes += Triple(date, n, v * rate) }
        }
        leftOut(unsplit, "it doesn't say who paid or who it was for.", "they don't say who paid or who they were for.")
        leftOut(unread, "its amount can't be read.", "their amounts can't be read.")
        leftOut(uneven, "what each person paid or owes doesn't add up to the total.", "what each person paid or owes doesn't add up to the total.")
        leftOut(vague, "Tally can't tell exactly who it was split between. Write the names instead.", "Tally can't tell exactly who they were split between. Write the names instead.")

        val repayments = tables.flatMap { it.rows }
        var paidOn = first
        val undated = repayments.isNotEmpty() && repayments.all { it.date == null }
        val waiting = HashMap<Pair<String, String>, Double>()
        for (r in repayments) {
            r.date?.let { paidOn = it }
            val rate = rates.of(r.currency?.let(Money::display)) ?: run { unknown += Money.display(r.currency!!); null } ?: continue
            val from = person(r.from); val to = person(r.to)
            if (!r.arrived) { waiting[from to to] = (waiting[from to to] ?: 0.0) + r.amount * rate; continue }
            val on = if (undated) today else paidOn
            changes += Triple(on, from, -r.amount * rate); changes += Triple(on, to, r.amount * rate)
        }
        if (unknown.isNotEmpty()) { incomplete = true; notes += "Entries in ${unknown.joinToString()} are left out because there's no exchange rate for them. Set one under Exchange rates." }
        tables.flatMap { it.strangers }.distinct().take(3).forEach { incomplete = true; notes += "A repayment is left out because \"$it\" isn't in any entry. Check the spelling." }
        tables.sumOf { it.unmarked }.let { n -> if (n > 0) notes += if (n == 1) "1 repayment isn't marked as received, so it isn't counted." else "$n repayments aren't marked as received, so they aren't counted." }
        if (undated) notes += "Repayments have no dates in the sheet, so they're all shown on today's date."
        val converted = used.map(Money::display).distinct().filter { !rates.isBase(it) && rates.of(it) != null }
        if (converted.isNotEmpty()) notes += "Other currencies are converted to $base with " + converted.filter { rates.ownOf(it) != null }.let { set -> when {
            set.size == converted.size -> "the rates you set in Tally."
            set.isEmpty() -> "the sheet's own rates."
            else -> "the sheet's own rates, except ${set.joinToString()}, which you set in Tally."
        } }
        if (rates.turned) notes += "The sheet's rates look like amounts per 1 $base, so Tally turned them round. If that's wrong, set your own under Exchange rates."
        if (everyone && group.size > 1) notes += "\"Everyone\" is taken to be ${group.take(12).let { if (it.size < group.size) it.joinToString() + " and ${group.size - 12} more" else it.dropLast(1).joinToString() + " and " + it.last() }}."
        schema.extra.unclearDates?.let { notes += "Dates like $it could mean two different days, so Tally doesn't use them. The balances aren't affected." }
        // Two spellings of one name would quietly split that person's balance.
        val rare = group.filter { it.length >= 4 && (times[it] ?: 0) <= 2 }
        if (group.size <= 60) rare.firstNotNullOfOrNull { a -> group.firstOrNull { b -> (times[b] ?: 0) >= 3 && a[0].equals(b[0], true) && Words.near(Names.key(a), Names.key(b), 1) }?.let { a to it } }?.let { (a, b) -> notes += "\"$a\" and \"$b\" are counted as two people. If they're the same person, fix the spelling in the sheet." }

        val byDay = changes.groupBy { it.first }
        val days = (byDay.keys + if (byDay.isEmpty()) emptySet() else setOf(maxOf(today, byDay.keys.max()))).sorted()
        val names = spelling.values.toList(); val places = names.withIndex().associate { it.value to it.index }
        val sums = DoubleArray(names.size); val lines = names.map { ArrayList<Double>(days.size) }
        for (day in days) { byDay[day]?.forEach { sums[places.getValue(it.second)] += it.third }; lines.forEachIndexed { i, l -> l += sums[i] } }
        val balances: Map<String, List<Double>> = names.indices.associate { names[it] to lines[it] }.filterValues { v -> v.any { abs(it) >= DebtHistory.SETTLED } }
        val wording = used.filter { rates.isBase(Money.display(it)) }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: base
        return DebtHistory(days, balances, base, notes, waiting, incomplete, tables.firstNotNullOfOrNull { it.next }?.let { if (it.currency != null) it.copy(code = it.code ?: wording) else it }, wording)
    }

    /** A table with sender, amount and receiver columns. Calculated ones are suggestions, not payments that happened. */
    private fun repayments(g: Grid, known: Set<String>): Table? {
        val cleaned = HashMap<String, String>()
        for (r in 0 until minOf(60, g.rows.size)) {
            val width = g.rows[r].size
            val headers = List(width) { c -> g.cell(r, c).let { if (it.number != null || it.text.length > 60) "" else cleaned.getOrPut(it.text) { Words.corrected(it.text) } } }
            fun header(c: Int) = headers.getOrElse(c) { "" }
            fun sends(c: Int) = sender.containsMatchIn(header(c)) && !receiver.containsMatchIn(header(c))
            for (a in 0 until width) {
                if (!sends(a)) continue
                val end = (a + 1 until width).firstOrNull { sends(it) || header(it) == header(a) } ?: width
                val near = (a + 1 until minOf(end, a + 7)).toList()
                val to = near.firstOrNull { receiver.containsMatchIn(header(it)) } ?: continue
                val amount = near.firstOrNull { it != to && amountHeader.containsMatchIn(header(it)) } ?: continue
                // Typed-in suggestions of who should pay whom aren't payments either.
                if (r > 0 && (maxOf(0, a - 1)..to).any { suggested.containsMatchIn(Words.plain(g.cell(r - 1, it).text)) }) continue
                val status = near.firstOrNull { rx("\\b(status|received|done|settled|complete)\\b").containsMatchIn(header(it)) && it != to && it != amount }
                val day = near.firstOrNull { rx("\\b(date|day|when)\\b").containsMatchIn(header(it)) } ?: (a - 1).takeIf { it >= 0 && rx("\\b(date|day|when)\\b").containsMatchIn(header(it)) }
                val currency = near.firstOrNull { rx("\\b(currency|ccy|cur)\\b").containsMatchIn(header(it)) && it != to && it != amount && it != status }
                val order = day?.let { c -> DateText.order((r + 1..g.rows.lastIndex).map { g.cell(it, c) }.filter { !it.isDate }.map { it.text }) }
                var last = r; var styled = false; var unmarked = 0; val words = mutableListOf<String>(); val codes = mutableListOf<String>(); val strangers = linkedSetOf<String>()
                val rows = (r + 1..g.rows.lastIndex).mapNotNull { i ->
                    val from = g.cell(i, a); val paid = g.cell(i, amount); val who = g.cell(i, to)
                    if (from.isFormula || from.isBlank || who.isBlank) return@mapNotNull null
                    val sum = paid.number ?: parseMoney(paid.text) ?: return@mapNotNull null
                    val odd = listOf(from.text, who.text).filter { Names.key(it) !in known }
                    if (odd.isNotEmpty()) { if (odd.size == 1 && from.number == null && who.number == null) strangers += odd[0].trim(); return@mapNotNull null }
                    val state = status?.let { g.cell(i, it).text.trim() }
                    val arrived = state == null || done.containsMatchIn(state)
                    last = i
                    if (!arrived && !onItsWay.containsMatchIn(state!!)) { unmarked++; return@mapNotNull null }
                    if (arrived && state != null) words += state
                    val code = currency?.let { g.cell(i, it).text.trim().ifEmpty { null } }?.also { codes += it } ?: paid.currency ?: Money.beside(paid.text)?.takeIf { it != "$" }
                    Repayment(from.text, who.text, sum, code, day?.let { c -> g.cell(i, c).let { d -> if (d.isDate) styled = true; DateText.parse(d.text, order) } }, arrived)
                }
                if (rows.isEmpty() && unmarked == 0) continue
                val next = generateSequence(last + 1) { it + 1 }.first { i -> listOf(a, amount, to).all { g.cell(i, it).let { c -> c.isBlank && !c.isFormula } } }
                // A new one is worded like the others, or else the way the sheet's own list of choices puts it.
                val word = words.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
                    ?: status?.let { c -> g.validations.filter { v -> v.areas.any { it.hasColumn(c) } }.flatMap { it.options }.firstOrNull { done.containsMatchIn(it) } } ?: "Received"
                // Formulas and tick boxes can't be filled in with words, so the payment becomes an ordinary entry instead.
                val unsuited = word.equals("true", true) || listOfNotNull(status, day).any { g.cell(next, it).isFormula }
                return Table(rows, if (unsuited) null else RepaymentPlace(g.name, next, a, amount, to, status, word, day, styled, currency), unmarked, strangers)
            }
        }
        return null
    }
}
