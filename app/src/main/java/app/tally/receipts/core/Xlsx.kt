package app.tally.receipts.core

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.StringReader
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.xml.parsers.SAXParserFactory

/**
 * A small .xlsx editor. It changes only the cells it is asked to and copies every other byte of the
 * workbook (charts, styles, formulas, images) through untouched.
 */
class Xlsx private constructor(private val parts: LinkedHashMap<String, ByteArray>) {
    private class SheetRef(val name: String, val path: String, val hidden: Boolean)

    private val sheets: List<SheetRef>
    private val shared: List<String>
    private val dateStyles: Set<Int>
    private val moneyStyles: Map<Int, String>
    private val date1904: Boolean
    val sheetNames get() = sheets.filter { !it.hidden }.map { it.name }

    init {
        val rels = mutableMapOf<String, String>()
        sax(part("xl/_rels/workbook.xml.rels")) { n, a -> if (n == "Relationship") rels[a("Id")!!] = a("Target")!! }
        val list = mutableListOf<SheetRef>(); var d1904 = false
        sax(part("xl/workbook.xml")) { n, a ->
            if (n == "sheet") rels[a("r:id")]?.let { t ->
                val path = if (t.startsWith("/")) t.drop(1) else "xl/$t"
                if (path in parts) list += SheetRef(a("name")!!, path, a("state") in setOf("hidden", "veryHidden"))
            }
            if (n == "workbookPr") d1904 = a("date1904") in setOf("1", "true")
        }
        sheets = list; date1904 = d1904
        shared = parts["xl/sharedStrings.xml"]?.let { readShared(it) } ?: emptyList()
        val styles = parts["xl/styles.xml"]?.let { readStyles(it) }; dateStyles = styles?.first ?: emptySet(); moneyStyles = styles?.second ?: emptyMap()
        require(sheets.isNotEmpty()) { "This doesn't look like a spreadsheet." }
    }

    private fun part(name: String) = parts[name] ?: throw IllegalArgumentException("This doesn't look like an .xlsx file.")

    /** The top of a tab, enough to tell what it's for. A small tab is read whole. */
    fun preview(name: String): Grid {
        val ref = sheets.first { it.name == name }
        return if (parts[ref.path]!!.size < 200_000) grid(name) else Grid(name, readCells(ref, null, PREVIEW_ROWS).first)
    }

    private val grids = ConcurrentHashMap<String, Grid>()
    /** Kept once read, since [parts] never change. */
    fun grid(name: String): Grid = grids[name] ?: read(name).also { grids[name] = it }

    private fun read(name: String): Grid {
        val ref = sheets.first { it.name == name }
        val rules = mutableListOf<Pair<List<Area>, String>>()
        val (rows, merges) = readCells(ref, rules)
        val cache = mutableMapOf(name to rows)
        val validations = rules.mapNotNull { (areas, f) ->
            val options = if (f.startsWith("\"")) f.trim('"').split(',').map { it.trim() }
            else parseArea(f)?.let { (sheet, area) ->
                val src = cache.getOrPut(sheet ?: name) { sheets.firstOrNull { it.name == sheet }?.let { readCells(it, null).first } ?: emptyList() }
                (area.row0..minOf(area.row1, src.lastIndex)).flatMap { r -> (area.col0..area.col1).map { src[r].getOrNull(it)?.text?.trim() ?: "" } }
            } ?: emptyList()
            options.filter { it.isNotEmpty() }.distinct().takeIf { it.isNotEmpty() }?.let { Validation(areas, it) }
        }
        return Grid(name, rows, merges, validations)
    }

    /** [quick] is only turned off to check that both readers agree. */
    internal fun readCells(name: String, quick: Boolean) = readCells(sheets.first { it.name == name }, null, quick = quick)

    private fun readCells(ref: SheetRef, rules: MutableList<Pair<List<Area>, String>>?, limit: Int = Int.MAX_VALUE, quick: Boolean = true): Pair<List<List<Cell>>, List<Area>> {
        val xml = parts[ref.path]!!
        val span = if (quick) FastCells.rowsIn(xml) else null
        if (span != null) try {
            val rows = ArrayList<MutableList<Cell>>()
            FastCells(xml, span.first, span.last + 1).read(limit) { r, c, t, s, f, v -> place(ref, rows, r, c, t, s, f, v) }
            // Everything around the rows, such as merged cells and dropdowns, still goes through the full parser.
            val merges = if (limit < Int.MAX_VALUE) emptyList() else parse(ref, xml.copyOfRange(0, span.first) + xml.copyOfRange(span.last + 1, xml.size), rules, limit).second
            return rows to merges
        } catch (e: NotSimple) { rules?.clear() }
        return parse(ref, xml, rules, limit)
    }

    private fun place(ref: SheetRef, rows: MutableList<MutableList<Cell>>, row: Int, col: Int, type: String?, style: Int, formula: Boolean, v: String?) {
        if (col >= 200 || (v == null && !formula)) return
        if (row >= MAX_ROWS) {
            // Ignoring these would make the next receipt overwrite one of them.
            require(formula || v.isNullOrBlank()) { "\"${ref.name}\" has more than %,d rows, which is too many for Tally.".format(MAX_ROWS) }
            return
        }
        while (rows.size <= row) rows += ArrayList<Cell>(12)
        val r = rows[row]; while (r.size <= col) r += Cell.EMPTY
        val n = if (type == null || type == "n") v?.toDoubleOrNull() else null
        val isDate = n != null && style in dateStyles
        val s = when {
            type == "b" -> if (v == "1" || v.equals("true", true)) "TRUE" else "FALSE"
            type == "s" -> shared.getOrElse(v?.toIntOrNull() ?: -1) { "" }
            isDate -> Dates.fromSerial(n!! + if (date1904) 1462 else 0).toString()
            n != null && n % 1.0 == 0.0 && n < 1e15 -> n.toLong().toString()
            else -> v ?: ""
        }
        r[col] = Cell(s, n, formula, isDate, if (n != null && !isDate) moneyStyles[style] else null)
    }

    private fun parse(ref: SheetRef, xml: ByteArray, rules: MutableList<Pair<List<Area>, String>>?, limit: Int): Pair<List<List<Cell>>, List<Area>> {
        val rows = mutableListOf<MutableList<Cell>>(); val merges = mutableListOf<Area>()
        val handler = object : Handler() {
            var row = -1; var col = -1; var type: String? = null; var style = 0; var formula = false
            var v: String? = null; var list = false; var sqref = ""; var f1 = ""
            override fun startElement(u: String?, l: String?, q: String, a: Attributes) {
                text.setLength(0)
                when (q.substringAfter(':')) {
                    "row" -> { row = a.getValue("r")?.toInt()?.minus(1) ?: (row + 1); col = -1; if (row >= limit) throw Enough() }
                    "c" -> {
                        col = a.getValue("r")?.let(::columnOf) ?: (col + 1)
                        type = a.getValue("t"); style = a.getValue("s")?.toInt() ?: 0; formula = false; v = null
                    }
                    "f" -> if (q == "f") formula = true
                    "mergeCell" -> a.getValue("ref")?.let { parseArea(it) }?.let { merges += it.second }
                    "dataValidation" -> { list = a.getValue("type") == "list"; sqref = a.getValue("sqref") ?: ""; f1 = "" }
                }
            }
            override fun endElement(u: String?, l: String?, q: String) {
                when (q.substringAfter(':')) {
                    "v" -> v = text.toString()
                    "t" -> if (type == "inlineStr") v = (v ?: "") + text
                    "c" -> place(ref, rows, row, col, type, style, formula, v)
                    "formula1" -> f1 = f1.ifEmpty { text.toString().trim() }
                    "sqref" -> sqref = text.toString()
                    "dataValidation" -> if (list && f1.isNotEmpty()) rules?.add(sqref.trim().split(' ').mapNotNull { parseArea(it)?.second } to f1)
                }
            }
        }
        try { SAXParserFactory.newInstance().newSAXParser().parse(ByteArrayInputStream(xml), handler) } catch (e: Enough) { }
        return rows to merges
    }

    fun raw(sheet: String, row: Int, columns: Set<Int>): Map<Int, Value> {
        val xml = parts[sheets.first { it.name == sheet }.path]!!.decodeToString()
        val cells = findRow(xml, row)?.let { parseRow(xml.substring(it.bodyStart, it.bodyEnd)) } ?: sortedMapOf()
        return columns.associateWith { c -> cells[c]?.let { Value.Raw(it) } ?: Value.Clear }
    }

    /** Writes [values] (by column) into a row, returning the whole new file. [carry] copies formulas down from the row above. New cells can look [like] another column's. */
    fun write(sheet: String, row: Int, values: Map<Int, Value>, carry: Boolean = true, like: Int? = null): ByteArray {
        val ref = sheets.first { it.name == sheet }
        var xml = parts[ref.path]!!.decodeToString()
        require("<sheetData" in xml) { "This spreadsheet uses a format the app can't edit safely." }
        xml = xml.replaceFirst(Regex("<sheetData\\s*/>"), "<sheetData></sheetData>")
        val target = findRow(xml, row); val above = findRow(xml, row - 1)
        val cells = target?.let { parseRow(xml.substring(it.bodyStart, it.bodyEnd)) } ?: sortedMapOf()
        val aboveCells = above?.let { parseRow(xml.substring(it.bodyStart, it.bodyEnd)) } ?: sortedMapOf()
        val edited = parts.toMutableMap() as LinkedHashMap<String, ByteArray>

        for ((col, value) in values) {
            val old = cells[col]
            if (old != null && "<f" in old) {
                require(!Regex("<f\\b[^>]*\\sref=").containsMatchIn(old)) { "${columnLetters(col)}${row + 1} holds a formula that other cells rely on. Change it in the spreadsheet itself." }
                dropCalcChain(edited)
            }
            var style = attr(old ?: aboveCells[col] ?: like?.let { cells[it] } ?: "", "s")?.toInt()
            if (value is Value.Date && (style == null || style !in dateStyles)) {
                style = attr(aboveCells[col] ?: "", "s")?.toInt()?.takeIf { it in dateStyles } ?: dateStyles.minOrNull() ?: addDateStyle(edited)
            }
            val head = "<c r=\"${columnLetters(col)}${row + 1}\"" + (style?.let { " s=\"$it\"" } ?: "")
            cells[col] = when (value) {
                is Value.Clear -> "$head/>"
                is Value.Raw -> value.data
                is Value.Flag -> "$head t=\"b\"><v>${if (value.on) 1 else 0}</v></c>"
                is Value.Number -> "$head><v>${value.number.toBigDecimal().toPlainString()}</v></c>"
                is Value.Date -> "$head><v>${Dates.toSerial(value.date) - if (date1904) 1462 else 0}</v></c>"
                is Value.Text -> "$head t=\"inlineStr\"><is><t xml:space=\"preserve\">${escape(value.text)}</t></is></c>"
            }
        }
        // Carry formulas down when the sheet doesn't already have them on the new row.
        if (carry && values.values.any { it !is Value.Clear }) aboveCells.forEach { (col, c) ->
            val f = Regex("<f>([^<]*)</f>").find(c)?.groupValues?.get(1)
            if (f != null && col !in values && cells[col]?.contains("<f") != true)
                cells[col] = "<c r=\"${columnLetters(col)}${row + 1}\"${attr(c, "s")?.let { " s=\"$it\"" } ?: ""}><f>${shiftDown(f)}</f></c>"
        }
        val body = cells.values.joinToString("")
        xml = if (target != null) {
            val open = xml.substring(target.start, target.openEnd).removeSuffix("/>").removeSuffix(">").replace(Regex("\\sspans=\"[^\"]*\""), "") + ">"
            xml.substring(0, target.start) + open + body + "</row>" + xml.substring(target.end)
        } else {
            val at = insertionPoint(xml, row)
            xml.substring(0, at) + "<row r=\"${row + 1}\">$body</row>" + xml.substring(at)
        }
        edited[ref.path] = xml.encodeToByteArray()
        edited["xl/workbook.xml"] = recalcOnOpen(part("xl/workbook.xml").decodeToString()).encodeToByteArray()
        return zip(edited)
    }

    private class RowSpan(val start: Int, val openEnd: Int, val bodyStart: Int, val bodyEnd: Int, val end: Int)

    private fun findRow(xml: String, row: Int): RowSpan? {
        var i = xml.indexOf("<sheetData")
        while (true) {
            i = xml.indexOf("<row", i + 1); if (i < 0) return null
            val gt = xml.indexOf('>', i)
            if (rowNumber(xml, i, gt) != row + 1) continue
            if (xml[gt - 1] == '/') return RowSpan(i, gt + 1, gt + 1, gt + 1, gt + 1)
            val close = xml.indexOf("</row>", gt)
            return RowSpan(i, gt + 1, gt + 1, close, close + 6)
        }
    }

    /** The r="…" of the row tag between [from] and [to], or 0. Called for every row, so it avoids a regex. */
    private fun rowNumber(xml: String, from: Int, to: Int): Int {
        var i = from
        while (true) {
            i = xml.indexOf("r=\"", i + 1); if (i < 0 || i >= to) return 0
            if (xml[i - 1].isWhitespace()) return xml.substring(i + 3, xml.indexOf('"', i + 3)).toIntOrNull() ?: 0
        }
    }

    private fun insertionPoint(xml: String, row: Int): Int {
        var i = xml.indexOf("<sheetData")
        while (true) {
            i = xml.indexOf("<row", i + 1); if (i < 0) return xml.indexOf("</sheetData>")
            if (rowNumber(xml, i, xml.indexOf('>', i)) > row + 1) return i
        }
    }

    private fun parseRow(body: String) = sortedMapOf<Int, String>().also { out ->
        Regex("<c\\b[^>]*?(?:/>|>.*?</c>)", RegexOption.DOT_MATCHES_ALL).findAll(body).forEach { m ->
            attr(m.value, "r")?.let { out[columnIndex(it.takeWhile { ch -> ch.isLetter() })] = m.value }
        }
    }

    private fun addDateStyle(edited: MutableMap<String, ByteArray>): Int? {
        val xml = edited["xl/styles.xml"]?.decodeToString() ?: return null
        val m = Regex("<cellXfs\\b[^>]*>(.*?)</cellXfs>", RegexOption.DOT_MATCHES_ALL).find(xml) ?: return null
        val n = Regex("<xf\\b").findAll(m.groupValues[1]).count()
        val block = "<cellXfs count=\"${n + 1}\">${m.groupValues[1]}<xf numFmtId=\"14\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\" applyNumberFormat=\"1\"/></cellXfs>"
        edited["xl/styles.xml"] = xml.replaceRange(m.range, block).encodeToByteArray()
        return n
    }

    /** Excel's optional list of formula cells. It rebuilds it, but complains if it names a cell that no longer has one. */
    private fun dropCalcChain(edited: MutableMap<String, ByteArray>) {
        if (edited.remove("xl/calcChain.xml") == null) return
        for ((name, tag) in listOf("[Content_Types].xml" to "Override", "xl/_rels/workbook.xml.rels" to "Relationship"))
            edited[name]?.let { edited[name] = it.decodeToString().replace(Regex("<$tag\\b[^>]*calcChain[^>]*/>"), "").encodeToByteArray() }
    }

    private fun recalcOnOpen(xml: String): String {
        val m = Regex("<calcPr\\b([^>]*?)/>").find(xml)
            ?: return Regex("</definedNames>|</sheets>").findAll(xml).last().let { xml.substring(0, it.range.last + 1) + "<calcPr fullCalcOnLoad=\"1\"/>" + xml.substring(it.range.last + 1) }
        return xml.replaceRange(m.range, "<calcPr${m.groupValues[1].replace(Regex("\\s*fullCalcOnLoad=\"[^\"]*\""), "")} fullCalcOnLoad=\"1\"/>")
    }

    companion object {
        private const val MAX_BYTES = 80L * 1024 * 1024
        const val MAX_ROWS = 50_000
        /** Further down than columns are worked out from. */
        private const val PREVIEW_ROWS = 320

        /** Stops reading once there's enough for a preview. */
        private class Enough : org.xml.sax.SAXException()

        private fun columnOf(ref: String): Int {
            var n = 0
            for (ch in ref) { val u = ch.uppercaseChar(); if (u !in 'A'..'Z') break; n = n * 26 + (u - 'A' + 1) }
            return n - 1
        }

        fun open(bytes: ByteArray): Xlsx {
            val parts = LinkedHashMap<String, ByteArray>(); var size = 0L
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    if (e.isDirectory) continue
                    val out = ByteArrayOutputStream(); val buf = ByteArray(16384)
                    while (true) { val n = zip.read(buf); if (n < 0) break; size += n; require(size < MAX_BYTES) { "This spreadsheet is too large." }; out.write(buf, 0, n) }
                    parts[e.name] = out.toByteArray()
                }
            }
            return Xlsx(parts)
        }

        private fun zip(parts: Map<String, ByteArray>) = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { z -> parts.forEach { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } }
        }.toByteArray()

        internal fun attr(tag: String, name: String) = Regex("\\s$name=\"([^\"]*)\"").find(tag.substringBefore('>'))?.groupValues?.get(1)

        /** Moves relative row references down one, leaving $-locked rows, text and function names alone. */
        internal fun shiftDown(f: String) = Regex("\"[^\"]*\"|'[^']*'|(?<![A-Za-z0-9_.$])(\\$?[A-Z]{1,3})(\\d+)(?![A-Za-z0-9_(.])").replace(f) { m ->
            if (m.groupValues[2].isEmpty()) m.value else m.groupValues[1] + (m.groupValues[2].toInt() + 1)
        }

        private fun escape(s: String) = s.filter { it >= ' ' || it == '\n' }.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

        private abstract class Handler : DefaultHandler() {
            val text = StringBuilder()
            override fun characters(ch: CharArray, s: Int, n: Int) { text.append(ch, s, n) }
            override fun resolveEntity(p: String?, s: String?) = InputSource(StringReader(""))
        }

        private fun sax(bytes: ByteArray, onStart: (String, (String) -> String?) -> Unit) =
            SAXParserFactory.newInstance().newSAXParser().parse(ByteArrayInputStream(bytes), object : Handler() {
                override fun startElement(u: String?, l: String?, q: String, a: Attributes) = onStart(q) { a.getValue(it) }
            })

        private fun readShared(bytes: ByteArray): List<String> {
            val out = mutableListOf<String>()
            SAXParserFactory.newInstance().newSAXParser().parse(ByteArrayInputStream(bytes), object : Handler() {
                val item = StringBuilder(); var phonetic = false
                override fun startElement(u: String?, l: String?, q: String, a: Attributes) { text.setLength(0); if (q == "si") item.setLength(0); if (q == "rPh") phonetic = true }
                override fun endElement(u: String?, l: String?, q: String) { when (q) { "t" -> if (!phonetic) item.append(text); "rPh" -> phonetic = false; "si" -> out += item.toString() } }
            })
            return out
        }

        private val sign = Regex("\\[\\$([^\\]-]+)[^\\]]*]|(?:CA|US|MX|NZ|HK|[ACRS])?[$]|[€£¥₹₩฿]")

        /** Which styles show dates, and which show a currency. */
        private fun readStyles(bytes: ByteArray): Pair<Set<Int>, Map<Int, String>> {
            val formats = mutableMapOf<Int, String>(); val out = mutableSetOf<Int>(); val money = mutableMapOf<Int, String>(); var inXfs = false; var i = 0
            SAXParserFactory.newInstance().newSAXParser().parse(ByteArrayInputStream(bytes), object : Handler() {
                override fun startElement(u: String?, l: String?, q: String, a: Attributes) {
                    when (q) {
                        "numFmt" -> formats[a.getValue("numFmtId").toInt()] = a.getValue("formatCode")
                        "cellXfs" -> inXfs = true
                        "xf" -> if (inXfs) {
                            val id = a.getValue("numFmtId")?.toInt() ?: 0
                            val code = formats[id]?.replace(Regex("\"[^\"]*\"|\\[[^]]*]|\\\\."), "")?.lowercase()
                            if (id in 14..17 || id == 22 || (code != null && 'y' in code || code != null && 'd' in code)) out += i
                            else (formats[id]?.let { f -> sign.find(f)?.let { it.groupValues[1].ifEmpty { it.value } } } ?: "$".takeIf { id in 5..8 || id == 44 })?.let { Money.known(it.trim()) }?.let { money[i] = it }
                            i++
                        }
                    }
                }
                override fun endElement(u: String?, l: String?, q: String) { if (q == "cellXfs") inXfs = false }
            })
            return out to money
        }
    }
}
