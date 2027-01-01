package app.tally.receipts.data

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import app.tally.receipts.core.*
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationRequest.ResourceParameter
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.lang.ref.SoftReference
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Somewhere a spreadsheet lives. */
interface SheetSource {
    suspend fun title(): String
    suspend fun tabs(): List<String>
    /** Always read afresh. */
    suspend fun grid(tab: String): Grid
    /** The tabs and one tab's contents together. */
    suspend fun load(tab: String): Pair<List<String>, Grid>
    /** Several tabs at once. One that can't be read is null. */
    suspend fun grids(tabs: List<String>): List<Grid?>
    /** Just the top of each tab, enough to choose between them. */
    suspend fun previews(tabs: List<String>): List<Grid?>
    /** Cells exactly as stored, to hand back to [write] when undoing. */
    suspend fun raw(tab: String, row: Int, columns: Set<Int>): Map<Int, Value>
    /** [carry] copies formulas down from the row above, which only a new entry needs. */
    suspend fun write(tab: String, row: Int, values: Map<Int, Value>, carry: Boolean = true)
    /** Puts new headings in empty cells of a header row, styled like the heading in column [like]. */
    suspend fun addHeadings(tab: String, row: Int, headings: Map<Int, Value>, like: Int)
}

/** A message that is safe and useful to show as is. */
open class UserError(message: String) : Exception(message)
/** Tally has no access to this Google Sheet until the user picks it in Google's file picker. */
class NeedsPick(val id: String) : UserError("Tally now asks for one Google Sheet at a time. Choose this sheet again to keep using it.")
class NeedsConsent(val intent: PendingIntent) : Exception()

/**
 * An .xlsx or .csv picked with Android's file picker, so it can live in Google Drive, OneDrive,
 * Dropbox or on the phone. No account setup is needed: the picker grants access to that one file.
 */
class FileSource(private val context: Context, private val uri: Uri) : SheetSource {
    private val resolver = context.contentResolver

    override suspend fun title(): String = withContext(Dispatchers.IO) {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "Spreadsheet"
    }

    private fun bytes(): ByteArray {
        if (resolver.getType(uri) == "application/vnd.google-apps.spreadsheet")
            throw UserError("That's a Google Sheet, not a file. Go back and tap \"Choose a Google Sheet\" instead.")
        try {
            return resolver.openInputStream(uri)?.use { it.readBytes() } ?: throw IOException()
        } catch (e: SecurityException) { throw UserError("Access to this file has expired. Choose it again.")
        } catch (e: IOException) { throw UserError("Couldn't open the file. Check your connection, or choose it again.") }
    }

    /** The file as last read. Dropped when memory runs short. */
    private class Book(val digest: ByteArray, val xlsx: Xlsx?, val csv: Csv?) {
        val tabs get() = xlsx?.sheetNames ?: listOf("Sheet")
        private val only by lazy { csv!!.grid("Sheet") }
        fun grid(tab: String) = when {
            xlsx == null -> only
            tab in xlsx.sheetNames -> xlsx.grid(tab)
            else -> throw UserError("The tab \"$tab\" is no longer in this file.")
        }
        fun preview(tab: String) = xlsx?.preview(tab) ?: grid(tab)
    }
    @Volatile private var last = SoftReference<Book>(null)

    /** Reads the file every time, but only works through the contents again when they have changed. */
    private fun book(b: ByteArray = bytes()): Book {
        val digest = MessageDigest.getInstance("SHA-256").digest(b)
        last.get()?.let { if (it.digest.contentEquals(digest)) return it }
        if (b.size > 4 && b[0] == 0xD0.toByte()) throw UserError("Old .xls files can't be edited. Save it as .xlsx first.")
        return (if (isXlsx(b)) Book(digest, open(b), null) else Book(digest, null, Csv(b.decodeToString()))).also { last = SoftReference(it) }
    }

    private fun isXlsx(b: ByteArray) = b.size > 4 && b[0] == 'P'.code.toByte() && b[1] == 'K'.code.toByte()
    private fun open(b: ByteArray) = try { Xlsx.open(b) } catch (e: IllegalArgumentException) { throw UserError(e.message ?: "Couldn't read this spreadsheet.") }

    override suspend fun tabs() = withContext(Dispatchers.IO) { book().tabs }
    override suspend fun grid(tab: String) = withContext(Dispatchers.IO) { book().grid(tab) }
    override suspend fun load(tab: String) = withContext(Dispatchers.IO) { book().let { it.tabs to it.grid(tab) } }
    override suspend fun grids(tabs: List<String>) = each(tabs) { it::grid }
    override suspend fun previews(tabs: List<String>) = each(tabs) { it::preview }

    private suspend fun each(tabs: List<String>, how: (Book) -> (String) -> Grid): List<Grid?> {
        val read = how(withContext(Dispatchers.IO) { book() })
        return coroutineScope { tabs.map { t -> async(Dispatchers.Default) { try { read(t) } catch (e: UserError) { throw e } catch (e: Exception) { null } } }.awaitAll() }
    }

    override suspend fun raw(tab: String, row: Int, columns: Set<Int>) = withContext(Dispatchers.IO) { book().let { it.xlsx?.raw(tab, row, columns) ?: it.csv!!.raw(row, columns) } }

    override suspend fun write(tab: String, row: Int, values: Map<Int, Value>, carry: Boolean) = save(tab, row, values, carry, null)
    override suspend fun addHeadings(tab: String, row: Int, headings: Map<Int, Value>, like: Int) = save(tab, row, headings, false, like)

    private suspend fun save(tab: String, row: Int, values: Map<Int, Value>, carry: Boolean, like: Int?) = withContext(Dispatchers.IO) {
        val before = bytes()
        val old = book(before)
        val after = old.xlsx?.write(tab, row, values, carry, like) ?: old.csv!!.write(row, values).encodeToByteArray()
        book(after).grid(tab) // must read back cleanly before it replaces the original
        if (uri.scheme != "file") context.filesDir.resolve("last-backup").writeBytes(before) // the demo has nothing worth keeping
        try {
            resolver.openOutputStream(uri, "wt")?.use { it.write(after) } ?: throw IOException()
        } catch (e: SecurityException) { throw UserError("This file is read-only. Choose a copy you can edit.")
        } catch (e: UnsupportedOperationException) { throw UserError("This file is read-only. Choose a copy you can edit.")
        } catch (e: IOException) { throw UserError("Couldn't save to the file. Check your connection and try again.") }
    }
}

/** A made-up spreadsheet for trying Tally without an account. It's a private copy, so edits stay on the phone. */
class DemoSource(context: Context) : SheetSource by FileSource(context, Uri.fromFile(file(context))) {
    override suspend fun title() = "Tally demo"

    companion object {
        const val STORED = "demo"
        private fun file(context: Context) = context.filesDir.resolve("demo.xlsx").also { if (!it.exists()) copy(context, it) }
        private fun copy(context: Context, to: File) = context.assets.open("demo.xlsx").use { from -> to.outputStream().use { from.copyTo(it) } }
        fun reset(context: Context) = copy(context, context.filesDir.resolve("demo.xlsx"))
    }
}

/** A short-lived pass for one Google permission. Throws [NeedsConsent] when the user has to approve it first. */
suspend fun googleToken(context: Context, scope: String): String =
    authorize(context, scope).accessToken ?: throw UserError("Google sign-in didn't finish. Try again.")

private suspend fun authorize(context: Context, scope: String, more: AuthorizationRequest.Builder.() -> Unit = {}): AuthorizationResult = suspendCancellableCoroutine { k ->
    // Each permission is asked for by itself, so an older and wider one is never picked up along with it.
    val request = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(scope))).setOptOutIncludingGrantedScopes(true).apply(more).build()
    Identity.getAuthorizationClient(context).authorize(request)
        .addOnSuccessListener { r ->
            val pending = r.pendingIntent
            if (r.hasResolution() && pending != null) k.resumeWithException(NeedsConsent(pending)) else k.resume(r)
        }
        .addOnFailureListener { e ->
            k.resumeWithException(UserError(
                if (e is ApiException && e.statusCode in setOf(8, 10)) "Google access isn't set up for this build of the app yet. See \"Google Sheets\" in the README."
                else "Couldn't sign in to Google. Check your connection and try again."))
        }
}

/**
 * Google's own file picker. Choosing a sheet there is what gives Tally access to it, and to nothing else in Drive.
 * It opens through [NeedsConsent]. [only] narrows it to one sheet that was opened before.
 */
object GooglePicker {
    /** Covers only files the user picks for Tally. */
    const val SCOPE = "https://www.googleapis.com/auth/drive.file"

    suspend fun open(context: Context, only: String?): String? = picked(authorize(context, SCOPE) {
        setPrompt(AuthorizationRequest.Prompt.CONSENT) // otherwise the picker is skipped once any sheet has been chosen
        addResourceParameter(ResourceParameter.PICKER_OAUTH_TRIGGER, "true")
        addResourceParameter(ResourceParameter.PICKER_MIMETYPES, "application/vnd.google-apps.spreadsheet")
        if (only != null) addResourceParameter(ResourceParameter.PICKER_FILE_IDS, only)
    })

    /** The sheet chosen, or null if [data] didn't come from the picker or nothing was chosen. */
    fun picked(context: Context, data: Intent?): String? =
        try { data?.let { picked(Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(it)) } } catch (e: ApiException) { null }

    /** True when Google refused, rather than the user simply backing out. */
    fun failed(context: Context, data: Intent?): Boolean {
        if (data == null) return false
        return try { Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(data); false
        } catch (e: ApiException) { android.util.Log.w("Tally", "Google's file picker closed with status ${e.statusCode}"); e.statusCode != CommonStatusCodes.CANCELED }
    }

    private fun picked(result: AuthorizationResult) = result.tokenResponseParams?.getString("picked_file_ids")?.let(::firstId)
    /** Ids arrive separated by commas. */
    fun firstId(ids: String) = ids.split(',', ' ').map { it.trim() }.firstOrNull { it.matches(Regex("[A-Za-z0-9_-]{20,}")) }
}

/** A native Google Sheet the user picked, edited through the Sheets API as the signed-in user. */
class GoogleSheetSource(private val context: Context, private val id: String) : SheetSource {
    private var meta: JSONObject? = null

    private suspend fun call(path: String, body: JSONObject? = null): JSONObject {
        val token = try { googleToken(context, GooglePicker.SCOPE) } catch (e: NeedsConsent) { throw NeedsPick(id) }
        return withContext(Dispatchers.IO) {
            val c = URL("https://sheets.googleapis.com/v4/spreadsheets/$id$path").openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 15_000; c.readTimeout = 30_000
                c.setRequestProperty("Authorization", "Bearer $token")
                c.setRequestProperty("User-Agent", "Tally (gzip)") // Google only compresses replies when this says so too
                if (body != null) { c.requestMethod = "POST"; c.doOutput = true; c.setRequestProperty("Content-Type", "application/json"); c.outputStream.use { it.write(body.toString().encodeToByteArray()) } }
                when (val code = c.responseCode) {
                    in 200..299 -> JSONObject(c.inputStream.use { it.readBytes() }.decodeToString())
                    // Reading fails like this when the sheet hasn't been picked, or is no longer shared with this account.
                    403, 404 -> throw if (body == null) NeedsPick(id) else UserError("Your Google account can't edit this sheet. Ask its owner for edit access.")
                    401 -> throw UserError("Google sign-in didn't finish. Try again.")
                    429 -> throw UserError("Google is busy right now. Wait a minute and try again.")
                    else -> throw UserError("Google Sheets had a problem (error $code). Try again.")
                }
            } catch (e: IOException) { throw UserError("Couldn't reach Google Sheets. Check your connection.")
            } finally { c.disconnect() }
        }
    }
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun quoted(tab: String) = "'" + tab.replace("'", "''") + "'"

    private suspend fun meta(fresh: Boolean = false) = meta?.takeIf { !fresh } ?: call("?fields=" + enc("properties.title,sheets.properties(sheetId,title,hidden,gridProperties)")).also { meta = it }
    private suspend fun props(tab: String) = meta().getJSONArray("sheets").objects().map { it.getJSONObject("properties") }.firstOrNull { it.getString("title") == tab }
        ?: throw UserError("The tab \"$tab\" is no longer in this sheet.")

    override suspend fun title(): String = meta().getJSONObject("properties").getString("title")
    override suspend fun tabs() = tabs(meta())
    private fun tabs(meta: JSONObject) = meta.getJSONArray("sheets").objects().map { it.getJSONObject("properties") }.filter { !it.optBoolean("hidden") && it.has("gridProperties") }.map { it.getString("title") }

    override suspend fun grid(tab: String) = parse(tab, fetch(listOf(quoted(tab))).first())

    override suspend fun load(tab: String) = coroutineScope {
        val about = async { meta(fresh = true) }; val grid = async { grid(tab) }
        tabs(about.await()) to grid.await()
    }

    override suspend fun grids(tabs: List<String>): List<Grid?> = coroutineScope {
        val few = Semaphore(3) // kind to the phone's memory and Google's limits
        tabs.map { t -> async { few.withPermit { try { grid(t) } catch (e: org.json.JSONException) { null } } } }.awaitAll()
    }

    override suspend fun previews(tabs: List<String>): List<Grid?> {
        if (tabs.isEmpty()) return emptyList()
        val found = fetch(tabs.map { t -> "${quoted(t)}!1:${minOf(PREVIEW_ROWS, rowCount(props(t)))}" }).associateBy { it.getJSONObject("properties").getString("title") }
        return tabs.map { t -> found[t]?.let { parse(t, it) } }
    }

    private fun rowCount(props: JSONObject) = props.getJSONObject("gridProperties").getInt("rowCount")

    private suspend fun fetch(ranges: List<String>): List<JSONObject> {
        val fields = "sheets(properties.title,merges,data(rowData(values(userEnteredValue.formulaValue,effectiveValue.numberValue,formattedValue,effectiveFormat.numberFormat.type,dataValidation.condition))))"
        return call("?" + ranges.joinToString("") { "ranges=${enc(it)}&" } + "fields=${enc(fields)}").getJSONArray("sheets").objects()
    }

    private suspend fun parse(tab: String, sheet: JSONObject): Grid = withContext(Dispatchers.Default) {
        val rules = linkedMapOf<String, Pair<JSONObject, MutableList<Area>>>()
        val rows = sheet.optJSONArray("data")?.optJSONObject(0)?.optJSONArray("rowData").objects().mapIndexed { r, row ->
            row.optJSONArray("values").objects().mapIndexed { c, v ->
                v.optJSONObject("dataValidation")?.optJSONObject("condition")?.let { cond ->
                    val areas = rules.getOrPut("$c$cond") { cond to mutableListOf() }.second
                    val last = areas.lastOrNull()
                    if (last != null && last.row1 == r - 1) areas[areas.lastIndex] = last.copy(row1 = r) else areas += Area(r, c, r, c)
                }
                val n = v.optJSONObject("effectiveValue")?.takeIf { it.has("numberValue") }?.getDouble("numberValue")
                val type = v.optJSONObject("effectiveFormat")?.optJSONObject("numberFormat")?.optString("type")
                val isDate = n != null && (type == "DATE" || type == "DATE_TIME")
                Cell(if (isDate) Dates.fromSerial(n).toString() else v.optString("formattedValue"), n, v.optJSONObject("userEnteredValue")?.has("formulaValue") == true, isDate)
            }
        }
        val validations = rules.values.mapNotNull { (cond, areas) ->
            val given = cond.optJSONArray("values").objects().map { it.optString("userEnteredValue") }
            val options = when (cond.optString("type")) {
                "ONE_OF_LIST" -> given
                "ONE_OF_RANGE" -> range(given.first().removePrefix("="), tab)
                else -> emptyList()
            }.filter { it.isNotBlank() }.distinct()
            options.takeIf { it.isNotEmpty() }?.let { Validation(areas, it) }
        }
        val merges = sheet.optJSONArray("merges").objects().map { Area(it.optInt("startRowIndex"), it.optInt("startColumnIndex"), it.getInt("endRowIndex") - 1, it.getInt("endColumnIndex") - 1) }
        Grid(tab, rows, merges, validations)
    }

    private val ranges = ConcurrentHashMap<String, List<String>>()
    private suspend fun range(ref: String, tab: String): List<String> {
        val full = if ('!' in ref) ref else "${quoted(tab)}!$ref"
        return ranges[full] ?: run {
            call("/values/${enc(full).replace("+", "%20")}").optJSONArray("values").let { a -> (0 until (a?.length() ?: 0)).flatMap { i -> a!!.getJSONArray(i).let { r -> (0 until r.length()).map { r.getString(it).trim() } } } }
        }.also { ranges[full] = it }
    }

    override suspend fun raw(tab: String, row: Int, columns: Set<Int>): Map<Int, Value> {
        val range = "${quoted(tab)}!A${row + 1}:${columnLetters(columns.maxOrNull() ?: 0)}${row + 1}"
        val sheet = call("?ranges=${enc(range)}&fields=${enc("sheets(data(rowData(values(userEnteredValue,userEnteredFormat.numberFormat))))")}").getJSONArray("sheets").getJSONObject(0)
        val cells = sheet.optJSONArray("data")?.optJSONObject(0)?.optJSONArray("rowData").objects().firstOrNull()?.optJSONArray("values").objects()
        return columns.associateWith { Value.Raw((cells.getOrNull(it) ?: JSONObject()).toString()) }
    }

    override suspend fun addHeadings(tab: String, row: Int, headings: Map<Int, Value>, like: Int) {
        meta = null
        val p = props(tab); val sheetId = p.getInt("sheetId"); val requests = JSONArray()
        val have = p.getJSONObject("gridProperties").getInt("columnCount"); val need = headings.keys.max() + 1
        if (need > have) requests.put(JSONObject().put("appendDimension", JSONObject().put("sheetId", sheetId).put("dimension", "COLUMNS").put("length", need - have)))
        headings.forEach { (c, v) ->
            fun at(col: Int) = JSONObject().put("sheetId", sheetId).put("startRowIndex", row).put("endRowIndex", row + 1).put("startColumnIndex", col).put("endColumnIndex", col + 1)
            requests.put(JSONObject().put("copyPaste", JSONObject().put("source", at(like)).put("destination", at(c)).put("pasteType", "PASTE_FORMAT")))
            requests.put(JSONObject().put("updateCells", JSONObject().put("rows", JSONArray().put(JSONObject().put("values", JSONArray().put(JSONObject().put("userEnteredValue", JSONObject().put("stringValue", (v as Value.Text).text))))))
                .put("fields", "userEnteredValue").put("start", JSONObject().put("sheetId", sheetId).put("rowIndex", row).put("columnIndex", c))))
        }
        call(":batchUpdate", JSONObject().put("requests", requests)); meta = null
    }

    override suspend fun write(tab: String, row: Int, values: Map<Int, Value>, carry: Boolean) {
        meta = null
        val p = props(tab); val sheetId = p.getInt("sheetId")
        val requests = JSONArray()
        val have = rowCount(p)
        if (row >= have) requests.put(JSONObject().put("appendDimension", JSONObject().put("sheetId", sheetId).put("dimension", "ROWS").put("length", row - have + 20)))
        values.forEach { (col, v) ->
            val cell = if (v is Value.Raw) JSONObject(v.data) else JSONObject(); var fields = "userEnteredValue"
            when (v) {
                is Value.Clear -> Unit
                is Value.Raw -> fields += ",userEnteredFormat.numberFormat"
                // Typed values: receipt text can never be interpreted as a formula.
                is Value.Text -> cell.put("userEnteredValue", JSONObject().put("stringValue", v.text))
                is Value.Flag -> cell.put("userEnteredValue", JSONObject().put("boolValue", v.on))
                is Value.Number -> cell.put("userEnteredValue", JSONObject().put("numberValue", v.number))
                is Value.Date -> {
                    cell.put("userEnteredValue", JSONObject().put("numberValue", Dates.toSerial(v.date)))
                    if (!v.styled) {
                        cell.put("userEnteredFormat", JSONObject().put("numberFormat", JSONObject().put("type", "DATE").put("pattern", "yyyy-mm-dd")))
                        fields += ",userEnteredFormat.numberFormat"
                    }
                }
            }
            requests.put(JSONObject().put("updateCells", JSONObject()
                .put("rows", JSONArray().put(JSONObject().put("values", JSONArray().put(cell))))
                .put("fields", fields).put("start", JSONObject().put("sheetId", sheetId).put("rowIndex", row).put("columnIndex", col))))
        }
        // Carry formulas down if the sheet doesn't already have them on this row.
        if (carry && values.values.any { it !is Value.Clear } && row in 1..have) {
            val g = parse(tab, fetch(listOf("${quoted(tab)}!$row:${minOf(row + 1, have)}")).first()) // only the row above and this one
            (0 until g.width).filter { c -> c !in values && g.cell(0, c).isFormula && g.cell(1, c).let { it.isBlank && !it.isFormula } }.forEach { c ->
                fun at(r: Int) = JSONObject().put("sheetId", sheetId).put("startRowIndex", r).put("endRowIndex", r + 1).put("startColumnIndex", c).put("endColumnIndex", c + 1)
                requests.put(JSONObject().put("copyPaste", JSONObject().put("source", at(row - 1)).put("destination", at(row)).put("pasteType", "PASTE_FORMULA")))
            }
        }
        call(":batchUpdate", JSONObject().put("requests", requests))
    }

    companion object {
        /** Further down than columns are worked out from. */
        private const val PREVIEW_ROWS = 320
    }
}

private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).map { optJSONObject(it) ?: JSONObject() }
