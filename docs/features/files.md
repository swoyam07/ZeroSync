# Files

Status: v0.1 implemented (code in `app/src/main/java/com/zerosync/app/files/`). View-only.

## Access
- "All files access" (MANAGE_EXTERNAL_STORAGE), turned on by the user in Settings (approved
  2026-10-21). Used only to READ documents; never writes, never sends. Still no INTERNET.
- Files found through MediaStore (whole shared storage), newest first.

## List
- Pill tabs with counts: PDF · Word · PPT · Excel · Text (.pdf / .docx .doc / .pptx .ppt /
  .xlsx .xls / .txt .csv) · Images · Videos. Row: type tag, name, size · date. Old
  .doc/.ppt/.xls say "no preview".
- Images / Videos: grid of thumbnails, 3 per row, scrolls (lazy). Videos show a play mark.
- Delete (all tabs), two steps: hold an item → "Delete this file?" → red Delete. Removes the file
  from the phone (MediaStore delete, allowed by All files access).

## All files + Timer (2026-10-23)
- Rail starts with "All files" (folder icon): every file on the phone (no folders), A–Z by
  name, same rows (type tag · name · size · date), up to 20 000. Known types open in their
  viewer; others say "No preview". Hold = delete, as everywhere.
- Rail ends (after a thin line) with a Timer/clock icon: placeholder, does nothing yet.
  Planned there: stopwatch, alarm, private calendar (not in the main nav, user choice).

## Books (2026-10-25) — `Books.kt`
- Book icon in the rail (after PDF). Hold a PDF → "+ Add to Books" (or "✓ In Books") / Delete file.
  Hold a book → Remove from Books (the PDF file stays).
- Opening from Books starts at the saved page; double tap a page = save it ("Page N saved" toast,
  "Saved" tag on that page). Opening the same PDF from the PDF tab always starts at page 1.
- Only the list + page numbers are stored (private prefs); PDF files are never modified.
- Deleting a PDF that is in Books (PDF tab or All files): first "This PDF is in Books → Remove
  from Books", then the normal delete confirm appears.

## Viewers (full screen, nav hidden; back arrow + name top-left; system back works)
- PDF: built-in `PdfRenderer`, exact pages, scroll down; two-finger pinch zoom 1–4x.
- Word .docx: own zip+XML reader: headings, bold/italic, bullets, pictures, simple tables.
- PowerPoint .pptx: screen turns landscape automatically on open (no tilt sensor) and back
  on close. One slide per screen, swipe sideways; text boxes + pictures at their positions
  (white slide). Layout-only placeholders get a typical spot. No animations/charts/shapes.
- Excel .xlsx: sheet tabs, cell grid (scroll down + sideways), values only (≤5000 × 100).
- Text/CSV: monospace, ≤2M chars.
- Image: full screen (system thumbnail ≤2048 px), pinch zoom.
- Video: opens PAUSED with player controls; user taps play. Player released on close.

## Technical notes
- No libraries: java.util.zip + Android XmlPullParser (`OfficeParsers.kt`).
- Unzip capped at 200 MB; pictures decoded sampled to ≤1400 px; PDF pages drawn at 1.5x width.
- MainActivity handles rotation itself (configChanges), so turning for slides doesn't restart.

## Install APKs (All files tab)
- Tap an .apk = Android's own install screen via PackageInstaller (no ContentProvider, nothing shared).
  First time: Settings "Allow from this source" for ZeroSync. Nothing installs without tapping Install.
- Permission REQUEST_INSTALL_PACKAGES + non-exported InstallResultReceiver (user-approved 2026-12-08).

## HTML tab
- .html/.htm get their own tab (</> icon). Opens in Android's built-in WebView: buttons + JavaScript work.
- Fully offline and boxed in: http/https requests blocked, no JS bridge to the app, website links do
  nothing (never open other apps). Pictures/styles/scripts next to the file load.

## Bin, Search, Storage, ZIP, photo tools (2026-12-08)
- Right panel, under the types: Search · Bin · Storage (panel scrolls on short screens).
- Bin: every delete (Files, Gallery feed, Camera) moves the file to the Bin; no time limit.
  Phone files → `ZeroSync/.bin` (+ .nomedia, hidden from all lists); Camera files → private `bin` folder.
  Tap = select; Restore / Delete for the selection; hold = Restore / Delete one; Empty = delete all. Deleting in the Bin is final.
- Search: one box over all files, by name. Storage: used/free bar (grays) + size per type, Bin, apps & system.
- ZIP: tap a .zip → list → Extract all / tap one file. Extracts into the zip's folder, " (1)" on name clash.
- Hold a photo (Images tab): Info (date, size, resolution, camera, GPS) · Rotate (copy) · Crop (copy) ·
  Wallpaper (screen-shaped crop → Home / Lock / Both; SET_WALLPAPER). Original never changed.
- Backup / Restore buttons in Storage: see docs/decisions.md.
