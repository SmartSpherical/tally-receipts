package app.tally.receipts

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.tally.receipts.core.*
import app.tally.receipts.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.LocalDate
import java.util.Locale

enum class Screen { CONNECT, HOME, DEBTS, REMINDERS, REVIEW, COLUMNS }

/** [row] counts from 1, as the sheet shows it. [cells] is what the row held when it was read. */
data class Entry(val row: Int, val title: String, val subtitle: String, val amount: String, val cells: Map<Int, Cell>)

/** What's on the review screen. Everything is text while it is being edited. */
data class Form(
    val date: LocalDate? = null,
    /** An existing date Tally can't read, shown as it is until a new one is picked. */
    val dateText: String = "",
    val merchant: String = "",
    val total: String = "",
    val currency: String = "",
    val payers: List<String> = emptyList(),
    val payerAmounts: Map<String, String> = emptyMap(),
    val participants: List<String> = emptyList(),
    val extras: Map<Int, String> = emptyMap(),
    val fromPhoto: Boolean = false,
)

data class UiState(
    val screen: Screen = Screen.CONNECT,
    val busy: String? = null,
    val title: String = "",
    val tab: String = "",
    val tabs: List<String> = emptyList(),
    val schema: Schema? = null,
    val recent: List<Entry> = emptyList(),
    val nextRow: Int = 0,
    val form: Form = Form(),
    /** The saved entry on the review screen and what it said at first, or null for a new receipt. */
    val editing: Entry? = null,
    val original: Form? = null,
    val debts: DebtSnapshot? = null,
    val reminders: ReminderSettings = ReminderSettings(),
    val consent: PendingIntent? = null,
    val message: String? = null,
    val undoable: Boolean = false,
    /** Why the spreadsheet isn't showing; stays on screen until it loads. */
    val loadError: String? = null,
    /** True for a moment after a receipt is safely in the sheet. */
    val justSaved: Boolean = false,
)

private class Saved(val tab: String, val row: Int, val written: Map<Int, Value>, val before: Map<Int, Value>, val undone: String)

class TallyViewModel(app: Application) : AndroidViewModel(app) {
    var ui by mutableStateOf(UiState()); private set
    private val ledger = Ledger(app)
    private val prefs = ledger.prefs
    private val stored get() = prefs.getString("source", "")!!
    private var source: SheetSource? = null
    private var saved: Saved? = null
    private var retry: (() -> Unit)? = null
    private var job: Job? = null

    init {
        if (ledger.automatic != null) Mail.schedule(app, on = true, fresh = false)
        prefs.getString("source", null)?.let { stored ->
            source = ledger.open(stored)
            ui = ui.copy(screen = Screen.HOME, title = prefs.getString("title", "")!!, tab = prefs.getString("tab", "")!!)
            refresh()
        }
    }

    private fun run(label: String, block: suspend () -> Unit) {
        if (ui.busy != null) return
        ui = ui.copy(busy = label, message = null)
        job = viewModelScope.launch {
            try { block() } catch (e: CancellationException) { throw e
            } catch (e: NeedsConsent) { retry = { run(label, block) }; ui = ui.copy(consent = e.intent)
            } catch (e: UserError) { say(e.message!!)
            } catch (e: IllegalArgumentException) { say(e.message ?: "Something in this sheet couldn't be read.")
            } catch (e: Exception) { android.util.Log.e("Tally", label, e); say("Something went wrong. Nothing else was changed.")
            } finally { ui = ui.copy(busy = null) }
        }
    }

    private fun say(text: String, undo: Boolean = false) {
        ui = if (ui.screen == Screen.HOME && ui.schema == null) ui.copy(loadError = text) else ui.copy(message = text, undoable = undo)
    }
    fun messageShown() { ui = ui.copy(message = null, undoable = false) }
    fun savedSeen() { ui = ui.copy(justSaved = false) }
    fun go(screen: Screen) { ui = ui.copy(screen = screen) }
    fun edit(change: (Form) -> Form) { ui = ui.copy(form = change(ui.form)) }

    fun consentLaunched() { ui = ui.copy(consent = null) }
    fun consentResult(granted: Boolean) { val again = retry; retry = null; if (granted) again?.invoke() else say("Tally can't do that without your permission.") }

    // ----- Connecting -----

    fun connectFile(uri: Uri) {
        runCatching { getApplication<Application>().contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        connect(uri.toString())
    }
    fun connectLink(link: String) {
        val id = GoogleSheetSource.idFrom(link) ?: return say("That isn't a Google Sheets link. It should contain docs.google.com/spreadsheets.")
        connect("google:$id")
    }
    private fun connect(stored: String) = run("Opening your spreadsheet") {
        val s = ledger.open(stored); val title = s.title(); val tabs = s.tabs()
        // Start on the tab that looks most like an expense list.
        val best = tabs.mapNotNull { t -> runCatching { s.grid(t) }.onFailure { if (it is NeedsConsent || it is UserError) throw it }.getOrNull()?.let { g -> SchemaDetector.detect(g)?.let { Triple(t, g, it) } } }
            .maxByOrNull { (t, _, sc) -> sc.columns.filter { it.role !in setOf(Role.OTHER, Role.IGNORE, Role.CALCULATED) }.map { it.role }.distinct().size * 2 + (if (Regex("expense|receipt|transaction|spend", RegexOption.IGNORE_CASE).containsMatchIn(t)) 3 else 0) }
            ?: throw UserError("No tab in this file has a header row with things like Date, Item and Amount. Add one, then try again.")
        source = s
        prefs.edit { putString("source", stored); putString("title", title) }
        ui = ui.copy(title = title, tabs = tabs, screen = Screen.HOME)
        show(best.first, best.second)
    }

    fun refresh() = run("Updating") {
        val s = source ?: return@run
        val tabs = s.tabs(); ui = ui.copy(tabs = tabs)
        show(ui.tab, s.grid(ui.tab))
    }
    fun chooseTab(tab: String) = run("Opening $tab") { show(tab, source!!.grid(tab)) }

    private suspend fun show(tab: String, grid: Grid) {
        val schema = schemaOf(tab, grid) ?: throw UserError("\"$tab\" has no header row with things like Date, Item and Amount.")
        val next = schema.nextRow(grid)
        fun text(r: Int, role: Role) = schema.of(role).mapNotNull { c -> grid.cell(r, c.index).text.trim().ifEmpty { null } }
        val recent = (next - 1 downTo schema.headerRow + 1).asSequence().filter { schema.isEntry(grid, it) }.take(MAX_ENTRIES).map { r ->
            val amount = schema.of(Role.AMOUNT).firstOrNull()?.let { grid.cell(r, it.index).number }?.let { String.format(Locale.getDefault(), "%,.2f", it) } ?: ""
            val who = (text(r, Role.PAYER) + text(r, Role.CO_PAYER)).joinToString(" + ")
            Entry(r + 1, text(r, Role.DESCRIPTION).firstOrNull() ?: "Row ${r + 1}", listOfNotNull(text(r, Role.DATE).firstOrNull()?.let(::niceDate), who.ifEmpty { null }?.let { "$it paid" }).joinToString("  ·  "), amount, schema.cells(grid, r))
        }.toList()
        prefs.edit { putString("tab", tab) }
        ui = ui.copy(tab = tab, schema = schema, nextRow = next, recent = recent, loadError = null)
    }

    private suspend fun schemaOf(tab: String, grid: Grid) = ledger.schema(stored, tab, grid)

    fun setRole(column: Column, role: Role) {
        val schema = ui.schema ?: return
        val key = "roles:$stored:${ui.tab}"
        val stored = prefs.getString(key, null)?.let(::JSONObject) ?: JSONObject()
        stored.put("${column.index}|${column.header}", role.name)
        prefs.edit { putString(key, stored.toString()) }
        ui = ui.copy(schema = schema.withRoles(mapOf(column.index to role)))
    }

    // ----- Debts and reminders -----

    fun openDebts() = run("Working out who owes what") {
        val s = source ?: return@run
        val d = ledger.debts(s, stored, ui.tab); val saved = ledger.reminders(stored, ui.tab)
        val people = d.history.people.map { n -> saved.people.firstOrNull { it.name == n } ?: d.contacts.emails[n].let { ReminderPerson(n, it ?: "", it != null && n !in d.contacts.optedOut) } }
        ui = ui.copy(screen = Screen.DEBTS, debts = d, reminders = saved.copy(people = people))
    }
    fun setReminders(change: (ReminderSettings) -> ReminderSettings) { ui = ui.copy(reminders = change(ui.reminders)); ledger.save(stored, ui.tab, ui.reminders) }

    fun setAutomatic(on: Boolean) {
        if (!on) { setReminders { it.copy(automatic = false, status = "") }; return Mail.schedule(getApplication(), false) }
        run("Turning on reminders") {
            Mail.token(getApplication()) // asks for permission now, while there's someone to answer
            setReminders { it.copy(automatic = true, status = "") }
            Mail.schedule(getApplication(), true)
            say("Automatic reminders are on")
        }
    }
    fun sendReminders() {
        val d = ui.debts ?: return; setReminders { it }
        run("Sending reminders") {
            val n = try { Mail.sendAll(getApplication(), ledger, stored, ui.tab, d, onlyDue = false) } finally {
                ui = ui.copy(reminders = ledger.reminders(stored, ui.tab))
            }
            say(if (n == 1) "1 reminder sent" else "$n reminders sent")
        }
    }

    // ----- Receipts -----

    fun scan(photo: Uri) {
        val schema = ui.schema ?: return say("Choose a spreadsheet first, then share the receipt again.")
        run("Reading receipt") {
            val lines = Ocr.read(getApplication(), photo)
            val d = withContext(Dispatchers.Default) { ReceiptParser.parse(lines, dayFirst = dayFirst()) }
            ui = ui.copy(screen = Screen.REVIEW, form = formFrom(d, schema, true), editing = null, original = null)
            if (d.total == null && d.merchant.isEmpty()) say("Couldn't make out this receipt. Fill it in below, or scan it again.")
        }
    }
    /** For a receipt shared from another app, which can arrive while the sheet is still loading. */
    fun scanWhenReady(photo: Uri) {
        viewModelScope.launch { if (ui.schema == null) job?.join(); scan(photo) }
    }
    fun startBlank() { ui.schema?.let { ui = ui.copy(screen = Screen.REVIEW, form = formFrom(Draft(date = LocalDate.now()), it, false), editing = null, original = null) } }

    fun open(entry: Entry) {
        val s = ui.schema ?: return; val d = s.read(entry.cells)
        val form = Form(d.date, if (d.date == null) s.of(Role.DATE).firstOrNull()?.let { entry.cells[it.index]?.text?.trim() } ?: "" else "", d.merchant, d.total?.let(::money) ?: "", d.currency ?: "",
            d.payers.map { it.name }, d.payers.mapNotNull { p -> p.amount?.let { p.name to money(it) } }.toMap(), d.participants, buildMap {
                putAll(d.extras)
                fun put(role: Role, v: String?) { if (!v.isNullOrEmpty()) s.of(role).firstOrNull()?.let { put(it.index, v) } }
                put(Role.SUBTOTAL, d.subtotal?.let(::money)); put(Role.TAX, d.tax?.let(::money)); put(Role.TIP, d.tip?.let(::money)); put(Role.PAYMENT, d.payment)
            })
        ui = ui.copy(screen = Screen.REVIEW, form = form, editing = entry, original = form)
    }

    private fun dayFirst() = Locale.getDefault().country !in setOf("US", "CA", "PH", "")

    private fun formFrom(d: Draft, s: Schema, photo: Boolean): Form {
        val currencies = s.of(Role.CURRENCY).firstOrNull()?.options.orEmpty()
        val currency = d.currency?.takeIf { currencies.isEmpty() || it in currencies } ?: prefs.getString("currency", null)?.takeIf { it in currencies } ?: currencies.firstOrNull() ?: ""
        val extras = buildMap {
            fun put(role: Role, v: String?) { if (!v.isNullOrEmpty()) s.of(role).firstOrNull()?.let { put(it.index, v) } }
            put(Role.SUBTOTAL, d.subtotal?.let(::money)); put(Role.TAX, d.tax?.let(::money)); put(Role.TIP, d.tip?.let(::money))
            s.of(Role.PAYMENT).firstOrNull()?.let { c -> (if (c.options.isEmpty()) d.payment else c.options.firstOrNull { it.equals(d.payment, true) })?.let { if (it.isNotEmpty()) put(c.index, it) } }
        }
        val me = prefs.getString("payer", null)?.takeIf { it in s.people }
        return Form(d.date, "", d.merchant, d.total?.let(::money) ?: "", currency, listOfNotNull(me).take(s.maxPayers), extras = extras, fromPhoto = photo)
    }

    /** The first thing stopping this receipt from being saved, in words. */
    fun problem(): String? {
        val s = ui.schema ?: return null; val f = ui.form; val total = parseMoney(f.total)
        // An entry that was already missing something can still be corrected elsewhere.
        val was = ui.original
        return when {
            f == was -> "No changes yet"
            s.has(Role.AMOUNT) && total == null && (was == null || parseMoney(was.total) != null) -> "Enter the total"
            s.has(Role.PAYER) && f.payers.isEmpty() && was?.payers?.isEmpty() != true -> "Choose who paid"
            s.has(Role.PARTICIPANT) && f.participants.isEmpty() && was?.participants?.isEmpty() != true -> "Choose who it's split between"
            total != null && f.payers.drop(1).sumOf { f.payerAmounts[it]?.let(::parseMoney) ?: 0.0 } > total + 0.005 -> "Payers add up to more than the total"
            else -> null
        }
    }

    /** Reads the sheet again, so nothing someone else has just done is overwritten. */
    private suspend fun reread(s: SheetSource, shown: Schema): Pair<Grid, Schema> {
        val grid = s.grid(ui.tab); val schema = schemaOf(ui.tab, grid)
        if (schema == null || schema.columns.map { it.index to it.header } != shown.columns.map { it.index to it.header }) {
            show(ui.tab, grid); throw UserError("The sheet's columns have changed since you opened it. Check the details, then save again.")
        }
        return grid to schema
    }

    private fun draft(f: Form, schema: Schema): Draft {
        fun num(role: Role) = schema.of(role).firstOrNull()?.let { f.extras[it.index] }?.let(::parseMoney)
        return Draft(f.date, f.merchant, parseMoney(f.total), f.currency, num(Role.SUBTOTAL), num(Role.TAX), num(Role.TIP),
            schema.of(Role.PAYMENT).firstOrNull()?.let { f.extras[it.index] } ?: "",
            f.payers.mapIndexed { i, n -> Payer(n, if (i == 0) null else f.payerAmounts[n]?.let(::parseMoney)) }, f.participants, f.extras)
    }

    /** Changes one saved entry, after checking that its row still holds what was shown. */
    private fun change(label: String, done: String, undone: String, values: (Grid, Schema, Entry) -> Map<Int, Value>) {
        val shown = ui.schema ?: return; val entry = ui.editing ?: return; val s = source ?: return
        run(label) {
            val (grid, schema) = reread(s, shown); val row = entry.row - 1
            if (!schema.unchanged(entry.cells, grid, row)) {
                show(ui.tab, grid); ui = ui.copy(screen = Screen.HOME)
                throw UserError("That entry has changed in the sheet since you opened it. Here's the latest, so try again.")
            }
            val new = values(grid, schema, entry)
            if (new.isNotEmpty()) {
                val before = s.raw(ui.tab, row, new.keys)
                s.write(ui.tab, row, new, carry = false)
                saved = Saved(ui.tab, row, new, before, undone)
            }
            ui = ui.copy(screen = Screen.HOME)
            show(ui.tab, s.grid(ui.tab))
            say(done, undo = new.isNotEmpty())
        }
    }
    private fun saveChanges() {
        val f = ui.form; val was = ui.original ?: return
        change("Saving changes", "Changes saved", "Change undone") { _, schema, entry -> schema.changes(entry.cells, draft(was, schema), draft(f, schema)) }
    }
    fun delete() = change("Deleting entry", "Entry deleted", "Entry restored") { grid, schema, entry -> schema.clearing(grid, entry.row - 1) }

    fun save() {
        if (problem() != null) return
        if (ui.editing != null) return saveChanges()
        val shown = ui.schema ?: return; val f = ui.form; val s = source ?: return
        run("Adding to ${ui.tab}") {
            val (grid, schema) = reread(s, shown)
            val row = schema.nextRow(grid)
            val values = schema.toRow(draft(f, schema))
            s.write(ui.tab, row, values)
            saved = Saved(ui.tab, row, values, values.mapValues { Value.Clear }, "Removed")
            prefs.edit { f.payers.firstOrNull()?.let { putString("payer", it) }; putString("currency", f.currency) }
            ui = ui.copy(screen = Screen.HOME, form = Form())
            show(ui.tab, s.grid(ui.tab))
            say("Added to row ${row + 1}", undo = true)
            ui = ui.copy(justSaved = true)
        }
    }

    fun undo() {
        val last = saved ?: return; val s = source ?: return
        run("Undoing") {
            val grid = s.grid(last.tab)
            val intact = last.written.all { (c, v) -> v.isIn(grid.cell(last.row, c)) }
            if (!intact) throw UserError("That row has been edited since, so it was left alone.")
            s.write(last.tab, last.row, last.before, carry = false)
            saved = null
            show(last.tab, s.grid(last.tab)); say(last.undone)
        }
    }
}

private const val MAX_ENTRIES = 500

fun niceDate(iso: String): String = runCatching {
    LocalDate.parse(iso).let { d -> d.format(java.time.format.DateTimeFormatter.ofPattern(if (d.year == LocalDate.now().year) "MMM d" else "MMM d, yyyy")) }
}.getOrDefault(iso)
