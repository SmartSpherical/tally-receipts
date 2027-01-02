package app.tally.receipts

import app.tally.receipts.core.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import kotlin.math.abs

/**
 * The same three expenses laid out in many ways. Alex paid 90 for all three, Sam paid 40 for Sam and Jo, and Jo paid 10 for Alex,
 * so Alex is owed 50, Sam owes 10 and Jo owes 40. Every layout must give that, or say that it can't.
 */
class LayoutsTest {
    private val today = LocalDate.of(2026, 12, 31)
    private val usual = mapOf("Alex" to -50.0, "Sam" to 10.0, "Jo" to 40.0)
    private fun grid(text: String, name: String = "S") = Csv(text.trimIndent()).grid(name)

    private enum class Ends { RIGHT, SAID }
    private class Case(val name: String, val sheet: String, val others: List<String> = emptyList(), val want: Map<String, Double>? = null, val currency: String? = null, val ends: Ends = Ends.RIGHT)

    /** What's wrong with how a layout is read, or null. */
    private fun fault(c: Case): String? {
        val g = grid(c.sheet); val s = SchemaDetector.detect(g)
        val columns = s?.columns?.joinToString { "${it.header.replace('\n', ' ')}=${it.role}" }
        if (s == null || s.missingForDebts.isNotEmpty()) return if (c.ends == Ends.SAID) null else "can't be read, and says so. $columns"
        val h = Debts.history(g, s, c.others.map { grid(it) }, today)
        if (h.incomplete) return if (c.ends == Ends.SAID) null else "left entries out, and says so: ${h.notes} ${h.now} $columns"
        if (c.ends == Ends.SAID) return "should have said it can't be sure, but gave ${h.now}"
        val want = c.want ?: usual
        val now = h.balances.mapValues { it.value.last() }.filterValues { abs(it) >= 0.01 }
        val low = now.mapKeys { it.key.lowercase() }; val right = want.mapKeys { it.key.lowercase() }
        if (low.keys != right.keys || right.any { (n, v) -> abs(low.getValue(n) - v) > 0.011 }) return "SILENTLY WRONG: $now ${h.currency} ${h.notes} $columns"
        if (c.currency != null && c.currency != h.currency) return "WRONG CURRENCY: ${h.currency}"
        return null
    }

    private fun check(vararg cases: Case) {
        val bad = cases.mapNotNull { c -> (try { fault(c) } catch (e: Throwable) { "CRASHED: $e" })?.let { "${c.name}: $it" } }
        assertTrue("${bad.size} of ${cases.size} layouts:\n" + bad.joinToString("\n"), bad.isEmpty())
    }
    private fun rows(head: String, a: String = "2026-12-01,Hotel,90,Alex,\"Alex, Sam, Jo\"", b: String = "2026-12-02,Lunch,40,Sam,\"Sam, Jo\"", c: String = "2026-12-03,Bus,10,Jo,Alex") = listOf(head, a, b, c).joinToString("\n")
    private val plain = "Date,Item,Amount,Paid by,Split between"

    @Test fun headings() = check(
        Case("plain", rows(plain)),
        Case("misspelled", rows("Dat,Itme,Ammount,Payed by,Splitt betwen")),
        Case("misspelled 2", rows("Date,Discription,Amout,Paid bye,Spilt between")),
        Case("underscores", rows("EXPENSE_DATE,ITEM_NAME,TOTAL_AMOUNT,PAID_BY,SPLIT_BETWEEN")),
        Case("camel case", rows("expenseDate,itemName,totalAmount,paidBy,splitBetween")),
        Case("line breaks", rows("Date,Item,Amount,\"Paid\nby\",\"Split\nbetween\"")),
        Case("colons and spaces", rows(" Date: , Item: ,Amount: ,Paid by: ,Split between: ")),
        Case("double spaces", rows("Date,Item,Amount,Paid  by,Split  between")),
        Case("hyphens", rows("Date,Item,Amount,Paid-by,Split-between")),
        Case("short", rows("When,What,How much,Who paid,For")),
        Case("everyday words", rows("Date,Purchase,Price,Payer,For who")),
        Case("owed by", rows("Date,Item,Cost,Paid by,Owed by")),
        Case("people", rows("Day,Expense,Value,Who,People")),
        Case("split with", rows("Date,Item,Amount,Paid by,Split with")),
        Case("shared among", rows("Date,Item,Amount,Bought by,Shared among")),
        Case("units in headings", rows("Date,Item,Amount (\$),Paid by,Split between (names)")),
        Case("French", rows("Date,Libellé,Montant,Payé par,Partagé entre")),
        Case("Spanish", rows("Fecha,Concepto,Importe,Pagado por,Dividido entre")),
        Case("German", rows("Datum,Beschreibung,Betrag,Bezahlt von,Geteilt zwischen")),
        Case("Portuguese", rows("Data,Descrição,Valor,Pago por,Dividido entre")),
        Case("Italian", rows("Data,Descrizione,Importo,Pagato da,Diviso tra")),
        Case("title and blank lines above", "Our trip to Peru,,,,\n,,,,\nMade by Alex,,,,\n,,,,\n" + rows(plain)),
        Case("summary above", "Total spent,140,,,\nPeople,3,,,\n,,,,\n" + rows(plain)),
        Case("long introduction above", "Notes,,,,\n".repeat(20) + rows(plain)),
        Case("no headings", rows(plain).substringAfter('\n'), ends = Ends.SAID),
        Case("empty first columns", rows(plain).lines().joinToString("\n") { ",,$it" }),
        Case("blank lines between", rows(plain).replace("\n", "\n,,,,\n")),
        Case("other order", "Split between,Paid by,Amount,Item,Date\n\"Alex, Sam, Jo\",Alex,90,Hotel,2026-12-01\n\"Sam, Jo\",Sam,40,Lunch,2026-12-02\nAlex,Jo,10,Bus,2026-12-03"),
        Case("headings repeated further down", rows(plain).lines().let { it.take(3) + it[0] + it.drop(3) }.joinToString("\n")),
        Case("semicolons", rows(plain, "2026-12-01,Hotel,90,Alex,Alex/Sam/Jo", "2026-12-02,Lunch,40,Sam,Sam/Jo").replace(',', ';')),
        Case("tabs", rows(plain, "2026-12-01,Hotel,90,Alex,Alex/Sam/Jo", "2026-12-02,Lunch,40,Sam,Sam/Jo").replace(',', '\t')),
        Case("extra columns", "#,Date,Item,Category,Payment method,Amount,Tax,Paid by,Split between,Per person,Notes,Receipt?\n1,2026-12-01,Hotel,Stay,Visa,90,5,Alex,\"Alex, Sam, Jo\",30,for all,yes\n2,2026-12-02,Lunch,Food,Cash,40,2,Sam,\"Sam, Jo\",20,,\n3,2026-12-03,Bus,Travel,Cash,10,,Jo,Alex,10,,no"),
    )

    @Test fun amounts() = check(
        Case("symbols", rows(plain, "2026-12-01,Hotel,\$90.00,Alex,\"Alex, Sam, Jo\"", "2026-12-02,Lunch,\$40,Sam,\"Sam, Jo\"", "2026-12-03,Bus,\$ 10.00,Jo,Alex")),
        Case("thousands", rows(plain, "2026-12-01,Hotel,\"\$9,000.00\",Alex,\"Alex, Sam, Jo\"", "2026-12-02,Lunch,\"4,000\",Sam,\"Sam, Jo\"", "2026-12-03,Bus,\"1 000,00\",Jo,Alex"), want = mapOf("Alex" to -5000.0, "Sam" to 1000.0, "Jo" to 4000.0)),
        Case("European", rows(plain, "2026-12-01,Hotel,\"9.000,00 €\",Alex,\"Alex, Sam, Jo\"", "2026-12-02,Lunch,\"4000,00 €\",Sam,\"Sam, Jo\"", "2026-12-03,Bus,\"1'000.00 €\",Jo,Alex"), want = mapOf("Alex" to -5000.0, "Sam" to 1000.0, "Jo" to 4000.0), currency = "EUR"),
        Case("refund with a minus", rows(plain) + "\n2026-12-04,Refund,-\$30.00,Alex,\"Alex, Sam, Jo\"", want = mapOf("Alex" to -30.0, "Jo" to 30.0)),
        Case("refund in brackets", rows(plain) + "\n2026-12-04,Refund,(\$30.00),Alex,\"Alex, Sam, Jo\"", want = mapOf("Alex" to -30.0, "Jo" to 30.0)),
        Case("refund with a long minus", rows(plain) + "\n2026-12-04,Refund,−30.00,Alex,\"Alex, Sam, Jo\"", want = mapOf("Alex" to -30.0, "Jo" to 30.0)),
        Case("code after the amount", rows(plain, "2026-12-01,Hotel,90 CAD,Alex,\"Alex, Sam, Jo\"", "2026-12-02,Lunch,40 CAD,Sam,\"Sam, Jo\"", "2026-12-03,Bus,10 CAD,Jo,Alex"), currency = "CAD"),
        Case("total at the bottom", rows(plain) + "\nTotal,,140,,"),
        Case("total at the bottom, other column", rows(plain) + "\n,,,,\n,Grand total:,140,,"),
        Case("a heading for each month", rows(plain).replace("\n2026-12-02", "\nDecember,,,,\n2026-12-02")),
        Case("amount not known yet", rows(plain) + "\n2026-12-04,Museum,,Alex,\"Alex, Sam\""),
        Case("amount in words", rows(plain) + "\n2026-12-04,Museum,tbd,Alex,\"Alex, Sam\"", ends = Ends.SAID),
        Case("no one named", rows(plain) + "\n2026-12-04,Museum,20,Alex,", ends = Ends.SAID),
        Case("subtotal, tax and total", "Date,Item,Subtotal,Tax,Total,Paid by,Split between\n2026-12-01,Hotel,80,10,90,Alex,\"Alex, Sam, Jo\"\n2026-12-02,Lunch,35,5,40,Sam,\"Sam, Jo\"\n2026-12-03,Bus,9,1,10,Jo,Alex"),
    )

    @Test fun names() = check(
        Case("slashes", rows(plain, "2026-12-01,Hotel,90,Alex,Alex/Sam/Jo", "2026-12-02,Lunch,40,Sam,Sam / Jo")),
        Case("and", rows(plain, "2026-12-01,Hotel,90,Alex,\"Alex, Sam and Jo\"", "2026-12-02,Lunch,40,Sam,Sam and Jo")),
        Case("plus", rows(plain, "2026-12-01,Hotel,90,Alex,Alex + Sam + Jo", "2026-12-02,Lunch,40,Sam,Sam+Jo")),
        Case("ampersand", rows(plain, "2026-12-01,Hotel,90,Alex,\"Alex, Sam & Jo\"", "2026-12-02,Lunch,40,Sam,Sam&Jo")),
        Case("line breaks", rows(plain, "2026-12-01,Hotel,90,Alex,\"Alex\nSam\nJo\"", "2026-12-02,Lunch,40,Sam,\"Sam\nJo\"")),
        Case("bars", rows(plain, "2026-12-01,Hotel,90,Alex,Alex|Sam|Jo", "2026-12-02,Lunch,40,Sam,Sam | Jo")),
        Case("spaces", rows(plain, "2026-12-01,Hotel,90,Alex,Alex Sam Jo", "2026-12-02,Lunch,40,Sam,Sam Jo")),
        Case("names with spaces stay whole", rows(plain, "2026-12-01,Hotel,90,Alex Li,\"Alex Li, Sam Roy, Jo Anne\"", "2026-12-02,Lunch,40,Sam Roy,\"Sam Roy, Jo Anne\"", "2026-12-03,Bus,10,Jo Anne,Alex Li"), want = mapOf("Alex Li" to -50.0, "Sam Roy" to 10.0, "Jo Anne" to 40.0)),
        Case("names with and in them", rows(plain).replace("Sam", "Sandy"), want = mapOf("Alex" to -50.0, "Sandy" to 10.0, "Jo" to 40.0)),
        Case("capitals and spaces", rows(plain, "2026-12-01,Hotel,90,ALEX ,\" alex,SAM , jo\"", "2026-12-02,Lunch,40,sam,\"Sam, Jo\"", "2026-12-03,Bus,10,Jo,Alex"), want = mapOf("ALEX" to -50.0, "sam" to 10.0, "jo" to 40.0)),
        Case("everyone", rows(plain, "2026-12-01,Hotel,90,Alex,Everyone")),
        Case("all", rows(plain, "2026-12-01,Hotel,90,Alex,ALL")),
        Case("all of us", rows(plain, "2026-12-01,Hotel,90,Alex,All of us")),
        Case("group", rows(plain, "2026-12-01,Hotel,90,Alex,Group")),
        Case("all 3", rows(plain, "2026-12-01,Hotel,90,Alex,All 3")),
        Case("everyone except", rows(plain, "2026-12-01,Hotel,90,Alex,everyone", "2026-12-02,Lunch,40,Sam,Everyone except Alex")),
        Case("all but", rows(plain, "2026-12-01,Hotel,90,Alex,all", "2026-12-02,Lunch,40,Sam,All but Alex")),
        Case("number of people, all", rows(plain, "2026-12-01,Hotel,90,Alex,3")),
        Case("number of people, some", rows(plain, "2026-12-01,Hotel,90,Alex,3", "2026-12-02,Lunch,40,Sam,2"), ends = Ends.SAID),
        Case("dash for nobody", rows(plain) + "\n2026-12-04,Museum,20,Alex,-", ends = Ends.SAID),
        Case("a column each", "Date,Item,Amount,Paid by,Split between,,\n2026-12-01,Hotel,90,Alex,Alex,Sam,Jo\n2026-12-02,Lunch,40,Sam,Sam,Jo,\n2026-12-03,Bus,10,Jo,Alex,,"),
        Case("a numbered column each", "Date,Item,Amount,Paid by,Person 1,Person 2,Person 3\n2026-12-01,Hotel,90,Alex,Alex,Sam,Jo\n2026-12-02,Lunch,40,Sam,Sam,Jo,\n2026-12-03,Bus,10,Jo,Alex,,"),
        Case("two payers, even", rows(plain, "2026-12-01,Hotel,90,\"Alex, Sam\",\"Alex, Sam, Jo\""), want = mapOf("Alex" to -5.0, "Sam" to -35.0, "Jo" to 40.0)),
    )

    private val each = "Date,Item,Amount,Paid by,Alex,Sam,Jo"
    private fun each(head: String, a: String, b: String, c: String) = "$head\n2026-12-01,Hotel,90,Alex,$a\n2026-12-02,Lunch,40,Sam,$b\n2026-12-03,Bus,10,Jo,$c"
    private val uneven = mapOf("Alex" to -40.0, "Sam" to 0.0, "Jo" to 40.0).filterValues { it != 0.0 }
    @Test fun shares() = check(
        Case("x under each name", each(each, "x,x,x", ",x,x", "x,,")),
        Case("ticks", each(each, "✓,✓,✓", ",✓,✓", "✓,,")),
        Case("tick boxes", each(each, "TRUE,TRUE,TRUE", "FALSE,TRUE,TRUE", "TRUE,FALSE,FALSE")),
        Case("yes and no", each(each, "Yes,Yes,Yes", "No,Yes,Yes", "yes,no,no")),
        Case("ones and zeros", each(each, "1,1,1", "0,1,1", "1,0,0")),
        Case("amounts", each(each, "30,30,30", ",20,20", "10,,")),
        Case("amounts with symbols", each(each, "\$30.00,\$30.00,\$30.00", "\$0.00,\$20.00,\$20.00", "\$10.00,-,-")),
        Case("rounded amounts", each(each, "30.00,30.00,30.00", ",20,20", "10,,") + "\n2026-12-04,Tea,10,Alex,3.33,3.33,3.33", want = mapOf("Alex" to -56.67, "Sam" to 13.33, "Jo" to 43.33)),
        Case("uneven amounts", each(each, "40,20,30", ",20,20", "10,,"), want = uneven),
        Case("percentages", each(each, "50%,20%,30%", ",50%,50%", "100%,,"), want = mapOf("Alex" to -35.0, "Sam" to -2.0, "Jo" to 37.0)),
        Case("weights", each(each, "2,1,0", ",1,1", "1,,"), want = mapOf("Alex" to -20.0, "Sam" to 10.0, "Jo" to 10.0)),
        Case("amounts that don't add up", each(each, "30,30,10", ",20,20", "10,,"), ends = Ends.SAID),
        Case("share in the headings", each("Date,Item,Amount,Paid by,Alex's share,Sam's share,Jo's share", "30,30,30", ",20,20", "10,,")),
        Case("owes in the headings", each("Date,Item,Amount,Paid by,Alex owes,Sam owes,Jo owes", "30,30,30", ",20,20", "10,,")),
        Case("someone who never paid", "Date,Item,Amount,Paid by,Alex,Sam,Jo,Notes\n2026-12-01,Hotel,90,Alex,x,x,x,hi\n2026-12-02,Lunch,40,Sam,,x,x,\n2026-12-03,Bus,10,Sam,x,,,", want = mapOf("Alex" to -50.0, "Jo" to 50.0)),
        Case("amounts beside names", rows(plain, "2026-12-01,Hotel,90,Alex,\"Alex (40), Sam (20), Jo (30)\""), want = uneven),
        Case("amounts after colons", rows(plain, "2026-12-01,Hotel,90,Alex,\"Alex: 40, Sam: 20, Jo: 30\""), want = uneven),
        Case("amounts after equals", rows(plain, "2026-12-01,Hotel,90,Alex,\"Alex=\$40, Sam=\$20, Jo=\$30\""), want = uneven),
        Case("percentages beside names", rows(plain, "2026-12-01,Hotel,90,Alex,\"Alex 50%, Sam 20%, Jo 30%\""), want = mapOf("Alex" to -35.0, "Sam" to -2.0, "Jo" to 37.0)),
        Case("weights beside names", rows(plain, "2026-12-01,Hotel,90,Alex,\"Alex x2, Sam\""), want = mapOf("Alex" to -20.0, "Sam" to 10.0, "Jo" to 10.0)),
        Case("amounts beside names that don't add up", rows(plain, "2026-12-01,Hotel,90,Alex,\"Alex (40), Sam (20), Jo (10)\""), ends = Ends.SAID),
    )

    /** A column for everyone at once, beside a column for each person. */
    @Test fun everyoneColumns() {
        fun g(head: String, a: String, b: String, c: String, more: String = "") = "Date,Item,Amount,Paid by,$head\n2026-12-01,Hotel,90,Alex,$a\n2026-12-02,Lunch,40,Sam,$b\n2026-12-03,Bus,10,Jo,$c$more"
        check(
            Case("All first", g("All,Alex,Sam,Jo", "1,0,0,0", "0,0,1,1", "0,1,0,0")),
            Case("All with someone else ticked too", g("All,Alex,Sam,Jo", "1,0,1,0", "0,0,1,1", "0,1,0,0")),
            Case("All with everyone ticked too", g("All,Alex,Sam,Jo", "1,1,1,1", "0,0,1,1", "0,1,0,0")),
            Case("Everyone last", g("Alex,Sam,Jo,Everyone", ",,,x", ",x,x,", "x,,,")),
            Case("Everybody, tick boxes", g("Everybody,Alex,Sam,Jo", "TRUE,FALSE,FALSE,FALSE", "FALSE,FALSE,TRUE,TRUE", "FALSE,TRUE,FALSE,FALSE")),
            Case("All 3", g("All 3,Alex,Sam,Jo", "yes,no,no,no", "no,no,yes,yes", "no,yes,no,no")),
            Case("All away from the names", g("All,Notes,Alex,Sam,Jo", "x,,,,", ",hi,,x,x", ",,x,,")),
            Case("Shared by all", g("Shared by all,Alex,Sam,Jo", "TRUE,FALSE,FALSE,FALSE", "FALSE,FALSE,TRUE,TRUE", "FALSE,TRUE,FALSE,FALSE")),
            Case("Split evenly", g("Split evenly?,Alex,Sam,Jo", "yes,,,", "no,,x,x", "no,x,,")),
            Case("Shared, with the people ticked", g("Shared,Alex,Sam,Jo", "TRUE,TRUE,TRUE,TRUE", "TRUE,FALSE,TRUE,TRUE", "FALSE,TRUE,FALSE,FALSE")),
            Case("amounts for all and for some", g("All,Alex,Sam,Jo", "90,,,", ",,20,20", ",10,,")),
            Case("some for all and some of their own", g("All,Alex,Sam,Jo", "60,10,10,10", ",,20,20", ",10,,")),
            Case("All, someone never paid and never named", g("All,Alex,Sam,Jo,Kim", "1,0,0,0,0", "0,0,1,1,0", "0,1,0,0,0"), want = mapOf("Alex" to -57.5, "Sam" to 2.5, "Jo" to 32.5, "Kim" to 22.5)),
            Case("All beside uneven shares", g("All,Alex,Sam,Jo", "1,3,0,0", "0,0,1,1", "0,1,0,0"), ends = Ends.SAID),
            Case("spare columns of zeros", g("All,Alex,Sam,Jo,,,", "1,0,0,0,0,0,0", "0,0,1,1,0,0,0", "0,1,0,0,0,0,0", "\n,,,,0,0,0,0,0,0,0".repeat(50))),
            Case("names under names", g("Alex,Sam,Jo", "Alex,Sam,Jo", ",Sam,Jo", "Alex,,")),
            Case("their own word", g("Alex,Sam,Jo", "included,included,included", ",included,included", "included,,")),
            Case("names apart", g("Alex,Sam,Category,Jo", "x,x,Bed,x", ",x,Food,x", "x,,Ride,")),
            Case("someone with ones who never paid", "Date,Item,Amount,Paid by,Alex,Sam,Jo\n2026-12-01,Hotel,90,Alex,1,1,1\n2026-12-02,Lunch,40,Sam,0,1,1\n2026-12-03,Bus,10,Sam,1,0,0", want = mapOf("Alex" to -50.0, "Jo" to 50.0)),
        )
    }

    /** Rows made ready for later aren't entries, whatever they're made ready with. */
    @Test fun rowsMadeReady() {
        val tick = each(each, "TRUE,TRUE,TRUE", "FALSE,TRUE,TRUE", "TRUE,FALSE,FALSE"); val ones = each(each, "1,1,1", "0,1,1", "1,0,0")
        val dated = "Date,Item,Amount,Paid by,Split between,Category,Done"
        fun more(s: String) = "\n$s".repeat(40)
        val sheets = mapOf("unticked boxes" to tick + more(",,,,FALSE,FALSE,FALSE"), "zeros" to ones + more(",,,,0,0,0"), "zero amounts too" to ones + more(",,0,,0,0,0"), "a usual payer" to ones + more(",,,Sam,0,0,0"),
            "everyone ticked" to tick + more(",,,,TRUE,TRUE,TRUE"), "a usual split" to rows(plain) + more(",,,Alex,\"Alex, Sam, Jo\""), "a category and a box" to rows(dated) + more(",,,,,Food,FALSE"),
            "the month's dates" to rows(plain) + (4..30).joinToString("") { "\n2026-12-%02d,,,,".format(it) }, "dates and a usual payer" to rows(plain) + (4..30).joinToString("") { "\n2026-12-%02d,,,Sam,".format(it) })
        for ((name, sheet) in sheets) {
            val g = Csv(sheet).grid("S"); val s = SchemaDetector.detect(g)!!
            assertEquals(name, 4, s.nextRow(g)); assertEquals(name, 3, Entry.all(g, s).size); same(name, usual, balances(g))
            // Add one, then delete it, and the row is ready again.
            var csv = Csv(Csv(sheet).write(4, s.toRow(Draft(today, "Pizza", 30.0, payers = listOf(Payer("Jo")), participants = listOf("Alex")))))
            fun now() = csv.grid("S")
            fun schema() = SchemaDetector.detect(now())!!
            assertEquals(name, 5, schema().nextRow(now())); assertEquals(name, "Pizza", Entry.all(now(), schema()).first().title); assertEquals(name, -20.0, balances(now()).getValue("Alex"), 0.011)
            csv = Csv(csv.write(4, schema().clearing(now(), 4))); assertEquals(name, 4, schema().nextRow(now())); same("$name, deleted", usual, balances(now()))
            csv = Csv(csv.write(2, schema().clearing(now(), 2))); assertEquals(name, 2, Entry.all(now(), schema()).size)
        }
        // Somebody may have only just started an entry, so one such row is kept.
        listOf(rows(plain) + "\n,,,Sam,", rows(plain) + "\n2026-12-04,,,,").forEach { t -> val g = grid(t); assertEquals(5, SchemaDetector.detect(g)!!.nextRow(g)) }
    }

    private val cur = "Date,Item,Amount,Currency,Paid by,Split between"
    /** 90 CAD, 20 USD at 2 and 20 SOL at 0.5, which come to the usual amounts in CAD. */
    private fun mixed(head: String = cur, cad: String = "CAD", usd: String = "USD", sol: String = "SOL") = "$head\n2026-12-01,Hotel,90,$cad,Alex,\"Alex, Sam, Jo\"\n2026-12-02,Lunch,20,$usd,Sam,\"Sam, Jo\"\n2026-12-03,Bus,20,$sol,Jo,Alex"
    private fun money(name: String, vararg others: String, sheet: String = mixed(), ends: Ends = Ends.RIGHT) = Case(name, sheet, others.toList(), currency = if (ends == Ends.RIGHT) "CAD" else null, ends = ends)
    @Test fun currencies() = check(
        money("plain", "Currency,Rate\nCAD,1\nUSD,2\nSOL,0.5"),
        money("misspelled", "Curency,Exchange rate\nCAD,1\nUSD,2\nSOL,0.5"),
        money("rate misspelled", "Currency,Exchnage rtae\nCAD,1\nUSD,2\nSOL,0.5"),
        money("no headings", "CAD,1\nUSD,2\nSOL,0.5"),
        money("below other constants", "Trip,Peru\nPeople,3\n,\nFX,\nCAD,1\nUSD,2\nSOL,0.5"),
        money("rate first", "Rate,Currency\n1,CAD\n2,USD\n0.5,SOL"),
        money("name between", "Code,Name,Rate to CAD\nCAD,Canadian dollar,1\nUSD,US dollar,2\nSOL,Peruvian sol,0.5"),
        money("across", "Currency,CAD,USD,SOL\nRate,1,2,0.5"),
        money("across without labels", "CAD,USD,SOL\n1,2,0.5"),
        money("in words", "Exchange rates\n1 USD = 2 CAD\n1 SOL = 0.5 CAD"),
        money("in words, the other way round", "Exchange rates\n1 CAD = 0.5 USD\n1 CAD = 2 SOL"),
        money("pairs", "Pair,Rate\nUSD/CAD,2\nSOL/CAD,0.5"),
        money("pairs in words", "Conversion,Value\nUSD to CAD,2\nSOL to CAD,0.5"),
        money("pairs, the other way round", "Pair,Rate\nCAD/USD,0.5\nCAD to SOL,2"),
        money("from and to", "From,To,Rate\nUSD,CAD,2\nSOL,CAD,0.5"),
        money("no main currency listed", "Currency,Rate to CAD\nUSD,2\nSOL,0.5"),
        money("the other way round", "Currency,Per 1 CAD\nCAD,1\nUSD,0.5\nSOL,2"),
        money("text with symbols", "Currency,Rate\nCAD,\$1.00\nUSD,\$2.00\nSOL,\$0.50"),
        money("decimal commas", "Currency;Rate\nCAD;1\nUSD;2,0\nSOL;0,5"),
        money("money in two tabs", "Name,Balance\nAlex,-50\nSam,10", "Currency,Rate\nCAD,1\nUSD,2\nSOL,0.5"),
        money("prices aren't rates", "Currency,Budget\nCAD,1000\nUSD,200\nSOL,500", ends = Ends.SAID),
        money("no rates", ends = Ends.SAID),
        money("one rate missing", "Currency,Rate\nCAD,1\nUSD,2", ends = Ends.SAID),
        money("lower case", "currency,rate\ncad,1\nusd,2\nsol,0.5", sheet = mixed(usd = "usd", sol = "Sol ")),
        money("symbols for codes", "Currency,Rate\nCAD,1\nUSD,2\nSOL,0.5", sheet = mixed(cad = "CA\$", usd = "US\$", sol = "S/")),
        money("names for codes", "Currency,Rate\nCanadian dollar,1\nUS dollars,2\nSoles,0.5", sheet = mixed(usd = "US Dollar", sol = "PEN")),
        money("heading misspelled", "Currency,Rate\nCAD,1\nUSD,2\nSOL,0.5", sheet = mixed("Date,Item,Amount,Curency,Paid by,Split between")),
        money("heading FX", "Currency,Rate\nCAD,1\nUSD,2\nSOL,0.5", sheet = mixed("Date,Item,Amount,Cur.,Paid by,Split between")),
        money("heading missing", "Currency,Rate\nCAD,1\nUSD,2\nSOL,0.5", sheet = mixed("Date,Item,Amount,,Paid by,Split between")),
        money("currency left blank", "Currency,Rate\nCAD,1\nUSD,2\nSOL,0.5", sheet = mixed(cad = "")),
        money("in the amounts", "Currency,Rate\nCAD,1\nUSD,2\nSOL,0.5", sheet = rows(plain, "2026-12-01,Hotel,CA\$90.00,Alex,\"Alex, Sam, Jo\"", "2026-12-02,Lunch,US\$20.00,Sam,\"Sam, Jo\"", "2026-12-03,Bus,S/ 20.00,Jo,Alex")),
        money("codes in the amounts", "Currency,Rate\nCAD,1\nUSD,2\nSOL,0.5", sheet = rows(plain, "2026-12-01,Hotel,90 CAD,Alex,\"Alex, Sam, Jo\"", "2026-12-02,Lunch,USD 20,Sam,\"Sam, Jo\"", "2026-12-03,Bus,20sol,Jo,Alex")),
        money("in the amounts, no rates", sheet = rows(plain, "2026-12-01,Hotel,\$90.00,Alex,\"Alex, Sam, Jo\"", "2026-12-02,Lunch,€20.00,Sam,\"Sam, Jo\""), ends = Ends.SAID),
        money("converted beside", sheet = "Date,Item,Amount,Currency,Amount (CAD),Paid by,Split between\n2026-12-01,Hotel,90,CAD,90,Alex,\"Alex, Sam, Jo\"\n2026-12-02,Lunch,20,USD,40,Sam,\"Sam, Jo\"\n2026-12-03,Bus,20,SOL,10,Jo,Alex"),
        money("converted beside, in other words", sheet = "Date,Item,Cost,Currency,Cost in CAD,Paid by,Split between\n2026-12-01,Hotel,90,CAD,90,Alex,\"Alex, Sam, Jo\"\n2026-12-02,Lunch,20,USD,40,Sam,\"Sam, Jo\"\n2026-12-03,Bus,20,SOL,10,Jo,Alex"),
        money("a rate on each row", sheet = "Date,Item,Amount,Currency,Exchange rate,Paid by,Split between\n2026-12-01,Hotel,90,CAD,1,Alex,\"Alex, Sam, Jo\"\n2026-12-02,Lunch,20,USD,2,Sam,\"Sam, Jo\"\n2026-12-03,Bus,20,SOL,0.5,Jo,Alex"),
        money("rates beside the entries", sheet = "Date,Item,Amount,Currency,Paid by,Split between,,Currency,Rate\n2026-12-01,Hotel,90,CAD,Alex,\"Alex, Sam, Jo\",,CAD,1\n2026-12-02,Lunch,20,USD,Sam,\"Sam, Jo\",,USD,2\n2026-12-03,Bus,20,SOL,Jo,Alex,,SOL,0.5"),
    )

    private val settled = emptyMap<String, Double>()
    @Test fun repayments() = check(
        Case("plain", rows(plain), listOf("From,Amount,To\nSam,10,Alex\nJo,40,Alex"), settled),
        Case("dates and status", rows(plain), listOf("Date,From,To,Amount,Status\n2026-12-05,Sam,Alex,10,Received\n2026-12-05,Jo,Alex,40,Paid"), settled),
        Case("misspelled", rows(plain), listOf("Sendr,Ammount,Reciever\nSam,10,Alex\nJo,40,Alex"), settled),
        Case("who paid whom", rows(plain), listOf("Date,Who paid,Paid to,How much\n2026-12-05,Sam,Alex,10\n2026-12-05,Jo,Alex,40"), settled),
        Case("underscores", rows(plain), listOf("paid_by,paid_to,amount\nSam,Alex,10\nJo,Alex,40"), settled),
        Case("not sent yet", rows(plain), listOf("From,Amount,To,Status\nSam,10,Alex,Not paid\nJo,40,Alex,Received"), mapOf("Alex" to -10.0, "Sam" to 10.0)),
        Case("with symbols", rows(plain), listOf("From,Amount,To\nSam,\$10.00,Alex\nJo,\"CA\$40.00\",Alex"), settled),
        Case("another currency", mixed(), listOf("Currency,Rate\nCAD,1\nUSD,2\nSOL,0.5", "From,Amount,Currency,To\nSam,5,USD,Alex\nJo,40,CAD,Alex"), settled),
        Case("another currency, no rate", rows(plain), listOf("From,Amount,Currency,To\nSam,5,USD,Alex\nJo,40,CAD,Alex"), ends = Ends.SAID),
        Case("two tables", rows(plain), listOf("From,Amount,To\nSam,10,Alex", "From,Amount,To\nJo,40,Alex"), settled),
        Case("beside the entries", "Date,Item,Amount,Paid by,Split between,,From,Amount,To\n2026-12-01,Hotel,90,Alex,\"Alex, Sam, Jo\",,Sam,10,Alex\n2026-12-02,Lunch,40,Sam,\"Sam, Jo\",,Jo,40,Alex\n2026-12-03,Bus,10,Jo,Alex,,,,", want = settled),
        Case("among the entries", rows(plain) + "\n2026-12-05,Repayment,10,Sam,Alex\n2026-12-05,Repayment,40,Jo,Alex", want = settled),
    )

    @Test fun dates() {
        fun days(vararg d: String) = grid("$plain\n" + d.joinToString("\n") { "\"$it\",Tea,5,Alex,Sam" }).let { g -> val s = SchemaDetector.detect(g)!!; Entry.all(g, s).reversed().map { it.date?.toString()?.drop(5) } }
        val want = listOf("12-01", "12-30")
        for (d in listOf(listOf("2026-12-01", "2026-12-30"), listOf("12/1/2026", "12/30/2026"), listOf("01/12/2026", "30/12/2026"), listOf("1.12.2026", "30.12.2026"), listOf("1-12-26", "30-12-26"), listOf("2026/12/1", "2026/12/30"),
            listOf("Dec 1, 2026", "December 30, 2026"), listOf("1 Dec 2026", "30 December 2026"), listOf("1-Dec-26", "30-Dec-2026"), listOf("Tue, Dec 1, 2026", "Wednesday 30 December 2026"), listOf("1st Dec 2026", "30th December 2026"),
            listOf("2026-12-01 10:30", "2026-12-30T22:15:00"), listOf("12/1/2026 9:05 PM", "12/30/2026 11:00"), listOf("20261201", "20261230"))) assertEquals("$d", want, days(*d.toTypedArray()))
        assertEquals("either could be the month", listOf(null, null), days("01/02/2026", "03/04/2026"))
        assertEquals("not dates", listOf(null, null, null), days("soon", "99/99/2026", "Feb 30, 2026"))
    }

    // ----- Formulas, writing and speed -----

    /** As [grid], but a cell starting with = is a formula that came to what follows. */
    private fun worked(text: String) = grid(text).let { g -> g.copy(rows = g.rows.map { r -> r.map { c -> if (!c.text.startsWith("=")) c else c.text.drop(1).let { Cell(it, it.toDoubleOrNull(), isFormula = true) } } }) }
    private fun balances(g: Grid, vararg others: Grid) = Debts.history(g, SchemaDetector.detect(g)!!, others.toList(), today).let { h -> assertEquals("${h.notes}", false, h.incomplete); h.now.filterValues { abs(it) >= 0.01 } }
    private fun same(about: String, want: Map<String, Double>, got: Map<String, Double>) { assertEquals(about, want.keys, got.keys); want.forEach { (n, v) -> assertEquals("$about $n", v, got.getValue(n), 0.011) } }

    @Test fun totalsWorkedOutByTheSheet() {
        val who = "Paid by,Split between"
        same("price and tax", usual, balances(worked("Date,Item,Price,Tax,Total,$who\n2026-12-01,Hotel,80,10,=90,Alex,\"Alex, Sam, Jo\"\n2026-12-02,Lunch,35,5,=40,Sam,\"Sam, Jo\"\n2026-12-03,Bus,10,,=10,Jo,Alex")))
        same("subtotal and tax", usual, balances(worked("Date,Item,Subtotal,Tax,Total,$who\n2026-12-01,Hotel,80,10,=90,Alex,\"Alex, Sam, Jo\"\n2026-12-02,Lunch,35,5,=40,Sam,\"Sam, Jo\"\n2026-12-03,Bus,10,,=10,Jo,Alex")))
        same("quantity", usual, balances(worked("Date,Item,Unit price,Qty,Total,$who\n2026-12-01,Hotel,30,3,=90,Alex,\"Alex, Sam, Jo\"\n2026-12-02,Lunch,20,2,=40,Sam,\"Sam, Jo\"\n2026-12-03,Bus,10,1,=10,Jo,Alex")))
        same("quantity, typed total", usual, balances(worked("Date,Item,Price,Quantity,Total,$who\n2026-12-01,Hotel,30,3,90,Alex,\"Alex, Sam, Jo\"\n2026-12-02,Lunch,20,2,40,Sam,\"Sam, Jo\"\n2026-12-03,Bus,10,1,10,Jo,Alex")))
        same("running total", usual, balances(worked("Date,Item,Amount,Total,$who\n2026-12-01,Hotel,90,=90,Alex,\"Alex, Sam, Jo\"\n2026-12-02,Lunch,40,=130,Sam,\"Sam, Jo\"\n2026-12-03,Bus,10,=140,Jo,Alex")))
        same("typed running total", usual, balances(worked("Date,Item,Amount,Total,$who\n2026-12-01,Hotel,90,90,Alex,\"Alex, Sam, Jo\"\n2026-12-02,Lunch,40,130,Sam,\"Sam, Jo\"\n2026-12-03,Bus,10,140,Jo,Alex")))
        same("per person", usual, balances(worked("Date,Item,Amount,Per person,$who\n2026-12-01,Hotel,90,=30,Alex,\"Alex, Sam, Jo\"\n2026-12-02,Lunch,40,=20,Sam,\"Sam, Jo\"\n2026-12-03,Bus,10,=10,Jo,Alex")))
        same("currency by formula", usual, balances(worked("Date,Item,Amount,Currency,$who\n2026-12-01,Hotel,90,=CAD,Alex,\"Alex, Sam, Jo\"\n2026-12-02,Lunch,20,=USD,Sam,\"Sam, Jo\"\n2026-12-03,Bus,20,=SOL,Jo,Alex"), grid("Currency,Rate\nCAD,1\nUSD,2\nSOL,0.5")))
        same("shares by formula", usual, balances(worked("Date,Item,Amount,Paid by,Alex,Sam,Jo\n2026-12-01,Hotel,90,Alex,=30,=30,=30\n2026-12-02,Lunch,40,Sam,=0,=20,=20\n2026-12-03,Bus,10,Jo,=10,=0,=0")))
        same("rates by formula", usual, balances(grid(mixed()), worked("Currency,Rate\nCAD,1\nUSD,=2\nSOL,=0.5")))
        same("converted by formula", usual, balances(worked("Date,Item,Amount,Currency,Amount (CAD),Cost Per Person (CAD),$who\n2026-12-01,Hotel,90,CAD,=90,=30,Alex,\"Alex, Sam, Jo\"\n2026-12-02,Lunch,20,USD,=40,=20,Sam,\"Sam, Jo\"\n2026-12-03,Bus,20,SOL,=10,=10,Jo,Alex")))
    }

    /** A new entry has to land the way the sheet does things, read back right, and survive being changed. */
    @Test fun entriesFitEveryLayout() {
        val add = Draft(today, "Pizza", 30.0, payers = listOf(Payer("Sam")), participants = listOf("Alex", "Jo"))
        val each = listOf("x,x,x|,x,x|x,,", "TRUE,TRUE,TRUE|FALSE,TRUE,TRUE|TRUE,FALSE,FALSE", "Yes,Yes,Yes|No,Yes,Yes|Yes,No,No", "1,1,1|0,1,1|1,0,0", "30,30,30|,20,20|10,,", "0.5,0.2,0.3|0,0.5,0.5|1,0,0", "50,20,30|,50,50|100,,", "Alex,Sam,Jo|,Sam,Jo|Alex,,", "in it,in it,in it|,in it,in it|in it,,")
        val all = listOf("1,0,0,0|0,0,1,1|0,1,0,0", "1,1,1,1|0,0,1,1|0,1,0,0", "TRUE,FALSE,FALSE,FALSE|FALSE,FALSE,TRUE,TRUE|FALSE,TRUE,FALSE,FALSE", "x,,,|,,x,x|,x,,", "90,,,|,,20,20|,10,,").map { it.split('|').let { (a, b, c) -> each("Date,Item,Amount,Paid by,All,Alex,Sam,Jo", a, b, c) } }
        val sheets = all + each.map { it.split('|').let { (a, b, c) -> each(this.each, a, b, c) } } + listOf(rows(plain), rows(plain) + "\n,,,,\nTotal,,140,,", rows("PAID DATE,Item_name,Ammount,Payed by,Splitt betwen"),
            "Date,Item,Amount,Paid by,Split between,,\n2026-12-01,Hotel,90,Alex,Alex,Sam,Jo\n2026-12-02,Lunch,40,Sam,Sam,Jo,\n2026-12-03,Bus,10,Jo,Alex,,", "Our trip,,,,\n,,,,\n" + rows(plain),
            "Date,Item,Price,Tax,Total,Paid by,Split between\n2026-12-01,Hotel,80,10,90,Alex,\"Alex, Sam, Jo\"\n2026-12-02,Lunch,35,5,40,Sam,\"Sam, Jo\"\n2026-12-03,Bus,10,,10,Jo,Alex")
        for (sheet in sheets) {
            val about = sheet.lines()[1]; var csv = Csv(sheet); val g = csv.grid("S"); val s = SchemaDetector.detect(g)!!; val before = Debts.history(g, s, emptyList(), today).now
            fun now() = csv.grid("S")
            fun gain(n: String) = Debts.history(now(), SchemaDetector.detect(now())!!, emptyList(), today).let { assertEquals("$about ${it.notes}", false, it.incomplete); it.now }.getOrDefault(n, 0.0) - before.getOrDefault(n, 0.0)
            val row = s.nextRow(g); csv = Csv(csv.write(row, s.toRow(add)))
            fun check(what: String, alex: Double, sam: Double, jo: Double) { assertEquals("$about $what", alex, gain("Alex"), 0.011); assertEquals("$about $what", sam, gain("Sam"), 0.011); assertEquals("$about $what", jo, gain("Jo"), 0.011) }
            check("added", 15.0, -30.0, 15.0)
            fun change(to: (Draft) -> Draft) { val cells = s.cells(now(), row); val was = s.read(cells).copy(parts = emptyMap()); csv = Csv(csv.write(row, s.changes(cells, was, to(was)))) }
            change { it.copy(merchant = "Pasta") }; check("renamed", 15.0, -30.0, 15.0); assertEquals("Pasta", s.read(s.cells(now(), row)).merchant)
            change { it.copy(total = 50.0) }; check("new total", 25.0, -50.0, 25.0)
            change { it.copy(participants = listOf("Sam", "Jo")) }; check("new people", 0.0, -25.0, 25.0)
            change { it.copy(payers = listOf(Payer("Jo"))) }; check("new payer", 0.0, 25.0, -25.0)
            val clear = s.clearing(now(), row); csv = Csv(csv.write(row, clear)); check("deleted", 0.0, 0.0, 0.0)
            same("$about others untouched", before.filterValues { abs(it) >= 0.01 }, balances(now()))
        }
        // An uneven split keeps its proportions when only the total changes, and formulas are left to work themselves out.
        val g = grid(each(this.each, "40,20,30", ",20,20", "10,,")); val s = SchemaDetector.detect(g)!!; val cells = s.cells(g, 1); val was = s.read(cells)
        assertEquals(mapOf(2 to Value.Number(45.0), 4 to Value.Number(20.0), 5 to Value.Number(10.0), 6 to Value.Number(15.0)), s.changes(cells, was, was.copy(total = 45.0)))
        val f = worked(each(this.each, "=30,=30,=30", "=0,=20,=20", "=10,=0,=0")); val fs = SchemaDetector.detect(f)!!; val fc = fs.cells(f, 1)
        assertEquals(setOf(2), fs.changes(fc, fs.read(fc), fs.read(fc).copy(total = 45.0)).keys)
        assertTrue("someone without a column", runCatching { s.toRow(add.copy(participants = listOf("Kim"))) }.exceptionOrNull()?.message.orEmpty().contains("none for Kim"))
        // Tick boxes are ticked, not typed over.
        SchemaDetector.detect(grid(each(this.each, "TRUE,TRUE,TRUE", "FALSE,TRUE,TRUE", "TRUE,FALSE,FALSE")))!!.toRow(add).let { assertEquals(listOf(Value.Flag(true), Value.Flag(false), Value.Flag(true)), listOf(it[4], it[5], it[6])) }
        // Where the total is worked out, what goes into it is filled in.
        val q = worked("Date,Item,Unit price,Qty,Total,Paid by,Split between\n2026-12-01,Hotel,30,3,=90,Alex,Sam\n2026-12-02,Lunch,20,2,=40,Sam,Jo"); val qs = SchemaDetector.detect(q)!!
        qs.toRow(add).let { assertEquals(Value.Number(30.0), it[2]); assertEquals(Value.Number(1.0), it[3]); assertEquals(null, it[4]) }
        qs.cells(q, 1).let { c -> val d = qs.read(c); assertEquals(90.0, d.total!!, 1e-9); assertEquals(emptyMap<Int, Value>(), qs.changes(c, d, d)); assertEquals(mapOf(2 to Value.Number(40.0)), qs.changes(c, d, d.copy(total = 120.0))) }
        val t = worked("Date,Item,Price,Tax,Total,Paid by,Split between\n2026-12-01,Hotel,80,10,=90,Alex,Sam\n2026-12-02,Lunch,35,5,=40,Sam,Jo"); val ts = SchemaDetector.detect(t)!!
        ts.toRow(add.copy(tax = 4.0)).let { assertEquals(Value.Number(26.0), it[2]); assertEquals(Value.Number(4.0), it[3]) }
        ts.cells(t, 1).let { c -> val d = ts.read(c); assertEquals(90.0, d.total!!, 1e-9); assertEquals(mapOf(2 to Value.Number(85.0)), ts.changes(c, d, d.copy(total = 95.0))) }
    }

    @Test fun saysWhatItDid() {
        fun notes(sheet: String, vararg others: String) = grid(sheet).let { g -> Debts.history(g, SchemaDetector.detect(g)!!, others.map { grid(it) }, today).notes.joinToString(" ") }
        assertTrue("\"Everyone\" is taken to be Alex, Sam and Jo." in notes(rows(plain, "2026-12-01,Hotel,90,Alex,Everyone")))
        notes(mixed(usd = "USD"), "Currency,Exchange rate\nCAD,1\nUSD,0.72\nSOL,2.24").let { assertTrue(it, "turned them round" in it) }
        notes(mixed(), "Currency,Exchange rate\nCAD,1\nUSD,1.39\nSOL,0.446548").let { assertTrue(it, "turned" !in it) }
        notes(rows(plain), "From,Amount,To\nSam,10,Alex\nJoe,40,Alex").let { assertTrue(it, "\"Joe\" isn't in any entry" in it) }
        notes(rows(plain), "From,Amount,To,Status\nSam,10,Alex,\nJo,40,Alex,Received").let { assertTrue(it, "1 repayment isn't marked as received" in it) }
        assertEquals("flights aren't repayments", "", notes(rows(plain), "From,To,Price\nToronto,Lima,500\nLima,Cusco,80"))
        notes("$plain\n01/02/2026,A,5,Alex,Sam\n03/04/2026,B,5,Alex,Sam").let { assertTrue(it, "01/02/2026" in it) }
        notes(rows(plain) + "\n2026-12-04,Tea,6,Alexa,Alex\n2026-12-04,Tea,6,Alex,Alex").let { assertTrue(it, "counted as two people" in it) }
    }

    @Test fun amountsAsPeopleTypeThem() {
        val right = mapOf("12.50" to 12.5, "\$1,234.56" to 1234.56, "1.234,56 €" to 1234.56, "1 234,56" to 1234.56, "1'234.50" to 1234.5, "1,234" to 1234.0, "1.234.567" to 1234567.0, "1,234,567.8" to 1234567.8, "0,5" to 0.5, "0.125" to 0.125, "12.3456" to 12.3456,
            ".50" to 0.5, "\$.50" to 0.5, "S/ 20" to 20.0, "S/. 20" to 20.0, "S/.20.50" to 20.5, "-5" to -5.0, "-\$5.25" to -5.25, "\$-5.25" to -5.25, "(5.25)" to -5.25, "(\$5)" to -5.0, "−5" to -5.0, "5-" to -5.0, "007" to 7.0, "CA\$ 12" to 12.0, "12 CAD" to 12.0, "12." to 12.0)
        right.forEach { (t, v) -> assertEquals(t, v, parseMoney(t) ?: Double.NaN, 1e-9) }
        for (t in listOf("", "tbd", "20 + 30", "2 x 15", "10-20", "-")) assertEquals(t, null, parseMoney(t))
    }

    /** Anything at all may be in a spreadsheet, so nothing may crash. */
    @Test fun neverCrashes() {
        val bits = listOf("", "Date", "Amount", "Paid by", "Split between", "Currency", "Rate", "From", "To", "Status", "Alex", "Sam", "Jo", "Alex, Sam", "everyone except", "all but Zed", "(", ")", "Alex (", "x2", "50%", "1/0", "=", "1 USD = CAD", "CAD", "USD", "\$", "€5", "-", "0", "1", "1e400", "NaN", "99999999999999999999", "2026-12-01", "31/31/2026", "TRUE", "\n", "\"", "é", "😀", "Total", "Qty", "Tax", "Payer 2", "Paid 2", "Alex's share", "All", "Split evenly", "FALSE", "²", "٣")
        val r = java.util.Random(7)
        repeat(4000) { n ->
            fun sheet() = Grid("S", List(1 + r.nextInt(8)) { List(1 + r.nextInt(9)) { bits[r.nextInt(bits.size)].let { t -> val v = t.toDoubleOrNull()?.takeIf { it.isFinite() }; Cell(t, v, r.nextInt(12) == 0, t.length == 10 && t.startsWith("2026")) } } })
            val g = sheet().let { if (n % 2 == 0) it.copy(rows = listOf(listOf("Date", "Item", "Amount", "Currency", "Paid by", "Alex", "Sam", "Split between", "Notes").map { t -> Cell(t) }) + it.rows) else it }
            try {
                val s = SchemaDetector.detect(g) ?: return@repeat
                Debts.history(g, s, listOf(sheet(), sheet()), today).let { h -> assertTrue("$h", h.balances.values.all { l -> l.all { it.isFinite() } }); Reminders.unpaid(h) }
                Entry.all(g, s).forEach { e -> e.title; val d = s.read(e.cells); runCatching { s.changes(e.cells, d, d.copy(total = 5.0, participants = listOf("Alex"))) }.exceptionOrNull()?.let { if (it !is IllegalArgumentException) throw it } }
            } catch (e: Throwable) { throw AssertionError("$n: ${g.rows.map { l -> l.map { it.text } }}", e) }
        }
    }

    @Test fun staysQuick() {
        val names = listOf("Alex", "Sam", "Jo", "Kim", "Lee"); val r = java.util.Random(3)
        fun sheet(rows: Int) = Grid("S", listOf("Date,Item,Amount,Currency,Amount (CAD),Paid by,Split between,Notes".split(',').map { Cell(it) }) + List(rows) { i ->
            val a = 5.0 + r.nextInt(90); val c = listOf("CAD", "USD", "SOL")[i % 3]; val rate = listOf(1.0, 1.39, 0.45)[i % 3]
            listOf(Cell(LocalDate.of(2020, 1, 1).plusDays(i / 20L).toString(), 1.0, isDate = true), Cell("Thing $i"), Cell("$a", a), Cell(c), Cell("${a * rate}", a * rate, true), Cell(names[i % 5]), Cell(names.shuffled(r).take(1 + i % 5).joinToString()), Cell(if (i % 7 == 0) "note $i" else "")) })
        fun time(g: Grid): Long { val t = System.nanoTime(); val s = SchemaDetector.detect(g)!!; val h = Debts.history(g, s, emptyList(), today); assertEquals(0.0, h.now.values.sum(), 1e-3); return (System.nanoTime() - t) / 1_000_000 }
        time(sheet(2000)); val ms = time(sheet(40_000)); println("40,000 rows in $ms ms"); assertTrue("$ms ms", ms < 3000)
    }
}
