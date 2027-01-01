package app.tally.receipts.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.tally.receipts.TallyViewModel
import app.tally.receipts.core.*
import app.tally.receipts.niceDate
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** How the entries are sorted and which are showing. */
@Composable
internal fun ListControls(vm: TallyViewModel) {
    val ui = vm.ui; var sorting by remember { mutableStateOf(false) }; var filtering by rememberSaveable { mutableStateOf(false) }; val count = ui.filter.count
    Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            TextButton({ sorting = true }, contentPadding = PaddingValues(start = 4.dp, end = 8.dp)) {
                Text(if (ui.sort == Sort.ADDED) "Latest entries" else ui.sort.label); Icon(Icons.Default.ArrowDropDown, "Sort")
            }
            DropdownMenu(sorting, { sorting = false }, shape = MaterialTheme.shapes.medium) {
                Sort.entries.filter { it.needs == null || ui.schema?.has(it.needs) == true }.forEach { s ->
                    DropdownMenuItem({ Text(s.label) }, { sorting = false; vm.sort(s) }, trailingIcon = { if (s == ui.sort) Icon(Icons.Default.Check, "Selected") })
                }
            }
        }
        FilterChip(count > 0, { filtering = true }, { Text(if (count > 0) "Filter  ·  $count" else "Filter") }, shape = CircleShape)
    }
    if (count > 0) Row(Modifier.fillMaxWidth().padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (ui.shown.isEmpty()) "Nothing matches" else "%,d of %,d entries".format(ui.shown.size, ui.recent.size), Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton({ vm.filter { Filter() } }) { Text("Clear filter") }
    }
    if (filtering) FilterSheet(vm) { filtering = false }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FilterSheet(vm: TallyViewModel, onClose: () -> Unit) {
    val f = vm.ui.filter; val c = vm.ui.choices
    ModalBottomSheet(onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Filter entries", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                if (f != Filter()) TextButton({ vm.filter { Filter() } }) { Text("Clear all") }
            }
            Spacer(Modifier.height(8.dp))
            Field("Search", f.text, { t -> vm.filter { it.copy(text = t) } })
            if (c.dates) { Section("Date", null); Dates(vm) }
            if (c.amounts) {
                Section("Price", if (c.currencies.size > 1) "In ${f.currencies.singleOrNull() ?: vm.ui.rates?.base ?: "each entry's currency"}" else null)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.weight(1f)) { Field("At least", f.least, { t -> vm.filter { it.copy(least = t) } }, KeyboardType.Decimal) }
                    Box(Modifier.weight(1f)) { Field("At most", f.most, { t -> vm.filter { it.copy(most = t) } }, KeyboardType.Decimal) }
                }
            }
            Options("Paid by", c.payers, f.payers) { v -> vm.filter { it.copy(payers = v) } }
            Options("Split between", c.people, f.people) { v -> vm.filter { it.copy(people = v) } }
            Options("Category", c.categories, f.categories) { v -> vm.filter { it.copy(categories = v) } }
            if (c.currencies.size > 1) Options("Currency", c.currencies, f.currencies) { v -> vm.filter { it.copy(currencies = v) } }
            Spacer(Modifier.height(20.dp))
        }
        val n = vm.ui.shown.size
        Box(Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) { BigButton(when (n) { 0 -> "Nothing matches"; 1 -> "Show 1 entry"; else -> "Show %,d entries".format(n) }, onClick = onClose) }
    }
}

@Composable
private fun Options(title: String, all: List<String>, chosen: Set<String>, onChange: (Set<String>) -> Unit) {
    if (all.isEmpty()) return
    Section(title, null)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { all.forEach { n -> Choice(n, n in chosen) { onChange(if (n in chosen) chosen - n else chosen + n) } } }
}

@Composable
private fun Choice(label: String, on: Boolean, onClick: () -> Unit) = FilterChip(on, onClick, { Text(label, Modifier.padding(vertical = 9.dp), style = MaterialTheme.typography.labelLarge) }, shape = CircleShape, border = null,
    colors = FilterChipDefaults.filterChipColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest, selectedContainerColor = MaterialTheme.colorScheme.primary, selectedLabelColor = MaterialTheme.colorScheme.onPrimary))

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Dates(vm: TallyViewModel) {
    val f = vm.ui.filter; val today = LocalDate.now(); val month = today.withDayOfMonth(1); var picking by rememberSaveable { mutableStateOf(false) }
    val presets = listOf("This month" to (month to month.plusMonths(1).minusDays(1)), "Last month" to (month.minusMonths(1) to month.minusDays(1)),
        "This year" to (today.withDayOfYear(1) to LocalDate.of(today.year, 12, 31)), "Last year" to (LocalDate.of(today.year - 1, 1, 1) to LocalDate.of(today.year - 1, 12, 31)))
    val preset = presets.firstOrNull { it.second == f.from to f.to }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        presets.forEach { p -> Choice(p.first, p == preset) { vm.filter { if (p == preset) it.copy(from = null, to = null) else it.copy(from = p.second.first, to = p.second.second) } } }
        val own = preset == null && (f.from != null || f.to != null)
        Choice(if (own) listOfNotNull(f.from, f.to).distinct().joinToString(" to ") { niceDate(it.toString()) } else "Choose dates", own) { picking = true }
    }
    if (picking) {
        fun LocalDate.ms() = atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        fun day(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate()
        val state = rememberDateRangePickerState(f.from?.ms(), f.to?.ms())
        DatePickerDialog({ picking = false }, confirmButton = { TextButton({
            // One date on its own means just that day.
            val from = state.selectedStartDateMillis?.let(::day); vm.filter { it.copy(from = from, to = state.selectedEndDateMillis?.let(::day) ?: from) }; picking = false
        }, enabled = state.selectedStartDateMillis != null) { Text("Set dates") } }, dismissButton = { TextButton({ picking = false }) { Text("Cancel") } }) {
            DateRangePicker(state, Modifier.weight(1f), title = { Text("Choose dates", Modifier.padding(start = 24.dp, top = 20.dp), style = MaterialTheme.typography.labelLarge) })
        }
    }
}

/** What each other currency is worth in the sheet's main one. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RatesSheet(vm: TallyViewModel, onClose: () -> Unit) {
    val r = vm.ui.rates ?: return; val codes = remember(r, vm.ui.choices) { vm.ui.choices.currencies.filter { !r.isBase(it) } }
    val typed = rememberSaveable(saver = mapSaver({ it.toMap() }, { m -> mutableStateMapOf<String, String>().apply { m.forEach { (k, v) -> put(k, v as String) } } })) { mutableStateMapOf<String, String>().apply { r.own.forEach { (k, v) -> put(k, Rates.plain(v)) } } }
    val wrong = typed.values.any { it.isNotBlank() && Rates.parse(it) == null }
    ModalBottomSheet(onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            Text("Exchange rates", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            Text("Used for who owes what, and to sort and filter by price. They're kept in Tally, so your sheet doesn't change.", Modifier.padding(top = 8.dp, bottom = 16.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            codes.forEach { c ->
                val own = typed[c] ?: ""; val sheet = r.sheetOf(c)
                Field("1 $c in ${r.base}", own, { typed[c] = it }, KeyboardType.Decimal)
                Text(when {
                    own.isNotBlank() && Rates.parse(own) == null -> "Enter a number above zero"
                    sheet != null && own.isBlank() -> "Using your sheet's rate, ${Rates.plain(sheet)}"
                    sheet != null -> "Your sheet says ${Rates.plain(sheet)}. Leave blank to use it."
                    own.isBlank() -> "No rate yet, so these entries are left out of who owes what"
                    else -> "Set in Tally"
                }, Modifier.padding(start = 4.dp, top = 6.dp, bottom = 16.dp), style = MaterialTheme.typography.bodyMedium, color = if (own.isNotBlank() && Rates.parse(own) == null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Box(Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) {
            BigButton("Save rates", enabled = !wrong && vm.ui.busy == null) { vm.setRates(typed.mapNotNull { (k, v) -> Rates.parse(v)?.let { k to it } }.toMap()); onClose() }
        }
    }
}
