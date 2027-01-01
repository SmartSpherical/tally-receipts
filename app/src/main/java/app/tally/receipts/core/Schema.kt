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
    fun of(role: Role) = columns.filter { it.role == role }
    fun has(role: Role) = columns.any { it.role == role }

    /** With one payer column restricted to a list, only as many payers fit as there are columns. */
    val maxPayers: Int
        get() = if (has(Role.CO_PAYER) || of(Role.PAYER).any { it.options.isNotEmpty() })
            of(Role.PAYER).size + of(Role.CO_PAYER).size else if (has(Role.PAYER)) 20 else 0
    val maxParticipants: Int
        get() = of(Role.PARTICIPANT).let { if (it.size == 1 && it[0].options.isEmpty()) 50 else it.size }

    fun withRoles(overrides: Map<Int, Role>) =
        copy(columns = columns.map { c -> overrides[c.index]?.takeIf { c.role != Role.CALCULATED }?.let { c.copy(role = it) } ?: c })

    /** First row below everything already entered. Pre-filled formulas and currencies don't count as entries. */
    fun nextRow(grid: Grid): Int {
        val inputs = columns.filter { it.role != Role.CALCULATED && it.role != Role.CURRENCY && it.role != Role.IGNORE }.map { it.index }
        for (r in grid.rows.indices.reversed()) {
            if (r <= headerRow) break
            if (inputs.any { c -> grid.cell(r, c).let { !it.isBlank && !it.isFormula } }) return r + 1
        }
        return headerRow + 1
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
                columns.firstOrNull { it.index == c.index + 1 && it.role == Role.CO_AMOUNT }?.let { out[it.index] = Value.Number(p.amount) }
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
            (headerRow + 1..grid.rows.lastIndex).map { grid.cell(it, col.index) }.filter { !it.isFormula }.flatMap { it.text.split(',', ';', '&') }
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

fun money(d: Double): String = BigDecimal(d).setScale(2, RoundingMode.HALF_UP).toPlainString()
