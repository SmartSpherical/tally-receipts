package app.tally.receipts.core

/** Rates typed into Tally. They only mean something against the currency they were set for. */
data class OwnRates(val base: String, val rates: Map<String, Double>)

/** What one unit of each currency is worth in [base]. Rates set in Tally win over the sheet's. */
data class Rates(val base: String?, val sheet: Map<String, Double>, val own: Map<String, Double>) {
    /** An entry without a currency is taken to be in the main one. */
    fun of(code: String?): Double? = if (code == null || code == base) 1.0 else own[code] ?: sheet[code]
    fun value(e: Entry): Double? = e.total?.let { t -> of(e.currency)?.let { it * t } }

    companion object {
        /** [used] has the currency of every entry that gives one. */
        fun find(others: List<Grid>, used: List<String>, own: OwnRates?): Rates {
            val sheet = others.firstNotNullOfOrNull(::table).orEmpty()
            val base = sheet.entries.firstOrNull { it.value == 1.0 }?.key ?: own?.base ?: used.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
            return Rates(base, sheet, own?.takeIf { it.base == base }?.rates.orEmpty())
        }

        /** Rates can have many decimals, so unlike prices a lone comma or dot is always the decimal point. */
        fun parse(s: String): Double? = s.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 }
        fun plain(d: Double): String = java.math.BigDecimal(d).round(java.math.MathContext(8)).stripTrailingZeros().toPlainString()

        private val code = Regex("^(currency|code)$", RegexOption.IGNORE_CASE)
        private val rate = Regex("\\brate\\b", RegexOption.IGNORE_CASE)

        /** A "Currency | Rate" table, where the sheet's own currency has a rate of 1. */
        private fun table(g: Grid): Map<String, Double>? {
            for (r in 0 until minOf(15, g.rows.size)) for (c in g.rows[r].indices) {
                if (!code.matches(g.cell(r, c).text.trim()) || !rate.containsMatchIn(g.cell(r, c + 1).text)) continue
                return (r + 1..g.rows.lastIndex).mapNotNull { i -> g.cell(i, c + 1).number?.takeIf { it > 0 }?.let { n -> g.cell(i, c).text.trim().uppercase().ifEmpty { null }?.to(n) } }.toMap().ifEmpty { null }
            }
            return null
        }
    }
}
