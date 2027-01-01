package app.tally.receipts.core

/** Something the quick reader doesn't handle, so the thorough one should read this sheet instead. */
internal class NotSimple : Exception() { override fun fillInStackTrace() = this }

/**
 * Reads the rows of a worksheet several times faster than a general XML parser. It only accepts the plain
 * form that spreadsheet apps normally write and throws [NotSimple] at anything else, never guessing.
 */
internal class FastCells(private val b: ByteArray, private var p: Int, private val end: Int) {
    fun interface Sink { fun cell(row: Int, col: Int, type: String?, style: Int, formula: Boolean, value: String?) }

    private var ref = -1; private var refEnd = 0; private var style = 0; private var type: String? = null

    fun read(limit: Int, out: Sink) = try { rows(limit, out) } catch (e: IndexOutOfBoundsException) { throw NotSimple() }

    private fun rows(limit: Int, out: Sink) {
        var row = -1
        while (true) {
            space(); if (p >= end) return
            take("<row"); val empty = attributes()
            row = if (ref < 0) row + 1 else int(ref, refEnd) - 1
            if (row < 0) throw NotSimple()
            if (row >= limit) return
            if (empty) continue
            var col = -1
            while (true) {
                space()
                if (b[p + 1] == SLASH) { take("</row"); space(); take(">"); break }
                take("<c"); val blank = attributes(); col = if (ref < 0) col + 1 else column()
                val t = type; val s = style; var formula = false; var v: String? = null
                while (!blank) {
                    space()
                    if (b[p + 1] == SLASH) { take("</c"); space(); take(">"); break }
                    when (b[p + 1].toInt().toChar()) {
                        'v' -> { take("<v"); v = if (attributes()) "" else text().also { take("</v>") } }
                        'f' -> { take("<f"); formula = true; if (!attributes()) { text(false); take("</f>") } }
                        'i' -> {
                            take("<is"); if (attributes()) continue
                            space(); take("<t"); val w = if (attributes()) "" else text().also { take("</t>") }
                            if (t == "inlineStr") v = (v ?: "") + w
                            space(); take("</is>")
                        }
                        else -> throw NotSimple()
                    }
                }
                out.cell(row, col, t, s, formula, v)
            }
        }
    }

    private fun space() { while (p < end && b[p] <= 32 && b[p] >= 0) p++ }

    private fun take(s: String) { for (ch in s) if (b[p++].toInt() != ch.code) throw NotSimple() }

    /** Reads to the end of a tag, noting r, s and t. True when the tag closes itself. */
    private fun attributes(): Boolean {
        ref = -1; style = 0; type = null
        while (true) {
            val before = p; space()
            when (b[p]) { GT -> { p++; return false }; SLASH -> { p++; take(">"); return true } }
            if (p == before) throw NotSimple() // the tag's name goes on, so it's a different tag
            val name = p; while (b[p] != EQUALS) { if (b[p] <= 32 || b[p] == GT) throw NotSimple(); p++ }
            val length = p - name; p++
            val quote = b[p++]; if (quote != '"'.code.toByte() && quote != '\''.code.toByte()) throw NotSimple()
            val from = p; while (b[p] != quote) p++
            if (length == 1) when (b[name].toInt().toChar()) {
                'r' -> { ref = from; refEnd = p }
                's' -> style = int(from, p)
                't' -> type = String(b, from, p - from, Charsets.UTF_8).let { t -> TYPES.firstOrNull { it == t } ?: throw NotSimple() }
            }
            p++
        }
    }

    private fun text(wanted: Boolean = true): String {
        val from = p; var plain = true
        while (b[p] != LT) { if (b[p] == '&'.code.toByte() || b[p] == '\r'.code.toByte()) plain = false; p++ }
        if (!wanted) return ""
        val s = String(b, from, p - from, Charsets.UTF_8)
        return if (plain) s else ENTITY.replace(s.replace("\r\n", "\n").replace('\r', '\n')) { m ->
            when (val e = m.groupValues[1]) {
                "amp" -> "&"; "lt" -> "<"; "gt" -> ">"; "quot" -> "\""; "apos" -> "'"
                else -> {
                    val code = if (e.startsWith("#x")) e.drop(2).toIntOrNull(16) else if (e.startsWith("#")) e.drop(1).toIntOrNull() else null
                    if (code == null || !Character.isValidCodePoint(code)) throw NotSimple()
                    String(Character.toChars(code))
                }
            }
        }
    }

    private fun int(from: Int, to: Int): Int {
        if (to <= from || to - from > 9) throw NotSimple()
        var n = 0; for (i in from until to) { val d = b[i] - 48; if (d !in 0..9) throw NotSimple(); n = n * 10 + d }
        return n
    }

    private fun column(): Int {
        var n = 0; var i = ref
        while (i < refEnd) { val u = b[i].toInt() and 0xDF; if (u !in 65..90) break; n = n * 26 + (u - 64); i++ }
        if (i == ref || i - ref > 3) throw NotSimple()
        return n - 1
    }

    companion object {
        private const val LT = '<'.code.toByte(); private const val GT = '>'.code.toByte(); private const val SLASH = '/'.code.toByte(); private const val EQUALS = '='.code.toByte()
        private val TYPES = listOf("s", "n", "str", "b", "e", "inlineStr", "d")
        private val ENTITY = Regex("&([^;]*);?")

        /** Where the rows are, or null when the sheet isn't in the expected form. */
        fun rowsIn(b: ByteArray): IntRange? {
            val head = String(b, 0, minOf(b.size, 200), Charsets.ISO_8859_1)
            if (!head.trimStart('\u00EF', '\u00BB', '\u00BF').startsWith("<")) return null
            Regex("encoding\\s*=\\s*[\"']([^\"']*)").find(head.substringBefore("?>"))?.let { if (it.groupValues[1].lowercase() !in setOf("utf-8", "us-ascii")) return null }
            val open = find(b, "<sheetData>", 0, 1); if (open < 0) return null
            val close = find(b, "</sheetData>", b.size - 12, -1); if (close < open) return null
            return open + 11 until close
        }

        private fun find(b: ByteArray, s: String, from: Int, step: Int): Int {
            val t = s.toByteArray(); var i = from
            while (i >= 0 && i <= b.size - t.size) { if (b[i] == t[0] && t.indices.all { b[i + it] == t[it] }) return i; i += step }
            return -1
        }
    }
}
