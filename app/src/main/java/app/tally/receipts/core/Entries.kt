package app.tally.receipts.core

import java.time.LocalDate

/** One saved line of the sheet. [row] is numbered from 1, as spreadsheets show it. */
class Entry(val row: Int, private val grid: Grid, private val schema: Schema) {
    private inner class Facts {
        val read = schema.debtPart(grid, row - 1)
        val payers = read.payers.map { it.name }
        val currency = read.currency?.let(Money::display)
        val title = first(Role.DESCRIPTION) ?: "Row $row"
        val category = first(Role.CATEGORY)
    }
    /** Worked out when first needed, so a long sheet can be listed without reading all of it. */
    private val facts by lazy(LazyThreadSafetyMode.PUBLICATION) { Facts() }
    val date get() = facts.read.date
    val total get() = facts.read.total
    val currency get() = facts.currency
    val payers get() = facts.payers
    val people get() = facts.read.participants
    val title get() = facts.title
    val category get() = facts.category
    /** The date as the sheet has it, for dates Tally can't read. */
    val dateText get() = first(Role.DATE)
    /** The typed cells, kept to tell later whether someone else has changed them. */
    val cells by lazy { schema.cells(grid, row - 1) }

    private fun first(role: Role) = schema.of(role).firstNotNullOfOrNull { c -> grid.cell(row - 1, c.index).text.trim().ifEmpty { null } }
    fun says(text: String) = schema.columns.any { grid.cell(row - 1, it.index).text.contains(text, ignoreCase = true) }

    companion object {
        /** Everything entered in the sheet, the last row first. */
        fun all(grid: Grid, schema: Schema, next: Int = schema.nextRow(grid)) = (next - 1 downTo schema.headerRow + 1).filter { schema.isRecord(grid, it) }.map { Entry(it + 1, grid, schema) }
    }
}

/** Ties keep the later row first, and entries missing the value being sorted always come last. */
enum class Sort(val label: String, val needs: Role?) {
    ADDED("Last in sheet", null), NEWEST("Newest date", Role.DATE), OLDEST("Oldest date", Role.DATE),
    HIGHEST("Highest price", Role.AMOUNT), LOWEST("Lowest price", Role.AMOUNT), NAME("Name, A to Z", Role.DESCRIPTION), PAYER("Who paid, A to Z", Role.PAYER);

    /** Prices are compared in the sheet's main currency. One that can't be converted counts as missing. */
    fun of(entries: List<Entry>, rates: Rates? = null): List<Entry> = when (this) {
        ADDED -> entries
        NEWEST -> entries.sortedWith(compareBy(nullsLast(reverseOrder<LocalDate>())) { it.date })
        OLDEST -> entries.sortedWith(compareBy(nullsLast<LocalDate>()) { it.date })
        HIGHEST -> entries.sortedWith(compareBy(nullsLast(reverseOrder<Double>())) { e -> if (rates == null) e.total else rates.value(e) })
        LOWEST -> entries.sortedWith(compareBy(nullsLast<Double>()) { e -> if (rates == null) e.total else rates.value(e) })
        NAME -> entries.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
        PAYER -> entries.sortedWith(compareBy(nullsLast(String.CASE_INSENSITIVE_ORDER)) { it.payers.firstOrNull() })
    }
}

/** What to show. Different kinds of choice must all match; within one kind, any of them will do. */
data class Filter(
    val text: String = "", val from: LocalDate? = null, val to: LocalDate? = null,
    /** As typed, so a half-finished number isn't rewritten. */
    val least: String = "", val most: String = "",
    val payers: Set<String> = emptySet(), val people: Set<String> = emptySet(), val categories: Set<String> = emptySet(), val currencies: Set<String> = emptySet(),
) {
    /** How many kinds of choice are in use. */
    val count get() = listOf(text.isNotBlank(), from != null || to != null, parseMoney(least) != null || parseMoney(most) != null, payers.isNotEmpty(), people.isNotEmpty(), categories.isNotEmpty(), currencies.isNotEmpty()).count { it }

    /** With one currency chosen, prices are in that one. Otherwise they're in the sheet's main currency. */
    fun of(entries: List<Entry>, rates: Rates? = null): List<Entry> {
        fun price(e: Entry) = if (rates == null || currencies.size == 1) e.total else rates.value(e)
        if (count == 0) return entries
        val words = text.trim(); val low = parseMoney(least); val high = parseMoney(most)
        fun Set<String>.lower() = mapTo(HashSet()) { it.lowercase() }
        val paid = payers.lower(); val split = people.lower(); val kinds = categories.lower()
        return entries.filter { e ->
            (from == null || e.date?.let { it >= from } == true) && (to == null || e.date?.let { it <= to } == true) &&
                (low == null || price(e)?.let { it >= low } == true) && (high == null || price(e)?.let { it <= high } == true) &&
                (paid.isEmpty() || e.payers.any { it.lowercase() in paid }) &&
                (split.isEmpty() || e.people.any { it.lowercase() in split || Names.meansEveryone(it) }) &&
                (kinds.isEmpty() || e.category?.lowercase() in kinds) && (currencies.isEmpty() || e.currency in currencies) &&
                (words.isEmpty() || e.says(words))
        }
    }
}

/** The values there are to filter by, most used first. */
class Choices(entries: List<Entry>) {
    val payers = common(entries.flatMap { it.payers })
    val people = common(entries.flatMap { it.people }.filterNot(Names::isGroup))
    val categories = common(entries.mapNotNull { it.category })
    val currencies = common(entries.mapNotNull { it.currency })
    val dates = entries.any { it.date != null }
    val amounts = entries.any { it.total != null }

    private fun common(all: List<String>) = all.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key }.distinctBy { it.lowercase() }.take(40)
}
