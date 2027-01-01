# Tally

An Android app that reads a receipt and adds it to your spreadsheet, whatever columns that spreadsheet has.

<img src="docs/review.png" width="230"> <img src="docs/saved.png" width="230"> <img src="docs/columns.png" width="230">

- **Scans on the phone.** Text recognition is free and on-device. Receipt photos are never uploaded.
- **Adapts to your columns.** It finds the header row and matches columns such as date, merchant, total, currency, tax, tip, category, who paid and who it's split between. Correct any guess under *Match columns*.
- **Knows your people.** Names come from the sheet's dropdown lists, or from names already entered.
- **Shared bills.** Pick several payers and set what each one covered, in money or as a percentage. Anyone left blank covers an even part of the rest.
- **Missing a column?** If the sheet has nowhere to record something, Tally offers to add the columns after everything already there. It asks first, and you can undo it.
- **Who owes what.** A line graph of everyone's balance, from the last day to all time, worked out from who paid and who each expense was split between. It also reads a repayments table (sender, amount, receiver) and a currency and rate table if the sheet has them on other tabs.
- **Several currencies.** Uses your sheet's exchange rates, or ones you set in the app.
- **Email reminders.** Sends people who owe $1 or more a note from your own Gmail, when you tap or automatically every day or week. Off until you turn it on, and only to addresses you've confirmed.
- **Sort and filter.** Order entries by date, price, name or payer, and narrow them by date, price, people, category, currency or any text.
- **Switch spreadsheets.** Tap the spreadsheet's name to go back to one you've opened before.
- **Careful with your file.** It re-reads the sheet before saving, writes only the cells it needs to, keeps formulas and formatting, and offers Undo.
- **Fix mistakes.** Tap a saved entry to edit or delete it. Only the cells you change are rewritten, and deleting clears the row without moving the others.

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

For email reminders, also enable the **Gmail API** and add the `gmail.send` scope under **Data access**. It lets Tally send, not read.

Nothing needs to be added to the code. An app signed with a different key needs its own client ID. Copies installed from Google Play are signed by Google, so they need one too, using the SHA-1 under *App signing* in the Play Console.

## Limits

- Scanned text is a first guess. Check the total before saving.
- Receipts in Latin-script languages only. Items are not split out line by line.
- Up to 50,000 rows and 200 columns per tab.
- New columns aren't included in the sheet's own formulas until you update them.
- `.xls`, password-protected files and Excel's row-expanding Tables are not supported.
- The camera scanner needs Google Play services. Without it, use the photo button.

## Code

`core/` is plain Kotlin with no Android code: receipt parsing, column detection, and a small `.xlsx` editor that leaves everything but the cells being changed untouched. `data/` reads and writes files and Google Sheets. `ui/` is Jetpack Compose.

```bash
./gradlew :app:testDebugUnitTest
```

To check the debt graph against a workbook with `Expenses`, `Repayments` and `Debt Graph` tabs, set `DEBT_SAMPLE` to its path.

To also test against your own workbooks (each needs an `Expenses` tab), set `XLSX_SAMPLES` to their paths, separated by `|`.
