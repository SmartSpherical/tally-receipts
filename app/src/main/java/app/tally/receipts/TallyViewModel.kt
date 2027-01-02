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
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.LocalDate
import java.util.Locale

enum class Screen { CONNECT, HOME, DEBTS, REMINDERS, REVIEW, COLUMNS }

/** [row] counts from 1, as the sheet shows it. [cells] is what the row held when it was read. */
/** An entry's second line in the list. */
val Entry.subtitle get() = listOfNotNull(dateText?.let(::niceDate), payers.joinToString(" + ").ifEmpty { null }?.let { "$it paid" }).joinToString("  ·  ")
val Entry.amount get() = total?.let { String.format(Locale.getDefault(), "%,.2f", it) } ?: ""
/** The amount with its currency. In a sheet that mixes them, an entry without one counts as the main one. */
fun Entry.amount(rates: Rates?) = (currency ?: rates?.base).let { if (amount.isEmpty()) "" else Money.label(amount, it) }

/** What's on the review screen. Everything is text while it is being edited. */
data class Form(
    val date: LocalDate? = null,
    /** An existing date Tally can't read, shown as it is until a new one is picked. */
    val dateText: String = "",
    val merchant: String = "",
    val total: String = "",
    val currency: String = "",
    val payers: List<String> = emptyList(),
    /** What was typed for each payer: money, or a percentage of the total when [inPercent]. */
    val payerAmounts: Map<String, String> = emptyMap(),
    val participants: List<String> = emptyList(),
    val extras: Map<Int, String> = emptyMap(),
    val fromPhoto: Boolean = false,
    val inPercent: Boolean = false,
)

data class UiState(
    val screen: Screen = Screen.CONNECT,
    val busy: String? = null,
    val title: String = "",
    val tab: String = "",
    val tabs: List<String> = emptyList(),
    val schema: Schema? = null,
    /** Every entry in the tab, and the ones showing once sorted and filtered. */
    val recent: List<Entry> = emptyList(),
    val shown: List<Entry> = emptyList(),
    val choices: Choices = Choices(emptyList()),
    val sort: Sort = Sort.ADDED,
    val filter: Filter = Filter(),
    /** Null until known, or when the whole tab is in one currency. */
    val rates: Rates? = null,
    /** Spreadsheets opened before, latest first. */
    val sheets: List<Recent> = emptyList(),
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
    /** The Google Sheet to choose again before it can be opened. */
    val repick: String? = null,
    /** True for a moment after a receipt is safely in the sheet. */
    val justSaved: Boolean = false,
)

private class Saved(val tab: String, val row: Int, val written: Map<Int, Value>, val before: Map<Int, Value>, val undone: String, val payment: Boolean = false)

class TallyViewModel(app: Application) : AndroidViewModel(app) {
    var ui by mutableStateOf(UiState()); private set
    private val ledger = Ledger(app)
    private val prefs = ledger.prefs
    private val stored get() = prefs.getString("source", "")!!
    private var source: SheetSource? = null
    private var saved: Saved? = null
    private var retry: (() -> Unit)? = null
    /** What to do with the outcome of Google's file picker while it's open. */
    private var picking: ((String?) -> Unit)? = null
    private var job: Job? = null
    /** Who owes what, worked out while the sheet is on screen so it opens straight away. */
    private var ahead: Deferred<DebtSnapshot>? = null
    private var checking: Job? = null
    private var arranging: Job? = null
    private var choosing: Job? = null
    private var grid: Grid? = null
    /** The spreadsheet the filter was set on. */
    private var filtered: String? = null
    /** False while the balances showing are from before the sheet was last read. */
    private var confirmed = true

    init {
        if (ledger.automatic != null) Mail.schedule(app, on = true, fresh = false)
        ui = ui.copy(sort = Sort.entries.firstOrNull { it.name == prefs.getString("sort", null) } ?: Sort.ADDED)
        prefs.getString("source", null)?.let { stored ->
            source = ledger.open(stored)
            ui = ui.copy(screen = Screen.HOME, title = prefs.getString("title", "")!!, tab = prefs.getString("tab", "")!!)
            if (ledger.recents.isEmpty()) ledger.opened(Recent(stored, ui.title, ui.tab, LocalDate.now()))
            ui = ui.copy(sheets = ledger.recents)
            refresh()
        }
    }

    private fun run(label: String, block: suspend () -> Unit) {
        if (ui.busy != null) return
        ui = ui.copy(busy = label, message = null, repick = null)
        job = viewModelScope.launch {
            var pick: String? = null
            try { block() } catch (e: CancellationException) { throw e
            } catch (e: NeedsConsent) { retry = { run(label, block) }; ui = ui.copy(consent = e.intent)
            } catch (e: NeedsPick) {
                // Straight to the picker if they asked for this sheet; explained first if Tally was opening it by itself.
                if (ui.schema != null || ui.screen == Screen.CONNECT) pick = e.id else { ui = ui.copy(repick = e.id); say(e.message!!) }
            } catch (e: UserError) { say(e.message!!)
            } catch (e: IllegalArgumentException) { say(e.message ?: "Something in this sheet couldn't be read.")
            } catch (e: OutOfMemoryError) { say("This spreadsheet is too big for this phone's memory.")
            } catch (e: Exception) { android.util.Log.e("Tally", label, e); say("Something went wrong. Nothing else was changed.")
            } finally { ui = ui.copy(busy = null) }
            pick?.let(::chooseGoogleSheet)
        }
    }

    private fun say(text: String, undo: Boolean = false) {
        ui = if (ui.screen == Screen.HOME && ui.schema == null) ui.copy(loadError = text) else ui.copy(message = text, undoable = undo)
    }
    fun tell(text: String) { ui = ui.copy(message = text, undoable = false) }
    fun messageShown() { ui = ui.copy(message = null, undoable = false) }
    fun savedSeen() { ui = ui.copy(justSaved = false) }
    fun go(screen: Screen) { ui = ui.copy(screen = screen) }
    fun edit(change: (Form) -> Form) { ui = ui.copy(form = change(ui.form)) }

    fun consentLaunched() { ui = ui.copy(consent = null) }
    fun consentResult(granted: Boolean, data: Intent?) {
        val again = retry; val chosen = picking; retry = null; picking = null
        val sheet = if (granted) GooglePicker.picked(getApplication(), data) else null
        when {
            chosen != null && granted -> chosen(sheet)
            // Backing out of the picker needs no message.
            chosen != null -> if (GooglePicker.failed(getApplication(), data)) say("Google couldn't open your sheets. Check your connection and try again.")
            sheet != null -> connect("google:$sheet") // Android closed Tally while the picker was open
            granted -> again?.invoke()
            else -> say("Tally can't do that without your permission.")
        }
    }

    // ----- Connecting -----

    fun connectFile(uri: Uri) {
        runCatching { getApplication<Application>().contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        connect(uri.toString())
    }
    /**
     * Opens Google's file picker, for just [only] when that sheet was used before.
     * Google Play services from before 2026 lets people choose a sheet, but never says which one.
     */
    fun chooseGoogleSheet(only: String? = null) {
        if (ui.busy != null) return
        fun outdated(what: String) = say("$what Update Google Play services, then try again.")
        val done = { chosen: String? -> val id = chosen ?: only; if (id != null) connect("google:$id", picked = true) else outdated("Tally couldn't tell which sheet you chose.") }
        ui = ui.copy(busy = "Opening Google Drive", message = null)
        job = viewModelScope.launch {
            val result = runCatching { GooglePicker.open(getApplication(), only) }
            ui = ui.copy(busy = null)
            result.onSuccess { id -> if (id != null) done(id) else outdated("Google's file picker didn't open.") }.onFailure { e ->
                when (e) {
                    is NeedsConsent -> { picking = done; ui = ui.copy(consent = e.intent) }
                    is CancellationException -> throw e
                    else -> say((e as? UserError)?.message ?: "Couldn't open Google Drive. Try again.")
                }
            }
        }
    }
    /** Starts the demo afresh each time. */
    fun tryDemo() = connect(DemoSource.STORED, fresh = true)
    val isDemo get() = stored == DemoSource.STORED

    /** [picked] means the user has just chosen this Google Sheet, so asking them to choose it again wouldn't help. */
    private fun connect(stored: String, fresh: Boolean = false, picked: Boolean = false) = run("Opening your spreadsheet") {
        if (fresh) withContext(Dispatchers.IO) { ledger.resetDemo() }
        val s = ledger.open(stored)
        val title = try { s.title() } catch (e: NeedsPick) { if (picked) throw UserError("Google didn't let Tally open that sheet. Check that your account can edit it, then try again.") else throw e }
        val tabs = s.tabs()
        // Go back to the tab it was left on, or else the one that looks most like an expense list.
        val last = ledger.recents.firstOrNull { it.stored == stored }?.tab?.takeIf { it in tabs }?.let { t -> s.grid(t).takeIf { ledger.schema(stored, t, it) != null }?.let { t to it } }
        val (tab, grid) = last ?: best(s, tabs)
        source = s
        saved = null // undo only ever applies to the sheet it came from
        prefs.edit { putString("source", stored); putString("title", title) }
        ui = ui.copy(title = title, tabs = tabs, screen = Screen.HOME, undoable = false)
        show(tab, grid)
    }
    private suspend fun best(s: SheetSource, tabs: List<String>): Pair<String, Grid> {
        val tops = s.previews(tabs)
        val tab = withContext(Dispatchers.Default) { tabs.zip(tops).mapNotNull { (t, g) -> g?.let(SchemaDetector::detect)?.let { t to it } } }
            .maxByOrNull { (t, sc) -> sc.columns.filter { it.role !in setOf(Role.OTHER, Role.IGNORE, Role.CALCULATED) }.map { it.role }.distinct().size * 2 + (if (Regex("expense|receipt|transaction|spend", RegexOption.IGNORE_CASE).containsMatchIn(t)) 3 else 0) }
            ?.first ?: throw UserError("No tab in this file has a header row with things like Date, Item and Amount. Add one, then try again.")
        return tab to s.grid(tab)
    }

    val current: String? get() = prefs.getString("source", null)
    fun openRecent(sheet: Recent) { if (sheet.stored == current && ui.schema != null) go(Screen.HOME) else connect(sheet.stored) }
    fun forget(sheet: Recent) {
        if (ledger.automatic?.first == sheet.stored) return say("Automatic reminders are on for this spreadsheet. Turn them off before removing it.")
        ledger.forget(sheet.stored); ui = ui.copy(sheets = ledger.recents)
    }

    fun refresh() = run("Updating") {
        val s = source ?: return@run
        // If the tab has gone, still list the others to choose from.
        val (tabs, grid) = try { s.load(ui.tab) } catch (e: UserError) { runCatching { ui = ui.copy(tabs = s.tabs()) }; throw e }
        ui = ui.copy(tabs = tabs)
        show(ui.tab, grid)
    }
    fun chooseTab(tab: String) = run("Opening $tab") { show(tab, source!!.grid(tab)) }

    private suspend fun show(tab: String, grid: Grid) {
        val schema = schemaOf(tab, grid) ?: throw UserError("\"$tab\" has no header row with things like Date, Item and Amount.")
        // A filter belongs to the tab it was made for.
        val same = tab == ui.tab && filtered == stored
        val filter = if (same) ui.filter else Filter(); val rates = if (same) ui.rates else null
        val sort = ui.sort.takeIf { it.needs == null || schema.has(it.needs) } ?: Sort.ADDED
        val next = schema.nextRow(grid)
        val recent = withContext(Dispatchers.Default) { Entry.all(grid, schema, next) }
        val shown = withContext(Dispatchers.Default) { sort.of(filter.of(recent, rates), rates) }
        arranging?.cancel(); this.grid = grid; filtered = stored
        prefs.edit { putString("tab", tab) }
        ledger.opened(Recent(stored, ui.title, tab, LocalDate.now()))
        ui = ui.copy(sheets = ledger.recents, tab = tab, schema = schema, nextRow = next, recent = recent, shown = shown, sort = sort, filter = filter, rates = rates, loadError = null, repick = null)
        prepareDebts(); prepareChoices()
    }

    /** Sorting and filtering happen off the main thread, as a sheet can have tens of thousands of entries. */
    private fun arrange(sort: Sort = ui.sort, filter: Filter = ui.filter) {
        val all = ui.recent; val rates = ui.rates
        ui = ui.copy(sort = sort, filter = filter)
        arranging?.cancel()
        arranging = viewModelScope.launch {
            val shown = withContext(Dispatchers.Default) { sort.of(filter.of(all, rates), rates) }
            ui = ui.copy(shown = shown)
        }
    }
    fun sort(by: Sort) { prefs.edit { putString("sort", by.name) }; arrange(sort = by) }
    fun filter(change: (Filter) -> Filter) = arrange(filter = change(ui.filter))

    private suspend fun schemaOf(tab: String, grid: Grid) = ledger.schema(stored, tab, grid)

    fun setRole(column: Column, role: Role) {
        val schema = ui.schema ?: return
        val key = "roles:$stored:${ui.tab}"
        val stored = prefs.getString(key, null)?.let(::JSONObject) ?: JSONObject()
        stored.put("${column.index}|${column.header}", role.name)
        prefs.edit { putString(key, stored.toString()) }
        ui = ui.copy(schema = schema.withRoles(mapOf(column.index to role)))
        prepareDebts()
        // The list reads from these columns too.
        val grid = grid ?: return; val now = ui.schema!!
        arranging?.cancel()
        arranging = viewModelScope.launch {
            val sort = ui.sort.takeIf { it.needs == null || now.has(it.needs) } ?: Sort.ADDED
            val recent = withContext(Dispatchers.Default) { Entry.all(grid, now) }
            ui = ui.copy(recent = recent, shown = withContext(Dispatchers.Default) { sort.of(recent) }, sort = sort, filter = Filter(), rates = null)
            prepareChoices()
        }
    }

    // ----- Debts and reminders -----

    fun openDebts() = run("Working out who owes what") {
        val s = source ?: return@run; val sheet = stored; val tab = ui.tab
        checking?.cancel()
        val early = ahead?.let { try { it.await() } catch (e: Throwable) { currentCoroutineContext().ensureActive(); null } }
        confirmed = early == null
        showDebts(early ?: ledger.debts(s, sheet, tab))
        // The sheet may have changed since, so read it again while the balances are already showing.
        if (early != null) checking = viewModelScope.launch {
            try {
                val now = ledger.debts(s, sheet, tab)
                if (source !== s || ui.tab != tab || (ui.screen != Screen.DEBTS && ui.screen != Screen.REMINDERS)) return@launch
                if (now != ui.debts) { if (ui.busy != null) return@launch; showDebts(now, ui.screen) }
                confirmed = true
            } catch (e: CancellationException) { throw e
            } catch (e: Throwable) { if (ui.screen == Screen.DEBTS) tell("Couldn't check the sheet for newer entries. These balances are from when it was last opened.") }
        }
    }

    /** What there is to filter by, gathered once the list is already showing. */
    private fun prepareChoices() {
        choosing?.cancel()
        val all = ui.recent
        val s = source; val sheet = stored; val tab = ui.tab; val tabs = ui.tabs; val grid = grid; val schema = ui.schema
        choosing = viewModelScope.launch {
            val found = withContext(Dispatchers.Default) { Choices(all) }; ui = ui.copy(choices = found)
            val rates = if (found.currencies.size < 2 || s == null) null else {
                // Without the sheet's own table, rates set in Tally still work.
                val others = try { s.previews(tabs - tab).filterNotNull() } catch (e: CancellationException) { throw e } catch (e: Exception) { emptyList() }
                withContext(Dispatchers.Default) { Rates.find(others, all.mapNotNull { it.currency }, ledger.rates(sheet), grid, schema) }
            }
            if (rates != ui.rates) { ui = ui.copy(rates = rates); arrange() }
        }
    }

    /** Uses these rates from now on, for this spreadsheet only. */
    fun setRates(own: Map<String, Double>) {
        val rates = ui.rates ?: return; val base = rates.base ?: return
        ledger.save(stored, OwnRates(base, own))
        ui = ui.copy(rates = rates.copy(own = own)); arrange(); prepareDebts()
        if (ui.screen == Screen.DEBTS) openDebts()
    }

    private fun prepareDebts() {
        ahead?.cancel(); ahead = null
        val s = source ?: return; val sheet = stored; val tab = ui.tab
        // Reading many Google tabs just in case would use up the number of requests Google allows.
        if (ui.schema?.missingForDebts?.isEmpty() != true || (sheet.startsWith("google:") && ui.tabs.size > 12)) return
        ahead = viewModelScope.async { ledger.debts(s, sheet, tab) }
    }

    private fun showDebts(d: DebtSnapshot, screen: Screen = Screen.DEBTS) {
        val saved = ledger.reminders(stored, ui.tab)
        val people = d.history.people.map { n -> saved.people.firstOrNull { it.name == n } ?: d.contacts.emails[n].let { ReminderPerson(n, it ?: "", it != null && n !in d.contacts.optedOut) } }
        ui = ui.copy(screen = screen, debts = d, reminders = saved.copy(people = people))
    }

    /** Records that [t] was paid: in the sheet's own repayments table, or as an entry that cancels the debt if it has none. */
    fun markPaid(t: Transfer) = run("Recording payment") {
        val s = source ?: return@run; val was = ui.debts ?: return@run; val shown = ui.schema ?: return@run; val tab = ui.tab
        checking?.cancel()
        // Someone may have recorded it already, so work it all out again first.
        val now = ledger.debts(s, stored, tab); confirmed = true
        if (Reminders.unpaid(now.history) != Reminders.unpaid(was.history)) {
            showDebts(now); throw UserError("The sheet has changed, so nothing was recorded. Check the new amounts, then try again.")
        }
        val place = now.history.repayments; val today = LocalDate.now()
        val (to, row, values) = if (place != null) Triple(place.tab, place.row, place.values(t, today)) else {
            val (grid, schema) = reread(s, shown)
            Triple(tab, schema.nextRow(grid), schema.toRow(Draft(today, "Repayment", t.amount, now.history.wording, payers = listOf(Payer(t.from)), participants = listOf(t.to))))
        }
        s.write(to, row, values)
        saved = Saved(to, row, values, values.mapValues { Value.Clear }, "Payment removed", payment = true)
        show(tab, s.grid(tab)); showDebts(ledger.debts(s, stored, tab))
        say("Payment added to $to, row ${row + 1}", undo = true)
    }

    fun setReminders(change: (ReminderSettings) -> ReminderSettings) { ui = ui.copy(reminders = change(ui.reminders)); ledger.save(stored, ui.tab, ui.reminders) }

    fun setAutomatic(on: Boolean) {
        if (isDemo) return tell("The demo never sends email. With your own spreadsheet, this sends reminders from your Gmail.")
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
        if (isDemo) return tell("Nothing was sent, as this is the demo. With your own spreadsheet, Tally would have emailed ${d.reminders(ui.reminders).joinToString(" and ") { it.name }}.")
        run("Sending reminders") {
            if (!confirmed) {
                val now = ledger.debts(source ?: return@run, stored, ui.tab); confirmed = true
                if (now != d) { showDebts(now, Screen.REMINDERS); throw UserError("The sheet has changed, so nothing was sent. Check the new amounts, then send again.") }
            }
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

    /** What each payer covers, or null when there's nothing to divide or nowhere to record it. */
    fun shares(f: Form = ui.form): Shares? {
        val total = parseMoney(f.total) ?: return null
        if (ui.schema?.holdsAmounts(f.payers.size) != true) return null
        return Share.split(total, f.payers.map { f.payerAmounts[it] }, f.inPercent)
    }
    fun sharesInPercent(on: Boolean) = edit { f ->
        val total = parseMoney(f.total)
        if (on == f.inPercent) f else f.copy(inPercent = on, payerAmounts = if (total == null) emptyMap() else f.payerAmounts.mapValues { Share.convert(total, it.value, on) })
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
            s.has(Role.PAYER) && f.payers.size > s.maxPayers && f.payers != was?.payers -> if (s.maxPayers == 1) "This sheet has room for 1 payer" else "This sheet has room for ${s.maxPayers} payers"
            else -> shares()?.problem
        }
    }

    /** Adds headings the sheet lacks, after everything already in it. What's on the review screen is kept. */
    fun addColumns(missing: (Schema) -> List<String>, then: () -> Unit = {}) {
        val shown = ui.schema ?: return; val s = source ?: return; val tab = ui.tab
        run("Adding columns") {
            val (grid, schema) = reread(s, shown)
            val names = missing(schema); val first = schema.freeColumn(grid)
            if (names.isEmpty()) { show(tab, grid); then(); return@run } // someone has added them already
            if (first + names.size > MAX_COLUMNS) throw UserError("This tab is too wide for more columns.")
            val headings = names.mapIndexed { i, n -> first + i to Value.Text(n) }.toMap()
            s.addHeadings(tab, schema.headerRow, headings, schema.columns.last { it.header.isNotEmpty() }.index)
            saved = Saved(tab, schema.headerRow, headings, headings.mapValues { Value.Clear }, "Columns removed")
            show(tab, s.grid(tab))
            if (missing(ui.schema!!).isNotEmpty()) throw UserError("The columns were added, but Tally can't tell what they're for. Set them in Match columns.")
            then(); say("Added ${names.joinToString(" and ")}", undo = true)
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

    /**
     * The sheet only has amounts for extra payers; the first covers the rest. Someone left blank stays blank,
     * which means an even part of what's left, unless the first payer's own amount decides theirs.
     */
    private fun payers(f: Form): List<Payer> {
        val shares = shares(f)?.takeIf { it.problem == null }?.amounts
        fun typed(n: String) = !f.payerAmounts[n].isNullOrBlank()
        return f.payers.mapIndexed { i, n -> Payer(n, if (i > 0 && (typed(n) || typed(f.payers[0]))) shares?.get(i) else null) }
    }

    private fun draft(f: Form, schema: Schema): Draft {
        fun num(role: Role) = schema.of(role).firstOrNull()?.let { f.extras[it.index] }?.let(::parseMoney)
        return Draft(f.date, f.merchant, parseMoney(f.total), f.currency, num(Role.SUBTOTAL), num(Role.TAX), num(Role.TIP),
            schema.of(Role.PAYMENT).firstOrNull()?.let { f.extras[it.index] } ?: "",
            payers(f), f.participants, f.extras)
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
            // Undo puts back anything the sheet had ready in the row, such as unticked boxes.
            val before = if (values.keys.any { !grid.cell(row, it).isBlank }) s.raw(ui.tab, row, values.keys) else values.mapValues { Value.Clear }
            s.write(ui.tab, row, values)
            saved = Saved(ui.tab, row, values, before, "Removed")
            if (!isDemo) prefs.edit { f.payers.firstOrNull()?.let { putString("payer", it) }; putString("currency", f.currency) }
            ui = ui.copy(screen = Screen.HOME, form = Form(), filter = Filter()) // so the new entry is never hidden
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
            // A payment can be in another tab, so stay on the one that's open.
            val tab = if (last.payment) ui.tab else last.tab
            show(tab, s.grid(tab))
            if (last.payment && ui.screen == Screen.DEBTS) showDebts(ledger.debts(s, stored, tab))
            say(last.undone)
        }
    }
}

private const val MAX_COLUMNS = 200

fun niceDate(iso: String): String = runCatching {
    LocalDate.parse(iso).let { d -> d.format(java.time.format.DateTimeFormatter.ofPattern(if (d.year == LocalDate.now().year) "MMM d" else "MMM d, yyyy")) }
}.getOrDefault(iso)
