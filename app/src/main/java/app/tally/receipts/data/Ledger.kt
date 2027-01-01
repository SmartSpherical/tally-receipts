package app.tally.receipts.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.edit
import app.tally.receipts.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

data class DebtSnapshot(val history: DebtHistory, val contacts: Contacts, val link: String?)

data class ReminderPerson(val name: String, val email: String, val on: Boolean, val last: LocalDate? = null)
data class ReminderSettings(val people: List<ReminderPerson> = emptyList(), val automatic: Boolean = false, val everyDays: Int = 7, val status: String = "")

/** Reads a connected spreadsheet the same way for the app and for reminders sent in the background. */
class Ledger(private val context: Context) {
    val prefs = context.getSharedPreferences("tally", 0)!!

    fun open(stored: String): SheetSource = when {
        stored == DemoSource.STORED -> DemoSource(context)
        stored.startsWith("google:") -> GoogleSheetSource(context, stored.removePrefix("google:"))
        else -> FileSource(context, Uri.parse(stored))
    }

    /** Puts the demo back to how it first was, with nothing remembered about it. */
    fun resetDemo() {
        DemoSource.reset(context)
        prefs.edit { prefs.all.keys.filter { it == "rates:${DemoSource.STORED}" || it.startsWith("roles:${DemoSource.STORED}:") || it.startsWith("reminders:${DemoSource.STORED}|") }.forEach(::remove) }
    }

    suspend fun schema(stored: String, tab: String, grid: Grid) = withContext(Dispatchers.Default) { SchemaDetector.detect(grid) }?.let { s ->
        val roles = prefs.getString("roles:$stored:$tab", null)?.let(::JSONObject) ?: JSONObject()
        // Remembered by header as well as position, so moving columns around can't misfile anything.
        s.withRoles(s.columns.mapNotNull { c -> roles.optString("${c.index}|${c.header}").takeIf { it.isNotEmpty() }?.let { c.index to Role.valueOf(it) } }.toMap())
    }

    suspend fun debts(source: SheetSource, stored: String, tab: String): DebtSnapshot {
        val tabs = source.tabs(); val all = source.grids((listOf(tab) + tabs).distinct())
        val grid = all.first() ?: source.grid(tab)
        val schema = schema(stored, tab, grid) ?: throw UserError("\"$tab\" has no header row with things like Date, Item and Amount.")
        val others = all.drop(1).filterNotNull()
        return withContext(Dispatchers.Default) {
            val h = Debts.history(grid, schema, others, LocalDate.now(), rates(stored))
            DebtSnapshot(h, Reminders.contacts(others + grid, h.balances.keys), stored.takeIf { it.startsWith("google:") }?.let { "https://docs.google.com/spreadsheets/d/${it.removePrefix("google:")}" })
        }
    }

    // ----- Exchange rates set in Tally, kept per spreadsheet. The sheet itself isn't changed. -----

    fun rates(stored: String): OwnRates? = prefs.getString("rates:$stored", null)?.let(::JSONObject)?.let { j ->
        val r = j.getJSONObject("rates"); OwnRates(j.getString("base"), r.keys().asSequence().associateWith { r.getDouble(it) })
    }
    fun save(stored: String, own: OwnRates) = prefs.edit {
        if (own.rates.isEmpty()) remove("rates:$stored") else putString("rates:$stored", JSONObject().put("base", own.base).put("rates", JSONObject(own.rates)).toString())
    }

    // ----- Spreadsheets opened before, latest first -----

    val recents: List<Recent> get() = prefs.getString("recents", null)?.let(::JSONArray)?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.orEmpty()
        .map { Recent(it.getString("stored"), it.getString("title"), it.getString("tab"), LocalDate.parse(it.getString("opened"))) }

    fun opened(now: Recent) = saveRecents(Recents.opened(recents, now, automatic?.first))
    fun forget(stored: String) = saveRecents(recents.filter { it.stored != stored })

    private fun saveRecents(list: List<Recent>) {
        val gone = recents.map { it.stored } - list.map { it.stored }.toSet()
        prefs.edit { putString("recents", JSONArray(list.map { JSONObject().put("stored", it.stored).put("title", it.title).put("tab", it.tab).put("opened", it.opened.toString()) }).toString()) }
        // Hand back access to files that are no longer listed.
        gone.filter { !it.startsWith("google:") }.forEach {
            runCatching { context.contentResolver.releasePersistableUriPermission(Uri.parse(it), Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        }
    }

    // ----- Reminder settings. Only addresses saved here are ever emailed; the sheet just suggests them. -----

    private fun key(stored: String, tab: String) = "reminders:$stored|$tab"
    /** The one spreadsheet whose reminders go out by themselves. */
    val automatic: Pair<String, String>? get() = prefs.getString("remindersFor", null)?.let { it.substringBeforeLast('|') to it.substringAfterLast('|') }

    fun reminders(stored: String, tab: String): ReminderSettings {
        val j = prefs.getString(key(stored, tab), null)?.let(::JSONObject) ?: return ReminderSettings()
        val people = j.getJSONArray("people").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
            .map { p -> ReminderPerson(p.getString("name"), p.getString("email"), p.getBoolean("on"), p.optString("last").ifEmpty { null }?.let(LocalDate::parse)) }
        return ReminderSettings(people, automatic == stored to tab, j.getInt("every"), j.optString("status"))
    }

    fun save(stored: String, tab: String, s: ReminderSettings) = prefs.edit(commit = true) {
        val people = JSONArray()
        s.people.forEach { people.put(JSONObject().put("name", it.name).put("email", it.email.trim()).put("on", it.on).put("last", it.last?.toString() ?: "")) }
        putString(key(stored, tab), JSONObject().put("people", people).put("every", s.everyDays).put("status", s.status).toString())
        if (s.automatic) putString("remindersFor", "$stored|$tab") else if (automatic == stored to tab) remove("remindersFor")
    }
}

/** The reminders these settings would send now. */
fun DebtSnapshot.reminders(s: ReminderSettings): List<Reminder> {
    val owing = Reminders.owing(history)
    return s.people.filter { it.on && Reminders.isEmail(it.email) }.mapNotNull { p -> owing[p.name]?.let { Reminders.write(p.name, p.email, it, history.currency, contacts.emails, link) } }
}
