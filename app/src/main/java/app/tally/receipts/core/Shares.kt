package app.tally.receipts.core

import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.abs

/** How a bill paid by several people divides up. [amounts] follow the order of the payers and always add up to the total. */
data class Shares(val amounts: List<Double>, val problem: String? = null)

object Share {
    private fun cents(d: Double) = BigDecimal.valueOf(d).movePointRight(2).setScale(0, RoundingMode.HALF_UP).toLong()

    fun percent(s: String): Double? = s.trim().removeSuffix("%").trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }
    private fun blank(s: String?) = s.isNullOrBlank()

    /** [typed] is in order, blank for anyone who just covers an even part of what the others leave. */
    fun split(total: Double, typed: List<String?>, percent: Boolean): Shares {
        val all = cents(total); val none = List(typed.size) { 0.0 }
        fun fail(why: String) = Shares(none, why)
        val given = typed.map { t ->
            if (blank(t)) null else {
                val n = (if (percent) percent(t!!) else parseMoney(t!!)) ?: return fail("Check how much each person paid")
                if (n < 0 && total >= 0) return fail("Amounts paid can't be below zero")
                n
            }
        }
        val open = given.indices.filter { given[it] == null }
        if (percent) {
            val sum = given.sumOf { it ?: 0.0 }
            if (sum > 100.05) return fail("Percentages add up to more than 100%")
            // 33.33% three times is near enough to everything.
            if (open.isEmpty() && abs(sum - 100) > 0.05) return fail("Percentages add up to ${plain(sum)}%, not 100%")
        }
        val out = given.map { if (it == null) 0L else cents(if (percent) total * it / 100 else it) }.toMutableList()
        var left = all - out.sum()
        if (!percent && total >= 0 && left < 0) return fail("Payers add up to more than the total")
        if (!percent && open.isEmpty() && left != 0L) return fail("Payers add up to ${money(out.sum() / 100.0)}, not ${money(total)}")
        // Spare cents from rounding go to the first people they can.
        val to = open.ifEmpty { given.indices.toList() }
        if (to.isNotEmpty()) { val each = left / to.size; to.forEach { out[it] += each }; left -= each * to.size }
        var i = 0; while (left != 0L) { val step = if (left > 0) 1 else -1; out[to[i++ % to.size]] += step.toLong(); left -= step }
        return Shares(out.map { it / 100.0 })
    }

    fun plain(d: Double): String = BigDecimal(d).setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()

    /** The same share in the other unit, with just enough decimals to turn back into the same cents. */
    fun convert(total: Double, typed: String, toPercent: Boolean): String {
        if (blank(typed) || total == 0.0) return ""
        if (!toPercent) return percent(typed)?.let { money(total * it / 100) } ?: ""
        val amount = parseMoney(typed) ?: return ""
        for (places in 0..6) {
            val p = BigDecimal(amount / total * 100).setScale(places, RoundingMode.HALF_UP)
            if (cents(total * p.toDouble() / 100) == cents(amount)) return p.toPlainString()
        }
        return plain(amount / total * 100)
    }
}
