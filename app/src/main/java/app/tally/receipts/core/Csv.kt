package app.tally.receipts.core

import java.time.LocalDate

class Csv(text: String) {
    private val body = text.removePrefix("\uFEFF")
    private val newline = if ("\r\n" in body) "\r\n" else "\n"
    private val delimiter = body.lineSequence().firstOrNull().orEmpty().let { l -> listOf(',', ';', '\t').maxByOrNull { d -> l.count { it == d } }!! }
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
        Cell(s, s.trim().toDoubleOrNull(), false, runCatching { LocalDate.parse(s.trim()) }.isSuccess)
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
