package app.tally.receipts.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role as UiRole
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.tally.receipts.*
import app.tally.receipts.ads.Ads
import app.tally.receipts.ads.BannerAd
import app.tally.receipts.core.*
import app.tally.receipts.data.reminders
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.*

// Checked to stay distinguishable with colour blindness on each theme's card colour.
private val LightLines = listOf(Color(0xFF257DE0), Color(0xFFF47230), Color(0xFF00B894), Color(0xFFF2A600))
private val DarkLines = listOf(Color(0xFF338CED), Color(0xFFE76624), Color(0xFF00A888), Color(0xFFD28E05))

private fun sum(d: Double, currency: String?) = String.format(Locale.getDefault(), "%,.2f", abs(d)).let { Money.label(it, currency ?: "$") }
private fun says(d: Double) = when { d >= DebtHistory.SETTLED -> "owes"; d <= -DebtHistory.SETTLED -> "is owed"; else -> "settled up" }

@Composable
internal fun DebtsScreen(vm: TallyViewModel, ads: Ads) {
    val h = vm.ui.debts?.history ?: return
    // A person keeps their colour for as long as they're shown, whoever else comes and goes.
    val slots = remember(h) { mutableStateMapOf<String, Int>().apply { h.people.take(4).forEachIndexed { i, n -> put(n, i) } } }
    var picked by remember(h) { mutableStateOf<LocalDate?>(null) }
    var rates by rememberSaveable { mutableStateOf(false) }
    if (rates) RatesSheet(vm) { rates = false }
    var paying by remember(h) { mutableStateOf<Transfer?>(null) }
    paying?.let { t -> PaidDialog(t, h.currency, h.repayments?.tab ?: vm.ui.tab, { paying = null }) { paying = null; vm.markPaid(it) } }
    var range by rememberSaveable { mutableStateOf(Range.ALL) }
    val view = remember(h, range) { range.of(h, LocalDate.now()) }
    val colors = if (isSystemInDarkTheme()) DarkLines else LightLines
    Column(Modifier.fillMaxSize().insideEdges()) {
        Row(Modifier.padding(horizontal = 8.dp)) { BackButton { vm.go(Screen.HOME) } }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            Text("Who owes what", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineLarge)
            if (h.balances.isEmpty()) {
                Text(if (vm.ui.schema?.has(Role.PARTICIPANT) != true) "This tab doesn't say who each expense was for, so Tally can't tell who owes money. Add a column called \"Split between\", or set one under Match columns." else "Nobody owes anything yet.",
                    Modifier.padding(top = 10.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                h.notes.forEach { Text(it, Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                return@Column
            }
            // Wrong-looking balances need explaining before they're read, not after.
            if (h.incomplete) h.notes.forEach { Text(it, Modifier.padding(top = 10.dp), color = MaterialTheme.colorScheme.error) }
            Spacer(Modifier.height(18.dp))
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column(Modifier.padding(16.dp)) {
                    Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(picked?.let { niceDate(it.toString()) } ?: "Balances today", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        if (picked != null) TextButton({ picked = null }) { Text("Back to today") }
                        else h.currency?.takeIf { it != "$" }?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                    Spacer(Modifier.height(8.dp))
                    DebtGraph(view, slots, colors, picked) { picked = it }
                    Ranges(range) { r -> range = r; picked = null }
                    Text("Above 0 owes the group, below 0 is owed. Drag across to look back.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.height(14.dp))
            val at = picked?.let { d -> h.days.indexOfLast { it <= d }.coerceAtLeast(0) } ?: h.days.lastIndex
            h.people.forEach { n ->
                val slot = slots[n]; val v = h.balances[n]!![at]; val full = slot == null && slots.size == 4
                Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).toggleable(slot != null, enabled = !full, UiRole.Checkbox) { on -> if (on) slots[n] = (0..3).first { it !in slots.values } else slots.remove(n) }
                    .padding(horizontal = 6.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(14.dp).then(if (slot != null) Modifier.background(colors[slot], CircleShape) else Modifier.border(1.5.dp, MaterialTheme.colorScheme.outline, CircleShape)))
                    Text(n, Modifier.weight(1f).padding(start = 14.dp), style = MaterialTheme.typography.titleMedium)
                    Text(says(v), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (abs(v) >= DebtHistory.SETTLED) Text(sum(v, h.currency), Modifier.widthIn(min = 88.dp).padding(start = 12.dp), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.End)
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
            if (h.people.size > 4) Text("Tap a name to show or hide its line. Up to four fit at once.", Modifier.padding(6.dp, 12.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!h.incomplete) h.notes.forEach { Text(it, Modifier.padding(6.dp, 6.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            val unpaid = remember(h) { Reminders.unpaid(h) }
            if (picked == null && unpaid.isNotEmpty()) {
                Section("To settle up", null)
                unpaid.forEach { t ->
                    Row(Modifier.fillMaxWidth().padding(start = 6.dp).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("${t.from} pays ${t.to}", style = MaterialTheme.typography.titleMedium)
                            Text(sum(t.amount, h.currency), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        TextButton({ paying = t }, Modifier.semantics { contentDescription = "Mark ${t.from}'s payment to ${t.to} as paid" }, enabled = vm.ui.busy == null) { Text("Mark as paid") }
                    }
                }
            }
            if (vm.ui.rates != null) TextButton({ rates = true }, enabled = vm.ui.busy == null) { Text("Exchange rates") }
            BannerAd(ads, "debts")
            Spacer(Modifier.height(20.dp))
        }
        if (h.balances.isNotEmpty()) Box(Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) { BigButton("Email reminders") { vm.go(Screen.REMINDERS) } }
    }
}

/** Asks how much was paid, as it may only be part of the debt. */
@Composable
private fun PaidDialog(t: Transfer, currency: String?, tab: String, onClose: () -> Unit, onPaid: (Transfer) -> Unit) {
    var typed by remember { mutableStateOf(money(t.amount)) }
    val amount = parseMoney(typed)?.takeIf { it >= 0.01 && it <= t.amount + DebtHistory.SETTLED }
    AlertDialog(onClose, title = { Text("${t.from} paid ${t.to}") }, text = {
        Column {
            Field("Amount", typed, { typed = it }, KeyboardType.Decimal)
            Text(if (amount == null) "Enter an amount up to ${sum(t.amount, currency)}." else "This is only recorded in \"$tab\". Tally doesn't move any money.",
                Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodyMedium, color = if (amount == null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }, confirmButton = { TextButton({ amount?.let { onPaid(t.copy(amount = it)) } }, enabled = amount != null) { Text("Mark as paid") } }, dismissButton = { TextButton(onClose) { Text("Cancel") } })
}

/** Shares the width evenly, and scrolls instead of squeezing when the text is large. */
@Composable
private fun Ranges(selected: Range, onPick: (Range) -> Unit) = BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
    val each = maxWidth / Range.entries.size
    Row(Modifier.horizontalScroll(rememberScrollState()).selectableGroup()) {
        Range.entries.forEach { r ->
            val on = r == selected
            Box(Modifier.widthIn(min = each).height(48.dp).clip(MaterialTheme.shapes.small).selectable(on, role = UiRole.RadioButton) { onPick(r) }.clearAndSetSemantics { contentDescription = r.spoken; this.selected = on; role = UiRole.RadioButton; onClick { onPick(r); true } }, Alignment.Center) {
                Text(r.label, Modifier.clip(CircleShape).background(if (on) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent).padding(horizontal = 5.dp, vertical = 6.dp),
                    style = MaterialTheme.typography.labelMedium, softWrap = false, color = if (on) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Balances only move on days something happened, so the lines step rather than slope. */
@Composable
private fun DebtGraph(h: DebtHistory, slots: Map<String, Int>, colors: List<Color>, picked: LocalDate?, onPick: (LocalDate) -> Unit) {
    val measurer = rememberTextMeasurer(); val label = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = MaterialTheme.typography.bodyMedium.fontSize * 0.86f)
    val grid = MaterialTheme.colorScheme.outlineVariant; val zero = MaterialTheme.colorScheme.outline; val ink = MaterialTheme.colorScheme.onSurface; val card = MaterialTheme.colorScheme.surfaceContainerLow
    val shown = slots.keys.toList().flatMap { h.balances[it].orEmpty() }
    val low = min(0.0, shown.minOrNull() ?: 0.0); val high = max(0.0, shown.maxOrNull() ?: 0.0).let { if (it - low < 1) low + 1 else it }
    val step = ((high - low) / 4).let { raw -> val p = 10.0.pow(floor(log10(raw))); listOf(1, 2, 5, 10).map { it * p }.first { it >= raw - 1e-9 } }
    val from = floor(low / step) * step; val to = ceil(high / step) * step
    val ticks = (0..((to - from) / step).roundToInt()).map { from + it * step }
    val names = ticks.map { measurer.measure(String.format(Locale.getDefault(), if (step < 1) "%,.2f" else "%,.0f", if (abs(it) < 1e-9) 0.0 else it), label) }
    val first = h.days.first(); val span = max(1L, ChronoUnit.DAYS.between(first, h.days.last()))
    val gutter = names.maxOf { it.size.width }.toFloat()
    val summary = slots.keys.joinToString { n -> h.balances[n]!!.last().let { "$n ${says(it)}" + if (abs(it) >= DebtHistory.SETTLED) " ${sum(it, h.currency)}" else "" } }
    Canvas(Modifier.fillMaxWidth().height(230.dp).semantics { contentDescription = "Line graph of balances from ${niceDate(first.toString())} to today. $summary" }
        .pointerInput(h, gutter) {
            fun day(x: Float): LocalDate { val left = gutter + 10.dp.toPx(); return first.plusDays(((x - left) / (size.width - left - 6.dp.toPx()) * span).roundToLong().coerceIn(0, span)) }
            detectTapGestures { onPick(day(it.x)) }
        }
        .pointerInput(h, gutter) {
            fun day(x: Float): LocalDate { val left = gutter + 10.dp.toPx(); return first.plusDays(((x - left) / (size.width - left - 6.dp.toPx()) * span).roundToLong().coerceIn(0, span)) }
            detectHorizontalDragGestures(onDragStart = { onPick(day(it.x)) }) { c, _ -> c.consume(); onPick(day(c.position.x)) }
        }) {
        val left = gutter + 10.dp.toPx(); val right = size.width - 6.dp.toPx(); val top = 8.dp.toPx(); val bottom = size.height - 26.dp.toPx()
        fun x(d: LocalDate) = left + (right - left) * ChronoUnit.DAYS.between(first, d) / span
        fun y(v: Double) = (bottom - (bottom - top) * (v - from) / (to - from)).toFloat()
        ticks.forEachIndexed { i, t ->
            drawLine(if (abs(t) < 1e-9) zero else grid, Offset(left, y(t)), Offset(right, y(t)), if (abs(t) < 1e-9) 1.5.dp.toPx() else 1.dp.toPx())
            drawText(names[i], topLeft = Offset(gutter - names[i].size.width, y(t) - names[i].size.height / 2f))
        }
        val a = measurer.measure(niceDate(first.toString()), label); val b = measurer.measure("Today", label)
        drawText(a, topLeft = Offset(left, size.height - a.size.height)); drawText(b, topLeft = Offset(right - b.size.width, size.height - b.size.height))
        slots.entries.sortedBy { it.value }.forEach { (n, slot) ->
            val v = h.balances[n] ?: return@forEach
            val path = Path().apply { moveTo(x(first), y(v[0])); for (i in 1..v.lastIndex) { lineTo(x(h.days[i]), y(v[i - 1])); lineTo(x(h.days[i]), y(v[i])) } }
            drawPath(path, colors[slot], style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        val at = picked ?: h.days.last(); val i = h.days.indexOfLast { it <= at }.coerceAtLeast(0)
        if (picked != null) drawLine(ink, Offset(x(at), top), Offset(x(at), bottom), 1.dp.toPx())
        slots.entries.sortedBy { it.value }.forEach { (n, slot) ->
            val c = Offset(x(at), y(h.balances[n]?.get(i) ?: return@forEach))
            drawCircle(card, 6.dp.toPx(), c); drawCircle(colors[slot], 4.dp.toPx(), c)
        }
    }
}

@Composable
internal fun RemindersScreen(vm: TallyViewModel) {
    val d = vm.ui.debts ?: return; val s = vm.ui.reminders; val owing = remember(d) { Reminders.owing(d.history) }
    val drafts = d.reminders(s); var ask by remember { mutableStateOf<String?>(null) }; val idle = vm.ui.busy == null
    val blocked = d.history.incomplete
    Column(Modifier.fillMaxSize().insideEdges().imePadding()) {
        Row(Modifier.padding(horizontal = 8.dp)) { BackButton { vm.go(Screen.DEBTS) } }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            Text("Email reminders", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineLarge)
            Text(if (blocked) "Reminders are paused, because some entries can't be worked out and the amounts could be wrong. Fix those in the sheet first." else if (vm.isDemo) "Sent from your own Gmail to people who owe $1 or more. This is the demo, so nothing is ever sent." else "Sent from your own Gmail to people who owe $1 or more.",
                Modifier.padding(top = 8.dp, bottom = 18.dp), color = if (blocked) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column(Modifier.padding(18.dp)) {
                    Row(Modifier.fillMaxWidth().toggleable(s.automatic, enabled = idle && (s.automatic || (!blocked && s.people.any { it.on && Reminders.isEmail(it.email) })), UiRole.Switch) { if (it) ask = "auto" else vm.setAutomatic(false) }, verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Send automatically", style = MaterialTheme.typography.titleMedium)
                            Text(s.status.ifEmpty { "Around 9 in the morning, until they've paid" }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(s.automatic, null, enabled = idle)
                    }
                    Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(1 to "Every day", 7 to "Every week").forEach { (n, t) -> FilterChip(s.everyDays == n, { vm.setReminders { it.copy(everyDays = n) } }, { Text(t, Modifier.padding(vertical = 8.dp)) }, shape = CircleShape) }
                    }
                }
            }
            Section("People", "Only those switched on")
            s.people.sortedByDescending { it.name in owing }.forEach { p ->
                fun set(change: (app.tally.receipts.data.ReminderPerson) -> app.tally.receipts.data.ReminderPerson) = vm.setReminders { r -> r.copy(people = r.people.map { if (it.name == p.name) change(it) else it }) }
                Row(Modifier.fillMaxWidth().padding(start = 4.dp, top = 10.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(p.name, style = MaterialTheme.typography.titleMedium)
                        Text(listOfNotNull(owing[p.name]?.let { l -> "owes " + sum(l.sumOf { it.amount }, d.history.currency) } ?: "nothing to pay", p.last?.let { "emailed ${niceDate(it.toString())}" }).joinToString("  ·  "), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(p.on, { on -> set { it.copy(on = on) } }, Modifier.semantics { contentDescription = "Remind ${p.name}" })
                }
                if (p.on) Field("${p.name}'s email", p.email, { v -> set { it.copy(email = v) } }, KeyboardType.Email, "name@example.com")
            }
            drafts.firstOrNull()?.let { r ->
                Section("What ${r.name} will get", null)
                Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Column(Modifier.padding(18.dp)) { Text(r.subject, style = MaterialTheme.typography.titleMedium); Text(r.body, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium) }
                }
            }
            Spacer(Modifier.height(20.dp))
        }
        Box(Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) {
            BigButton(when (drafts.size) { 0 -> "Nobody to remind"; 1 -> "Send 1 reminder now"; else -> "Send ${drafts.size} reminders now" }, enabled = drafts.isNotEmpty() && idle && !blocked) { ask = "now" }
        }
    }
    ask?.let { what ->
        val auto = what == "auto"; val people = s.people.filter { it.on && Reminders.isEmail(it.email) }
        AlertDialog({ ask = null }, title = { Text(if (auto) "Turn on automatic reminders?" else if (drafts.size == 1) "Send this reminder?" else "Send ${drafts.size} reminders?") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(if (auto) "Tally will email these people from your Gmail ${if (s.everyDays == 1) "every day" else "every week"} whenever they owe $1 or more, starting around 9 in the morning:" else "From your Gmail, straight away, to:")
                if (auto) people.forEach { Text("${it.name}, ${it.email}", Modifier.padding(top = 8.dp)) } else drafts.forEach { Text("${it.name}, ${it.to}, ${sum(it.total, d.history.currency)}", Modifier.padding(top = 8.dp)) }
            }
        }, confirmButton = { TextButton({ ask = null; if (auto) vm.setAutomatic(true) else vm.sendReminders() }) { Text(if (auto) "Turn on" else "Send") } }, dismissButton = { TextButton({ ask = null }) { Text("Cancel") } })
    }
}
