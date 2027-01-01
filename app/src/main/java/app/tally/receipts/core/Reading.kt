package app.tally.receipts.core

import java.text.Normalizer
import java.time.LocalDate
import kotlin.math.abs

/** Evens out the many ways people write the same heading. */
internal object Words {
    private val marks = Regex("\\p{M}+")
    private val camel = Regex("(?<=[a-z])(?=[A-Z])")
    private val gaps = Regex("[\\s_\\-./:]+")
    private val slips = mapOf("payed" to "paid", "payd" to "paid", "bye" to "by", "btw" to "between", "b/w" to "between")
    private val vocabulary = listOf("date", "item", "description", "merchant", "amount", "total", "price", "cost", "paid", "payer", "split", "between", "shared",
        "participants", "currency", "exchange", "rate", "category", "sender", "receiver", "recipient", "payee", "status", "expense", "subtotal")
    /** Real words a letter or two away from those. */
    private val fine = setOf("received", "payer", "paper", "player", "players", "rated", "late", "host", "post", "cast", "account", "state", "team", "items", "dates", "prices", "costs", "rates", "payers", "count", "data")

    /** "PAID_BY", "paidBy" and "Paid\nby:" all become "paid by". Accents are dropped. */
    fun plain(s: String) = gaps.replace(unaccented(camel.replace(s.trim(), " ")), " ").trim().lowercase().split(' ').joinToString(" ") { slips[it] ?: it }

    /** [plain] with likely misspellings put right. Only a guess, so what the column holds has to back it up. */
    fun corrected(s: String) = plain(s).split(' ').joinToString(" ") { w -> if (w.length < 3 || w in vocabulary || w in fine) w else vocabulary.firstOrNull { near(w, it, if (it.length >= 8) 2 else 1) } ?: w }

    fun unaccented(s: String) = if (s.all { it < '\u0080' }) s else marks.replace(Normalizer.normalize(s, Normalizer.Form.NFD), "")

    /** Whether [a] becomes [b] in at most [most] slips: a letter added, missed, changed, or swapped with the next. */
    fun near(a: String, b: String, most: Int): Boolean {
        if (abs(a.length - b.length) > most) return false
        val d = Array(a.length + 1) { i -> IntArray(b.length + 1) { j -> if (i == 0) j else if (j == 0) i else 0 } }
        for (i in 1..a.length) for (j in 1..b.length) {
            val same = if (a[i - 1] == b[j - 1]) 0 else 1
            d[i][j] = minOf(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + same)
            if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) d[i][j] = minOf(d[i][j], d[i - 2][j - 2] + 1)
        }
        return d[a.length][b.length] <= most
    }
}

/** Currencies, however a sheet writes them. */
object Money {
    private val names: Map<String, String> = buildMap {
        fun all(code: String, vararg words: String) = words.forEach { put(it, code) }
        all("CAD", "CA$", "C$", "CDN", "CDN$", "CAN$", "CAD$", "\$CAD", "CANADIAN", "CANADIAN DOLLAR", "CANADIAN DOLLARS"); all("USD", "US$", "U.S.", "U.S.$", "USD$", "\$USD", "\$US", "US DOLLAR", "US DOLLARS", "AMERICAN DOLLAR", "AMERICAN DOLLARS")
        all("EUR", "€", "EURO", "EUROS"); all("GBP", "£", "POUND", "POUNDS", "STERLING", "POUND STERLING"); all("JPY", "JP¥", "YEN", "JAPANESE YEN"); all("CNY", "CN¥", "RMB", "YUAN", "RENMINBI")
        all("PEN", "S/", "S/.", "SOLES", "PERUVIAN SOL", "PERUVIAN SOLES", "NUEVO SOL", "NUEVOS SOLES"); all("MXN", "MX$", "MEXICAN PESO", "MEXICAN PESOS"); all("BRL", "R$", "REAL", "REAIS")
        all("AUD", "A$", "AU$", "AUSTRALIAN DOLLAR", "AUSTRALIAN DOLLARS"); all("NZD", "NZ$"); all("HKD", "HK$"); all("SGD", "S$", "SG$"); all("TWD", "NT$", "NTD"); all("INR", "₹", "RS", "RS.", "RUPEE", "RUPEES")
        all("KRW", "₩", "WON"); all("THB", "฿", "BAHT"); all("VND", "₫", "DONG"); all("PHP", "₱"); all("ILS", "₪", "SHEKEL", "SHEKELS"); all("PLN", "ZŁ", "ZLOTY"); all("TRY", "₺", "LIRA"); all("RUB", "₽"); all("CHF", "FR.", "SWISS FRANC", "SWISS FRANCS")
        all("$", "$", "DOLLAR", "DOLLARS"); all("¥", "¥")
    }
    private val codes by lazy { java.util.Currency.getAvailableCurrencies().mapTo(HashSet()) { it.currencyCode } + "SOL" }
    private val dollars = setOf("CAD", "USD", "AUD", "NZD", "HKD", "SGD", "TWD", "MXN", "CLP", "COP", "ARS")

    /** Very roughly what each is worth in US dollars. Never used to convert, only to tell which way round a sheet's rates are. */
    val rough = mapOf("USD" to 1.0, "EUR" to 1.1, "GBP" to 1.3, "CAD" to 0.72, "AUD" to 0.66, "NZD" to 0.6, "CHF" to 1.15, "JPY" to 0.0066, "CNY" to 0.14, "HKD" to 0.128, "SGD" to 0.75, "MXN" to 0.055, "BRL" to 0.18,
        "PEN" to 0.27, "INR" to 0.0115, "KRW" to 0.00072, "THB" to 0.029, "SEK" to 0.1, "NOK" to 0.095, "DKK" to 0.15, "PLN" to 0.26, "CZK" to 0.044, "TRY" to 0.025, "ZAR" to 0.055, "ILS" to 0.28, "AED" to 0.27, "TWD" to 0.031,
        "PHP" to 0.0175, "IDR" to 0.000062, "VND" to 0.00004, "MYR" to 0.23, "CLP" to 0.00105, "COP" to 0.00025, "HUF" to 0.0028, "ISK" to 0.0075)

    /** How Tally names it: "ca$" is CAD, and anything unfamiliar is kept in capitals. */
    fun display(s: String): String = s.trim().uppercase().let { names[it] ?: it }
    /** The same for currencies that go by two codes. */
    fun canon(s: String): String = display(s).let { if (it == "SOL") "PEN" else it }

    /** The currency [s] names, if it is one. Short words such as "All" only count in capitals, or when the sheet uses them. */
    fun known(s: String, used: Set<String> = emptySet()): String? {
        val t = s.trim(); if (t.isEmpty() || t.length > 24) return null
        val up = t.uppercase(); names[up]?.let { return it }
        return up.takeIf { up in codes && (t == up || up in used || (t == t.lowercase() && (up in rough || up == "SOL"))) }
    }

    /** Whether a plain "$" or "¥" can mean [code]. */
    fun covers(sign: String, code: String) = (sign == "$" && code in dollars) || (sign == "¥" && (code == "JPY" || code == "CNY"))

    /** The currency written around a number, as in "US$12.50" or "12,50 €". */
    fun beside(text: String): String? {
        if (text.none { it.isDigit() } || text.all { it.isDigit() || it in ".,-' " }) return null
        return known(text.filter { !it.isDigit() && it !in ",'()-−+" && !it.isWhitespace() }.trim('.').let { if (it == "S/") it else it.trim() })
    }

    /** "$12.50" for plain dollars, "12.50 CAD" for anything with a name. */
    fun label(amount: String, currency: String?) = when { currency == null -> amount; currency == "$" && amount.startsWith("-") -> "-$" + amount.drop(1); currency == "$" -> "$$amount"; else -> "$amount $currency" }
}

internal object DateText {
    private val iso = Regex("(\\d{4})[-/.](\\d{1,2})[-/.](\\d{1,2})(?:[T ].*)?")
    private val run = Regex("(20\\d{2})(\\d{2})(\\d{2})")
    private val numbers = Regex("(\\d{1,2})[-/. ](\\d{1,2})[-/. ](\\d{4}|\\d{2})(?:[ ,T].*)?")
    private val months = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    private val word = Regex("[a-z]+|\\d+")

    private fun day(y: Int, m: Int, d: Int) = runCatching { LocalDate.of(if (y < 100) 2000 + y else y, m, d) }.getOrNull()

    /** Null when it isn't a date, or when it could be two different ones and [dayFirst] doesn't say which. */
    fun parse(text: String, dayFirst: Boolean? = null): LocalDate? {
        val s = text.trim(); if (s.length !in 6..40 || s.none { it.isDigit() }) return null
        fun MatchResult.n(i: Int) = groupValues[i].toInt()
        (iso.matchEntire(s) ?: run.matchEntire(s))?.let { return day(it.n(1), it.n(2), it.n(3)) }
        numbers.matchEntire(s)?.let { m ->
            val a = m.n(1); val b = m.n(2)
            return when { a > 12 || a == b || dayFirst == true && b <= 12 -> day(m.n(3), b, a); b > 12 || dayFirst == false -> day(m.n(3), a, b); else -> null }
        }
        val parts = word.findAll(s.lowercase()).map { it.value }.toList()
        val at = parts.indexOfFirst { p -> p.length >= 3 && months.any { p.startsWith(it) } && p.all { it.isLetter() } }; if (at < 0) return null
        val month = months.indexOfFirst { parts[at].startsWith(it) } + 1
        val digits = parts.filter { it[0].isDigit() }.take(2); if (digits.size < 2) return null
        val (x, y) = digits
        return if (x.length == 4) day(x.toInt(), month, y.toIntOrNull() ?: return null) else if (y.length == 4 || y.length == 2) day(y.toInt(), month, x.toIntOrNull() ?: return null) else null
    }

    /** Whether a column writes the day before the month, going by the dates that can only be read one way. */
    fun order(all: Iterable<String>): Boolean? = all.mapNotNull { numbers.matchEntire(it.trim()) }.mapNotNull { m ->
        val a = m.groupValues[1].toInt(); val b = m.groupValues[2].toInt(); if (a > 12 && b <= 12) true else if (b > 12 && a <= 12) false else null
    }.distinct().singleOrNull()
}

/** How much of an entry is someone's, in whatever way the sheet says it. RAW is a number whose meaning depends on the rest of the row. */
data class Part(val kind: Kind, val value: Double) { enum class Kind { AMOUNT, PERCENT, TIMES, RAW } }

object Names {
    private fun rx(s: String) = Regex(s, RegexOption.IGNORE_CASE)
    // Not inside brackets, and not the comma of "1,000".
    private val separator = rx("(?:[;&|/+\\n]|,(?!\\d)|(?<!\\d),|\\s+(?:and|y|et|und|e)\\s+)(?![^(]*\\))")
    private const val ALL = "(?:all|every(?:one|body)|(?:the )?(?:whole |entire )?(?:group|team)|all of us|we all|us all)"
    private val everyone = rx("$ALL(?: (?:in|of) the group)?")
    private val except = rx("$ALL,? \\(?(?:except|but|minus|excluding|excl\\.?|without|apart from|not)(?: for)? (.+?)\\)?")
    private val count = rx("(?:all )?(\\d{1,2})(?: (?:of us|people|ppl|ways|persons))?|(both)(?: of us)?")
    private val nobody = rx("n/?a|none|nobody|no ?one|tbd|tba|null|unknown|[-–—?.]+")
    private val bracket = rx("(.+?)\\s*(?:\\(([^()]*)\\)|[:=]\\s*(.+)|\\s[-–]\\s+(.+))")
    private val after = rx("(.*[^\\s\\d].*?)\\s+(\\d[\\d.,]*\\s?%|[$€£]\\s?\\d[\\d.,]*|x\\s?\\d+|\\d+\\s?x)")
    private val before = rx("(\\d+)\\s?x\\s+(.+)|(\\d[\\d.,]*\\s?%)\\s+(.+)")
    private val bare = rx("(.+?)\\s+(\\d[\\d.,]*)")

    class Token(val name: String, val part: Part? = null)

    fun meansEveryone(s: String) = everyone.matches(s.trim())
    fun isNobody(s: String) = nobody.matches(s.trim())
    fun isGroup(s: String) = s.trim().let { everyone.matches(it) || except.matches(it) || count.matches(it) }
    fun key(s: String) = Words.unaccented(s.trim()).lowercase().let { if ("  " in it || '\u00a0' in it) it.replace(Regex("[\\s\u00a0]+"), " ") else it }

    /** Who "everyone", "all but Jo" or "all 3" is, given everyone there is. Null when it can't be told. */
    fun members(s: String, group: List<String>, known: Set<String>): List<String>? {
        val t = s.trim()
        if (everyone.matches(t)) return group
        except.matchEntire(t)?.let { m ->
            val out = split(m.groupValues[1], known, emptyList()).map { key(it.name) }; val keys = group.mapTo(HashSet(), ::key)
            return if (out.isEmpty() || out.any { it !in keys }) null else group.filter { key(it) !in out }
        }
        val n = count.matchEntire(t)?.let { if (it.groupValues[2].isNotEmpty()) 2 else it.groupValues[1].toInt() }
        return group.takeIf { it.size == n }
    }

    /** The people in a cell. [known] has the names seen elsewhere, which settles cases like "Alex Sam Jo". */
    fun split(text: String, known: Set<String>, options: Collection<String>): List<Token> {
        val t = text.trim()
        if (t.isEmpty() || isNobody(t)) return emptyList()
        if (t in options || isGroup(t)) return listOf(Token(t))
        return separator.split(t).map { it.trim() }.filter { it.isNotEmpty() && !isNobody(it) }.flatMap { p ->
            if (p in options) return@flatMap listOf(Token(p))
            val words = p.split(' ').filter { it.isNotEmpty() }
            if (words.size > 1 && key(p) !in known && words.all { key(it) in known }) words.map(::Token) else listOf(token(p, known))
        }.distinctBy { key(it.name) }
    }

    private fun token(p: String, known: Set<String>): Token {
        bracket.matchEntire(p)?.let { m -> part(m.groupValues.drop(2).first { it.isNotEmpty() || m.groupValues.drop(2).all { g -> g.isEmpty() } })?.let { return Token(m.groupValues[1].trim(), it) } }
        after.matchEntire(p)?.let { m -> part(m.groupValues[2])?.let { return Token(m.groupValues[1].trim(), it) } }
        before.matchEntire(p)?.let { m -> val g = m.groupValues; part(g[1].ifEmpty { g[3] }.let { if (g[1].isEmpty()) it else "x$it" })?.let { return Token(g[2].ifEmpty { g[4] }.trim(), it) } }
        bare.matchEntire(p)?.takeIf { key(p) !in known && key(it.groupValues[1]) in known }?.let { m -> parseMoney(m.groupValues[2])?.let { return Token(m.groupValues[1].trim(), Part(Part.Kind.AMOUNT, it)) } }
        return Token(p)
    }

    private val times = rx("x\\s?(\\d+)|(\\d+)\\s?x|(\\d+) (?:shares?|parts?|ppl|people)")
    private val fraction = Regex("(\\d+)\\s?/\\s?(\\d+)")
    private val sum = rx("[^\\d\\s(−-]{0,4}\\s?[−-]?\\d[\\d.,' ]*\\s?[a-z€$£%]{0,4}")
    private fun part(s: String): Part? {
        val t = s.trim()
        times.matchEntire(t)?.let { m -> return Part(Part.Kind.TIMES, m.groupValues.drop(1).first { it.isNotEmpty() }.toDouble()) }
        fraction.matchEntire(t)?.let { m -> val d = m.groupValues[2].toDouble(); return if (d == 0.0) null else Part(Part.Kind.PERCENT, 100 * m.groupValues[1].toDouble() / d) }
        if (!sum.matches(t)) return null
        return if (t.endsWith("%")) Share.percent(t)?.let { Part(Part.Kind.PERCENT, it) } else parseMoney(t)?.let { Part(Part.Kind.AMOUNT, it) }
    }

    /** What each of [n] people covers of [total], or null when the sheet's own figures don't add up. */
    fun divide(total: Double, parts: List<Part?>): List<Double>? {
        val n = parts.size; if (n == 0) return null
        val given = parts.filterNotNull(); if (given.isEmpty()) return List(n) { total / n }
        val kind = given.map { it.kind }.distinct().singleOrNull() ?: return null
        val sum = given.sumOf { it.value }; val open = n - given.size
        fun amounts(): List<Double>? {
            val flip = if (total < 0 && given.all { it.value >= 0 }) -1 else 1
            val left = total - sum * flip
            if (open > 0) return if (left * (if (total < 0) -1 else 1) < -0.005) null else parts.map { p -> p?.let { it.value * flip } ?: (left / open) }
            // Each share may have been rounded to the nearest cent.
            return if (abs(left) > 0.005 + 0.01 * n) null else parts.map { it!!.value * flip + left / n }
        }
        fun percent(whole: Double): List<Double>? {
            val left = whole - sum
            if (open > 0) return if (left < -whole * 0.001) null else parts.map { p -> total * (p?.value ?: (left / open)) / whole }
            return if (abs(left) > whole * 0.011) null else parts.map { total * it!!.value / sum }
        }
        fun times() = parts.sumOf { it?.value ?: 1.0 }.let { all -> if (all <= 0) null else parts.map { total * (it?.value ?: 1.0) / all } }
        return when (kind) {
            Part.Kind.AMOUNT -> amounts(); Part.Kind.PERCENT -> percent(100.0); Part.Kind.TIMES -> times()
            Part.Kind.RAW -> amounts() ?: (if (given.any { it.value % 1 != 0.0 }) percent(1.0) else null) ?: percent(100.0)
                ?: if (given.all { it.value % 1 == 0.0 && it.value in 0.0..10.0 }) times() else null
        }
    }
}

private val firstNumber = Regex("\\d(?:[\\d.,]|['’ \u00a0\u202f](?=\\d{3}(?!\\d)))*")

/** The amount in a cell or field. Null when there isn't one, or when there are several and it can't be told which is meant. */
fun parseMoney(s: String): Double? {
    val all = firstNumber.findAll(s.trim()).toList()
    val m = all.singleOrNull() ?: return null
    val lead = s.trim().substring(0, m.range.first); val t = m.value.trimEnd('.', ',')
    val decimal = maxOf(t.lastIndexOf('.'), t.lastIndexOf(',')); val after = t.length - decimal - 1
    val whole = { x: String -> x.filter { it.isDigit() } }
    // Three digits after a lone separator are thousands, unless what's before it is just a zero or the other separator came first.
    val mark = t.getOrNull(decimal); val alone = decimal >= 0 && t.count { it == mark } == 1
    val fraction = decimal >= 0 && alone && (after != 3 || whole(t.take(decimal)).let { it == "0" || it.isEmpty() } || t.take(decimal).any { it == '.' || it == ',' })
    val n = (if (fraction) whole(t.take(decimal)).ifEmpty { "0" } + "." + whole(t.drop(decimal + 1)) else whole(t)).toDoubleOrNull() ?: return null
    // A lone dot before the number, as in ".50".
    val dot = lead.endsWith(".") && (lead.length == 1 || lead[lead.length - 2].let { it.isWhitespace() || it in "$€£-−(" }) && decimal < 0
    val value = if (dot) "0.${whole(t)}".toDouble() else n
    val negative = lead.any { it == '-' || it == '−' || it == '–' } || (lead.contains('(') && s.contains(')')) || s.trim().endsWith("-")
    return if (negative) -value else value
}
