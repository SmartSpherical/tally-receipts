package app.tally.receipts.core

import java.time.LocalDate
import java.time.temporal.ChronoUnit

data class Cell(
    val text: String = "",
    val number: Double? = null,
    val isFormula: Boolean = false,
    val isDate: Boolean = false,
    /** From the cell's format, when that shows a currency the text leaves out. */
    val currency: String? = null,
) {
    val isBlank get() = text.isBlank()

    companion object { val EMPTY = Cell() }
}

/** Zero-based, inclusive. */
data class Area(val row0: Int, val col0: Int, val row1: Int, val col1: Int) {
    fun hasColumn(c: Int) = c in col0..col1
}

data class Validation(val areas: List<Area>, val options: List<String>)

data class Grid(
    val name: String,
    val rows: List<List<Cell>>,
    val merges: List<Area> = emptyList(),
    val validations: List<Validation> = emptyList(),
) {
    val width by lazy { rows.maxOfOrNull { it.size } ?: 0 }
    fun cell(r: Int, c: Int) = rows.getOrNull(r)?.getOrNull(c) ?: Cell.EMPTY
}

sealed interface Value {
    data class Text(val text: String) : Value
    data class Number(val number: Double) : Value
    /** A tick box, or a plain TRUE or FALSE. */
    data class Flag(val on: Boolean) : Value
    /** [styled] when the cell already shows dates its own way, so the sheet's format is kept. */
    data class Date(val date: LocalDate, val styled: Boolean = false) : Value
    /** A cell exactly as its source stored it, so a change can be undone without losing anything. */
    data class Raw(val data: String) : Value
    data object Clear : Value
}

object Dates {
    private val epoch = LocalDate.of(1899, 12, 30)
    fun toSerial(d: LocalDate) = ChronoUnit.DAYS.between(epoch, d)
    fun fromSerial(n: Double): LocalDate = epoch.plusDays(n.toLong())
}

fun columnLetters(index: Int): String {
    var n = index + 1
    val out = StringBuilder()
    while (n > 0) { out.insert(0, 'A' + (n - 1) % 26); n = (n - 1) / 26 }
    return out.toString()
}

fun columnIndex(letters: String) = letters.fold(0) { n, ch -> n * 26 + (ch.uppercaseChar() - 'A' + 1) } - 1

/** Parses A1, $A$1:B9, A2:A or Sheet!A1:B2. Open ends run to [maxRow]. */
fun parseArea(ref: String, maxRow: Int = 1_048_575): Pair<String?, Area>? {
    val bang = ref.lastIndexOf('!')
    val sheet = if (bang >= 0) ref.substring(0, bang).trim('\'').replace("''", "'") else null
    val parts = ref.substring(bang + 1).replace("$", "").split(':')
    val re = Regex("([A-Za-z]{1,3})(\\d*)")
    val a = re.matchEntire(parts[0]) ?: return null
    val b = re.matchEntire(parts.getOrElse(1) { parts[0] }) ?: return null
    val r0 = a.groupValues[2].toIntOrNull()?.minus(1) ?: 0
    val r1 = b.groupValues[2].toIntOrNull()?.minus(1) ?: maxRow
    return sheet to Area(r0, columnIndex(a.groupValues[1]), r1, columnIndex(b.groupValues[1]))
}
