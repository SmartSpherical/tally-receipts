package app.tally.receipts.core

import java.time.LocalDate
import java.util.Base64

data class Transfer(val from: String, val to: String, val amount: Double)
/** What the sheet says about reaching each person. */
data class Contacts(val emails: Map<String, String>, val optedOut: Set<String>)
data class Reminder(val name: String, val to: String, val total: Double, val subject: String, val body: String)

object Reminders {
    const val MINIMUM = 1.0
    private val address = Regex("[^\\s@<>,;:\"()]+@[^\\s@<>,;:\"()]+\\.[^\\s@<>,;:\"().]+")
    fun isEmail(s: String) = address.matches(s.trim())

    /** The fewest-steps way to settle up: the biggest debt pays the biggest credit, again and again. */
    fun settle(now: Map<String, Double>): List<Transfer> {
        val left = now.toMutableMap(); val out = mutableListOf<Transfer>()
        while (out.size < 200) {
            val from = left.maxByOrNull { it.value } ?: break; val to = left.minByOrNull { it.value } ?: break
            val amount = money(minOf(from.value, -to.value).coerceAtLeast(0.0)).toDouble()
            if (amount < 0.01) break
            val (f, t) = from.key to to.key
            out += Transfer(f, t, amount); left[f] = left[f]!! - amount; left[t] = left[t]!! + amount
        }
        return out
    }

    /** Who still has to pay whom, leaving out payments already sent and waiting to be confirmed. */
    fun unpaid(h: DebtHistory): List<Transfer> = settle(h.now)
        .map { t -> t.copy(amount = t.amount - (h.waiting[t.from to t.to] ?: 0.0)) }.filter { it.amount >= DebtHistory.SETTLED }

    /** The same by person, for those who owe enough to be worth an email. */
    fun owing(h: DebtHistory): Map<String, List<Transfer>> = unpaid(h).groupBy { it.from }.filterValues { l -> l.sumOf { it.amount } >= MINIMUM - 0.001 }

    fun write(name: String, to: String, debts: List<Transfer>, currency: String?, payeeEmails: Map<String, String>, link: String?): Reminder {
        fun sum(d: Double) = Money.label(money(d), currency ?: "$")
        val total = debts.sumOf { it.amount }
        val lines = debts.joinToString("\n") { d -> "  - ${sum(d.amount)} to ${d.to}" + (payeeEmails[d.to]?.let { " (e-transfer: $it)" } ?: "") }
        return Reminder(name, to.trim(), total, "Reminder: you owe ${sum(total)}",
            "Hi $name,\n\nHere is what you still owe the group:\n\n$lines\n\nOnce you've paid, add it to the shared sheet and these emails will stop.${link?.let { "\n$it" } ?: ""}\n\nThanks!")
    }

    fun due(last: LocalDate?, everyDays: Int, today: LocalDate) = last == null || !last.plusDays(everyDays.toLong()).isAfter(today)

    /** An email in the form Gmail's API takes. Encoded throughout, so nothing in a sheet can add extra headers. */
    fun encode(r: Reminder): String {
        require(isEmail(r.to)) { "${r.to} isn't an email address." }
        val subject = Base64.getEncoder().encodeToString(r.subject.toByteArray())
        val body = Base64.getMimeEncoder().encodeToString(r.body.replace("\n", "\r\n").toByteArray())
        val mail = "To: ${r.to}\r\nSubject: =?UTF-8?B?$subject?=\r\nMIME-Version: 1.0\r\nContent-Type: text/plain; charset=UTF-8\r\nContent-Transfer-Encoding: base64\r\n\r\n$body"
        return Base64.getUrlEncoder().withoutPadding().encodeToString(mail.toByteArray())
    }

    /** Email addresses listed beside people's names in any tab, and anyone marked "No" in a column about emails or reminders. */
    fun contacts(grids: List<Grid>, people: Collection<String>): Contacts {
        val known = people.associateBy { it.lowercase() }; val emails = linkedMapOf<String, String>(); val out = mutableSetOf<String>()
        for (g in grids) for (r in 0 until minOf(15, g.rows.size)) {
            val headers = g.rows[r].map { it.text.trim().lowercase() }
            val about = headers.indices.filter { Regex("e-?mail|remind").containsMatchIn(headers[it]) }
            if (about.isEmpty()) continue
            for (i in r + 1..g.rows.lastIndex) {
                val name = (0 until about.first()).reversed().firstNotNullOfOrNull { known[g.cell(i, it).text.trim().lowercase()] } ?: continue
                about.forEach { c -> val t = g.cell(i, c).text.trim(); if (isEmail(t)) emails.putIfAbsent(name, t) else if (t.equals("no", true)) out += name }
            }
        }
        return Contacts(emails, out)
    }
}
