package app.tally.receipts

import app.tally.receipts.core.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate

class CoreTest {
    @Test fun recentSpreadsheets() {
        val day = LocalDate.of(2027, 1, 1)
        fun sheet(n: Int, tab: String = "Expenses") = Recent("google:$n", "Sheet $n", tab, day)
        var list = emptyList<Recent>()
        for (n in 1..Recents.MAX) list = Recents.opened(list, sheet(n))
        assertEquals(Recents.MAX, list.size); assertEquals("google:${Recents.MAX}", list.first().stored)
        // Opening one again moves it up and remembers its new tab, without a second copy.
        list = Recents.opened(list, sheet(3, "Trips"))
        assertEquals(Recents.MAX, list.size); assertEquals(sheet(3, "Trips"), list.first()); assertEquals(1, list.count { it.stored == "google:3" })
        // A full list drops the oldest, but never the one with automatic reminders.
        list = Recents.opened(list, sheet(99), keep = "google:1")
        assertEquals(Recents.MAX, list.size); assertTrue(list.any { it.stored == "google:1" }); assertTrue(list.none { it.stored == "google:2" })
    }

    private val today = LocalDate.of(2027, 1, 1)
    private fun receipt(vararg rows: String) = rows.flatMapIndexed { i, r ->
        val y = i * 40; val h = if (i == 0) 34 else 22
        r.split("|").mapIndexed { j, t -> OcrLine(t, j * 300, y, j * 300 + t.length * 10, y + h) }
    }
    private fun grid(vararg rows: String) = Csv(rows.joinToString("\n")).grid("S")

    @Test fun restaurantReceipt() {
        val d = ReceiptParser.parse(receipt("SAKURA SUSHI", "123 Queen St W", "416-555-0199", "12/19/2026 7:42 PM", "Salmon Roll|12.95", "Party Tray|48.00",
            "Subtotal|60.95", "HST 13%|7.92", "Total|$68.87", "VISA ****1234", "Tip|12.40", "Grand Total|$81.27"), today)
        assertEquals("Sakura Sushi", d.merchant); assertEquals(LocalDate.of(2026, 12, 19), d.date)
        assertEquals(81.27, d.total!!, 0.0); assertEquals(60.95, d.subtotal!!, 0.0); assertEquals(7.92, d.tax!!, 0.0); assertEquals(12.40, d.tip!!, 0.0)
        assertEquals("CAD", d.currency); assertEquals("Visa", d.payment)
    }
    @Test fun misreadLogoUsesPrintedName() {
        val d = ReceiptParser.parse(receipt("NonNa", "Nonna Pizzeria", "12 Example Ave", "Sampletown, ON A1A 1A1", "HST#123456789", "Server: Pat", "Check #1|Table 2",
            "Guest Count: 9", "Ordered:|2026-12-09 1:35 p.m.", "Margherita|$3.57", "Funghi|$3.71", "Marinara|$3.71",
            "Subtotal|$10.99", "Gratuity (18.00%)|$1.98", "HST|$1.68", "Total|$14.65", "$1USD = $1.40 CAD"), today)
        assertEquals("Nonna Pizzeria", d.merchant); assertEquals(LocalDate.of(2026, 12, 9), d.date)
        assertEquals(14.65, d.total!!, 0.0); assertEquals(10.99, d.subtotal!!, 0.0); assertEquals(1.98, d.tip!!, 0.0); assertEquals(1.68, d.tax!!, 0.0)
        assertEquals("Costco", ReceiptParser.parse(receipt("COSTCO", "Costco welcomes you", "Milk|4.29"), today).merchant)
    }
    @Test fun trickyReceipts() {
        val a = ReceiptParser.parse(receipt("Costco Wholesale", "TOTAL ITEMS SOLD 4", "SUBTOTAL|1,204.10", "TAX|96.33", "TOTAL", "1,300.43", "CASH|1,400.00", "CHANGE|99.57", "2026-11-05"), today)
        assertEquals(1300.43, a.total!!, 0.0); assertEquals(LocalDate.of(2026, 11, 5), a.date)
        val b = ReceiptParser.parse(receipt("Café Lune", "14 mars", "25/12/2026", "Total|23,50 €"), today)
        assertEquals(23.5, b.total!!, 0.0); assertEquals("EUR", b.currency); assertEquals(LocalDate.of(2026, 12, 25), b.date)
        val c = ReceiptParser.parse(receipt("Corner Shop", "Milk|4.29", "Bread|3.50", "Dec 3, 2026"), today)
        assertEquals(4.29, c.total!!, 0.0); assertEquals(LocalDate.of(2026, 12, 3), c.date)
        assertNull(ReceiptParser.parse(emptyList(), today).total)
    }
    @Test fun adaptsToDifferentColumns() {
        val work = SchemaDetector.detect(grid("Receipt log 2026,,,,", "When,Vendor,Category,Pre-tax,Tax,Total,Project code", "2026-01-02,Staples,Office,10,1.3,11.3,A1"))!!
        assertEquals(1, work.headerRow)
        assertEquals(listOf(Role.DATE, Role.DESCRIPTION, Role.CATEGORY, Role.SUBTOTAL, Role.TAX, Role.AMOUNT, Role.OTHER), work.columns.map { it.role })
        assertEquals(listOf("Office"), work.columns[2].options)
        val trip = SchemaDetector.detect(grid("Item,Cost,Paid by,Split between", "Hotel,300,Sam,\"Sam, Alex, Jo\""))!!
        assertEquals(listOf("Sam", "Alex", "Jo"), trip.people)
        val row = trip.toRow(Draft(merchant = "Taxi", total = 20.0, payers = listOf(Payer("Alex"), Payer("Jo")), participants = listOf("Sam", "Jo")))
        assertEquals(Value.Text("Alex, Jo"), row[2]); assertEquals(Value.Text("Sam, Jo"), row[3])
        assertNull(SchemaDetector.detect(grid("hello", "1,2")))
    }
    @Test fun csvIsSafeAndReversible() {
        val src = "Date,Item,Amount\n2026-01-01,\"Tea, green\",4.5\n"
        val csv = Csv(src); val s = SchemaDetector.detect(csv.grid("x"))!!; val r = s.nextRow(csv.grid("x"))
        val out = csv.write(r, s.toRow(Draft(LocalDate.of(2026, 2, 3), "=HYPERLINK(1)", 5.0)))
        assertTrue(out, out.endsWith("2026-02-03,'=HYPERLINK(1),5.0\n"))
        assertEquals(src, Csv(out).write(r, mapOf(0 to Value.Clear, 1 to Value.Clear, 2 to Value.Clear)))
    }
    @Test fun editTouchesOnlyWhatChanged() {
        val src = "Date,Item,Amount,Paid by,Notes\n14 Dec,NonNa,$14.65,\"Alex, Jo\",x\n2026-12-28,Cafe,12.5,Alex,\n"
        val csv = Csv(src); val g = csv.grid("S"); val s = SchemaDetector.detect(g)!!; val cells = s.cells(g, 1); val old = s.read(cells)
        assertEquals(listOf("Alex", "Jo"), old.payers.map { it.name }); assertEquals(14.65, old.total!!, 0.0); assertNull(old.date)
        assertTrue(s.changes(cells, old, old).isEmpty())
        val edit = s.changes(cells, old, old.copy(merchant = "Nonna Pizzeria")); assertEquals(setOf(1), edit.keys)
        val out = csv.write(1, edit); assertEquals(src.replace("NonNa", "Nonna Pizzeria"), out)
        assertEquals(src, Csv(out).write(1, csv.raw(1, edit.keys)))
        assertEquals(Value.Clear, s.changes(cells, old, old.copy(extras = emptyMap()))[4])
        assertFalse(s.unchanged(cells, Csv(out).grid("S"), 1)); assertTrue(s.unchanged(cells, g, 1))
        val clear = s.clearing(g, 1); val gone = csv.write(1, clear); val h = Csv(gone).grid("S")
        assertFalse(s.isEntry(h, 1)); assertEquals(g.rows[2], h.rows[2]); assertEquals(3, s.nextRow(h)); assertEquals(src, Csv(gone).write(1, csv.raw(1, clear.keys)))
    }
    @Test fun editKeepsPayerColumnsTidy() {
        val g = grid("Date,Item,Total,Paid by,Payer 2,Paid 2,Split between,,Person,Owes", "2026-12-01,Cab,30,Sam,Alex,10,\"Sam, Jo\",,Jo,15", "2026-12-02,Tea,5,Sam,,,Jo,,Sam,0")
        val s = SchemaDetector.detect(g)!!; val cells = s.cells(g, 1); val old = s.read(cells)
        assertEquals(listOf(Payer("Sam"), Payer("Alex", 10.0)), old.payers)
        assertEquals(mapOf(3 to Value.Text("Alex"), 4 to Value.Clear, 5 to Value.Clear), s.changes(cells, old, old.copy(payers = listOf(Payer("Alex")))))
        assertEquals("a table to the side is left alone", (0..6).toSet(), s.clearing(g, 1).keys)
    }
    private fun workbook(rows: String, styles: String = "<styleSheet><cellXfs count=\"2\"><xf numFmtId=\"0\"/><xf numFmtId=\"14\"/></cellXfs></styleSheet>"): ByteArray = java.io.ByteArrayOutputStream().also { o -> java.util.zip.ZipOutputStream(o).use { z ->
        mapOf("[Content_Types].xml" to "<Types><Override PartName=\"/xl/calcChain.xml\" ContentType=\"c\"/></Types>",
            "xl/workbook.xml" to "<workbook><sheets><sheet name=\"S\" r:id=\"r1\"/></sheets></workbook>",
            "xl/_rels/workbook.xml.rels" to "<Relationships><Relationship Id=\"r1\" Target=\"worksheets/s.xml\"/><Relationship Id=\"r2\" Target=\"calcChain.xml\"/></Relationships>",
            "xl/calcChain.xml" to "<calcChain><c r=\"C2\"/></calcChain>",
            "xl/styles.xml" to styles,
            "xl/worksheets/s.xml" to "<worksheet><sheetData>$rows</sheetData></worksheet>",
        ).forEach { (n, b) -> z.putNextEntry(java.util.zip.ZipEntry(n)); z.write(b.toByteArray()); z.closeEntry() } } }.toByteArray()
    @Test fun excelEditDeleteAndUndo() {
        fun t(r: String, v: String) = "<c r=\"$r\" t=\"inlineStr\"><is><t>$v</t></is></c>"
        val head = "<row r=\"1\">${t("A1", "Date")}${t("B1", "Item")}${t("C1", "Amount")}${t("D1", "Running total")}</row>"
        fun row(n: Int, amount: String) = "<row r=\"$n\"><c r=\"A$n\" s=\"1\"><v>46000</v></c>${t("B$n", "Shop$n")}<c r=\"C$n\">$amount</c><c r=\"D$n\"><f>SUM(C\$2:C$n)</f><v>1</v></c></row>"
        val x = Xlsx.open(workbook(head + row(2, "<f>4+5</f><v>9</v>") + row(3, "<v>7</v>") + row(4, "<v>8</v>")))
        val g = x.grid("S"); val s = SchemaDetector.detect(g)!!; val cells = s.cells(g, 1); val old = s.read(cells)
        val named = Xlsx.open(x.write("S", 1, s.changes(cells, old, old.copy(merchant = "New & better")), carry = false)).grid("S")
        assertEquals("New & better", named.cell(1, 1).text); assertTrue("amount formula survives", named.cell(1, 2).isFormula)
        val clear = s.clearing(g, 1); assertEquals(setOf(0, 1, 2), clear.keys)
        val deletedBytes = x.write("S", 1, clear, carry = false); val deleted = Xlsx.open(deletedBytes); val d = deleted.grid("S")
        assertFalse(s.isEntry(d, 1)); assertTrue(d.cell(1, 3).isFormula); assertEquals(g.rows.drop(2), d.rows.drop(2)); assertEquals(4, s.nextRow(d))
        assertFalse(deletedBytes.decodeToString().contains("calcChain"))
        assertEquals(g.rows, Xlsx.open(deleted.write("S", 1, x.raw("S", 1, clear.keys), carry = false)).grid("S").rows)
        val shared = Xlsx.open(workbook(head + row(2, "<f t=\"shared\" ref=\"C2:C3\" si=\"0\">1+1</f><v>2</v>")))
        assertThrows(IllegalArgumentException::class.java) { shared.write("S", 1, mapOf(2 to Value.Number(3.0)), carry = false) }
    }
    @Test fun longSheets() {
        fun t(r: String, v: String) = "<c r=\"$r\" t=\"inlineStr\"><is><t>$v</t></is></c>"
        val header = "<row r=\"1\">${t("A1", "Date")}${t("B1", "Item")}${t("C1", "Amount")}</row>"
        fun rows(n: Int) = header + (2..n).joinToString("") { "<row spans=\"1:3\" r=\"$it\"><c r=\"A$it\" s=\"1\"><v>46000</v></c>${t("B$it", "Shop$it")}<c r=\"C$it\"><v>$it</v></c></row>" }
        val x = Xlsx.open(workbook(rows(30_000))); val name = x.sheetNames.first()
        // The top alone is enough to recognise the columns.
        assertTrue(x.preview(name).rows.size < 400)
        val g = x.grid(name); val s = SchemaDetector.detect(g)!!
        assertEquals(s.columns.map { it.role }, SchemaDetector.detect(x.preview(name))!!.columns.map { it.role })
        // A new entry goes after the last row, however far down that is.
        assertEquals(30_000, s.nextRow(g))
        val after = Xlsx.open(x.write(name, 30_000, mapOf(1 to Value.Text("New"), 2 to Value.Number(5.0)))).grid(name)
        assertEquals(30_001, after.rows.size); assertEquals("New", after.cell(30_000, 1).text); assertEquals(g.rows, after.rows.take(30_000))
        // Too long to read whole is refused, never cut short.
        val long = Xlsx.open(workbook(rows(Xlsx.MAX_ROWS + 1)))
        assertThrows(IllegalArgumentException::class.java) { long.grid(long.sheetNames.first()) }
    }

    @Test fun payerShares() {
        fun dollars(total: Double, vararg t: String?) = Share.split(total, t.toList(), false)
        fun percent(total: Double, vararg t: String?) = Share.split(total, t.toList(), true)
        assertEquals(listOf(10.0, 20.0), dollars(30.0, null, "20").amounts)
        assertEquals(listOf(5.0, 20.0, 5.0), dollars(30.0, "", "20", "").amounts)
        assertEquals(listOf(33.34, 33.33, 33.33), dollars(100.0, null, null, null).amounts)
        assertEquals(listOf(7.5, 22.5), percent(30.0, "25", null).amounts)
        assertEquals(listOf(3.34, 3.33, 3.33), percent(10.0, "33.33", "33.33%", "33,33").amounts)
        for (bad in listOf(dollars(30.0, null, "31"), dollars(30.0, "10", "10"), dollars(30.0, null, "-5"), dollars(30.0, null, "x"), percent(30.0, "60", "50"), percent(30.0, "60", "30"))) assertNotNull(bad.problem)
        // Switching units and back never moves a cent.
        for (total in listOf(0.03, 19.99, 1234.56, 98765.43)) for (part in listOf(0.01, 7.77, 1000.1)) if (part <= total) {
            val p = Share.convert(total, money(part), true); assertEquals("$part of $total", money(part), Share.convert(total, p, false)) }
    }

    /** Every layout gets the columns it lacks, then an entry with three payers is added, edited, deleted and undone. Nothing else may change. */
    @Test fun anyLayoutCanGrow() {
        fun t(r: String, v: String) = "<c r=\"$r\" t=\"inlineStr\"><is><t>$v</t></is></c>"
        fun rows(vararg rows: String) = rows.mapIndexed { i, r -> "<row r=\"${i + 1}\" spans=\"1:9\">" + r.split('|').mapIndexed { c, v -> val at = columnLetters(c) + (i + 1)
            when { v.isEmpty() -> ""; v.startsWith("=") -> "<c r=\"$at\"><f>${v.drop(1)}</f><v>1</v></c>"; v.startsWith("d") && v.drop(1).toIntOrNull() != null -> "<c r=\"$at\" s=\"1\"><v>${v.drop(1)}</v></c>"
                v.toDoubleOrNull() != null -> "<c r=\"$at\"><v>$v</v></c>"; else -> t(at, v) } }.joinToString("") + "</row>" }.joinToString("")
        val layouts = mapOf(
            "no people" to rows("Date|Item|Amount", "d46000|Tea|5"),
            "typed names" to rows("Date|Vendor|Cost|Who paid|Shared with", "d46000|Tea|5|Sam, Alex|Sam, Jo"),
            "title above" to rows("Trip to Peru", "", "When|What|Price|Paid by|Split between|Notes", "d46000|Tea|5|Sam|Jo|hi"),
            "second payer, no amount" to rows("Date|Item|Total|Paid by|Payer 2|Category|Split between", "d46000|Tea|5|Sam|Alex|Food|Jo"),
            "second payer with amount" to rows("Date|Item|Total|Paid by|Payer 2|Paid 2|Split between", "d46000|Tea|5|Sam|Alex|2|Jo"),
            "formulas and a side table" to rows("Date|Item|Total|Paid by|Split between|Each||Person|Owes", "d46000|Tea|5|Sam|Jo|=C2/2||Jo|=SUM(C:C)", "d46001|Cab|8|Alex|Jo|=C3/2||Sam|9"),
            "empty below header" to rows("Date|Item|Total|Paid by|Split between"),
        )
        for ((name, xml) in layouts) for (csv in listOf(false, true)) {
            val first = Xlsx.open(workbook(xml))
            var bytes = if (csv) first.grid("S").rows.joinToString("\n") { r -> r.joinToString(";") { it.text } }.encodeToByteArray() else workbook(xml)
            fun grid() = if (csv) Csv(bytes.decodeToString()).grid("S") else Xlsx.open(bytes).grid("S")
            fun write(row: Int, v: Map<Int, Value>, like: Int? = null) { bytes = if (csv) Csv(bytes.decodeToString()).write(row, v).encodeToByteArray() else Xlsx.open(bytes).write("S", row, v, carry = false, like = like) }
            fun raw(row: Int, c: Set<Int>) = if (csv) Csv(bytes.decodeToString()).raw(row, c) else Xlsx.open(bytes).raw("S", row, c)
            val about = "$name csv=$csv"; val before = grid(); val s0 = SchemaDetector.detect(before)!!
            fun same(g: Grid, except: Int = -1) = before.rows.forEachIndexed { r, row -> if (r != except) row.forEachIndexed { c, v -> assertEquals("$about ${columnLetters(c)}${r + 1}", v.text, g.cell(r, c).text); assertEquals(v.isFormula, g.cell(r, c).isFormula) } }
            val old = s0.read(s0.cells(before, s0.headerRow + 1))
            for (missing in listOf<(Schema) -> List<String>>({ it.missingForDebts }, { it.missingFor(3) })) {
                val g = grid(); val s = SchemaDetector.detect(g)!!; val names = missing(s); val at = s.freeColumn(g)
                if (names.isNotEmpty()) write(s.headerRow, names.mapIndexed { i, n -> at + i to Value.Text(n) }.toMap(), s.columns.last().index)
                assertEquals(about, emptyList<String>(), missing(SchemaDetector.detect(grid())!!)); same(grid())
            }
            val g = grid(); val s = SchemaDetector.detect(g)!!; assertTrue(about, s.holdsAmounts(3)); assertEquals(about, s0.nextRow(before), s.nextRow(g))
            if (before.rows.size > s0.headerRow + 1) assertEquals("$about keeps reading old entries", old.copy(extras = emptyMap()), s.read(s.cells(g, s.headerRow + 1)).copy(extras = emptyMap()))
            val row = s.nextRow(g); val d = Draft(LocalDate.of(2026, 12, 31), "Pizza", 30.0, payers = listOf(Payer("Sam"), Payer("Alex", 7.5), Payer("Jo", 12.0)), participants = listOf("Sam", "Jo"))
            write(row, s.toRow(d)); same(grid())
            val added = grid(); val cells = s.cells(added, row); val back = s.read(cells)
            assertEquals(about, d.copy(extras = emptyMap()), back.copy(extras = emptyMap()))
            val h = Debts.history(added, s, emptyList(), today); if (before.rows.size == s0.headerRow + 1) { assertEquals(about, 4.5, h.now["Sam"]!!, 1e-9); assertEquals(about, -7.5, h.now["Alex"]!!, 1e-9); assertEquals(about, 3.0, h.now["Jo"]!!, 1e-9) }
            write(row, s.changes(cells, back, back.copy(payers = listOf(Payer("Jo"), Payer("Sam", 9.0))))); assertEquals(about, listOf(Payer("Jo"), Payer("Sam", 9.0)), s.read(s.cells(grid(), row)).payers); same(grid())
            val now = grid(); val clear = s.clearing(now, row); val kept = raw(row, clear.keys)
            write(row, clear); assertFalse(about, s.isEntry(grid(), row)); same(grid())
            write(row, kept); assertEquals(about, now.rows.map { r -> r.map { it.text }.dropLastWhile { it.isEmpty() } }, grid().rows.map { r -> r.map { it.text }.dropLastWhile { it.isEmpty() } })
        }
        // A dropdown allows one payer until there's room for more.
        val x = workbook(rows("Date|Item|Total|Paid by|Split between", "d46000|Tea|5|Sam|Jo")).let { Xlsx.open(it) }
        assertEquals(20, SchemaDetector.detect(x.grid("S"))!!.maxPayers)
        val g = x.grid("S").copy(validations = listOf(Validation(listOf(Area(1, 3, 99, 3)), listOf("Sam", "Alex", "Jo")))); val s = SchemaDetector.detect(g)!!
        assertEquals(1, s.maxPayers); assertEquals(listOf("Payer 2", "Paid 2"), s.missingFor(2))
    }

    @Test fun sortingAndFiltering() {
        val g = Csv("""Date,Item,Amount,Currency,Category,Paid by,Split between
2026-01-05,Tea,5.00,CAD,Food,Sam,"Sam, Jo"
,Undated,7.00,CAD,,Jo,Everyone
2026-03-01,cab,20.00,USD,Travel,"Jo, Alex",Alex
2025-12-31,Apples,,CAD,food,sam,Jo
2026-01-05,Zoo,20.00,CAD,Fun,Alex,"Sam, Alex"
""").grid("S"); val s = SchemaDetector.detect(g)!!; val all = Entry.all(g, s)
        fun Sort.rows() = of(all).map { it.row }
        fun Filter.rows() = of(all).map { it.row }
        assertEquals(listOf(6, 5, 4, 3, 2), Sort.ADDED.rows()); assertEquals(listOf(4, 6, 2, 5, 3), Sort.NEWEST.rows()); assertEquals(listOf(5, 6, 2, 4, 3), Sort.OLDEST.rows())
        assertEquals(listOf(6, 4, 3, 2, 5), Sort.HIGHEST.rows()); assertEquals(listOf(2, 3, 6, 4, 5), Sort.LOWEST.rows()); assertEquals(listOf(5, 4, 2, 3, 6), Sort.NAME.rows())
        assertEquals(listOf(6, 4, 3, 5, 2).toSet(), Sort.PAYER.rows().toSet()); assertEquals(listOf(6, 5, 4, 3, 2), Filter().rows())
        assertEquals(listOf(5, 2), Filter(payers = setOf("Sam")).rows()); assertEquals(listOf(4, 3), Filter(payers = setOf("Jo")).rows()); assertEquals(listOf(6, 3, 2), Filter(people = setOf("Sam")).rows())
        assertEquals(listOf(6, 2), Filter(from = LocalDate.of(2026, 1, 5), to = LocalDate.of(2026, 1, 5)).rows()); assertEquals(listOf(5, 2), Filter(categories = setOf("Food")).rows())
        assertEquals(listOf(6, 4), Filter(least = "20").rows()); assertEquals(listOf(3, 2), Filter(most = "19.99").rows()); assertEquals(listOf(4), Filter(least = "20", currencies = setOf("USD")).rows())
        assertEquals(listOf(4), Filter(text = " CAB ").rows()); assertEquals(3, Filter(text = "a", least = "1", payers = setOf("Jo")).count); assertEquals(0, Filter(least = "-").count)
        val c = Choices(all); assertEquals(setOf("sam", "jo", "alex"), c.payers.map { it.lowercase() }.toSet()); assertEquals(3, c.categories.size); assertEquals(listOf("CAD", "USD"), c.currencies); assertFalse("Everyone" in c.people)
    }

    @Test fun exchangeRates() {
        val g = Csv("Date,Item,Amount,Currency,Paid by,Split between\n2026-01-01,A,20,CAD,Sam,Jo\n2026-01-02,B,16,usd,Sam,Jo\n2026-01-03,C,10,EUR,Sam,Jo\n2026-01-04,D,5,,Sam,Jo\n2026-01-05,E,1,CAD,Sam,Jo\n").grid("S")
        val s = SchemaDetector.detect(g)!!; val all = Entry.all(g, s); val used = all.mapNotNull { it.currency }
        val table = Csv("Currency,Rate\nCAD,1\nUSD,1.5\n").grid("Rates")
        fun owes(others: List<Grid>, own: OwnRates?) = Debts.history(g, s, others, today, own).let { it.now["Jo"]!! to it.notes.joinToString(" ") }
        assertEquals(26.0, owes(emptyList(), null).first, 1e-9); assertEquals(50.0, owes(listOf(table), null).first, 1e-9) // the sheet has no euro rate
        val own = OwnRates("CAD", mapOf("EUR" to 1.6, "USD" to 1.25))
        owes(listOf(table), own).let { (d, n) -> assertEquals(62.0, d, 1e-9); assertTrue(n, "the rates you set in Tally" in n && "left out" !in n) }
        assertEquals(62.0, owes(emptyList(), own).first, 1e-9); owes(listOf(table), own.copy(rates = mapOf("EUR" to 1.6))).let { (d, n) -> assertEquals(66.0, d, 1e-9); assertTrue(n, "except EUR" in n) }
        // Rates set against another main currency would be wrong here, so they're ignored.
        assertEquals(50.0, owes(listOf(table), OwnRates("USD", mapOf("EUR" to 1.1))).first, 1e-9)
        val r = Rates.find(listOf(table), used, null); assertEquals(listOf("B", "A", "D", "E", "C"), Sort.HIGHEST.of(all, r).map { it.title }); assertEquals(listOf("E", "D", "A", "B", "C"), Sort.LOWEST.of(all, r).map { it.title })
        assertEquals(listOf("B"), Filter(least = "21").of(all, r).map { it.title }); assertEquals(listOf("B"), Filter(most = "16", currencies = setOf("USD")).of(all, r).map { it.title })
        assertEquals(1.3725, Rates.parse("1.3725")!!, 0.0); assertEquals(0.0091, Rates.parse("0,0091")!!, 0.0); for (bad in listOf("", "0", "-1", "x", "1,2.3")) assertNull(Rates.parse(bad)); assertEquals("0.0091", Rates.plain(0.0091)); assertEquals("1.3725", Rates.plain(1.3725))
    }

    /** Excel keeps the currency in a cell's format rather than its text, and tick boxes as 1 and 0. */
    @Test fun excelCurrenciesAndTickBoxes() {
        fun t(r: String, v: String) = "<c r=\"$r\" t=\"inlineStr\"><is><t>$v</t></is></c>"
        fun n(r: String, v: String, style: Int) = "<c r=\"$r\" s=\"$style\"><v>$v</v></c>"
        fun b(r: String, v: Int) = "<c r=\"$r\" t=\"b\"><v>$v</v></c>"
        fun row(i: Int, item: String, amount: String, style: Int, who: String, a: Int, s: Int) = "<row r=\"$i\">${t("A$i", item)}${n("B$i", amount, style)}${t("C$i", who)}${b("D$i", a)}${b("E$i", s)}</row>"
        val styles = "<styleSheet><numFmts><numFmt numFmtId=\"170\" formatCode=\"[\$€-407]#,##0.00\"/><numFmt numFmtId=\"171\" formatCode=\"&quot;CA\$&quot;#,##0.00\"/><numFmt numFmtId=\"172\" formatCode=\"[\$-409]d mmm yyyy\"/></numFmts><cellXfs><xf numFmtId=\"0\"/><xf numFmtId=\"170\"/><xf numFmtId=\"171\"/><xf numFmtId=\"172\"/><xf numFmtId=\"44\"/></cellXfs></styleSheet>"
        val bytes = workbook("<row r=\"1\">${listOf("Item", "Amount", "Paid by", "Alex", "Sam").mapIndexed { i, h -> t("${columnLetters(i)}1", h) }.joinToString("")}</row>" + row(2, "Hotel", "100", 2, "Alex", 1, 1) + row(3, "Train", "20", 1, "Sam", 1, 0), styles)
        val x = Xlsx.open(bytes); val g = x.grid("S"); val s = SchemaDetector.detect(g)!!
        assertEquals(listOf("CAD", "EUR"), listOf(1, 2).map { g.cell(it, 1).currency }); assertEquals("TRUE", g.cell(1, 3).text)
        val h = Debts.history(g, s, emptyList(), today); assertTrue("euros aren't dollars: ${h.notes}", h.incomplete)
        Debts.history(g, s, listOf(grid("Currency,Rate", "CAD,1", "EUR,1.5")), today).let { assertFalse(it.incomplete); assertEquals(-20.0, it.now["Alex"]!!, 1e-9) }
        // A new entry ticks the boxes rather than typing in them.
        val after = Xlsx.open(x.write("S", 3, s.toRow(Draft(null, "Tea", 6.0, payers = listOf(Payer("Sam")), participants = listOf("Sam"))), true, null)).grid("S")
        assertEquals(listOf("FALSE", "TRUE"), listOf(after.cell(3, 3).text, after.cell(3, 4).text)); assertEquals(listOf("Sam"), s.read(s.cells(after, 3)).participants)
    }

    /** A misspelt heading once hid the rates, which left out every entry not in the most used currency. */
    @Test fun findsRatesUnderAnyHeading() {
        val g = grid("Date,Name,Amount,Currency,Amount (CAD),Description,Paid For", "2026-01-01,Alex,90,CAD,90,Hotel,\"Alex, Sam\"", "2026-01-02,Sam,10,USD,14,Lunch,\"Alex, Sam\"",
            "2026-01-03,Sam,20,SOL,9,Taxi,Sam", "2026-01-03,Sam,20,SOL,9,Tea,Sam", "2026-01-03,Alex,20,SOL,9,Bus,\"Alex, Sam\"")
        val s = SchemaDetector.detect(g)!!; val paid = grid("Payer (Sender),Amount,Payee (Receiver),Status", "Sam,42.5,Alex,Received")
        for (heading in listOf("Currency", "Curency", "Money", "")) {
            val rates = grid("$heading,Exchange rate", "CAD,1", "SOL,0.45", "USD,1.4")
            Debts.history(g, s, listOf(grid("Name,Balance", "Alex,0"), paid, rates), today).let { h ->
                assertEquals(heading, "CAD", h.currency); assertFalse(heading, h.incomplete); assertEquals(emptyList<Transfer>(), Reminders.unpaid(h))
            }
        }
        assertTrue("other kinds of rate aren't exchange rates", Rates.find(listOf(grid("Tax,Rate", "HST,13", "GST,5")), listOf("SOL", "CAD"), null).sheet.isEmpty())
    }

    @Test fun graphRanges() {
        val days = listOf("2020-05-01", "2025-12-31", "2026-06-01", "2026-09-20", "2026-09-30").map(LocalDate::parse)
        val now = days.last(); val h = DebtHistory(days, mapOf("Sam" to listOf(1.0, 2.0, 3.0, 4.0, 5.0)), "CAD", emptyList())
        fun seen(r: Range) = r.of(h, now).let { it.days.first().toString() to it.balances["Sam"] }
        assertEquals("2026-09-29" to listOf(4.0, 5.0), seen(Range.DAY)); assertEquals("2026-09-23" to listOf(4.0, 5.0), seen(Range.WEEK))
        assertEquals("2026-08-30" to listOf(3.0, 4.0, 5.0), seen(Range.MONTH)); assertEquals("2025-12-31" to listOf(2.0, 3.0, 4.0, 5.0), seen(Range.YTD))
        assertEquals("2021-09-30" to listOf(1.0, 2.0, 3.0, 4.0, 5.0), seen(Range.FIVE)); assertEquals(h, Range.ALL.of(h, now))
        for (r in Range.entries) r.of(h, now).let { v -> assertEquals(v.days.size, v.balances["Sam"]!!.size); assertEquals(v.days, v.days.distinct().sorted()); assertEquals(h.now, v.now) }
        // A group newer than the range, or with a single day, is shown whole.
        val fresh = DebtHistory(listOf(now), mapOf("Sam" to listOf(5.0)), null, emptyList()); for (r in Range.entries) assertEquals(fresh, r.of(fresh, now))
    }

    @Test fun bothReadersAgree() {
        fun same(rows: String, wrap: (String) -> String = { it }) { val x = Xlsx.open(workbook(wrap(rows))); assertEquals(rows, x.readCells("S", false).first, x.readCells("S", true).first) }
        same("")
        same("<row r=\"1\"><c r=\"A1\" t=\"inlineStr\"><is><t xml:space=\"preserve\"> Tom &amp; J&#233;r&#xF4;me \ud83c\udf55 </t></is></c><c r=\"C1\" s=\"1\"><v>46000.5</v></c></row>")
        same("<row><c><v>1</v></c><c/><c t='b'><v>1</v></c></row>\n  <row r='5' spans='1:3' ><c r='B5'>\n<f>A1&gt;2</f><v/></c></row><row r=\"7\"/>")
        same("<row r=\"2\"><c r=\"AA2\" t=\"str\"><f t=\"shared\" si=\"0\"/><v>a\r\nb</v></c><c r=\"AB2\" t=\"e\"><v>#N/A</v></c><c r=\"AC2\"><v>1.5E-3</v></c></row>")
        // Rarer forms, left to the full parser.
        same("<row r=\"1\"><c r=\"A1\" t=\"inlineStr\"><is><r><t>Rich</t></r><r><t> text</t></r></is></c></row>")
        same("<row r=\"1\"><!-- note --><c r=\"A1\" t=\"str\"><v><![CDATA[a<b]]></v></c></row>")
        for (f in System.getenv("XLSX_SAMPLES")?.split("|")?.map(::File).orEmpty()) Xlsx.open(f.readBytes()).let { x ->
            x.sheetNames.forEach { n -> assertEquals("${f.name} $n", x.readCells(n, false), x.readCells(n, true).let { it.first to x.grid(n).merges }.let { it.first to x.readCells(n, true).second }) } }
    }

    @Test fun formulasShiftOneRow() {
        assertEquals("SUM(A\$2:B6)*\$C6+LOG10(D6)&\"A5\"+Sheet1!E6", Xlsx.shiftDown("SUM(A\$2:B5)*\$C5+LOG10(D5)&\"A5\"+Sheet1!E5"))
    }

    /** Runs against real workbooks when XLSX_SAMPLES lists them (separated by |). Nothing personal is stored in the project. */
    @Test fun realWorkbooks() {
        val files = System.getenv("XLSX_SAMPLES")?.split("|")?.map(::File).orEmpty(); assumeTrue(files.isNotEmpty())
        for (f in files) {
            val x = Xlsx.open(f.readBytes()); val g = x.grid("Expenses"); val s = SchemaDetector.detect(g)!!
            println("${f.name}: tabs=${x.sheetNames} next=${s.nextRow(g) + 1} payers=${s.maxPayers} for=${s.maxParticipants} people=${s.people.size}")
            println(s.columns.joinToString { "${columnLetters(it.index)}:${it.header}=${it.role}" })
            val r = s.nextRow(g)
            val names = s.people.take(3)
            val values = s.toRow(Draft(LocalDate.of(2026, 12, 31), "Test & <dinner>", 90.0, "CAD", payers = names.take(s.maxPayers.coerceAtMost(2)).map { Payer(it) }, participants = names))
            val bytes = x.write("Expenses", r, values)
            val y = Xlsx.open(bytes); val h = y.grid("Expenses")
            assertEquals(r + 1, s.nextRow(h)); assertEquals("Test & <dinner>", h.cell(r, s.of(Role.DESCRIPTION)[0].index).text)
            assertTrue(h.cell(r, 0).isDate); assertEquals("2026-12-31", h.cell(r, 0).text)
            for (i in g.rows.indices) if (i != r) assertEquals(g.rows[i], h.rows[i])
            s.of(Role.CALCULATED).forEach { assertTrue(it.header, h.cell(r, it.index).isFormula) }
            val undone = Xlsx.open(y.write("Expenses", r, values.mapValues { Value.Clear })); assertEquals(r, s.nextRow(undone.grid("Expenses")))
            System.getenv("XLSX_OUT")?.let { File(it, f.name.hashCode().toString() + ".xlsx").writeBytes(bytes) }
        }
    }

    @Test fun debtsAddUpOverTime() {
        val g = grid("Date,Item,Amount,Currency,Paid by,Payer 2,Paid 2,Split between", "2026-12-01,Dinner,90,CAD,Sam,,,\"Sam, Alex, Jo\"", ",Cab,10,USD,Alex,Jo,4,\"alex, Jo\"", "2026-12-05,Gas,20,EUR,Sam,,,Jo", "2026-12-06,Gum,2,CAD,Sam,,,")
        fun tab(vararg rows: String) = Csv(rows.joinToString("\n")).grid("T")
        val pay = tab("Payer (Sender),Amount,Payee (Receiver),Status,Date", "Alex,30,Sam,Received,2026-12-10", "Jo,5,Sam,Pending,2026-12-11", "Nobody,5,Sam,Received,2026-12-11")
        val h = Debts.history(g, SchemaDetector.detect(g)!!, listOf(pay, tab("Currency,Exchange rate", "CAD,1", "USD,1.5")), today)
        assertEquals(listOf(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 10), today), h.days); assertEquals("CAD", h.currency)
        fun check(p: String, vararg v: Double) = v.forEachIndexed { i, x -> assertEquals(p, x, h.balances[p]!![i], 1e-9) }
        // Alex: 30 dinner + 7.50 cab - 9 paid. Jo: 30 + 7.50 - 6.
        check("Sam", -60.0, -30.0, -30.0); check("Alex", 28.5, -1.5, -1.5); check("Jo", 31.5, 31.5, 31.5)
        assertEquals(4, h.notes.size); assertTrue("says who it left out", h.notes.any { "Nobody" in it }); assertEquals("Jo", h.people.first())
        assertTrue(Debts.history(grid("Date,Item,Amount,Paid by", "2026-12-01,Tea,5,Sam"), SchemaDetector.detect(grid("Date,Item,Amount,Paid by", "2026-12-01,Tea,5,Sam"))!!, emptyList(), today).balances.isEmpty())
    }

    @Test fun remindersAreRightAndSafe() {
        assertEquals(listOf(Transfer("A", "C", 30.0), Transfer("B", "C", 10.0), Transfer("B", "D", 5.0)), Reminders.settle(mapOf("A" to 30.0, "B" to 15.0, "C" to -40.0, "D" to -5.0)))
        val h = DebtHistory(listOf(today), mapOf("A" to listOf(30.0), "B" to listOf(0.6), "C" to listOf(-30.6)), "CAD", emptyList(), waiting = mapOf(("A" to "C") to 10.0))
        val owing = Reminders.owing(h); assertEquals(setOf("A"), owing.keys); assertEquals(20.0, owing["A"]!!.sumOf { it.amount }, 1e-9)
        val r = Reminders.write("A", "a@example.com", owing["A"]!!, "CAD", mapOf("C" to "c@example.com"), null)
        assertEquals("Reminder: you owe 20.00 CAD", r.subject); assertTrue(r.body, "20.00 CAD to C (e-transfer: c@example.com)" in r.body)
        val mail = String(java.util.Base64.getUrlDecoder().decode(Reminders.encode(r.copy(name = "É", subject = "Hi\r\nBcc: x@example.com"))))
        assertEquals(1, Regex("(?m)^(To|Bcc|Cc):").findAll(mail).count())
        listOf("a@example.com\r\nBcc: b@example.com", "a@example.com, b@example.com", "a@b", "").forEach { assertFalse(it, Reminders.isEmail(it)) }
        assertTrue(Reminders.due(null, 7, today)); assertFalse(Reminders.due(today.minusDays(6), 7, today)); assertTrue(Reminders.due(today.minusDays(7), 7, today)); assertFalse(Reminders.due(today, 1, today))
        val c = Reminders.contacts(listOf(Csv("Name,E-Transfer Email,Daily Email\nalex,alex@example.com,Yes\nSam,sam@example.com,No\n").grid("O")), listOf("Alex", "Sam"))
        assertEquals(mapOf("Alex" to "alex@example.com", "Sam" to "sam@example.com"), c.emails); assertEquals(setOf("Sam"), c.optedOut)
    }

    /** Tally's graph must agree with the Debt Graph tab of a real workbook, on every date that tab plots. */
    @Test fun debtsMatchRealWorkbook() {
        val f = System.getenv("DEBT_SAMPLE")?.let(::File); assumeTrue(f != null)
        val x = Xlsx.open(f!!.readBytes()); val g = x.grid("Expenses")
        val h = Debts.history(g, SchemaDetector.detect(g)!!, x.sheetNames.filter { it != "Expenses" }.map { x.grid(it) }, today)
        println("people=${h.people.size} days=${h.days.size} notes=${h.notes}")
        val t = x.grid("Debt Graph"); val names = (1..4).map { t.cell(3, it).text }; var checked = 0
        for (r in 20..t.rows.lastIndex) { val day = t.cell(r, 0).takeIf { it.isDate }?.let { LocalDate.parse(it.text) } ?: continue
            val i = h.days.indexOfLast { it <= day }; if (i < 0) continue
            names.forEachIndexed { c, n -> assertEquals("$n $day", t.cell(r, c + 1).number!!, h.balances[n]!![i], 0.005); checked++ } }
        println("compared=$checked"); assertTrue(checked > 100)
        val sheet = x.grid("Repayments").let { p -> (2..20).mapNotNull { r -> p.cell(r, 9).number?.takeIf { it > 0 }?.let { Transfer(p.cell(r, 8).text, p.cell(r, 10).text, it) } } }
        val ours = Reminders.settle(h.now); println("transfers=${sheet.size}"); assertEquals(sheet.size, ours.size)
        sheet.zip(ours).forEach { (a, b) -> assertEquals(a.from to a.to, b.from to b.to); assertEquals(a.amount, b.amount, 0.005) }
    }

    /** Records every payment still owed, one at a time, as the app does, and checks that nobody owes anything afterwards. */
    private fun settleAll(start: Xlsx, tab: String): Xlsx {
        var x = start; fun state(): Triple<Grid, Schema, DebtHistory> { val g = x.grid(tab); val s = SchemaDetector.detect(g)!!; return Triple(g, s, Debts.history(g, s, x.sheetNames.filter { it != tab }.map { x.grid(it) }, today)) }
        var steps = 0
        while (true) {
            val (g, s, h) = state(); val t = Reminders.unpaid(h).firstOrNull() ?: break; assertTrue(steps++ < 50)
            val place = h.repayments; val to = place?.tab ?: tab; val before = x.grid(to); val row = place?.row ?: s.nextRow(g)
            val values = place?.values(t, today) ?: s.toRow(Draft(today, "Repayment", t.amount, h.currency, payers = listOf(Payer(t.from)), participants = listOf(t.to)))
            values.keys.forEach { assertTrue("$to row ${row + 1} is free", before.cell(row, it).let { c -> c.isBlank && !c.isFormula }) }
            x = Xlsx.open(x.write(to, row, values, true, null)); val after = x.grid(to)
            for (r in before.rows.indices) if (r != row) before.rows[r].forEachIndexed { c, v -> assertEquals(v.isFormula, after.cell(r, c).isFormula); if (!v.isFormula) assertEquals(v.text, after.cell(r, c).text) }
            val now = state().third
            assertEquals(h.now.getValue(t.from) - t.amount, now.now[t.from] ?: 0.0, 0.005); assertEquals(h.now.getValue(t.to) + t.amount, now.now[t.to] ?: 0.0, 0.005)
        }
        println("$tab: settled in $steps payments, in ${state().third.repayments?.tab ?: tab}"); assertTrue(steps > 0)
        return x
    }
    @Test fun markingPaidSettlesTheDemo() { settleAll(Xlsx.open(File("src/main/assets/demo.xlsx").readBytes()), "Expenses") }
    @Test fun markingPaidSettlesRealWorkbook() {
        val f = System.getenv("DEBT_SAMPLE")?.let(::File); assumeTrue(f != null); settleAll(Xlsx.open(f!!.readBytes()), "Expenses")
    }

    @Test fun repaymentsGoWhereTheSheetKeepsThem() {
        val g = grid("Date,Item,Amount,Paid by,Split between", "2026-12-01,Dinner,60,Alex,\"Alex, Sam, Jo\""); val s = SchemaDetector.detect(g)!!
        fun history(vararg table: String) = Debts.history(g, s, listOf(Csv(table.joinToString("\n")).grid("Repayments")), today)
        assertNull("headings alone aren't enough to go by", history("Date,From,Amount,To").repayments)
        assertNull(Debts.history(g, s, emptyList(), today).repayments)
        // A part payment, worded like the ones before it. What's sent but not confirmed isn't asked for twice.
        val h = history("Date,From,Amount,To,Status", "2026-12-02,Sam,5,Alex,Received", "2026-12-03,Jo,8,Alex,Sent", ",,,,", "Total,,13,,")
        assertEquals(RepaymentPlace("Repayments", 3, 1, 2, 3, 4, "Received", 0, true), h.repayments)
        assertEquals(mapOf("Sam" to 15.0, "Jo" to 12.0), Reminders.unpaid(h).associate { it.from to it.amount })
        assertEquals(mapOf(1 to Value.Text("Sam"), 2 to Value.Number(4.5), 3 to Value.Text("Alex"), 4 to Value.Text("Received"), 0 to Value.Date(today, true)), h.repayments!!.values(Transfer("Sam", "Alex", 4.5), today))
        assertEquals("✓", history("From,Amount,To,Received", "Sam,5,Alex,✓").repayments!!.received)
        history("From,Amount,To,Received", "Sam,5,Alex,TRUE").let { assertNull("tick boxes", it.repayments); assertEquals(15.0, it.now["Sam"]!!, 1e-9) }
    }

    @Test fun demoWorksFromStartToFinish() {
        val x = Xlsx.open(File("src/main/assets/demo.xlsx").readBytes()); val g = x.grid("Expenses"); val s = SchemaDetector.detect(g)!!
        assertEquals(12, Entry.all(g, s).size); assertEquals(emptyList<String>(), s.missingForDebts); assertEquals(setOf("Alex", "Jordan", "Priya", "Sam"), s.people.toSet())
        val others = listOf(x.grid("People")); val h = Debts.history(g, s, others, today)
        assertFalse(h.incomplete); assertEquals(emptyList<String>(), h.notes); assertEquals(0.0, h.now.values.sum(), 1e-6)
        val emails = Reminders.contacts(others + g, h.balances.keys).emails
        assertEquals(4, emails.size); assertTrue(emails.values.all { it.endsWith("@example.com") })
        assertTrue(Reminders.owing(h).isNotEmpty())
        // A new entry can be added and read back.
        val row = s.nextRow(g); val after = Xlsx.open(x.write("Expenses", row, s.toRow(Draft(today, "Tea", 4.0, payers = listOf(Payer("Sam", null)), participants = listOf("Sam", "Alex"))), true, null)).grid("Expenses")
        assertEquals(13, Entry.all(after, s).size)
    }

    @Test fun fullScreenAdOnlyOnEveryThirdReceipt() {
        org.junit.Assert.assertEquals(listOf(false, false, true), (1..3).map { app.tally.receipts.ads.fullScreenAdDue(it) })
    }

    @Test fun readsTheSheetChosenInGooglesPicker() {
        val id = "1AbCdEfGhIjKlMnOpQrStUvWxYz_0123456789-abcd"
        org.junit.Assert.assertEquals(id, app.tally.receipts.data.GooglePicker.firstId(id))
        org.junit.Assert.assertEquals(id, app.tally.receipts.data.GooglePicker.firstId("$id,2ZyXwVuTsRqPoNmLkJiHgFeDcBa_0123456789-zyxw"))
        listOf("", ",", "short", "../../other/path/that/is/long/enough").forEach { org.junit.Assert.assertNull(app.tally.receipts.data.GooglePicker.firstId(it)) }
    }
}
