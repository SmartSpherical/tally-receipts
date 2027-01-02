package app.tally.receipts.core

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import kotlin.math.abs

/** What a spreadsheet column is for. This is how any layout is mapped onto a receipt. */
enum class Role(val label: String) {
    DATE("Date"), DESCRIPTION("Merchant or description"), AMOUNT("Total"), CURRENCY("Currency"),
    PAYER("Paid by"), CO_PAYER("Extra payer"), CO_AMOUNT("Extra payer's amount"), PARTICIPANT("Split between"),
    SUBTOTAL("Subtotal"), TAX("Tax"), TIP("Tip"), CATEGORY("Category"), PAYMENT("Payment method"),
    OTHER("Ask me each time"), IGNORE("Leave blank"), CALCULATED("Formula"),
}

data class Column(val index: Int, val header: String, val role: Role, val options: List<String> = emptyList(),
    /** Whose share the column holds, when each person has one of their own. */
    val person: String? = null,
    /** A dropdown that lets several names be chosen at once. */
    val several: Boolean = false,
)

/** How a sheet with a column for each person marks who's included: with [on], or with what they owe out of the total or [whole]. */
data class ShareStyle(val kind: Kind, val on: Value = Value.Text("x"), val off: Value? = null, val whole: Double = 1.0,
    /** An "All" column, and whether the sheet ticks everyone's own column along with it. */
    val everyone: Int? = null, val allToo: Boolean = false,
    /** A "Split evenly" column, which only says who's included when nobody in particular is marked. */
    val evenly: Int? = null,
    /** This sheet's own word for someone being included, or their name under their own heading. */
    val word: String? = null, val ownNames: Boolean = false,
) { enum class Kind { MARK, AMOUNT, PERCENT } }

/** Things worth reading that aren't for filling in, by column index, and how the sheet writes things. */
data class Extra(
    /** A formula for what the whole entry comes to, such as price times quantity, or price plus tax. */
    val total: Int? = null, val quantity: Int? = null, val withTax: Boolean = false, val withTip: Boolean = false,
    val currency: Int? = null,
    /** The amount in the main currency, or the rate into it. */
    val converted: Int? = null, val rate: Int? = null, val base: String? = null,
    val dayFirst: Boolean? = null, val unclearDates: String? = null, val shares: ShareStyle? = null,
)

data class Payer(val name: String, val amount: Double? = null)

data class Draft(
    val date: LocalDate? = null,
    val merchant: String = "",
    val total: Double? = null,
    val currency: String? = null,
    val subtotal: Double? = null,
    val tax: Double? = null,
    val tip: Double? = null,
    val payment: String = "",
    val payers: List<Payer> = emptyList(),
    val participants: List<String> = emptyList(),
    /** Anything else the sheet asks for, by column index. */
    val extras: Map<Int, String> = emptyMap(),
    /** How much each participant covers, where the sheet says. */
    val parts: Map<String, Part> = emptyMap(),
    /** True when something that decides who owes what couldn't be made out. */
    val unclear: Boolean = false,
)

data class Schema(val headerRow: Int, val columns: List<Column>, val people: List<String>, val extra: Extra = Extra()) {
    private val byRole = columns.groupBy { it.role }
    private val typed = columns.filter { it.role != Role.CALCULATED }
    fun of(role: Role) = byRole[role].orEmpty()
    fun has(role: Role) = role in byRole

    /** With one payer column restricted to a list, only as many payers fit as there are columns. */
    val maxPayers: Int
        get() = if (has(Role.CO_PAYER) || of(Role.PAYER).any { it.options.isNotEmpty() && !it.several })
            of(Role.PAYER).size + of(Role.CO_PAYER).size else if (has(Role.PAYER)) 20 else 0
    val maxParticipants: Int
        get() = of(Role.PARTICIPANT).let { if (perPerson.isNotEmpty()) perPerson.size else if (it.size == 1 && it[0].person == null && (it[0].options.isEmpty() || it[0].several)) 50 else it.size }

    private val payerColumns = of(Role.PAYER) + of(Role.CO_PAYER)
    private val amountColumns by lazy { of(Role.CO_PAYER).associateWith(::findAmountColumn) }
    private fun amountColumn(payer: Column) = amountColumns[payer]

    /** Where an extra payer's amount goes: beside their name, or under a matching "Paid 2" heading elsewhere. */
    private fun findAmountColumn(payer: Column): Column? {
        val amounts = of(Role.CO_AMOUNT)
        return amounts.firstOrNull { it.index == payer.index + 1 }
            ?: amounts.firstOrNull { a -> Words.plain(a.header) == "paid ${payerColumns.indexOf(payer) + 1}" && of(Role.CO_PAYER).none { it.index == a.index - 1 } }
    }

    /** Whether the sheet can record what each of [payers] people paid, rather than just their names. */
    fun holdsAmounts(payers: Int) = payers >= 2 && payerColumns.size >= payers && payerColumns.subList(1, payers).all { amountColumn(it) != null }

    /** Headings to add so that [payers] people can each have an amount. */
    fun missingFor(payers: Int): List<String> = (2..payers).flatMap { n ->
        val column = payerColumns.getOrNull(n - 1)
        listOfNotNull("Payer $n".takeIf { column == null }, "Paid $n".takeIf { column == null || amountColumn(column) == null })
    }

    /** Headings to add so that Tally can work out who owes what. */
    val missingForDebts get() = listOfNotNull("Paid by".takeIf { !has(Role.PAYER) }, "Split between".takeIf { !has(Role.PARTICIPANT) })

    /** The first column with nothing in or beyond it, where new headings can't disturb anything. */
    fun freeColumn(grid: Grid) = maxOf(grid.width, grid.merges.maxOfOrNull { it.col1 + 1 } ?: 0, columns.maxOf { it.index } + 1)

    fun withRoles(overrides: Map<Int, Role>) =
        if (overrides.isEmpty()) this else copy(columns = columns.map { c -> overrides[c.index]?.takeIf { c.role != Role.CALCULATED }?.let { c.copy(role = it, person = if (it == Role.PARTICIPANT) c.person else null) } ?: c },
            // What was worked out from the old columns may not hold for the new ones.
            extra = if (overrides.values.any { it == Role.AMOUNT || it == Role.SUBTOTAL || it == Role.TAX || it == Role.TIP }) extra.copy(total = null, quantity = null, withTax = false, withTip = false) else extra)

    /** First row below everything already entered. Pre-filled formulas and currencies don't count as entries. */
    fun nextRow(grid: Grid): Int {
        for (r in grid.rows.indices.reversed()) {
            if (r <= headerRow) break
            if (isEntry(grid, r)) return r + 1
        }
        return headerRow + 1
    }

    fun isEntry(grid: Grid, row: Int): Boolean {
        val spare = prefilled(grid)
        return columns.any { c -> grid.cell(row, c.index).let { !silent(c, it) && !(c.role == Role.DATE && spare.dates) && spare.usual[c.index].let { u -> u == null || (u != it.text && (it.number == null || parseMoney(u) != it.number)) } } }
    }

    /** Whether a cell says nothing by itself: empty, worked out by the sheet, or a box left unticked. */
    private fun silent(c: Column, cell: Cell) = cell.isBlank || cell.isFormula || c.role == Role.CALCULATED || c.role == Role.CURRENCY || c.role == Role.IGNORE ||
        cell.text.equals("false", true) || (c.person != null && mark(cell) == Mark.Off)

    /** What the sheet has ready in rows that haven't been used yet, such as zeros, a usual payer, or the month's dates. */
    private class Prefilled(val usual: Map<Int, String> = emptyMap(), val dates: Boolean = false)
    @Volatile private var lastPrefilled: Pair<Grid, Prefilled>? = null
    private fun prefilled(grid: Grid): Prefilled {
        lastPrefilled?.let { if (it.first === grid) return it.second }
        fun typed(r: Int) = columns.filter { !silent(it, grid.cell(r, it.index)) }
        fun unused(r: Int) = (of(Role.DESCRIPTION) + of(Role.AMOUNT) + of(Role.SUBTOTAL)).all { c -> grid.cell(r, c.index).let { it.isBlank || it.isFormula || (c.role != Role.DESCRIPTION && (it.number ?: parseMoney(it.text)) == 0.0) } }
        fun usual(r: Int) = typed(r).filter { it.role != Role.DATE }.associate { it.index to grid.cell(r, it.index).text }
        val end = grid.rows.indices.reversed().firstOrNull { it > headerRow && typed(it).isNotEmpty() }
        // One such row may be an entry somebody has only started. Two the same are the sheet's own doing.
        val found = if (end == null || end - 1 <= headerRow || (!has(Role.AMOUNT) && !has(Role.DESCRIPTION)) || !unused(end) || !unused(end - 1) || typed(end).map { it.index } != typed(end - 1).map { it.index } || usual(end) != usual(end - 1)) Prefilled()
            else Prefilled(usual(end), typed(end).any { it.role == Role.DATE })
        return found.also { lastPrefilled = grid to it }
    }

    private val summary = Regex("^(?:(?:grand |sub ?|sum )?totals?(?: (?:spent|cost|paid|amount|expenses?|so far))?|sum|balance|average|avg|subtotal) ?$")
    private val core = columns.filter { it.role in setOf(Role.DATE, Role.DESCRIPTION, Role.AMOUNT, Role.PAYER, Role.PARTICIPANT, Role.CURRENCY) }

    /** An entry, rather than a line of totals or the headings over again. */
    fun isRecord(grid: Grid, row: Int): Boolean {
        if (!isEntry(grid, row)) return false
        if ((payerColumns + of(Role.PARTICIPANT)).all { grid.cell(row, it.index).isBlank } && columns.any { c -> grid.cell(row, c.index).let { it.number == null && it.text.length in 3..30 && summary.matches(Words.plain(it.text)) } }) return false
        return core.size < 3 || core.any { c -> c.header.isEmpty() || !grid.cell(row, c.index).text.trim().equals(c.header, true) }
    }

    /** What's left of the entries' own tab once the entries are taken out, as some sheets keep other tables beside or above them. */
    fun beside(grid: Grid, rows: Int = Int.MAX_VALUE): Grid {
        val mine = columns.filter { it.role !in setOf(Role.OTHER, Role.IGNORE, Role.CALCULATED) || it.index == extra.total || it.index == extra.rate || it.index == extra.converted || it.index == extra.currency }.map { it.index }.toSet()
        return Grid(grid.name, grid.rows.take(rows).mapIndexed { r, row -> if (r < headerRow) row else row.mapIndexed { c, v -> if (c in mine) Cell.EMPTY else v } }, validations = grid.validations)
    }

    /** An entry in the main currency by the sheet's own working, if it shows any. */
    fun inBase(grid: Grid, row: Int, total: Double): Double? =
        extra.converted?.let { grid.cell(row, it).run { number ?: parseMoney(text) } }?.takeIf { it != 0.0 || total == 0.0 } ?: extra.rate?.let { grid.cell(row, it).run { number ?: Rates.parse(text) } }?.takeIf { it > 0 }?.let { it * total }

    /** The rates that [inBase] comes to, and the currency it's in. */
    fun impliedRates(grid: Grid): Pair<String, Map<String, Double>>? {
        if (extra.converted == null && extra.rate == null) return null
        val seen = (headerRow + 1..grid.rows.lastIndex).filter { isRecord(grid, it) }.mapNotNull { r ->
            val d = debtPart(grid, r); val t = d.total?.takeIf { it != 0.0 } ?: return@mapNotNull null; val c = d.currency ?: return@mapNotNull null
            inBase(grid, r, t)?.let { Money.display(c) to it / t }
        }.groupBy({ it.first }, { it.second }).mapValues { (_, l) -> l.sorted()[l.size / 2] }
        val base = extra.base ?: seen.entries.firstOrNull { kotlin.math.abs(it.value - 1) < 1e-9 }?.key ?: return null
        return base to seen.filterValues { it > 0 }
    }

    /** The typed part of a row, kept to tell later whether someone else has changed it. */
    fun cells(grid: Grid, row: Int): Map<Int, Cell> = typed.associate { it.index to grid.cell(row, it.index) }

    fun unchanged(cells: Map<Int, Cell>, grid: Grid, row: Int) = cells.all { (c, was) ->
        grid.cell(row, c).let { now -> now.isFormula == was.isFormula && (was.isFormula || now.text == was.text) }
    }

    /** The reverse of [toRow]: what an existing row says. */
    fun read(cells: Map<Int, Cell>) = read(brief = false) { cells[it.index] ?: Cell.EMPTY }

    /** Just the parts of a row that decide who owes what, which is much quicker over a long sheet. */
    fun debtPart(grid: Grid, row: Int): Draft {
        val d = read(brief = true) { grid.cell(row, it.index) }
        val sum = extra.total?.let { grid.cell(row, it) }
        val currency = d.currency ?: extra.currency?.let { grid.cell(row, it).text.trim().ifEmpty { null } }
            ?: (of(Role.AMOUNT).firstOrNull()?.let { grid.cell(row, it.index) } ?: sum)?.let { it.currency ?: if (it.number != null && it.text.length < 12 && it.text.all { c -> c.isDigit() || c == '.' }) null else Money.beside(it.text) }?.takeIf { !has(Role.CURRENCY) || it != "$" }
        return d.copy(total = sum?.number ?: d.total, currency = currency)
    }

    private fun day(s: String) = if (s.length == 10 && s[4] == '-') runCatching { LocalDate.parse(s) }.getOrNull() ?: DateText.parse(s, extra.dayFirst) else DateText.parse(s, extra.dayFirst)

    private val options = columns.filter { it.role == Role.PAYER || it.role == Role.CO_PAYER || it.role == Role.PARTICIPANT }.flatMap { it.options }.toSet()
    private val known by lazy { people.mapTo(HashSet(), Names::key) }
    private val cellNames = java.util.concurrent.ConcurrentHashMap<String, List<Names.Token>>() // the same few names come up thousands of times
    private fun names(cell: Cell): List<Names.Token> = if (cell.isBlank) emptyList() else cellNames[cell.text] ?: Names.split(cell.text, known, options).also { cellNames[cell.text] = it }
    private val perPerson = of(Role.PARTICIPANT).filter { it.person != null && it.index != extra.shares?.everyone }
    private val together = of(Role.PARTICIPANT).firstOrNull { it.person != null && it.index == extra.shares?.everyone }
    private val evenly = columns.firstOrNull { it.index == extra.shares?.evenly && it.role == Role.OTHER }

    private fun price(cell: (Column) -> Cell): Double? {
        fun num(c: Column?) = c?.let(cell)?.let { it.number ?: parseMoney(it.text) }
        val p = num(of(Role.AMOUNT).firstOrNull()) ?: return null
        val times = extra.quantity?.let { q -> num(columns.first { it.index == q }) ?: 1.0 } ?: 1.0
        return p * times + (if (extra.withTax) num(of(Role.TAX).firstOrNull()) ?: 0.0 else 0.0) + (if (extra.withTip) num(of(Role.TIP).firstOrNull()) ?: 0.0 else 0.0)
    }

    private fun read(brief: Boolean, cell: (Column) -> Cell): Draft {
        fun text(role: Role) = of(role).firstOrNull()?.let { cell(it).text.trim() } ?: ""
        fun num(role: Role) = of(role).firstOrNull()?.let(cell)?.let { it.number ?: parseMoney(it.text) }
        val total = price(cell); var unclear = total == null && of(Role.AMOUNT).any { !cell(it).isBlank }
        val amounts = of(Role.CO_PAYER).associate { c -> Names.key(cell(c).text) to amountColumn(c)?.let(cell)?.takeIf { !it.isFormula }?.let { it.number ?: parseMoney(it.text) } }
        val payers = payerColumns.flatMap { names(cell(it)) }.distinctBy { Names.key(it.name) }.mapIndexed { i, t ->
            val own = when (t.part?.kind) { null -> null; Part.Kind.AMOUNT -> t.part.value; Part.Kind.PERCENT -> total?.let { it * t.part.value / 100 }; else -> { unclear = true; null } }
            Payer(t.name, own ?: if (i == 0) null else amounts[Names.key(t.name)])
        }
        val parts = linkedMapOf<String, Part>()
        val participants = if (perPerson.isNotEmpty()) perPerson.mapNotNull { c ->
            when (val m = if (extra.shares?.ownNames == true && Names.key(cell(c).text) == Names.key(c.person!!)) Mark.On else mark(cell(c))) { Mark.Off -> null; Mark.Unclear -> { unclear = true; null }; Mark.On -> c.person!!; is Mark.Some -> { parts[c.person!!] = m.part; c.person } }
        }.let { some ->
            val all = together?.let { mark(cell(it)) } ?: Mark.Off; val names = perPerson.map { it.person!! }
            when {
                all is Mark.Unclear -> { unclear = true; some }
                all is Mark.Some && all.part.kind == Part.Kind.AMOUNT -> { // shared by everyone, on top of anything of their own
                    if (some.any { it !in parts }) unclear = true
                    names.forEach { parts[it] = Part(Part.Kind.AMOUNT, (parts[it]?.value ?: 0.0) + all.part.value / names.size) }; names
                }
                all !is Mark.Off -> { if (parts.values.any { it.value != 1.0 }) unclear = true; parts.clear(); names }
                some.isEmpty() && evenly != null && mark(cell(evenly)).let { it !is Mark.Off && it !is Mark.Unclear } -> names
                else -> some
            }
        } else of(Role.PARTICIPANT).flatMap { names(cell(it)) }.distinctBy { Names.key(it.name) }.map { t -> t.part?.let { parts[t.name] = it }; t.name }
        if (brief) return Draft(day(text(Role.DATE)), total = total, currency = text(Role.CURRENCY).ifEmpty { null }, payers = payers, participants = participants, parts = parts, unclear = unclear)
        return Draft(
            date = day(text(Role.DATE)), merchant = text(Role.DESCRIPTION), total = total,
            currency = text(Role.CURRENCY).ifEmpty { null }, subtotal = num(Role.SUBTOTAL), tax = num(Role.TAX), tip = num(Role.TIP), payment = text(Role.PAYMENT),
            payers = payers, participants = participants,
            extras = columns.filter { it.role == Role.OTHER || it.role == Role.CATEGORY }.associate { it.index to cell(it).text.trim() }.filterValues { it.isNotEmpty() },
            parts = parts, unclear = unclear,
        )
    }

    private sealed interface Mark { data object On : Mark; data object Off : Mark; data object Unclear : Mark; class Some(val part: Part) : Mark }
    private fun mark(c: Cell): Mark {
        val t = c.text.trim().lowercase()
        if (t.isEmpty() || t in OFF) return Mark.Off
        if (t in ON || t == extra.shares?.word) return Mark.On
        if (t.endsWith("%")) return Share.percent(t)?.let { if (it == 0.0) Mark.Off else Mark.Some(Part(Part.Kind.PERCENT, it)) } ?: Mark.Unclear
        val n = c.number ?: parseMoney(t) ?: return Mark.Unclear
        return if (n == 0.0) Mark.Off else Mark.Some(Part(if (extra.shares?.kind == ShareStyle.Kind.AMOUNT) Part.Kind.AMOUNT else Part.Kind.RAW, n))
    }

    /** Fills in each person's own column, the way the sheet already does it. */
    private fun shareCells(total: Double?, who: List<String>): Map<Int, Value> {
        val style = extra.shares ?: return emptyMap(); val keys = who.map(Names::key)
        who.forEach { n -> require(Names.isGroup(n) || perPerson.any { Names.key(it.person!!) == Names.key(n) }) { "This sheet has a column for each person, but none for $n. Add one in the sheet first." } }
        val chosen = if (who.any(Names::meansEveryone)) perPerson else perPerson.filter { Names.key(it.person!!) in keys }
        val asOne = together != null && style.kind != ShareStyle.Kind.AMOUNT && chosen.size == perPerson.size
        if (chosen.isEmpty()) return emptyMap()
        val each = if (style.kind == ShareStyle.Kind.AMOUNT) Share.split(total ?: return emptyMap(), List(chosen.size) { null }, false).amounts else emptyList()
        return buildMap {
            val on = if (asOne && !style.allToo) emptyList() else chosen
            if (style.off != null) (perPerson - on.toSet() + listOfNotNull(together)).forEach { put(it.index, style.off) }
            if (asOne) put(together!!.index, if (style.kind == ShareStyle.Kind.PERCENT) Value.Number(style.whole) else style.on)
            on.forEachIndexed { i, c -> put(c.index, when (style.kind) { ShareStyle.Kind.MARK -> if (style.ownNames) Value.Text(c.person!!) else style.on; ShareStyle.Kind.AMOUNT -> Value.Number(each[i]); ShareStyle.Kind.PERCENT -> Value.Number(style.whole / chosen.size) }) }
        }
    }

    /** Only the cells that differ between [old] and [new], so an edit leaves everything else in the row as it was. */
    fun changes(cells: Map<Int, Cell>, old: Draft, new: Draft): Map<Int, Value> {
        val own = (perPerson + listOfNotNull(together)).map { it.index }.toSet()
        val a = toRow(old) - own; var b: Map<Int, Value> = toRow(new) - own
        val touched = (a.keys + b.keys).filter { a[it] != b[it] }.toMutableSet()
        // Names can sit in any of their columns, so a changed list is written out whole.
        if (old.payers != new.payers) touched += (of(Role.PAYER) + of(Role.CO_PAYER) + of(Role.CO_AMOUNT).filter { cells[it.index]?.isFormula != true || it.index in b }).map { it.index }
        if (perPerson.isNotEmpty()) {
            if (old.participants != new.participants) { b = b + shareCells(new.total, new.participants); touched += own }
            // Uneven shares stay in proportion when only the total changes. Formulas look after themselves.
            else if (extra.shares?.kind == ShareStyle.Kind.AMOUNT && old.total != new.total && new.total != null && own.none { cells[it]?.isFormula == true }) {
                val had = own.mapNotNull { i -> cells[i]?.let { it.number ?: parseMoney(it.text) }?.takeIf { it != 0.0 }?.let { i to it } }; val sum = had.sumOf { it.second }
                if (had.isNotEmpty() && sum != 0.0) {
                    val typed = had.mapIndexed { i, (_, v) -> if (i == had.lastIndex) null else money(new.total * v / sum) }
                    Share.split(new.total, typed, false).takeIf { it.problem == null }?.amounts?.forEachIndexed { i, v -> b = b + (had[i].first to Value.Number(v)); touched += had[i].first }
                }
            }
        } else if (old.participants != new.participants) touched += of(Role.PARTICIPANT).map { it.index }
        return touched.associateWith { c -> (b[c] ?: Value.Clear).let { if (it is Value.Date) it.copy(styled = cells[c]?.isDate == true) else it } }
            .filterNot { (c, v) -> v is Value.Clear && cells[c].let { it == null || (it.isBlank && !it.isFormula) } }
    }

    /** What to clear to delete a row's entry. Pre-filled cells and anything beside the table are left alone. */
    fun clearing(grid: Grid, row: Int): Map<Int, Value> {
        val core = columns.filter { it.role in setOf(Role.DATE, Role.DESCRIPTION, Role.AMOUNT) }.map { it.index }
        if (core.isEmpty()) return emptyMap()
        val all = columns.map { it.index }.toSet()
        var first = core.min(); var last = core.max()
        while (first - 1 in all) first--
        while (last + 1 in all) last++
        val next = nextRow(grid)
        return columns.filter { it.index in first..last && it.role != Role.CALCULATED && it.role != Role.IGNORE }.map { it.index }
            // Extra payers belong to the entry even when their columns were added past a table to the side.
            .plus((of(Role.CO_PAYER) + of(Role.CO_PAYER).mapNotNull(::amountColumn)).map { it.index }).distinct()
            .filter { c -> grid.cell(row, c).let { !it.isBlank || it.isFormula } && !grid.cell(next, c).isFormula }
            .mapNotNull { c ->
                val spare = grid.cell(next, c); val role = columns.first { it.index == c }.role
                when {
                    spare.isBlank -> c to Value.Clear
                    // Back to what the sheet has ready in an unused row, such as an unticked box.
                    role == Role.CURRENCY || role == Role.DATE || spare.text == grid.cell(row, c).text -> null
                    spare.number != null -> c to Value.Number(spare.number)
                    spare.text.equals("true", true) || spare.text.equals("false", true) -> c to Value.Flag(spare.text.equals("true", true))
                    else -> c to Value.Text(spare.text)
                }
            }.toMap()
    }

    fun toRow(d: Draft): Map<Int, Value> {
        val out = sortedMapOf<Int, Value>()
        fun text(role: Role, s: String?) { if (!s.isNullOrBlank()) of(role).firstOrNull()?.let { out[it.index] = Value.Text(s.trim()) } }
        fun num(role: Role, n: Double?) { if (n != null) of(role).firstOrNull()?.let { out[it.index] = Value.Number(n) } }
        d.date?.let { date -> of(Role.DATE).firstOrNull()?.let { out[it.index] = Value.Date(date) } }
        text(Role.DESCRIPTION, d.merchant); text(Role.CURRENCY, d.currency); text(Role.PAYMENT, d.payment)
        val extraCost = (if (extra.withTax) d.tax ?: 0.0 else 0.0) + (if (extra.withTip) d.tip ?: 0.0 else 0.0)
        val times = extra.quantity?.let { q -> d.extras[q]?.let(::parseMoney)?.takeIf { it != 0.0 } ?: 1.0.also { if (d.total != null) out[q] = Value.Number(1.0) } } ?: 1.0
        num(Role.AMOUNT, d.total?.let { if (extraCost == 0.0 && times == 1.0) it else BigDecimal((it - extraCost) / times).setScale(6, RoundingMode.HALF_UP).stripTrailingZeros().toDouble() })
        // Where the total is a formula over the parts, the parts are what has to be filled in.
        num(Role.SUBTOTAL, d.subtotal ?: d.total?.takeIf { !has(Role.AMOUNT) && extra.total != null }?.let { it - (d.tax ?: 0.0) - (d.tip ?: 0.0) }); num(Role.TAX, d.tax); num(Role.TIP, d.tip)

        val payerCols = of(Role.PAYER) + of(Role.CO_PAYER)
        require(d.payers.size <= maxPayers || payerCols.isEmpty()) { "This sheet has room for $maxPayers payer(s)." }
        if (payerCols.size == 1) text(payerCols[0].role, d.payers.joinToString(", ") { it.name })
        else d.payers.zip(payerCols).forEach { (p, c) ->
            out[c.index] = Value.Text(p.name)
            if (c.role == Role.CO_PAYER && p.amount != null)
                amountColumn(c)?.let { out[it.index] = Value.Number(p.amount) }
        }
        val who = of(Role.PARTICIPANT)
        require(d.participants.size <= maxParticipants || who.isEmpty()) { "This sheet has room for $maxParticipants people." }
        if (perPerson.isNotEmpty()) out += shareCells(d.total, d.participants)
        else if (who.size == 1) text(Role.PARTICIPANT, d.participants.joinToString(", "))
        else d.participants.zip(who).forEach { (n, c) -> out[c.index] = Value.Text(n) }

        d.extras.forEach { (i, s) ->
            val role = columns.firstOrNull { it.index == i }?.role
            if (s.isNotBlank() && (role == Role.OTHER || role == Role.CATEGORY))
                out[i] = s.trim().toDoubleOrNull()?.takeIf { role == Role.OTHER && !s.trim().startsWith("0") }?.let { Value.Number(it) } ?: Value.Text(s.trim())
        }
        return out
    }
}

private val ON = setOf("x", "✓", "✔", "✅", "☑", "yes", "y", "true", "v", "•", "●", "in")
private val OFF = setOf("no", "n", "false", "-", "–", "—", "✗", "✘", "❌", "☐", "n/a", "out")

object SchemaDetector {
    private fun rx(s: String) = Regex(s, RegexOption.IGNORE_CASE)
    private val rules = listOf(
        Role.CO_AMOUNT to rx("^paid\\s*[2-9]$"),
        Role.CO_PAYER to rx("\\b(payer\\s*[2-9]|co ?payer|also paid by|(second|other|additional|extra) payers?)\\b"),
        Role.PARTICIPANT to rx("\\b(paid for|split|(shared?|divided?) (with|by|between|among|amongst)|participants?|debtors?|owed by|who owes|for (whom|who)|attendees|beneficiar(y|ies)|members|people|partage|(dividido|repartido) entre|geteilt|aufgeteilt|diviso|participantes?)\\b|^(person|participant|member|name|friend) ?#? ?\\d+$"),
        Role.PAYER to rx("\\b(paid by|payers?|who paid|buyer|purchased by|bought by|spent by|cardholder|creditor|employee|paye par|payeur|pagado por|quien pago|pagador|bezahlt von|zahler|pago por|pagato da)\\b|^(name|person|who|by)$"),
        Role.PAYMENT to rx("\\b(payment|pay) (method|type)\\b|^(card|account|method|payment)$"),
        Role.IGNORE to rx("\\b(per|each) (person|head)\\b|\\b(balance|check|status|exchange rate|fx rate)\\b|^(id|#|no\\.?|rate|fx)$"),
        Role.DATE to rx("\\b(date|day|when|fecha|datum)\\b"),
        Role.CURRENCY to rx("\\b(curr?ency|ccy|moneda|devise|wahrung|moeda|valuta)\\b"),
        Role.SUBTOTAL to rx("\\b(sub ?total|pre ?tax|net)\\b"),
        Role.TAX to rx("\\b(tax|taxes|hst|gst|pst|vat|qst)\\b"),
        Role.TIP to rx("\\b(tip|gratuity)\\b"),
        Role.CATEGORY to rx("\\b(category|type|tag|class)\\b"),
        Role.AMOUNT to rx("\\b(item|expense|purchase|store|unit|product) (amount|price|cost|total|value)\\b"),
        Role.DESCRIPTION to rx("\\b(description|merchant|vendor|store|shop|items?|details?|what|expense|payee|paid to|where|restaurant|supplier|place|title|memo|purchases?|concepto|descripcion|beschreibung|libelle|descricao|descrizione)\\b"),
        Role.AMOUNT to rx("\\b(total|amount|price|cost|spent|value|debit|sum|paid|how much|importe|monto|montant|betrag|valor|importo|prix|precio|preis)\\b"),
    )
    /** Words that only mean this when what's in the column agrees. */
    private val hints = listOf(
        Role.DATE to rx("^(data|dia|jour|time)$"),
        Role.PARTICIPANT to rx("\\b(for|with|among|between|para|pour|fur|per|who|owes|shares?|consumers?|users?)\\b"),
    )
    private val single = setOf(Role.DATE, Role.DESCRIPTION, Role.AMOUNT, Role.CURRENCY, Role.PAYER, Role.SUBTOTAL, Role.TAX, Role.TIP, Role.PAYMENT, Role.CATEGORY)
    private val money = setOf(Role.AMOUNT, Role.SUBTOTAL, Role.TAX, Role.TIP, Role.CO_AMOUNT)

    private fun roleOf(words: String) = rules.firstOrNull { it.second.containsMatchIn(words) }?.first
    private fun roleFor(header: String) = roleOf(Words.plain(header))

    private fun Cell.amount() = number ?: if (text.any { it.isDigit() }) parseMoney(text) else null
    private fun fits(role: Role, data: List<Cell>): Boolean {
        val some = data.take(60); if (some.isEmpty()) return true
        fun most(test: (Cell) -> Boolean) = some.count(test) * 2 >= some.size
        return when (role) {
            Role.DATE -> most { it.isDate || DateText.parse(it.text, true) != null || DateText.parse(it.text, false) != null }
            in money -> most { !it.isDate && it.amount() != null }
            Role.PAYER, Role.CO_PAYER, Role.PARTICIPANT, Role.DESCRIPTION, Role.CATEGORY -> most { it.number == null && !it.isDate && it.text.any(Char::isLetter) }
            Role.CURRENCY -> most { it.number == null && Money.known(it.text) != null }
            else -> true
        }
    }

    private fun Cell.sign() = text.trim().lowercase().let { it in ON || it in OFF }
    /** Tick boxes, or the like, rather than names. */
    private fun ticks(data: List<Cell>) = data.isNotEmpty() && data.all { it.sign() || it.number == 0.0 || it.number == 1.0 } && data.any { it.sign() || it.number == 0.0 }

    fun detect(grid: Grid): Schema? {
        val headerRow = (0 until minOf(60, grid.rows.size)).map { r ->
            val labels = grid.rows[r].filter { !it.isBlank && it.number == null && !it.isDate && it.text.length < 60 }
            val numbers = grid.rows[r].count { it.number != null }
            r to labels.size + 3 * labels.count { roleFor(it.text) != null } - 2 * numbers
        }.filter { it.second >= 5 }.maxByOrNull { it.second * 100 - it.first }?.first ?: return null

        val last = (headerRow + 300).coerceAtMost(grid.rows.lastIndex)
        val used = mutableSetOf<Role>()
        val cols = mutableListOf<Column>(); val held = mutableMapOf<Int, List<Cell>>()
        // A merged header can span columns nobody has filled in yet.
        val width = maxOf(grid.width, grid.merges.filter { headerRow in it.row0..it.row1 }.maxOfOrNull { it.col1 + 1 } ?: 0).coerceAtMost(200)
        for (c in 0 until width) {
            val own = grid.cell(headerRow, c).text.trim()
            val merged = grid.merges.firstOrNull { headerRow in it.row0..it.row1 && it.hasColumn(c) && it.col0 < c }
            val data = (headerRow + 1..last).map { grid.cell(it, c) }.filter { !it.isBlank || it.isFormula }
            val prev = cols.lastOrNull()?.takeIf { it.index == c - 1 }
            // "Paid For" spread over several columns: either merged, or blank headers with entries beneath.
            val continues = own.isEmpty() && prev != null && (merged != null || (data.isNotEmpty() && prev.role == Role.PARTICIPANT))
            // A column of nothing but currencies speaks for itself.
            val currencies = own.isEmpty() && !continues && data.isNotEmpty() && data.none { it.isFormula } && data.all { it.number == null && Money.known(it.text) != null }
            val header = own.ifEmpty { if (continues) prev.header else if (currencies) "Currency" else "" }
            if (header.isEmpty()) continue
            val options = grid.validations.filter { v -> v.areas.any { it.hasColumn(c) && it.row1 > headerRow } }.flatMap { it.options }.distinct()
            held[c] = data

            val exact = roleFor(header)
            var role = when {
                data.isNotEmpty() && data.count { it.isFormula } * 2 > data.size -> Role.CALCULATED
                continues -> if (prev.role == Role.PARTICIPANT) Role.PARTICIPANT else Role.IGNORE
                prev?.role == Role.CO_PAYER && rx("^(paid|amount|amt|share|how much)").containsMatchIn(header) -> Role.CO_AMOUNT
                (exact == Role.PARTICIPANT || exact == Role.PAYER) && ticks(data) -> Role.OTHER
                exact != null && (exact !in money || fits(exact, data)) && !(exact == Role.PARTICIPANT && data.isNotEmpty() && data.all { it.number != null } && rx("people|members").containsMatchIn(header)) -> exact
                else -> roleOf(Words.corrected(header))?.takeIf { it != exact && it !in used && fits(it, data) } ?: when {
                    data.isNotEmpty() && data.all { it.isDate } && Role.DATE !in used -> Role.DATE
                    data.isNotEmpty() && Role.CURRENCY !in used && data.all { it.number == null && Money.known(it.text) != null } -> Role.CURRENCY
                    else -> Role.OTHER
                }
            }
            if (role in single && !used.add(role)) role = Role.OTHER
            cols += Column(c, header, role, options, several = options.isNotEmpty() && data.any { d -> d.text.trim() !in options && Names.split(d.text, emptySet(), options).let { l -> l.size > 1 && l.all { it.name in options } } })
        }
        fun data(c: Column) = held[c.index].orEmpty()
        fun replace(c: Column, by: Column) { cols[cols.indexOfFirst { it.index == c.index }] = by }

        // Names are read twice: first as they stand, then again knowing who there is.
        fun listed(roles: Set<Role>): List<String> {
            val named = cols.filter { it.role in roles && it.person == null }; val options = named.flatMap { it.options }.toSet()
            // The same few names fill a long sheet, so each different cell is only looked at once.
            val texts = named.flatMap { col -> (headerRow + 1..grid.rows.lastIndex).mapNotNullTo(linkedSetOf()) { r -> grid.cell(r, col.index).takeIf { !it.isFormula && it.number == null && it.text.isNotBlank() && !it.text.trim().equals(col.header, true) }?.text } }.distinct()
            val once = texts.flatMap { Names.split(it, emptySet(), options) }.map { it.name }
            val short = once.filter { ' ' !in it }.mapTo(HashSet(), Names::key)
            return options.toList() + texts.flatMap { Names.split(it, short, options) }.map { it.name }
        }
        val payers = listed(setOf(Role.PAYER, Role.CO_PAYER)).filterNot(Names::isGroup).mapTo(HashSet(), Names::key)
        for (c in cols.filter { it.role == Role.OTHER }) {
            val role = hints.firstOrNull { it.second.containsMatchIn(Words.plain(c.header)) }?.first ?: continue
            val some = data(c).take(60); if (role in used || some.isEmpty() || cols.any { it.role == role }) continue
            val agrees = if (role == Role.PARTICIPANT) some.count { d -> Names.split(d.text, payers, emptyList()).any { Names.key(it.name) in payers || Names.isGroup(it.name) && it.name.any(Char::isLetter) } } * 2 >= some.size else fits(role, some)
            if (agrees) { if (role in single) used += role; replace(c, c.copy(role = role)) }
        }

        fun total(c: Column) = rx("\\btotal\\b").containsMatchIn(Words.plain(c.header)) && !rx("\\b(per|running|so far|balance|cumulative|each|share|owe[ds]?)\\b").containsMatchIn(Words.plain(c.header)) && inside(c.header) == null
        // With a price and a total, the total is what was spent.
        cols.firstOrNull { it.role == Role.AMOUNT }?.takeIf { !total(it) }?.let { first ->
            val better = cols.firstOrNull { it.role == Role.OTHER && roleFor(it.header) == Role.AMOUNT && total(it) && data(it).isNotEmpty() && fits(Role.AMOUNT, data(it)) && !piles(grid, headerRow, last, first.index, it.index) }
            if (better != null) { replace(first, first.copy(role = Role.OTHER)); replace(better, better.copy(role = Role.AMOUNT)) }
        }
        if (cols.none { it.role == Role.AMOUNT || it.role == Role.DESCRIPTION || it.role == Role.DATE }) return null

        val style = if (cols.any { it.role == Role.PARTICIPANT }) null else perPerson(grid, headerRow, last, cols, payers)
        val nameCols = setOf(Role.PAYER, Role.CO_PAYER, Role.PARTICIPANT)
        val people = (listed(nameCols) + cols.filter { it.index != style?.everyone }.mapNotNull { it.person }).map { it.trim() }.filter { n -> n.isNotEmpty() && n.toDoubleOrNull() == null && !(Names.isGroup(n) && n.any(Char::isDigit)) }.distinctBy(Names::key).take(60)
        // Learn categories already in use when the sheet has no dropdown for them.
        val finished = cols.map { c ->
            if (c.role == Role.CATEGORY && c.options.isEmpty())
                c.copy(options = (headerRow + 1..grid.rows.lastIndex).map { grid.cell(it, c.index).text.trim() }.filter { it.isNotEmpty() }.distinct().take(20))
            else c
        }
        return Schema(headerRow, finished, people, extra(grid, headerRow, last, finished, ::data, ::total).copy(shares = style))
    }

    /** A currency named in a heading, as in "Amount (CAD)" or "Cost in USD". */
    private fun inside(header: String): String? = header.split(Regex("[^\\p{L}$€£¥₹]+")).firstNotNullOfOrNull { w ->
        w.takeIf { (it.length == 3 && it == it.uppercase()) || (it.length <= 3 && it.any { c -> c in "€£₹$" }) }?.let { Money.known(it) }?.takeIf { it != "$" && it in Money.rough || it == "SOL" }
    }

    /** Whether [sum] is a running total of [each]. */
    private fun piles(grid: Grid, header: Int, last: Int, each: Int, sum: Int): Boolean {
        var run = 0.0; var same = 0; var rows = 0
        for (r in header + 1..last) { run += grid.cell(r, each).amount() ?: continue; val s = grid.cell(r, sum).amount() ?: continue; rows++; if (abs(s - run) < 0.02) same++ }
        return rows > 1 && same == rows
    }

    private fun extra(grid: Grid, header: Int, last: Int, cols: List<Column>, data: (Column) -> List<Cell>, total: (Column) -> Boolean): Extra {
        fun of(role: Role) = cols.firstOrNull { it.role == role }
        fun num(r: Int, c: Column?) = c?.let { grid.cell(r, it.index).amount() }
        val rows = header + 1..last; val amount = of(Role.AMOUNT); val formulas = cols.filter { it.role == Role.CALCULATED }
        val rate = rx("\\b(exchange rate|fx rate|conversion rate|conversion|rate|fx)\\b"); val personal = rx("\\b(per|each|share|owe[ds]?|running|balance|split|tax|tip)\\b")
        var out = Extra()

        // A total worked out by the sheet, and which of the typed columns go into it.
        val qty = cols.firstOrNull { it.role == Role.OTHER && rx("^(qty|quantity|units?|count|nights?|how many|number|no of \\w+|#)$").containsMatchIn(Words.plain(it.header)) }
        val sum = formulas.firstOrNull { c -> (if (amount == null) roleFor(c.header) == Role.AMOUNT && !personal.containsMatchIn(Words.plain(c.header)) else total(c)) && data(c).any { it.number != null } && (amount == null || !piles(grid, header, last, amount.index, c.index)) }
        if (sum != null && amount == null) out = out.copy(total = sum.index)
        else if (sum != null && amount != null) {
            val tax = of(Role.TAX); val tip = of(Role.TIP)
            val ways = listOf(Triple(qty, tax, tip), Triple(qty, tax, null), Triple(qty, null, tip), Triple(qty, null, null), Triple(null, tax, tip), Triple(null, tax, null), Triple(null, null, tip)).distinct().filter { it.first != null || it.second != null || it.third != null }
            val checked = rows.filter { num(it, sum) != null && num(it, amount) != null }
            ways.firstOrNull { (q, x, t) -> checked.isNotEmpty() && checked.all { r -> abs(num(r, amount)!! * (if (q == null) 1.0 else num(r, q) ?: 0.0) + (num(r, x) ?: 0.0) + (num(r, t) ?: 0.0) - num(r, sum)!!) < 0.02 } && checked.any { r -> abs(num(r, sum)!! - num(r, amount)!!) >= 0.005 } }
                ?.let { (q, x, t) -> out = out.copy(total = sum.index, quantity = q?.index, withTax = x != null, withTip = t != null) }
        }
        if (of(Role.CURRENCY) == null) formulas.firstOrNull { c -> data(c).let { d -> d.isNotEmpty() && d.all { it.number == null && (it.isBlank || Money.known(it.text) != null) } && d.any { !it.isBlank } } }?.let { out = out.copy(currency = it.index) }

        // The same amounts in the main currency, or a rate on every row.
        val mixed = of(Role.CURRENCY) != null || out.currency != null || amount != null && data(amount).any { it.currency != null || Money.beside(it.text) != null }
        val named = amount?.let { inside(it.header) }
        if (mixed) {
            val spare = cols.filter { it.role == Role.OTHER || it.role == Role.CALCULATED || it.role == Role.IGNORE }.filter { it.index != out.total }
            val converted = spare.firstOrNull { c -> !personal.containsMatchIn(Words.plain(c.header)) && !rate.containsMatchIn(Words.plain(c.header)) && (inside(c.header) != null || rx("\\b(converted|equivalent|home currency|base currency)\\b").containsMatchIn(Words.plain(c.header))) && data(c).isNotEmpty() && fits(Role.AMOUNT, data(c)) }
            val code = of(Role.CURRENCY)?.index ?: out.currency; val home = converted?.let { inside(it.header) }
            // Entries already in the main currency have to come out the same, or it's something else.
            val agrees = converted != null && rows.all { r -> val a = num(r, amount); val b = num(r, converted); a == null || b == null || code == null || home == null || Money.canon(grid.cell(r, code).text) != Money.canon(home) || abs(a - b) < 0.02 }
            if (agrees) out = out.copy(converted = converted!!.index, base = home)
            else spare.firstOrNull { c -> rate.containsMatchIn(Words.plain(c.header)) && data(c).isNotEmpty() && fits(Role.AMOUNT, data(c)) && code != null }?.let { c ->
                val one = rows.firstOrNull { grid.cell(it, c.index).number == 1.0 }?.let { grid.cell(it, code!!).text.trim().ifEmpty { null } }
                val by = rows.mapNotNull { r -> grid.cell(r, c.index).let { it.number ?: Rates.parse(it.text) }?.let { Money.display(grid.cell(r, code!!).text) to it } }.filter { it.first.isNotEmpty() }.toMap()
                // Upside-down rates are left to Tally's own list instead.
                val base = inside(c.header) ?: one?.let(Money::display)
                if (base != null && !Rates.isTurned(base, by)) out = out.copy(rate = c.index, base = base)
            }
        }
        if (out.base == null && named != null) out = out.copy(base = named)

        of(Role.DATE)?.let { d ->
            val texts = data(d).filter { !it.isDate && it.number == null }.map { it.text }; val order = DateText.order(texts)
            out = out.copy(dayFirst = order, unclearDates = if (order != null) null else texts.firstOrNull { DateText.parse(it) == null && DateText.parse(it, true) != null }?.trim())
        }
        return out
    }

    private val belonging = rx("(?:['’]s)?(?:\\s*[-:]?\\s*(?:share|owes|owed|portion|part|split|cost|amount))?\\s*(?:\\([^)]*\\))?$")
    private val notNames = rx("\\b(\\w+ed|done|paid|check|notes?|tax|receipt|invoice|refund|business|personal|recurring|extra|total|sum|other|comments?|count|qty)\\b|\\?$")

    private val evenly = rx("^(?:shared?|split|divided?)(?: (?:evenly|equally|fairly|between|among|by|with|for))*\\??$")
    private val settled = rx("^(?:paid|sent|pending|received|done|settled|owe[sd]?|late|unpaid|maybe|tbd|.*\\?.*)$")

    /** Finds the columns headed with people's names, and how they're filled in. Marks them in [cols]. */
    private fun perPerson(grid: Grid, header: Int, last: Int, cols: MutableList<Column>, payers: Set<String>): ShareStyle? {
        if (payers.isEmpty()) return null
        fun person(c: Column) = belonging.replace(c.header.trim(), "").trim()
        fun cell(r: Int, c: Column) = grid.cell(r, c.index)
        val rows = (header + 1..last).filter { r -> cols.any { it.role == Role.PAYER && !cell(r, it).isBlank } }
        fun known(c: Column) = Names.key(person(c)) in payers
        fun everyone(c: Column) = !known(c) && (Names.isGroup(person(c).trimEnd('?', ' ')) || rx("^(?:shared?|split|divided?|for)\\b.* (?:all|every(?:one|body))\\??$").containsMatchIn(Words.plain(c.header)))
        fun even(c: Column) = evenly.containsMatchIn(Words.plain(c.header))
        fun own(r: Int, c: Column) = Names.key(cell(r, c).text) == Names.key(person(c))
        // Some sheets have their own word for it, or put the name under the name.
        val theirs = cols.filter { it.role == Role.OTHER && known(it) }; val ownNames = theirs.any { c -> rows.any { own(it, c) } }
        val word = theirs.flatMap { c -> rows.filter { !own(it, c) }.map { cell(it, c) } }.filter { !it.isBlank && !it.sign() && it.amount() == null }.map { it.text.trim().lowercase() }
            .takeIf { it.size > 1 && it.distinct().size == 1 }?.first()?.takeIf { it.length <= 12 && !settled.matches(it) }
        fun odd(c: Column) = notNames.containsMatchIn(Words.plain(c.header)) || even(c) || roleFor(c.header) != null
        fun could(c: Column) = (c.role == Role.OTHER || (c.role == Role.CALCULATED && !everyone(c))) && person(c).let { it.length in 1..30 && it.any(Char::isLetter) } &&
            rows.all { r -> cell(r, c).let { it.isBlank || it.sign() || it.amount() != null || (ownNames && own(r, c)) || it.text.trim().lowercase() == word } } && (known(c) || everyone(c) || rows.any { !cell(it, c).isBlank } && !odd(c))
        val hits = cols.indices.filter { known(cols[it]) && could(cols[it]) }.ifEmpty { return null }
        var run = hits.let { var a = it.first(); var b = a; while (b + 1 < cols.size && could(cols[b + 1])) b++; while (a > 0 && could(cols[a - 1])) a--
            // Someone who's had nothing yet has an empty column among the others.
            val among = (it.first()..it.last()).filter { i -> val c = cols[i]; c.role == Role.OTHER && !odd(c) && rows.all { r -> cell(r, c).isBlank } && person(c).any(Char::isLetter) }
            ((a..b) + it + among + cols.indices.filter { i -> everyone(cols[i]) && could(cols[i]) }.take(1)).distinct().sorted().map { i -> cols[i] } }
        val amount = cols.firstOrNull { it.role == Role.AMOUNT }
        fun values(r: Int, l: List<Column>) = l.mapNotNull { cell(r, it).takeIf { c -> !c.isBlank && !c.sign() }?.let { c -> if (c.text.trim().endsWith("%")) null else c.amount() } }
        fun adds(l: List<Column>) = rows.count { r -> val t = amount?.let { cell(r, it).amount() }; val v = values(r, l); t != null && t != 0.0 && v.isNotEmpty() && abs(v.sum() - t) <= 0.005 + 0.01 * l.size }
        val numeric = rows.count { values(it, run).isNotEmpty() }
        val named = run.filter { known(it) || everyone(it) }
        fun units(c: Column) = rows.all { r -> cell(r, c).let { it.isBlank || it.sign() || it.number == 0.0 || it.number == 1.0 } }
        val sure = run.filter { c -> known(c) || everyone(c) || rows.all { cell(it, c).isBlank } || (units(c) && named.all(::units)) }
        // A number beside the names might not be another person's share, so only the sums can say.
        if (numeric > 0 && run.size > named.size && adds(run) <= adds(named)) run = sure
        val all = run.firstOrNull(::everyone); run = run.filter { it == all || !everyone(it) }
        if (run.size - (if (all == null) 0 else 1) < 2) return null
        val money = numeric > 0 && adds(run) * 2 > numeric && rows.any { r -> values(r, run).any { it != 1.0 } }
        run.forEach { c -> cols[cols.indexOfFirst { it.index == c.index }] = c.copy(role = Role.PARTICIPANT, person = person(c)) }

        val cells = rows.flatMap { r -> run.map { cell(r, it) } }
        val together = all?.let { a -> rows.filter { r -> cell(r, a).let { !it.isBlank && it.text.trim().lowercase() !in OFF && it.number != 0.0 } } }.orEmpty()
        val allToo = together.count { r -> run.all { c -> cell(r, c).let { !it.isBlank && it.text.trim().lowercase() !in OFF && it.number != 0.0 } } } * 2 > together.size
        val about = ShareStyle(ShareStyle.Kind.MARK, everyone = all?.index, allToo = allToo, evenly = cols.firstOrNull { it.role == Role.OTHER && even(it) && ticks(rows.map { r -> cell(r, it) }.filter { c -> !c.isBlank }) }?.index, word = word, ownNames = ownNames)
        if (money) return about.copy(kind = ShareStyle.Kind.AMOUNT)
        val whole = rows.map { r -> run.mapNotNull { cell(r, it).number }.sum() }.filter { it > 0 }
        if (cells.any { it.text.trim().endsWith("%") } || (whole.isNotEmpty() && cells.any { it.number != null && it.number % 1 != 0.0 } && whole.all { abs(it - 1) < 0.011 }) || (whole.isNotEmpty() && whole.all { abs(it - 100) < 1.1 }))
            return about.copy(kind = ShareStyle.Kind.PERCENT, whole = if (whole.isNotEmpty() && whole.all { abs(it - 100) < 1.1 }) 100.0 else 1.0)
        fun word(c: Cell): Value = when { c.text.trim().equals("true", true) -> Value.Flag(true); c.text.trim().equals("false", true) -> Value.Flag(false); c.number != null -> Value.Number(c.number); else -> Value.Text(c.text.trim()) }
        fun usual(l: List<Cell>) = l.map(::word).groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
        val off = cells.filter { !it.isBlank && (it.text.trim().lowercase() in OFF || it.number == 0.0) }
        val on = cells.filter { !it.isBlank && it !in off }
        return about.copy(on = if (on.isNotEmpty() && on.all { it.number != null }) Value.Number(1.0) else usual(on.filter { it.number == null }) ?: Value.Text("x"), off = usual(off))
    }
}

/** Whether a cell still holds what was written to it. */
fun Value.isIn(cell: Cell) = when (this) {
    is Value.Clear -> cell.isBlank
    is Value.Text -> cell.text.removePrefix("'") == text
    is Value.Number -> cell.number == number
    is Value.Flag -> cell.text.trim().equals(on.toString(), true)
    is Value.Date -> cell.text == date.toString()
    is Value.Raw -> true
}

fun money(d: Double): String = BigDecimal(d).setScale(2, RoundingMode.HALF_UP).toPlainString()
