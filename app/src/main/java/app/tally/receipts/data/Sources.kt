package app.tally.receipts.data

import android.app.PendingIntent
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import app.tally.receipts.core.*
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Somewhere a spreadsheet lives. */
interface SheetSource {
    suspend fun title(): String
    suspend fun tabs(): List<String>
    suspend fun grid(tab: String): Grid
    /** Cells exactly as stored, to hand back to [write] when undoing. */
    suspend fun raw(tab: String, row: Int, columns: Set<Int>): Map<Int, Value>
    /** [carry] copies formulas down from the row above, which only a new entry needs. */
    suspend fun write(tab: String, row: Int, values: Map<Int, Value>, carry: Boolean = true)
}

/** A message that is safe and useful to show as is. */
class UserError(message: String) : Exception(message)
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
            throw UserError("That's a Google Sheet, not a file. Go back and choose \"Paste a Google Sheets link\" instead.")
        try {
            return resolver.openInputStream(uri)?.use { it.readBytes() } ?: throw IOException()
        } catch (e: SecurityException) { throw UserError("Access to this file has expired. Choose it again.")
        } catch (e: IOException) { throw UserError("Couldn't open the file. Check your connection, or choose it again.") }
    }
    private fun isXlsx(b: ByteArray) = b.size > 4 && b[0] == 'P'.code.toByte() && b[1] == 'K'.code.toByte()
    private fun open(b: ByteArray) = try { Xlsx.open(b) } catch (e: IllegalArgumentException) { throw UserError(e.message ?: "Couldn't read this spreadsheet.") }

    override suspend fun tabs() = withContext(Dispatchers.IO) { bytes().let { if (isXlsx(it)) open(it).sheetNames else listOf("Sheet") } }

    override suspend fun grid(tab: String) = withContext(Dispatchers.IO) {
        val b = bytes()
        when {
            isXlsx(b) -> open(b).let { x -> if (tab in x.sheetNames) x.grid(tab) else throw UserError("The tab \"$tab\" is no longer in this file.") }
            b.size > 4 && b[0] == 0xD0.toByte() -> throw UserError("Old .xls files can't be edited. Save it as .xlsx first.")
            else -> Csv(b.decodeToString()).grid("Sheet")
        }
    }

    override suspend fun raw(tab: String, row: Int, columns: Set<Int>) = withContext(Dispatchers.IO) {
        bytes().let { if (isXlsx(it)) open(it).raw(tab, row, columns) else Csv(it.decodeToString()).raw(row, columns) }
    }

    override suspend fun write(tab: String, row: Int, values: Map<Int, Value>, carry: Boolean) = withContext(Dispatchers.IO) {
        val before = bytes()
        val after = if (isXlsx(before)) open(before).write(tab, row, values, carry) else Csv(before.decodeToString()).write(row, values).encodeToByteArray()
        if (isXlsx(after)) open(after).grid(tab) // must read back cleanly before it replaces the original
        context.filesDir.resolve("last-backup").writeBytes(before)
        try {
            resolver.openOutputStream(uri, "wt")?.use { it.write(after) } ?: throw IOException()
        } catch (e: SecurityException) { throw UserError("This file is read-only. Choose a copy you can edit.")
        } catch (e: UnsupportedOperationException) { throw UserError("This file is read-only. Choose a copy you can edit.")
        } catch (e: IOException) { throw UserError("Couldn't save to the file. Check your connection and try again.") }
    }
}

/** A short-lived pass for one Google permission. Throws [NeedsConsent] when the user has to approve it first. */
suspend fun googleToken(context: Context, scope: String): String = suspendCancellableCoroutine { k ->
    val request = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(scope))).build()
    Identity.getAuthorizationClient(context).authorize(request)
        .addOnSuccessListener { r ->
            val pending = r.pendingIntent
            when {
                r.hasResolution() && pending != null -> k.resumeWithException(NeedsConsent(pending))
                r.accessToken != null -> k.resume(r.accessToken!!)
                else -> k.resumeWithException(UserError("Google sign-in didn't finish. Try again."))
            }
        }
        .addOnFailureListener { e ->
            k.resumeWithException(UserError(
                if (e is ApiException && e.statusCode in setOf(8, 10)) "Google access isn't set up for this build of the app yet. See \"Google Sheets links\" in the README."
                else "Couldn't sign in to Google. Check your connection and try again."))
        }
}

/** A native Google Sheet, edited through the Sheets API as the signed-in user. */
class GoogleSheetSource(private val context: Context, private val id: String) : SheetSource {
    private var meta: JSONObject? = null

    private suspend fun call(path: String, body: JSONObject? = null): JSONObject {
        val token = googleToken(context, "https://www.googleapis.com/auth/spreadsheets")
        return withContext(Dispatchers.IO) {
            val c = URL("https://sheets.googleapis.com/v4/spreadsheets/$id$path").openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 15_000; c.readTimeout = 30_000
                c.setRequestProperty("Authorization", "Bearer $token")
                if (body != null) { c.requestMethod = "POST"; c.doOutput = true; c.setRequestProperty("Content-Type", "application/json"); c.outputStream.use { it.write(body.toString().encodeToByteArray()) } }
                when (val code = c.responseCode) {
                    in 200..299 -> JSONObject(c.inputStream.use { it.readBytes() }.decodeToString())
                    401, 403 -> throw UserError("Your Google account can't edit this sheet. Ask its owner for edit access.")
                    404 -> throw UserError("That sheet doesn't exist, or your account can't see it.")
                    429 -> throw UserError("Google is busy right now. Wait a minute and try again.")
                    else -> throw UserError("Google Sheets had a problem (error $code). Try again.")
                }
            } catch (e: IOException) { throw UserError("Couldn't reach Google Sheets. Check your connection.")
            } finally { c.disconnect() }
        }
    }
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun quoted(tab: String) = "'" + tab.replace("'", "''") + "'"

    private suspend fun meta() = meta ?: call("?fields=" + enc("properties.title,sheets.properties(sheetId,title,hidden,gridProperties)")).also { meta = it }
    private suspend fun props(tab: String) = meta().getJSONArray("sheets").objects().map { it.getJSONObject("properties") }.firstOrNull { it.getString("title") == tab }
        ?: throw UserError("The tab \"$tab\" is no longer in this sheet.")

    override suspend fun title(): String = meta().getJSONObject("properties").getString("title")
    override suspend fun tabs() = meta().getJSONArray("sheets").objects().map { it.getJSONObject("properties") }.filter { !it.optBoolean("hidden") && it.has("gridProperties") }.map { it.getString("title") }

    override suspend fun grid(tab: String): Grid {
        val fields = "sheets(merges,data(rowData(values(userEnteredValue,effectiveValue,formattedValue,effectiveFormat.numberFormat.type,dataValidation.condition))))"
        val sheet = call("?ranges=${enc(quoted(tab))}&fields=${enc(fields)}").getJSONArray("sheets").getJSONObject(0)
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
        return Grid(tab, rows, merges, validations)
    }

    private val ranges = mutableMapOf<String, List<String>>()
    private suspend fun range(ref: String, tab: String): List<String> {
        val full = if ('!' in ref) ref else "${quoted(tab)}!$ref"
        return ranges.getOrPut(full) {
            call("/values/${enc(full).replace("+", "%20")}").optJSONArray("values").let { a -> (0 until (a?.length() ?: 0)).flatMap { i -> a!!.getJSONArray(i).let { r -> (0 until r.length()).map { r.getString(it).trim() } } } }
        }
    }

    override suspend fun raw(tab: String, row: Int, columns: Set<Int>): Map<Int, Value> {
        val range = "${quoted(tab)}!A${row + 1}:${columnLetters(columns.maxOrNull() ?: 0)}${row + 1}"
        val sheet = call("?ranges=${enc(range)}&fields=${enc("sheets(data(rowData(values(userEnteredValue,userEnteredFormat.numberFormat))))")}").getJSONArray("sheets").getJSONObject(0)
        val cells = sheet.optJSONArray("data")?.optJSONObject(0)?.optJSONArray("rowData").objects().firstOrNull()?.optJSONArray("values").objects()
        return columns.associateWith { Value.Raw((cells.getOrNull(it) ?: JSONObject()).toString()) }
    }

    override suspend fun write(tab: String, row: Int, values: Map<Int, Value>, carry: Boolean) {
        meta = null
        val p = props(tab); val sheetId = p.getInt("sheetId")
        val requests = JSONArray()
        val have = p.getJSONObject("gridProperties").getInt("rowCount")
        if (row >= have) requests.put(JSONObject().put("appendDimension", JSONObject().put("sheetId", sheetId).put("dimension", "ROWS").put("length", row - have + 20)))
        values.forEach { (col, v) ->
            val cell = if (v is Value.Raw) JSONObject(v.data) else JSONObject(); var fields = "userEnteredValue"
            when (v) {
                is Value.Clear -> Unit
                is Value.Raw -> fields += ",userEnteredFormat.numberFormat"
                // Typed values: receipt text can never be interpreted as a formula.
                is Value.Text -> cell.put("userEnteredValue", JSONObject().put("stringValue", v.text))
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
        if (carry && values.values.any { it !is Value.Clear } && row > 0) {
            val g = grid(tab)
            (0 until g.width).filter { c -> c !in values && g.cell(row - 1, c).isFormula && g.cell(row, c).let { it.isBlank && !it.isFormula } }.forEach { c ->
                fun at(r: Int) = JSONObject().put("sheetId", sheetId).put("startRowIndex", r).put("endRowIndex", r + 1).put("startColumnIndex", c).put("endColumnIndex", c + 1)
                requests.put(JSONObject().put("copyPaste", JSONObject().put("source", at(row - 1)).put("destination", at(row)).put("pasteType", "PASTE_FORMULA")))
            }
        }
        call(":batchUpdate", JSONObject().put("requests", requests))
    }

    companion object {
        fun idFrom(link: String) = Regex("/spreadsheets/(?:u/\\d+/)?d/([A-Za-z0-9_-]{20,})").find(link)?.groupValues?.get(1)
    }
}

private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).map { optJSONObject(it) ?: JSONObject() }
