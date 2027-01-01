package app.tally.receipts

import app.tally.receipts.core.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate

class CoreTest {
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
    private fun workbook(rows: String): ByteArray = java.io.ByteArrayOutputStream().also { o -> java.util.zip.ZipOutputStream(o).use { z ->
        mapOf("[Content_Types].xml" to "<Types><Override PartName=\"/xl/calcChain.xml\" ContentType=\"c\"/></Types>",
            "xl/workbook.xml" to "<workbook><sheets><sheet name=\"S\" r:id=\"r1\"/></sheets></workbook>",
            "xl/_rels/workbook.xml.rels" to "<Relationships><Relationship Id=\"r1\" Target=\"worksheets/s.xml\"/><Relationship Id=\"r2\" Target=\"calcChain.xml\"/></Relationships>",
            "xl/calcChain.xml" to "<calcChain><c r=\"C2\"/></calcChain>",
            "xl/styles.xml" to "<styleSheet><cellXfs count=\"2\"><xf numFmtId=\"0\"/><xf numFmtId=\"14\"/></cellXfs></styleSheet>",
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
        assertEquals(3, h.notes.size); assertEquals("Jo", h.people.first())
        assertTrue(Debts.history(grid("Date,Item,Amount,Paid by", "2026-12-01,Tea,5,Sam"), SchemaDetector.detect(grid("Date,Item,Amount,Paid by", "2026-12-01,Tea,5,Sam"))!!, emptyList(), today).balances.isEmpty())
    }

    @Test fun remindersAreRightAndSafe() {
        assertEquals(listOf(Transfer("A", "C", 30.0), Transfer("B", "C", 10.0), Transfer("B", "D", 5.0)), Reminders.settle(mapOf("A" to 30.0, "B" to 15.0, "C" to -40.0, "D" to -5.0)))
        val h = DebtHistory(listOf(today), mapOf("A" to listOf(30.0), "B" to listOf(0.6), "C" to listOf(-30.6)), "CAD", emptyList(), waiting = mapOf(("A" to "C") to 10.0))
        val owing = Reminders.owing(h); assertEquals(setOf("A"), owing.keys); assertEquals(20.0, owing["A"]!!.sumOf { it.amount }, 1e-9)
        val r = Reminders.write("A", "a@example.com", owing["A"]!!, "CAD", mapOf("C" to "c@example.com"), null)
        assertEquals("Reminder: you owe \$20.00", r.subject); assertTrue(r.body, "\$20.00 to C (e-transfer: c@example.com)" in r.body)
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

    @Test fun fullScreenAdOnlyOnEveryThirdReceipt() {
        org.junit.Assert.assertEquals(listOf(false, false, true), (1..3).map { app.tally.receipts.ads.fullScreenAdDue(it) })
    }
}
