# Tally

An Android app that reads a receipt and adds it to your spreadsheet, whatever columns that spreadsheet has.

<img src="docs/review.png" width="230"> <img src="docs/saved.png" width="230"> <img src="docs/columns.png" width="230">

- **Scans on the phone.** Text recognition is free and on-device. Receipt photos are never uploaded.
- **Adapts to your columns.** It finds the header row and matches columns such as date, merchant, total, currency, tax, tip, category, who paid and who it's split between. Correct any guess under *Match columns*.
- **Knows your people.** Names come from the sheet's dropdown lists, or from names already entered.
- **Shared bills.** Pick several payers, and give an extra payer a custom amount if the sheet has a column for it.
- **Careful with your file.** It re-reads the sheet before saving, writes only the new row, keeps formulas and formatting, and offers Undo.

## Install

Needs Android 8 or later, JDK 17+ and the Android SDK (platform 36).

```bash
./gradlew :app:installDebug
```

## Where the spreadsheet can live

| | How | Setup |
|---|---|---|
| `.xlsx` or `.csv` in Google Drive, OneDrive, Dropbox or on the phone | *Choose a file* | None |
| A native Google Sheet | *Paste a Google Sheets link* | One-time, below |

### Google Sheets links

Google requires each app build to be registered before it can edit Sheets. It's free:

1. In the [Google Cloud console](https://console.cloud.google.com/), create a project and enable the **Google Sheets API**.
2. Set up the **OAuth consent screen** as External, leave it in Testing, and add the Google accounts that will use the app as test users.
3. Under **Credentials**, create an **OAuth client ID** of type **Android** with package name `com.smartspherical.tally` and the SHA-1 printed by:

   ```bash
   ./gradlew :app:signingReport
   ```

Nothing needs to be added to the code. An app signed with a different key needs its own client ID. Copies installed from Google Play are signed by Google, so they need one too, using the SHA-1 under *App signing* in the Play Console.

## Limits

- Scanned text is a first guess. Check the total before saving.
- Receipts in Latin-script languages only. Items are not split out line by line.
- `.xls`, password-protected files and Excel's row-expanding Tables are not supported.
- The camera scanner needs Google Play services. Without it, use the photo button.

## Code

`core/` is plain Kotlin with no Android code: receipt parsing, column detection, and a small `.xlsx` editor that leaves everything but the new row untouched. `data/` reads and writes files and Google Sheets. `ui/` is Jetpack Compose.

```bash
./gradlew :app:testDebugUnitTest
```

To also test against your own workbooks (each needs an `Expenses` tab), set `XLSX_SAMPLES` to their paths, separated by `|`.
