package app.tally.receipts.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.tally.receipts.*
import app.tally.receipts.R
import app.tally.receipts.ads.Ads
import app.tally.receipts.ads.BannerAd
import app.tally.receipts.ads.RemoveAds
import app.tally.receipts.core.*
import java.time.Instant
import java.time.ZoneOffset

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TallyApp(vm: TallyViewModel, ads: Ads, removeAds: RemoveAds, onScan: () -> Unit, onPhoto: () -> Unit, onPickFile: () -> Unit) {
    val ui = vm.ui
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(ui.message) {
        val m = ui.message ?: return@LaunchedEffect
        val r = snack.showSnackbar(m, if (ui.undoable) "Undo" else null, duration = if (ui.undoable || m.length > 60) SnackbarDuration.Long else SnackbarDuration.Short)
        vm.messageShown(); if (r == SnackbarResult.ActionPerformed) vm.undo()
    }
    BackHandler(ui.screen == Screen.REMINDERS) { vm.go(Screen.DEBTS) }
    BackHandler(ui.screen == Screen.DEBTS || ui.screen == Screen.REVIEW || ui.screen == Screen.COLUMNS || (ui.screen == Screen.CONNECT && ui.schema != null)) { vm.go(Screen.HOME) }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box {
            AnimatedContent(ui.screen, transitionSpec = {
                val forward = targetState.ordinal > initialState.ordinal
                (fadeIn(tween(220)) + slideInHorizontally(tween(260)) { if (forward) it / 12 else -it / 12 }) togetherWith fadeOut(tween(120))
            }, label = "screen") { screen ->
                when (screen) {
                    Screen.CONNECT -> Connect(vm, onPickFile)
                    Screen.HOME -> Home(vm, ads, removeAds, onScan, onPhoto)
                    Screen.DEBTS -> DebtsScreen(vm)
                    Screen.REMINDERS -> RemindersScreen(vm)
                    Screen.REVIEW -> Review(vm, onScan)
                    Screen.COLUMNS -> Columns(vm)
                }
            }
            AnimatedVisibility(ui.busy != null, Modifier.align(Alignment.TopCenter).insideEdges().padding(top = 10.dp), enter = fadeIn() + slideInVertically(), exit = fadeOut()) {
                Surface(shape = CircleShape, color = MaterialTheme.colorScheme.inverseSurface, shadowElevation = 6.dp) {
                    Row(Modifier.padding(horizontal = 18.dp, vertical = 11.dp).semantics { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.inversePrimary)
                        Spacer(Modifier.width(12.dp)); var last by remember { mutableStateOf("") }; ui.busy?.let { last = it }
                        Text(last, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
            // While typing, a message at the bottom would sit on top of the field.
            if (WindowInsets.isImeVisible) SnackbarHost(snack, Modifier.align(Alignment.TopCenter).insideEdges())
            else SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).insideEdges().padding(bottom = if (ui.screen == Screen.CONNECT || ui.screen == Screen.COLUMNS) 8.dp else 92.dp))
        }
    }
}

/**
 * Keeps clear of the status bar, navigation bar and camera cutout. Full-screen ads and the scanner hide the bars,
 * and some phones still report them as hidden afterwards, so this counts them whether or not they're showing.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Modifier.insideEdges() = windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout))

private const val PRIVACY_POLICY = "https://smartspherical.github.io/Tally-Privacy-Policy/"

// ----- Connect -----

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Connect(vm: TallyViewModel, onPickFile: () -> Unit) {
    var linkOpen by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().insideEdges().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp)) {
        if (vm.ui.schema != null) BackButton { vm.go(Screen.HOME) } else Spacer(Modifier.height(72.dp))
        Spacer(Modifier.height(24.dp))
        Text("Where do your receipts go?", style = MaterialTheme.typography.headlineLarge)
        Spacer(Modifier.height(12.dp))
        Text("Pick any spreadsheet with a header row. Tally works out the columns and the people in it.", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(32.dp))
        Choice(painterResource(R.drawable.ic_sheet), "Choose a file", "Excel or CSV in Google Drive, OneDrive, Dropbox or on this phone", onPickFile)
        Spacer(Modifier.height(12.dp))
        Choice(painterResource(R.drawable.ic_link), "Paste a Google Sheets link", "For sheets made in Google Sheets") { linkOpen = true }
        Spacer(Modifier.height(12.dp))
        Choice(painterResource(R.drawable.ic_graph), "Try the demo", "A sample spreadsheet, with no sign-in needed", vm::tryDemo)
        if (vm.ui.sheets.isNotEmpty()) {
            Spacer(Modifier.height(28.dp))
            Text("Opened before", Modifier.padding(start = 4.dp, bottom = 4.dp).semantics { heading() }, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            vm.ui.sheets.forEach { s -> key(s.stored) { SheetRow(vm, s) } }
        }
        Spacer(Modifier.height(24.dp))
        Text("Receipts are read on your phone and never uploaded.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (linkOpen) ModalBottomSheet({ linkOpen = false }, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        var link by rememberSaveable { mutableStateOf("") }
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 24.dp).navigationBarsPadding().imePadding()) {
            Text("Google Sheets link", style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(6.dp))
            Text("In Google Sheets, tap Share, then Copy link.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(18.dp))
            Field("Link", link, { link = it }, KeyboardType.Uri)
            Spacer(Modifier.height(18.dp))
            BigButton("Open sheet", enabled = link.isNotBlank()) { linkOpen = false; vm.connectLink(link) }
        }
    }
}

@Composable
private fun Choice(icon: Painter, title: String, detail: String, onClick: () -> Unit) = Surface(onClick, shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
    Row(Modifier.fillMaxWidth().padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(44.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape), Alignment.Center) { Icon(icon, null, tint = MaterialTheme.colorScheme.onPrimaryContainer) }
        Spacer(Modifier.width(16.dp))
        Column { Text(title, style = MaterialTheme.typography.titleMedium); Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

@Composable
private fun SheetRow(vm: TallyViewModel, s: Recent) {
    val open = s.stored == vm.current
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).clip(MaterialTheme.shapes.small).clickable(vm.ui.busy == null, onClickLabel = "Open") { vm.openRecent(s) }.padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
            Text(s.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${s.place}  ·  ${if (open) "Open now" else niceDate(s.opened.toString())}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (!open) IconButton({ vm.forget(s) }, enabled = vm.ui.busy == null) { Icon(Icons.Default.Close, "Remove ${s.title} from this list", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

// ----- Home -----

@Composable
private fun Home(vm: TallyViewModel, ads: Ads, removeAds: RemoveAds, onScan: () -> Unit, onPhoto: () -> Unit) {
    val ui = vm.ui; val ready = ui.schema != null && ui.busy == null
    var all by rememberSaveable(ui.title, ui.tab) { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    if (adding) AddColumns(vm, ui.schema?.missingForDebts.orEmpty(), { adding = false }) { vm.addColumns({ it.missingForDebts }) }
    Column(Modifier.fillMaxSize().insideEdges()) {
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(20.dp, 20.dp, 20.dp, 20.dp)) {
            item {
                Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer) {
                    Column(Modifier.fillMaxWidth().padding(start = 22.dp, end = 10.dp, top = 12.dp, bottom = 20.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.weight(1f)) { SheetPicker(vm) }
                            SheetMenu(vm, ads, removeAds)
                        }
                        TabPicker(vm)
                        if (ui.schema != null) Text("Next receipt goes in row ${ui.nextRow + 1}", style = MaterialTheme.typography.bodyMedium)
                        if (ui.schema?.has(Role.AMOUNT) == true) {
                            Spacer(Modifier.height(14.dp))
                            Surface({ if (ui.schema.missingForDebts.isEmpty()) vm.openDebts() else adding = true }, enabled = ready, shape = CircleShape, color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.1f), contentColor = MaterialTheme.colorScheme.onPrimaryContainer) {
                                Row(Modifier.padding(start = 14.dp, end = 18.dp, top = 11.dp, bottom = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(painterResource(R.drawable.ic_graph), null, Modifier.size(20.dp)); Spacer(Modifier.width(10.dp))
                                    Text("Who owes what", style = MaterialTheme.typography.labelLarge)
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(28.dp))
                if (ui.recent.isNotEmpty()) ListControls(vm)
                else if (ui.loadError != null && ui.busy == null) Column(Modifier.padding(4.dp)) {
                    Text(ui.loadError, style = MaterialTheme.typography.bodyLarge)
                    Spacer(Modifier.height(16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button({ vm.go(Screen.CONNECT) }) { Text("Choose spreadsheet") }
                        TextButton(vm::refresh) { Text("Try again") }
                    }
                }
                else if (ui.schema != null) Text("Nothing in this tab yet. Scan a receipt to add the first entry.", Modifier.padding(4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(if (all) ui.shown else ui.shown.take(6), key = { it.row }) { e ->
                Row(Modifier.fillMaxWidth().animateItem().clickable(ready, onClickLabel = "Edit or delete") { vm.open(e) }.padding(horizontal = 4.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(e.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (e.subtitle.isNotEmpty()) Text(e.subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(e.amount(ui.rates), Modifier.padding(start = 16.dp), style = MaterialTheme.typography.titleMedium)
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
            if (!all && ui.shown.size > 6) item(key = "older") { TextButton({ all = true }) { Text("Show all %,d entries".format(ui.shown.size)) } }
            // Well clear of the entries, which can be tapped, so nobody hits an ad by mistake.
            item(key = "ad") { BoxWithConstraints(Modifier.padding(top = 48.dp)) { BannerAd(ads, maxWidth.value.toInt()) } }
        }
        Row(Modifier.padding(horizontal = 20.dp, vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BigButton("Scan receipt", Modifier.weight(1f), painterResource(R.drawable.ic_scan), ready, onScan)
            SquareButton(painterResource(R.drawable.ic_photo), "Use a photo", ready, onPhoto)
            SquareButton(androidx.compose.ui.graphics.vector.rememberVectorPainter(Icons.Default.Edit), "Enter by hand", ready, vm::startBlank)
        }
    }
}

/** The spreadsheet's name, which opens the others used before. */
@Composable
private fun SheetPicker(vm: TallyViewModel) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.heightIn(min = 48.dp).clip(MaterialTheme.shapes.small).clickable(vm.ui.busy == null, onClickLabel = "Switch spreadsheet") { open = true }, verticalAlignment = Alignment.CenterVertically) {
        Text(vm.ui.title, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Icon(Icons.Default.ArrowDropDown, null)
    }
    DropdownMenu(open, { open = false }, shape = MaterialTheme.shapes.medium) {
        vm.ui.sheets.forEach { s ->
            DropdownMenuItem({
                Column(Modifier.padding(vertical = 6.dp).widthIn(max = 240.dp)) {
                    Text(s.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${s.place}  ·  ${s.tab}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }, { open = false; vm.openRecent(s) }, trailingIcon = { if (s.stored == vm.current) Icon(Icons.Default.Check, "Open now") })
        }
        HorizontalDivider()
        DropdownMenuItem({ Text("Open another") }, { open = false; vm.go(Screen.CONNECT) })
    }
}

@Composable
private fun TabPicker(vm: TallyViewModel) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(Modifier.clip(MaterialTheme.shapes.small).clickable(enabled = vm.ui.tabs.size > 1, onClickLabel = "Choose a tab") { open = true }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(vm.ui.tab, style = MaterialTheme.typography.headlineLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (vm.ui.tabs.size > 1) Icon(Icons.Default.ArrowDropDown, null)
        }
        DropdownMenu(open, { open = false }, shape = MaterialTheme.shapes.medium) {
            vm.ui.tabs.forEach { t -> DropdownMenuItem({ Text(t) }, { open = false; vm.chooseTab(t) }, trailingIcon = { if (t == vm.ui.tab) Icon(Icons.Default.Check, "Selected") }) }
        }
    }
}

@Composable
private fun SheetMenu(vm: TallyViewModel, ads: Ads, removeAds: RemoveAds) {
    val links = androidx.compose.ui.platform.LocalUriHandler.current
    var rates by rememberSaveable { mutableStateOf(false) }
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton({ open = true }) { Icon(Icons.Default.MoreVert, "Spreadsheet options") }
        if (rates) RatesSheet(vm) { rates = false }
        DropdownMenu(open, { open = false }, shape = MaterialTheme.shapes.medium) {
            DropdownMenuItem({ Text("Refresh") }, { open = false; vm.refresh() })
            DropdownMenuItem({ Text("Match columns") }, { open = false; vm.go(Screen.COLUMNS) }, enabled = vm.ui.schema != null)
            if (vm.ui.rates != null) DropdownMenuItem({ Text("Exchange rates") }, { open = false; rates = true })
            DropdownMenuItem({ Text("Change spreadsheet") }, { open = false; vm.go(Screen.CONNECT) })
            HorizontalDivider()
            if (!removeAds.owned) removeAds.price?.let { price -> DropdownMenuItem({ Text("Remove ads for $price") }, { open = false; removeAds.buy() }) }
            DropdownMenuItem({ Text("Privacy policy") }, { open = false; links.openUri(PRIVACY_POLICY) })
            if (ads.privacyChoices) DropdownMenuItem({ Text("Ad privacy choices") }, { open = false; ads.showPrivacyChoices() })
        }
    }
}

// ----- Review -----

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun Review(vm: TallyViewModel, onScan: () -> Unit) {
    val s = vm.ui.schema ?: return; val f = vm.ui.form
    val entry = vm.ui.editing
    var dateOpen by remember { mutableStateOf(false) }
    var deleteOpen by remember { mutableStateOf(false) }
    var adding by remember { mutableIntStateOf(0) }
    val problem = vm.problem()
    Column(Modifier.fillMaxSize().insideEdges().imePadding()) {
        Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            BackButton { vm.go(Screen.HOME) }
            Spacer(Modifier.weight(1f))
            if (f.fromPhoto) TextButton(onScan) { Text("Scan again") }
            if (entry != null) IconButton({ deleteOpen = true }, enabled = vm.ui.busy == null) { Icon(Icons.Default.Delete, "Delete entry") }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            Surface(Modifier.fillMaxWidth(), shape = ReceiptShape, color = MaterialTheme.colorScheme.surfaceContainerLowest) {
                Column(Modifier.padding(24.dp, 22.dp, 24.dp, 30.dp)) {
                    if (s.has(Role.DESCRIPTION)) BareField(f.merchant, { v -> vm.edit { it.copy(merchant = v) } }, "Merchant or description", MaterialTheme.typography.headlineSmall, keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done))
                    if (s.has(Role.AMOUNT)) {
                        Spacer(Modifier.height(10.dp))
                        BareField(f.total, { v -> vm.edit { it.copy(total = v) } }, "0.00", MaterialTheme.typography.displayMedium, "Total", KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done))
                    }
                    Spacer(Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (s.has(Role.DATE)) Pill(f.date?.toString()?.let(::niceDate) ?: f.dateText.ifEmpty { "Add a date" }) { dateOpen = true }
                        s.of(Role.CURRENCY).firstOrNull()?.let { c -> OptionPill(f.currency, "Currency", c.options.ifEmpty { listOf("CAD", "USD", "EUR", "GBP", "MXN") }) { v -> vm.edit { it.copy(currency = v) } } }
                    }
                }
            }
            if (s.has(Role.PAYER)) {
                Section("Paid by", if (s.maxPayers > 1 && f.payers.size < 2) "Tap more than one if the bill was shared" else null)
                People(s.people, f.payers, s.maxPayers) { names -> vm.edit { it.copy(payers = names) } }
                if (s.holdsAmounts(f.payers.size)) PayerShares(vm)
                else if (f.payers.size in 2..MOST_PAYERS && f.payers.size <= s.maxPayers) TextButton({ adding = f.payers.size }, enabled = vm.ui.busy == null) { Text("Set how much each person paid") }
                if (f.payers.isNotEmpty() && f.payers.size >= s.maxPayers && s.maxPayers < MOST_PAYERS) TextButton({ adding = s.maxPayers + 1 }, enabled = vm.ui.busy == null) { Text("Add another payer") }
            }
            if (s.has(Role.PARTICIPANT)) {
                val each = parseMoney(f.total)?.takeIf { f.participants.isNotEmpty() }?.let { money(it / f.participants.size) }
                Section("Split between", each?.let { "$it each" })
                People(s.people, f.participants, s.maxParticipants, everyone = true) { names -> vm.edit { it.copy(participants = names) } }
            }
            val more = s.columns.filter { it.role in setOf(Role.CATEGORY, Role.SUBTOTAL, Role.TAX, Role.TIP, Role.PAYMENT, Role.OTHER) }
            if (more.isNotEmpty()) {
                Section("Details", null)
                more.forEach { c ->
                    val v = f.extras[c.index] ?: ""; val set = { n: String -> vm.edit { it.copy(extras = it.extras + (c.index to n)) } }
                    if (c.options.isNotEmpty() && c.role != Role.OTHER || c.options.isNotEmpty()) OptionField(c.header, v, c.options, free = c.role == Role.CATEGORY, set)
                    else Field(c.header, v, set, if (c.role in setOf(Role.SUBTOTAL, Role.TAX, Role.TIP)) KeyboardType.Decimal else KeyboardType.Text)
                    Spacer(Modifier.height(10.dp))
                }
            }
            Spacer(Modifier.height(24.dp))
        }
        Box(Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) {
            BigButton(problem ?: if (entry != null) "Save changes" else "Add to ${vm.ui.tab}", Modifier.fillMaxWidth(), enabled = problem == null && vm.ui.busy == null, onClick = vm::save)
        }
    }
    if (adding > 0) AddColumns(vm, s.missingFor(adding), { adding = 0 }) { val n = adding; vm.addColumns({ it.missingFor(n) }) }
    if (deleteOpen && entry != null) AlertDialog({ deleteOpen = false }, title = { Text("Delete this entry?") },
        text = { Text("${entry.title}${if (entry.amount.isEmpty()) "" else ", ${entry.amount(vm.ui.rates)}"}. This clears row ${entry.row} in ${vm.ui.tab}. Your other rows stay where they are.") },
        confirmButton = { TextButton({ deleteOpen = false; vm.delete() }) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton({ deleteOpen = false }) { Text("Cancel") } })
    if (dateOpen) {
        val state = rememberDatePickerState((f.date ?: java.time.LocalDate.now()).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
        DatePickerDialog({ dateOpen = false }, confirmButton = { TextButton({
            state.selectedDateMillis?.let { ms -> vm.edit { it.copy(date = Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate()) } }; dateOpen = false
        }) { Text("Set date") } }, dismissButton = { TextButton({ dateOpen = false }) { Text("Cancel") } }) { DatePicker(state) }
    }
}

/** Beyond this, a sheet with one column per payer gets unwieldy. */
private const val MOST_PAYERS = 6

/** What each payer covered, typed as money or as a percentage. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PayerShares(vm: TallyViewModel) {
    val f = vm.ui.form; val shares = vm.shares()
    Spacer(Modifier.height(14.dp))
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        listOf("Amount", "Percent").forEachIndexed { i, label ->
            SegmentedButton(f.inPercent == (i == 1), { vm.sharesInPercent(i == 1) }, SegmentedButtonDefaults.itemShape(i, 2)) { Text(label) }
        }
    }
    Spacer(Modifier.height(10.dp))
    val total = parseMoney(f.total)
    f.payers.forEachIndexed { i, n ->
        val amount = shares?.takeIf { it.problem == null }?.amounts?.get(i)
        val typed = f.payerAmounts[n] ?: ""
        // Left blank, the field shows what this person covers.
        val note = when {
            f.inPercent -> (if (typed.isBlank() && amount != null && total != null && total != 0.0) Share.plain(amount / total * 100) else "") + "%" + (amount?.let { "  =  ${money(it)}" } ?: "")
            typed.isBlank() && amount != null -> money(amount)
            else -> null
        }
        Field("$n paid", typed, { v -> vm.edit { it.copy(payerAmounts = it.payerAmounts + (n to v)) } }, KeyboardType.Decimal,
            trailing = note?.let { t -> { Text(t, Modifier.padding(end = 16.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) } })
        Spacer(Modifier.height(8.dp))
    }
    Text(shares?.problem ?: "Anyone left blank covers an even part of the rest.", Modifier.padding(horizontal = 4.dp).semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium,
        color = if (shares?.problem != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Asks before changing the layout of someone's sheet. */
@Composable
private fun AddColumns(vm: TallyViewModel, names: List<String>, onClose: () -> Unit, onAdd: () -> Unit) = AlertDialog(onClose,
    title = { Text(if (names.size == 1) "Add a column to your sheet?" else "Add columns to your sheet?") },
    text = { Text("Tally will add ${names.joinToString(" and ") { "\"$it\"" }} to ${vm.ui.tab}, after everything that's already there. Nothing else changes.\n\nAny formulas of your own won't include ${if (names.size == 1) "it" else "them"} until you update them.") },
    confirmButton = { TextButton({ onAdd(); onClose() }) { Text("Add") } }, dismissButton = { TextButton(onClose) { Text("Not now") } })

@Composable
internal fun Section(title: String, hint: String?) {
    Spacer(Modifier.height(26.dp))
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
        if (hint != null) Text(hint, Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Spacer(Modifier.height(8.dp))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun People(people: List<String>, chosen: List<String>, max: Int, everyone: Boolean = false, onChange: (List<String>) -> Unit) {
    var adding by rememberSaveable { mutableStateOf(false) }
    val all = (people + chosen).distinct()
    val focus = LocalFocusManager.current
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        all.forEach { n ->
            val on = n in chosen
            FilterChip(on, { focus.clearFocus(); onChange(if (on) chosen - n else if (max == 1) listOf(n) else chosen + n) }, { Text(n, Modifier.padding(vertical = 9.dp), style = MaterialTheme.typography.labelLarge) },
                enabled = on || max == 1 || chosen.size < max, shape = CircleShape, border = null,
                leadingIcon = if (on) {{ Icon(Icons.Default.Check, null, Modifier.size(18.dp)) }} else null,
                colors = FilterChipDefaults.filterChipColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest, selectedContainerColor = MaterialTheme.colorScheme.primary, selectedLabelColor = MaterialTheme.colorScheme.onPrimary, selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimary, disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
        }
        if (everyone && all.size in 2..max) TextButton({ onChange(if (chosen.size == all.size) emptyList() else all) }) { Text(if (chosen.size == all.size) "Clear" else "Everyone") }
        if (chosen.size < max) TextButton({ adding = true }) { Text(if (all.isEmpty()) "Add a name" else "Someone else") }
    }
    if (adding) {
        var name by rememberSaveable { mutableStateOf("") }
        AlertDialog({ adding = false }, confirmButton = { TextButton({ val n = name.trim(); if (n !in chosen) onChange(if (max == 1) listOf(n) else chosen + n); adding = false }, enabled = name.isNotBlank()) { Text("Add") } },
            dismissButton = { TextButton({ adding = false }) { Text("Cancel") } }, title = { Text("Add someone") }, text = {
                Column { Field("Name", name, { name = it }); Spacer(Modifier.height(8.dp)); Text("If your sheet keeps a list of people, add them there too.", style = MaterialTheme.typography.bodyMedium) } })
    }
}

// ----- Columns -----

@Composable
private fun Columns(vm: TallyViewModel) {
    val s = vm.ui.schema ?: return
    LazyColumn(Modifier.fillMaxSize().insideEdges(), contentPadding = PaddingValues(20.dp, 0.dp, 20.dp, 24.dp)) {
        item {
            Row(Modifier.offset(x = (-12).dp)) { BackButton { vm.go(Screen.HOME) } }
            Text("Match columns", style = MaterialTheme.typography.headlineLarge)
            Text("Tally guessed what each column in ${vm.ui.tab} is for. Change any it got wrong.", Modifier.padding(top = 8.dp, bottom = 18.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(s.columns, key = { it.index }) { c ->
            var open by remember { mutableStateOf(false) }
            val locked = c.role == Role.CALCULATED
            Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).clickable(!locked, onClickLabel = "Change") { open = true }.padding(4.dp, 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(columnLetters(c.index), Modifier.width(38.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(c.header, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Box {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(c.role.label, style = MaterialTheme.typography.bodyMedium, color = if (locked) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary)
                        if (!locked) Icon(Icons.Default.ArrowDropDown, null, tint = MaterialTheme.colorScheme.primary)
                    }
                    DropdownMenu(open, { open = false }, shape = MaterialTheme.shapes.medium) {
                        Role.entries.filter { it != Role.CALCULATED }.forEach { r -> DropdownMenuItem({ Text(r.label) }, { open = false; vm.setRole(c, r) }, trailingIcon = { if (r == c.role) Icon(Icons.Default.Check, "Selected") }) }
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

// ----- Pieces -----

@Composable
internal fun BackButton(onClick: () -> Unit) = IconButton(onClick) { Icon(Icons.AutoMirrored.Default.ArrowBack, "Back") }

@Composable
internal fun BigButton(text: String, modifier: Modifier = Modifier.fillMaxWidth(), icon: Painter? = null, enabled: Boolean = true, onClick: () -> Unit) =
    Button(onClick, modifier.height(60.dp), enabled, shape = MaterialTheme.shapes.large) {
        if (icon != null) { Icon(icon, null); Spacer(Modifier.width(12.dp)) }
        Text(text, style = MaterialTheme.typography.titleMedium)
    }

@Composable
private fun SquareButton(icon: Painter, label: String, enabled: Boolean, onClick: () -> Unit) =
    FilledTonalIconButton(onClick, Modifier.size(60.dp), enabled, shape = MaterialTheme.shapes.large, colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest, contentColor = MaterialTheme.colorScheme.onSurface)) { Icon(icon, label) }

@Composable
private fun BareField(value: String, onChange: (String) -> Unit, hint: String, style: TextStyle, label: String = hint, keyboard: KeyboardOptions) {
    val focus = LocalFocusManager.current
    BasicTextField(value, onChange, Modifier.fillMaxWidth().semantics { contentDescription = label }, textStyle = style.copy(color = MaterialTheme.colorScheme.onSurface), singleLine = true,
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary), keyboardOptions = keyboard, keyboardActions = KeyboardActions { focus.clearFocus() },
        decorationBox = { inner -> Box { if (value.isEmpty()) Text(hint, style = style, color = MaterialTheme.colorScheme.outline); inner() } })
}

@Composable
internal fun Field(label: String, value: String, onChange: (String) -> Unit, type: KeyboardType = KeyboardType.Text, hint: String? = null, trailing: @Composable (() -> Unit)? = null) =
    TextField(value, onChange, Modifier.fillMaxWidth(), label = { Text(label) }, placeholder = hint?.let { { Text(it) } }, singleLine = true, shape = MaterialTheme.shapes.medium, trailingIcon = trailing,
        keyboardOptions = KeyboardOptions(keyboardType = type, imeAction = ImeAction.Done, capitalization = if (type == KeyboardType.Text) KeyboardCapitalization.Sentences else KeyboardCapitalization.None),
        colors = TextFieldDefaults.colors(focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest, unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
            focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent, unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent))

@Composable
private fun OptionField(label: String, value: String, options: List<String>, free: Boolean, onChange: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Field(label, value, { if (free) onChange(it) }, trailing = { IconButton({ open = true }) { Icon(Icons.Default.ArrowDropDown, "Choose $label") } })
        if (!free) Box(Modifier.matchParentSize().clip(MaterialTheme.shapes.medium).clickable(onClickLabel = "Choose $label") { open = true })
        DropdownMenu(open, { open = false }, shape = MaterialTheme.shapes.medium) { options.forEach { o -> DropdownMenuItem({ Text(o) }, { open = false; onChange(o) }) } }
    }
}

@Composable
internal fun Pill(text: String, onClick: () -> Unit) = Surface(onClick, shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh) { Text(text, Modifier.padding(horizontal = 16.dp, vertical = 9.dp), style = MaterialTheme.typography.labelLarge) }

@Composable
private fun OptionPill(value: String, hint: String, options: List<String>, onChange: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Pill(value.ifEmpty { hint }) { open = true }
        DropdownMenu(open, { open = false }, shape = MaterialTheme.shapes.medium) { options.forEach { o -> DropdownMenuItem({ Text(o) }, { open = false; onChange(o) }) } }
    }
}
