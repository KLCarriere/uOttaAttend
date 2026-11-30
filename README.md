<p align="center">
  <img src="docs/icon.png" width="128" alt="uOttaAttend icon">
</p>

<h1 align="center">uOttaAttend</h1>

An Android app that turns your University of Ottawa class schedule into an Apple Calendar–style calendar and keeps track of whether you actually went to each class. After every class it asks "Did you attend?", keeps a list of what you missed, and tracks attendance per course. An optional web mirror lets you view and edit everything from a computer.

Built with Kotlin, Jetpack Compose and Room. Package: `com.keefer.attendance`.

---

## Features

### Schedule and calendar
- **Day, Week and Month views** with an Apple Calendar–style layout. Overlapping classes sit side by side.
- **Dark theme by default**, with a light/dark toggle in Settings.
- **Calendar hours setting:** 8 am–9 pm, "fit my classes", or all 24 hours.
- **Red "now" line** on the current day, a **"next exam" strip**, and a setting for the **first day of the week**.
- Attendance shows on the calendar: attended classes fade, missed classes get a red outline.
- Tap any class block to see details and change its status.

### Getting your schedule in
1. **PDF import (recommended):** import the PDF from uOZone's "My Class Schedule" by clicking "Printer Friendly Page". The app reads the Days & Times and Start/End Date columns and generates every lecture, lab and tutorial for the whole term.
2. **Photo or screenshot import:** read a schedule from a picture, with the text recognised on the phone (nothing is uploaded). It handles:
   - the uOZone List View screenshot,
   - a weekly calendar grid screenshot (for example Apple Calendar's week view),
   - a photo of a paper schedule (less tested).
   You always get a **review screen** first, where you can edit, delete or add classes. Times that were estimated from the picture are flagged in red.
3. **By hand:** add courses, repeating classes and one-off events manually.

Before saving, the import preview shows what will be created. It warns if that semester was already imported. For classes that are already in the past, you choose how to treat them: **Ask me** (they go to Unconfirmed) or **Mark as attended**.

### Attendance tracking
- **"Did you attend?" notification** when each class ends (the delay is adjustable). Tapping it opens the confirm screen.
- **Statuses:** Attended, Missed, **Review** (attended but needs reviewing), Unconfirmed, Cancelled, Ignored.
- **Unconfirmed list** with Yes/No buttons and "All attended". If you ignore a notification, a **daily summary the next morning** reminds you. The time is adjustable.
- **Missed list**, grouped by course, with a missed count per course and a note on each missed class. Tick a class off when you've caught up.
- **Stats:** attendance per course, split by lectures, labs and tutorials. Retention scoring counts Attended as 100%, Review as 50% and Missed as 0%. Cancelled and ignored classes are not counted.
- **Miss limits:** set a limit per course, per class type (lecture, lab, tutorial, other), or one combined limit shared by several types.
- Old semesters stay in the app and their stats stay viewable.

### Editing and managing
- Add one-off events (midterms, quizzes, extra labs) with the same attendance tracking.
- Cancel a single class, or mark a **date range off** (reading week, holidays). Ending the days off restores the original statuses.
- Rename, recolor and delete courses and semesters.
- Repeats at any interval, from minutes to months.
- **Undo/redo** the last 5 actions.
- **Backup export/import** of the whole calendar, and a full reset behind several confirmation prompts.
- A set of debug buttons (test notification, test daily summary, copy extracted PDF text, copy photo text with positions) is kept in the app on purpose.

### Web mirror (optional)
A small Cloudflare-hosted site at your own domain shows the same calendar and lets you edit from a computer.

- The phone pushes a snapshot of its data to the web. This happens automatically when Auto sync is on, or by tapping **Sync to web now**.
- Web edits (classes, courses, miss limits, days off, terms, repeating classes) are **queued**, not applied directly. The phone downloads the queue, applies the edits, and sends back a fresh snapshot. The phone is always the source of truth, and edits show up on the web page immediately as "waiting for the phone".
- A **15-minute background check** (Android WorkManager) picks up queued web edits without you opening the app.

---

## Using the app

1. **Install** the APK and allow the notification permission when asked.
2. **Import your schedule** from the import screen: choose the PDF, or "Import from a photo or screenshot".
3. Check the preview, pick how to treat classes that have already happened, and save.
4. When a class ends, answer the notification. Anything you skip appears in **Unconfirmed**.
5. Use **Missed** to catch up, **Stats** to see how you're doing, and **Settings** for the theme, notification timing, daily summary time, calendar hours, and first day of the week.

**Samsung battery tip:** for reliable notifications and background checks, open Settings → Battery → Background usage limits and add the app to **Never auto sleeping apps**. Also set the app's battery usage to **Unrestricted**.

---

## Building the app

Requirements: Android Studio, a phone or emulator on API 26 or higher.

1. Clone the repo and open it in Android Studio.
2. Let Gradle sync. Notable dependencies:
   - Room (with KSP)
   - `pdfbox-android` for PDF reading
   - `androidx.work:work-runtime-ktx` for the background check (if `-ktx` fails to resolve with your version, use `androidx.work:work-runtime`)
   - `com.google.mlkit:text-recognition` for photo import
3. If the build complains about Kotlin source sets, `android.disallowKotlinSourceSets=false` goes in `gradle.properties`.
4. Run on a device, or build a release APK with **Build → Generate Signed App Bundle / APK**.

### App name and icon
- The launcher name is the `app_name` string in `res/values/strings.xml`.
- The icon is an adaptive icon: a white-on-transparent foreground layer plus a solid garnet background colour, made with Android Studio's Image Asset tool. Keep the artwork inside the centre 66 dp so no launcher shape crops it.

---

## Setting up the web mirror

This part is optional. You need a Cloudflare account and a domain on Cloudflare.

**What it consists of**
- A **Cloudflare Worker** with a **D1 database** and **Static Assets** for the page.
- **Cloudflare Access** in front of the page and the `/data/*` routes, so only you can open the site and edit.
- The phone's sync API under `/api/*`, which bypasses Access and is protected by a **Bearer token** instead.

**Steps** (starting in the repository's top folder)

1. Install the tools:
   ```
   cd worker
   npm install
   ```
2. Make your own config file. `wrangler.example.jsonc` holds placeholders. Copy it to `wrangler.jsonc` (this file is git-ignored, so your real values never get committed):
   ```
   cp wrangler.example.jsonc wrangler.jsonc
   ```
3. Create the database, paste the `database_id` it prints into your `wrangler.jsonc`, and create the table:
   ```
   npx wrangler d1 create attendance-db
   npx wrangler d1 execute attendance-db --remote --file=schema.sql
   ```
4. In your `wrangler.jsonc`, set the domain under `routes` to a subdomain you own on Cloudflare, and set `TEAM_DOMAIN` and `POLICY_AUD` to the values from your own Cloudflare Zero Trust Access application.
5. Set the sync secret. Enter it at the prompt, not on the command line:
   ```
   npx wrangler secret put SYNC_TOKEN
   ```
6. Deploy:
   ```
   npx wrangler deploy
   ```
7. In Cloudflare Zero Trust, create an Access application for the domain. Add a **bypass** policy for the `/api/*` path so the phone can reach it, and an allow policy for yourself on everything else.
8. In the app's Settings, enter the web address and the same token, then turn on **Auto sync** or tap **Sync to web now**. The web address is the one you set up in step 4, for example https://attendance.example.com.

**Routes**

| Route | Used by | Protection |
|---|---|---|
| `/data/snapshot`, `/data/edits` (GET) | web page | Access |
| `/data/edit`, `/data/edit/cancel` (POST) | web page | Access, `X-Requested-With` header, same-origin check, size limits |
| `/api/snapshot` (PUT) | phone | Bearer token |
| `/api/edits?after=N` (GET) | phone | Bearer token |

When the phone uploads a snapshot it tells the server which queued edits it has applied (`X-Applied-Upto`). The server deletes those edits in the same operation as saving the snapshot, so no edit is applied twice.

---

## Security and privacy

- **Never commit the sync token** to GitHub. It lives only in the Worker's secrets and in the phone's private app storage. It is excluded from backups.
- All data stays on your phone unless you turn on web sync. Photo text recognition happens on the device.
- The web page and its edit routes are behind Cloudflare Access. Edits are validated server-side against a fixed list of allowed operations.
- Keep `.idea/` and any local config containing secrets out of the repo.

---

## Project layout (main files)

| File | Purpose |
|---|---|
| `Entities.kt`, `AppDatabase.kt` | Room data model and queries |
| `ScheduleImport.kt` | PDF parser, class generator |
| `ImportScreen.kt` | Import preview and save flow |
| `PhotoParser.kt`, `PhotoOcr.kt`, `PhotoImportScreen.kt` | Photo import: text recognition, parsing, review screen |
| `Sync.kt`, `WebEdits.kt`, `BackgroundCheck.kt` | Web sync, applying queued web edits, 15-minute background check |
| `Prefs.kt` | Settings and sync state |
| `MainActivity.kt` | App entry point |
| `worker/` | Cloudflare Worker (`src/index.js`), web page (`public/index.html`), database schema and `wrangler.example.jsonc` |

---

## Known limitations
- Photo import is tuned on the uOttawa Student Center list and Apple Calendar's weekly view. Other calendar apps and paper photos may need more edits on the review screen.
- Removing an older days-off entry restores the whole range.
- Importing a PDF with a different term name creates a new term.
- Restoring from a backup file has only had limited testing.
- The app is built for personal use and has not been published to the Play Store. The uOttawa logo is a registered trademark, so don't redistribute the icon.

## License

Code is released into the public domain under [The Unlicense](LICENSE). The University of Ottawa logo used in the app icon is a trademark of the University of Ottawa and is not covered by this license.
