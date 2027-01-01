package app.tally.receipts.data

import android.content.Context
import androidx.work.*
import app.tally.receipts.core.Reminder
import app.tally.receipts.core.Reminders
import app.tally.receipts.niceDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.concurrent.TimeUnit

/** Sends from the user's own Gmail. The permission only allows sending, not reading. */
object Mail {
    private const val SEND = "https://www.googleapis.com/auth/gmail.send"
    private val sending = Mutex()

    suspend fun token(context: Context) = googleToken(context, SEND)

    private suspend fun send(token: String, r: Reminder) = withContext(Dispatchers.IO) {
        val c = URL("https://gmail.googleapis.com/gmail/v1/users/me/messages/send").openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000; c.readTimeout = 30_000; c.requestMethod = "POST"; c.doOutput = true
            c.setRequestProperty("Authorization", "Bearer $token"); c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(JSONObject().put("raw", Reminders.encode(r)).toString().encodeToByteArray()) }
            when (val code = c.responseCode) {
                in 200..299 -> Unit
                401, 403 -> throw UserError("Google didn't allow Tally to send from your Gmail.")
                429 -> throw UserError("Gmail's sending limit has been reached. Try again tomorrow.")
                else -> throw UserError("Gmail couldn't send the email to ${r.name} (error $code).")
            }
        } catch (e: IOException) { throw UserError("Couldn't reach Gmail. Check your connection.")
        } finally { c.disconnect() }
    }

    /** Sends what's due and records each one straight away, so a failure part-way never emails anyone twice. */
    suspend fun sendAll(context: Context, ledger: Ledger, stored: String, tab: String, debts: DebtSnapshot, onlyDue: Boolean): Int = sending.withLock {
        if (stored == DemoSource.STORED) throw UserError("The demo never sends email.")
        val today = LocalDate.now(); var sent = 0
        val all = ledger.reminders(stored, tab)
        if (onlyDue && !all.automatic) return 0
        val list = debts.reminders(all).filter { r -> !onlyDue || Reminders.due(all.people.first { it.name == r.name }.last, all.everyDays, today) }
        if (list.isEmpty()) return 0
        val token = token(context)
        for (r in list) {
            send(token, r); sent++
            val s = ledger.reminders(stored, tab)
            ledger.save(stored, tab, s.copy(people = s.people.map { if (it.name == r.name) it.copy(last = today) else it }, status = "Last sent ${niceDate(today.toString())}"))
        }
        sent
    }

    /** [fresh] starts the timetable over; otherwise one that is already running is left alone. */
    fun schedule(context: Context, on: Boolean, fresh: Boolean = true) {
        val work = WorkManager.getInstance(context)
        if (!on) { work.cancelUniqueWork("reminders"); return }
        val now = LocalDateTime.now(); val nine = now.toLocalDate().atTime(9, 0).let { if (it.isAfter(now)) it else it.plusDays(1) }
        work.enqueueUniquePeriodicWork("reminders", if (fresh) ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE else ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<ReminderWorker>(1, TimeUnit.DAYS).setInitialDelay(Duration.between(now, nine))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build())
    }
}

/** Runs once a day, and emails only the people who still owe money and are due a reminder. */
class ReminderWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val ledger = Ledger(applicationContext); val (stored, tab) = ledger.automatic ?: return Result.success()
        fun status(text: String) = ledger.reminders(stored, tab).let { ledger.save(stored, tab, it.copy(status = text)) }
        try {
            val debts = ledger.debts(ledger.open(stored), stored, tab)
            if (debts.history.incomplete) status("Paused: some entries in the sheet can't be worked out.")
            else Mail.sendAll(applicationContext, ledger, stored, tab, debts, onlyDue = true)
        } catch (e: CancellationException) { throw e
        } catch (e: NeedsPick) { status("Paused: open Tally and choose this Google Sheet again.")
        } catch (e: NeedsConsent) { status("Paused: Google needs you to sign in again. Turn automatic reminders off and on.")
        } catch (e: Exception) {
            if (runAttemptCount < 3) return Result.retry()
            status("Didn't send: " + ((e as? UserError)?.message ?: "something went wrong."))
        }
        return Result.success()
    }
}
