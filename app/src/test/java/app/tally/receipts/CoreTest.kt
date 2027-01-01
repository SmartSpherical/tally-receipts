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
}
