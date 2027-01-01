package app.tally.receipts.core

import java.time.LocalDate

/** A spreadsheet opened before, and the tab it was left on. */
data class Recent(val stored: String, val title: String, val tab: String, val opened: LocalDate) {
    /** Where it lives, in words. */
    val place: String get() = when {
        stored == "demo" -> "Sample data"
        stored.startsWith("google:") -> "Google Sheets"
        "com.google.android.apps.docs" in stored -> "Google Drive"
        "com.microsoft.skydrive" in stored -> "OneDrive"
        "com.dropbox" in stored -> "Dropbox"
        stored.startsWith("content://com.android.") -> "On this phone"
        else -> "File"
    }
}

object Recents {
    const val MAX = 12

    /** [list] with [now] at the front. The oldest drop off the end, except [keep], which is still in use. */
    fun opened(list: List<Recent>, now: Recent, keep: String? = null): List<Recent> {
        val all = listOf(now) + list.filter { it.stored != now.stored }
        val extra = all.drop(1).filter { it.stored != keep }.takeLast((all.size - MAX).coerceAtLeast(0))
        return all - extra.toSet()
    }
}
