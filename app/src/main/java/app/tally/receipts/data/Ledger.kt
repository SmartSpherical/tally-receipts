package app.tally.receipts.data

import android.content.Context
import android.net.Uri
import androidx.core.content.edit
import app.tally.receipts.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.LocalDate

class DebtSnapshot(val history: DebtHistory, val contacts: Contacts, val link: String?)

data class ReminderPerson(val name: String, val email: String, val on: Boolean, val last: LocalDate? = null)
data class ReminderSettings(val people: List<ReminderPerson> = emptyList(), val automatic: Boolean = false, val everyDays: Int = 7, val status: String = "")

/** Reads a connected spreadsheet the same way for the app and for reminders sent in the background. */
class Ledger(private val context: Context) {
    val prefs = context.getSharedPreferences("tally", 0)!!

    fun open(stored: String): SheetSource = if (stored.startsWith("google:")) GoogleSheetSource(context, stored.removePrefix("google:")) else FileSource(context, Uri.parse(stored))

    suspend fun schema(stored: String, tab: String, grid: Grid) = withContext(Dispatchers.Default) { SchemaDetector.detect(grid) }?.let { s ->
        val roles = prefs.getString("roles:$stored:$tab", null)?.let(::JSONObject) ?: JSONObject()
        // Remembered by header as well as position, so moving columns around can't misfile anything.
        s.withRoles(s.columns.mapNotNull { c -> roles.optString("${c.index}|${c.header}").takeIf { it.isNotEmpty() }?.let { c.index to Role.valueOf(it) } }.toMap())
    }

    suspend fun debts(source: SheetSource, stored: String, tab: String): DebtSnapshot {
        val grid = source.grid(tab)
        val schema = schema(stored, tab, grid) ?: throw UserError("\"$tab\" has no header row with things like Date, Item and Amount.")
        val others = source.tabs().filter { it != tab }.mapNotNull { t ->
            try { source.grid(t) } catch (e: Exception) { if (e is CancellationException || e is NeedsConsent || e is UserError) throw e; null }
        }
        return withContext(Dispatchers.Default) {
            val h = Debts.history(grid, schema, others, LocalDate.now())
            DebtSnapshot(h, Reminders.contacts(others + grid, h.balances.keys), stored.takeIf { it.startsWith("google:") }?.let { "https://docs.google.com/spreadsheets/d/${it.removePrefix("google:")}" })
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
        val people = org.json.JSONArray()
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
