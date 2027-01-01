package app.tally.receipts.core

import java.time.LocalDate

class Csv(text: String) {
    private val body = text.removePrefix("\uFEFF")
    private val newline = if ("\r\n" in body) "\r\n" else "\n"
    private val delimiter = separator()

    /** The one that divides the most of the first lines into the same number of parts, as a title may come before the headings. */
    private fun separator(): Char {
        val lines = body.lineSequence().filter { it.isNotBlank() }.take(20).toList()
        return listOf(',', ';', '\t').maxByOrNull { d ->
            val counts = lines.map { l -> var quoted = false; l.count { if (it == '"') quoted = !quoted; it == d && !quoted } }.filter { it > 0 }
            counts.groupingBy { it }.eachCount().maxOfOrNull { (n, times) -> n * times } ?: 0
        }!!
    }
    private val rows = parse()

    private fun parse(): MutableList<MutableList<String>> {
        val out = mutableListOf(mutableListOf<String>()); val cur = StringBuilder(); var quoted = false; var i = 0
        while (i < body.length) {
            val ch = body[i]
            when {
                quoted && ch == '"' && body.getOrNull(i + 1) == '"' -> { cur.append('"'); i++ }
                ch == '"' -> quoted = !quoted
                !quoted && ch == delimiter -> { out.last() += cur.toString(); cur.setLength(0) }
                !quoted && ch == '\n' -> { out.last() += cur.toString(); cur.setLength(0); out += mutableListOf<String>() }
                !quoted && ch == '\r' -> Unit
                else -> cur.append(ch)
            }
            i++
        }
        if (cur.isNotEmpty() || out.last().isNotEmpty()) out.last() += cur.toString()
        if (out.last().isEmpty()) out.removeAt(out.lastIndex)
        return out
    }

    fun grid(name: String) = Grid(name, rows.map { r -> r.map { s ->
        val t = s.trim(); val first = t.firstOrNull()
        // Checked cheaply first: trying to read every word as a number and a date is slow in a long file.
        Cell(s, if (first != null && (first.isDigit() || first in "+-.")) t.toDoubleOrNull() else null, false,
            t.length == 10 && t[4] == '-' && t[7] == '-' && runCatching { LocalDate.parse(t) }.isSuccess)
    } })

    fun raw(row: Int, columns: Set<Int>): Map<Int, Value> = columns.associateWith { Value.Raw(rows.getOrNull(row)?.getOrNull(it) ?: "") }

    fun write(row: Int, values: Map<Int, Value>): String {
        val copy = rows.map { it.toMutableList() }.toMutableList()
        while (copy.size <= row) copy += MutableList(rows.firstOrNull()?.size ?: 0) { "" }
        values.forEach { (c, v) ->
            while (copy[row].size <= c) copy[row] += ""
            copy[row][c] = when (v) {
                is Value.Clear -> ""
                is Value.Raw -> v.data
                is Value.Date -> v.date.toString()
                is Value.Flag -> if (v.on) "TRUE" else "FALSE"
                is Value.Number -> v.number.toBigDecimal().toPlainString()
                // A receipt must never be able to plant a formula.
                is Value.Text -> if (v.text.firstOrNull() in setOf('=', '+', '-', '@')) "'" + v.text else v.text
            }
        }
        while (copy.isNotEmpty() && copy.last().all { it.isEmpty() }) copy.removeAt(copy.lastIndex)
        return copy.joinToString(newline, postfix = newline) { r -> r.joinToString(delimiter.toString()) { s ->
            if (s.any { it == delimiter || it == '"' || it == '\n' }) "\"" + s.replace("\"", "\"\"") + "\"" else s } }
    }
}
