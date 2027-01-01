package app.tally.receipts.core

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate

/** What a spreadsheet column is for. This is how any layout is mapped onto a receipt. */
enum class Role(val label: String) {
    DATE("Date"), DESCRIPTION("Merchant or description"), AMOUNT("Total"), CURRENCY("Currency"),
    PAYER("Paid by"), CO_PAYER("Extra payer"), CO_AMOUNT("Extra payer's amount"), PARTICIPANT("Split between"),
    SUBTOTAL("Subtotal"), TAX("Tax"), TIP("Tip"), CATEGORY("Category"), PAYMENT("Payment method"),
    OTHER("Ask me each time"), IGNORE("Leave blank"), CALCULATED("Formula"),
}

data class Column(val index: Int, val header: String, val role: Role, val options: List<String> = emptyList())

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
)

data class Schema(val headerRow: Int, val columns: List<Column>, val people: List<String>) {
    private val byRole = columns.groupBy { it.role }
    private val typed = columns.filter { it.role != Role.CALCULATED }
    fun of(role: Role) = byRole[role].orEmpty()
    fun has(role: Role) = role in byRole

    /** With one payer column restricted to a list, only as many payers fit as there are columns. */
    val maxPayers: Int
        get() = if (has(Role.CO_PAYER) || of(Role.PAYER).any { it.options.isNotEmpty() })
            of(Role.PAYER).size + of(Role.CO_PAYER).size else if (has(Role.PAYER)) 20 else 0
    val maxParticipants: Int
        get() = of(Role.PARTICIPANT).let { if (it.size == 1 && it[0].options.isEmpty()) 50 else it.size }

    private val payerColumns = of(Role.PAYER) + of(Role.CO_PAYER)
    private val amountColumns by lazy { of(Role.CO_PAYER).associateWith(::findAmountColumn) }
    private fun amountColumn(payer: Column) = amountColumns[payer]

    /** Where an extra payer's amount goes: beside their name, or under a matching "Paid 2" heading elsewhere. */
    private fun findAmountColumn(payer: Column): Column? {
        val amounts = of(Role.CO_AMOUNT)
        return amounts.firstOrNull { it.index == payer.index + 1 }
            ?: amounts.firstOrNull { a -> a.header.trim().equals("Paid ${payerColumns.indexOf(payer) + 1}", true) && of(Role.CO_PAYER).none { it.index == a.index - 1 } }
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
        copy(columns = columns.map { c -> overrides[c.index]?.takeIf { c.role != Role.CALCULATED }?.let { c.copy(role = it) } ?: c })

    /** First row below everything already entered. Pre-filled formulas and currencies don't count as entries. */
    fun nextRow(grid: Grid): Int {
        for (r in grid.rows.indices.reversed()) {
            if (r <= headerRow) break
            if (isEntry(grid, r)) return r + 1
        }
        return headerRow + 1
    }

    fun isEntry(grid: Grid, row: Int) = columns.any { c ->
        c.role != Role.CALCULATED && c.role != Role.CURRENCY && c.role != Role.IGNORE && grid.cell(row, c.index).let { !it.isBlank && !it.isFormula }
    }

    /** The typed part of a row, kept to tell later whether someone else has changed it. */
    fun cells(grid: Grid, row: Int): Map<Int, Cell> = typed.associate { it.index to grid.cell(row, it.index) }

    fun unchanged(cells: Map<Int, Cell>, grid: Grid, row: Int) = cells.all { (c, was) ->
        grid.cell(row, c).let { now -> now.isFormula == was.isFormula && (was.isFormula || now.text == was.text) }
    }

    /** The reverse of [toRow]: what an existing row says. */
    fun read(cells: Map<Int, Cell>) = read(brief = false) { cells[it.index] ?: Cell.EMPTY }

    /** Just the parts of a row that decide who owes what, which is much quicker over a long sheet. */
    fun debtPart(grid: Grid, row: Int) = read(brief = true) { grid.cell(row, it.index) }

    private fun day(s: String) = if (s.length < 10) null else runCatching { LocalDate.parse(s) }.getOrNull()

    private fun read(brief: Boolean, cell: (Column) -> Cell): Draft {
        fun text(role: Role) = of(role).firstOrNull()?.let { cell(it).text.trim() } ?: ""
        fun num(role: Role) = of(role).firstOrNull()?.let(cell)?.let { it.number ?: parseMoney(it.text) }
        // A column without a dropdown may hold several names, even if more columns were added later.
        fun names(cols: List<Column>) = cols.flatMap { c -> if (c.options.isEmpty() && (cols.size == 1 || c.role == Role.PAYER)) cell(c).text.split(',', ';', '&') else listOf(cell(c).text) }
        fun List<String>.clean() = map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val payerCols = payerColumns
        val amounts = of(Role.CO_PAYER).associate { c -> cell(c).text.trim() to amountColumn(c)?.let(cell)?.takeIf { !it.isFormula }?.number }
        val payers = names(payerCols).clean().mapIndexed { i, n -> Payer(n, if (i == 0) null else amounts[n]) }
        val participants = names(of(Role.PARTICIPANT)).clean()
        if (brief) return Draft(day(text(Role.DATE)), total = num(Role.AMOUNT), currency = text(Role.CURRENCY).ifEmpty { null }, payers = payers, participants = participants)
        return Draft(
            date = day(text(Role.DATE)), merchant = text(Role.DESCRIPTION), total = num(Role.AMOUNT),
            currency = text(Role.CURRENCY).ifEmpty { null }, subtotal = num(Role.SUBTOTAL), tax = num(Role.TAX), tip = num(Role.TIP), payment = text(Role.PAYMENT),
            payers = payers, participants = participants,
            extras = columns.filter { it.role == Role.OTHER || it.role == Role.CATEGORY }.associate { it.index to cell(it).text.trim() }.filterValues { it.isNotEmpty() },
        )
    }

    /** Only the cells that differ between [old] and [new], so an edit leaves everything else in the row as it was. */
    fun changes(cells: Map<Int, Cell>, old: Draft, new: Draft): Map<Int, Value> {
        val a = toRow(old); val b = toRow(new)
        val touched = (a.keys + b.keys).filter { a[it] != b[it] }.toMutableSet()
        // Names can sit in any of their columns, so a changed list is written out whole.
        if (old.payers != new.payers) touched += (of(Role.PAYER) + of(Role.CO_PAYER) + of(Role.CO_AMOUNT).filter { cells[it.index]?.isFormula != true || it.index in b }).map { it.index }
        if (old.participants != new.participants) touched += of(Role.PARTICIPANT).map { it.index }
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
            .filter { c -> grid.cell(row, c).let { !it.isBlank || it.isFormula } && grid.cell(next, c).let { it.isBlank && !it.isFormula } }
            .associateWith { Value.Clear }
    }

    fun toRow(d: Draft): Map<Int, Value> {
        val out = sortedMapOf<Int, Value>()
        fun text(role: Role, s: String?) { if (!s.isNullOrBlank()) of(role).firstOrNull()?.let { out[it.index] = Value.Text(s.trim()) } }
        fun num(role: Role, n: Double?) { if (n != null) of(role).firstOrNull()?.let { out[it.index] = Value.Number(n) } }
        d.date?.let { date -> of(Role.DATE).firstOrNull()?.let { out[it.index] = Value.Date(date) } }
        text(Role.DESCRIPTION, d.merchant); text(Role.CURRENCY, d.currency); text(Role.PAYMENT, d.payment)
        num(Role.AMOUNT, d.total); num(Role.SUBTOTAL, d.subtotal); num(Role.TAX, d.tax); num(Role.TIP, d.tip)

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
        if (who.size == 1) text(Role.PARTICIPANT, d.participants.joinToString(", "))
        else d.participants.zip(who).forEach { (n, c) -> out[c.index] = Value.Text(n) }

        d.extras.forEach { (i, s) ->
            val role = columns.firstOrNull { it.index == i }?.role
            if (s.isNotBlank() && (role == Role.OTHER || role == Role.CATEGORY))
                out[i] = s.trim().toDoubleOrNull()?.takeIf { role == Role.OTHER && !s.trim().startsWith("0") }?.let { Value.Number(it) } ?: Value.Text(s.trim())
        }
        return out
    }
}

object SchemaDetector {
    private fun rx(s: String) = Regex(s, RegexOption.IGNORE_CASE)
    private val rules = listOf(
        Role.CO_AMOUNT to rx("^paid\\s*[2-9]$"),
        Role.CO_PAYER to rx("\\b(payer\\s*[2-9]|co-?payer|also paid by|(second|other|additional|extra) payers?)\\b"),
        Role.PARTICIPANT to rx("\\b(paid for|split|shared (with|by|between)|participants?|debtors?|owed by|who owes|for whom|attendees|beneficiar(y|ies)|members|people)\\b"),
        Role.PAYER to rx("\\b(paid by|payers?|who paid|buyer|purchased by|bought by|spent by|cardholder|creditor|employee)\\b|^(name|person|who|by)$"),
        Role.PAYMENT to rx("\\b(payment|pay) (method|type)\\b|^(card|account|method|payment)$"),
        Role.IGNORE to rx("\\bper (person|head)\\b|\\b(balance|check|status|exchange rate)\\b|^(id|#|no\\.?)$"),
        Role.DATE to rx("\\b(date|day|when)\\b"),
        Role.CURRENCY to rx("\\b(curr?ency|ccy)\\b"),
        Role.SUBTOTAL to rx("\\b(sub-?\\s?total|pre-?tax|net)\\b"),
        Role.TAX to rx("\\b(tax|taxes|hst|gst|pst|vat|qst)\\b"),
        Role.TIP to rx("\\b(tip|gratuity)\\b"),
        Role.CATEGORY to rx("\\b(category|type|tag|class)\\b"),
        Role.DESCRIPTION to rx("\\b(description|merchant|vendor|store|shop|items?|details?|what|expense|payee|where|restaurant|supplier|place|title|memo)\\b"),
        Role.AMOUNT to rx("\\b(total|amount|price|cost|spent|value|debit|sum|paid)\\b"),
    )
    private val single = setOf(Role.DATE, Role.DESCRIPTION, Role.AMOUNT, Role.CURRENCY, Role.PAYER, Role.SUBTOTAL, Role.TAX, Role.TIP, Role.PAYMENT, Role.CATEGORY)

    private fun roleFor(header: String) = rules.firstOrNull { it.second.containsMatchIn(header.trim()) }?.first

    fun detect(grid: Grid): Schema? {
        val headerRow = (0 until minOf(15, grid.rows.size)).map { r ->
            val labels = grid.rows[r].filter { !it.isBlank && it.number == null && !it.isDate && it.text.length < 60 }
            val numbers = grid.rows[r].count { it.number != null }
            r to labels.size + 3 * labels.count { roleFor(it.text) != null } - 2 * numbers
        }.filter { it.second >= 5 }.maxByOrNull { it.second * 100 - it.first }?.first ?: return null

        val last = (headerRow + 300).coerceAtMost(grid.rows.lastIndex)
        val used = mutableSetOf<Role>()
        val cols = mutableListOf<Column>()
        // A merged header can span columns nobody has filled in yet.
        val width = maxOf(grid.width, grid.merges.filter { headerRow in it.row0..it.row1 }.maxOfOrNull { it.col1 + 1 } ?: 0).coerceAtMost(200)
        for (c in 0 until width) {
            val own = grid.cell(headerRow, c).text.trim()
            val merged = grid.merges.firstOrNull { headerRow in it.row0..it.row1 && it.hasColumn(c) && it.col0 < c }
            val data = (headerRow + 1..last).map { grid.cell(it, c) }.filter { !it.isBlank || it.isFormula }
            val prev = cols.lastOrNull()?.takeIf { it.index == c - 1 }
            // "Paid For" spread over several columns: either merged, or blank headers with entries beneath.
            val continues = own.isEmpty() && prev != null && (merged != null || (data.isNotEmpty() && prev.role == Role.PARTICIPANT))
            val header = own.ifEmpty { if (continues) prev.header else "" }
            if (header.isEmpty()) continue
            val options = grid.validations.filter { v -> v.areas.any { it.hasColumn(c) && it.row1 > headerRow } }.flatMap { it.options }.distinct()

            var role = when {
                data.isNotEmpty() && data.count { it.isFormula } * 2 > data.size -> Role.CALCULATED
                continues -> if (prev.role == Role.PARTICIPANT) Role.PARTICIPANT else Role.IGNORE
                prev?.role == Role.CO_PAYER && rx("^(paid|amount|amt|share|how much)").containsMatchIn(header) -> Role.CO_AMOUNT
                else -> roleFor(header) ?: when {
                    data.isNotEmpty() && data.all { it.isDate } && Role.DATE !in used -> Role.DATE
                    else -> Role.OTHER
                }
            }
            if (role in single && !used.add(role)) role = Role.OTHER
            cols += Column(c, header, role, options)
        }
        if (cols.none { it.role == Role.AMOUNT || it.role == Role.DESCRIPTION || it.role == Role.DATE }) return null

        val nameCols = cols.filter { it.role in setOf(Role.PAYER, Role.CO_PAYER, Role.PARTICIPANT) }
        val people = (nameCols.flatMap { it.options } + nameCols.flatMap { col ->
            // The same few names fill a long sheet, so each different cell is only looked at once.
            (headerRow + 1..grid.rows.lastIndex).mapNotNullTo(linkedSetOf()) { r -> grid.cell(r, col.index).takeIf { !it.isFormula }?.text }.flatMap { it.split(',', ';', '&') }
        }).map { it.trim() }.filter { it.isNotEmpty() && it.toDoubleOrNull() == null }.distinctBy { it.lowercase() }.take(60)
        // Learn categories already in use when the sheet has no dropdown for them.
        val finished = cols.map { c ->
            if (c.role == Role.CATEGORY && c.options.isEmpty())
                c.copy(options = (headerRow + 1..grid.rows.lastIndex).map { grid.cell(it, c.index).text.trim() }.filter { it.isNotEmpty() }.distinct().take(20))
            else c
        }
        return Schema(headerRow, finished, people)
    }
}

fun parseMoney(s: String): Double? {
    val t = s.filter { it.isDigit() || it == '.' || it == ',' || it == '-' }
    val decimal = maxOf(t.lastIndexOf('.'), t.lastIndexOf(','))
    val hasCents = decimal >= 0 && t.length - decimal - 1 in 1..2
    return (if (hasCents) t.take(decimal).filter { it.isDigit() || it == '-' } + "." + t.drop(decimal + 1) else t.filter { it.isDigit() || it == '-' }).toDoubleOrNull()
}

/** Whether a cell still holds what was written to it. */
fun Value.isIn(cell: Cell) = when (this) {
    is Value.Clear -> cell.isBlank
    is Value.Text -> cell.text.removePrefix("'") == text
    is Value.Number -> cell.number == number
    is Value.Date -> cell.text == date.toString()
    is Value.Raw -> true
}

fun money(d: Double): String = BigDecimal(d).setScale(2, RoundingMode.HALF_UP).toPlainString()
