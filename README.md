# Inkwell

Inkwell is an Android app that opens and edits DOCX, DOC, RTF, XLSX, XLS, CSV, PDF, PPTX, PPT and OpenDocument files, and reads EPUB books and ZIP archives. It is written in Kotlin
with Jetpack Compose, and its own `core` module reads and writes the file formats without a third-party office library.

## Features

| Format | Open | Edit | Save as |
|---|---|---|---|
| **DOCX** | ✓ Shows tables, pictures (also TIFF), headers and the document's own formatting on a white sheet; keeps links, equations and styles | Bold, italic, underline, strikethrough, font size, headings, lists, quotes, alignment, find and replace; edit tables in place (tap a cell and type, add or remove rows and columns), insert tables and pictures | DOCX (only the text you changed is rewritten), PDF, print |
| **TXT / MD** | ✓ | Plain text; headings, lists and bold/italic in Markdown | TXT / MD, PDF |
| **XLSX** | ✓ Multiple sheets, styles, number and date formats, charts; keeps merged cells and conditional formatting | Cell editing; bold/italic/colours/fill/borders/alignment/number formats; 220 functions incl. VLOOKUP, XLOOKUP, INDEX/MATCH, SUMIFS, SUMPRODUCT, dates and TEXT (also under Turkish names such as DÜŞEYARA, ETOPLA, BUGÜN); rows/columns, sort, fill down, sheets, freeze panes, filter | XLSX, CSV, PDF |
| **CSV / TSV** | ✓ Detects the delimiter and encoding | Spreadsheet editor; typed dates, percentages and amounts become numbers | CSV, XLSX, PDF |
| **PDF** | ✓ Including password-protected files | Edit the text on the page: tap a paragraph and type, the old text is taken out of the file and the new one uses the paragraph's size, colour and alignment; pen, marker, shapes, arrows, text boxes and stamps saved as real annotations; highlights and notes you can delete later, signatures, form filling, redaction (blur or black box; Inkwell deletes the hidden content from the file), rotate/delete/extract pages, drag pages to reorder, bookmarks, merge, search, select and copy text, table of contents; night and sepia pages, read aloud | PDF |
| **PPTX** | ✓ Text boxes, images, layouts, speaker notes, presentation mode | Slide text; add, duplicate, move and delete slides; new presentations | PPTX, PDF |
| **PPT** | ✓ PowerPoint 97-2003: text, formatting, pictures, shapes and speaker notes | Same as PPTX | PPTX (a new copy), PDF |
| **RTF** | ✓ Formatting, headings, lists, tables | Same editor as DOCX | RTF, PDF |
| **EPUB** | ✓ Reader with contents, text size, sepia and night pages; remembers your place | | |
| **ZIP** | ✓ Browse folders and open the documents inside | | Save a copy of any file |
| **DOC / XLS** | ✓ Word and Excel 97-2003 files: text, styles, lists, tables, pictures, headers and notes; sheets, formats and values | Same editors as DOCX and XLSX | DOCX, XLSX (a new copy), PDF |
| **ODT / ODS / ODP** | ✓ | Same editors as DOCX, XLSX and PPTX; ODP is saved as PPTX | ODT, ODS, PPTX, PDF |

- **Notes tab** for handwriting with a pen or a finger: five pens, marker, eraser, shapes, lasso, text and pictures in any colour; the hand can rest on the screen while you write; line smoothing and clean shapes; lined, squared, dotted and other papers; folders, search, trash, backup and PDF export.
- **Write on a PDF** with the same pens. The ink is saved in the file as real annotations.
- **Tools tab** with 32 offline tools: merge, split, organize, rotate and delete pages; compress and repair;
  images, camera scans, Word, Excel, PowerPoint and text to PDF; PDF to images, Word, PowerPoint and text;
  sign, watermark, page numbers, password protect/unlock, redact, crop, fill form, flatten, properties,
  extract images and compare.
- **Scanner** with corner detection, perspective correction and filters (Google's scanner in the Play build), and text recognition for English and Turkish on the phone: searchable PDFs and image to text.
- **Templates**: CV, cover letter, letter, meeting notes, to-do list, invoice, budget and three slide themes, in the app's language.
- **Find all documents** (optional): every document on the phone, by type, with sorting, search, rename and delete.
- **Google Drive**: open files from your Drive and save files to it. It goes through the Drive app on the phone, so Inkwell needs no account and has no internet permission. Google Docs, Sheets and Slides open as Word, Excel and PowerPoint copies.
- **App lock** with a PIN, fingerprint or face, and **Private files** kept inside the app behind the lock.
- **Home screen widget** with Scan, New document, New sheet and your latest files.
- Launcher shortcuts for a new document, a new spreadsheet, scanning, the tools and the last opened file.
- Undo / redo in every editor.
- Drafts: Inkwell saves your changes as a draft a few seconds after you type and offers them back after a crash. You can also turn on saving straight to the file.
- Home: recent and pinned files, list or thumbnail grid, search, type filters, recovered drafts, and a **Folders** tab to browse, rename and delete files.
- 22 interface languages: Turkish, English, Chinese, Hindi, Spanish, French, Arabic, Bengali, Portuguese, Russian, Urdu, Indonesian, German, Japanese, Marathi, Telugu, Tamil, Vietnamese, Filipino, Korean, Persian and Swahili.
- Several files open at once: Back goes Home and leaves them open, the number in the top bar lists them. Can be turned off in Settings for one file at a time.
- A short welcome tour on first start shows the main settings, each with a button that opens it, and what you can do with each kind of file. Settings > Show the tour opens it again.
- Tablet and foldable layout with the file list beside the open file.
- Light, dark and true black themes with a turquoise accent you can change to blue, violet, pink, orange, green or your wallpaper colours; the app icon follows the wallpaper palette and themed icons.

## Download

The latest APK is on the **[Releases](../../releases/latest)** page. Download `Inkwell-x.y.z.apk` to your
phone and open it (you may need to allow installs from unknown sources). New versions install over the
old one.

**Automatic updates with Obtainium:** install [Obtainium](https://github.com/ImranR98/Obtainium/releases), then open
this link on your phone. Obtainium adds Inkwell, installs it from the latest release and notifies you about new versions.

<a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22com.inkwell.app%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Filhanyurek%2FInkwell%22%2C%22author%22%3A%22ilhanyurek%22%2C%22name%22%3A%22Inkwell%22%7D"><img src="docs/badge_obtainium.png" alt="Get it on Obtainium" height="48"></a>

**Zapstore:** install the [Zapstore](https://zapstore.dev) app and search for *Inkwell*. Every GitHub release
reaches Zapstore automatically, signed by the developer's key (owner steps in [docs/ZAPSTORE.md](docs/ZAPSTORE.md)).

Development builds are produced on every push: **Actions → Android → Artifacts → `inkwell-debug-apk`**.

## Publishing a release

Push a tag like `v1.2.3`, or run **Actions → Release → Run workflow** and enter a version number.
Signing requires these repository secrets: `SIGNING_KEYSTORE_BASE64`, `SIGNING_STORE_PASSWORD`,
`SIGNING_KEY_ALIAS`, `SIGNING_KEY_PASSWORD`.

Release notes live in [CHANGELOG.md](CHANGELOG.md); the release workflow copies the matching section
into the GitHub release.

## Building

```bash
./gradlew :app:assembleFossDebug    # open-source build, requires the Android SDK
./gradlew :app:assemblePlayDebug    # Google Play build (Google's scanner and text recognition)
./gradlew :core:test -PcoreOnly     # core tests, no Android SDK needed
```

## Project layout

```
core/   Pure Kotlin (no Android dependency): XML parser, DOCX/XLSX/PPTX readers and writers,
        CSV, Markdown, formula engine, rich-text editing model, unit tests
app/    Android app: Compose UI, file access (SAF), PDF (PdfRenderer + PdfBox-Android)
```

## Testing

- `core` unit tests, including files produced by python-docx, openpyxl, python-pptx and reportlab (`scripts/make_fixtures.py`).
- Files saved by Inkwell are re-opened with those libraries in CI (`scripts/validate_outputs.py`).
- Compose UI tests run on an Android emulator in CI, plus a smoke test of the minified release APK.

## Known limitations

- Legacy .doc and .xls files are saved as .docx/.xlsx. Pictures and shapes that do not stand in the text of .doc files are not shown yet, nor are files older than Word 97. Legacy .ppt files lose charts, OLE objects and animations, and pictures stored as WMF/EMF are left out.
- DOCX equations are kept but not editable in the app.
- PDF text editing works on one paragraph at a time; the edited paragraph takes a single style and justified text becomes left-aligned. Scanned pages have no text to edit.
- XLSX charts are kept but not shown; formulas the app does not know show the value Excel last saved.
- PPTX: only text can be edited; shapes and images are kept as they are.
- EPUB books are read only; fixed-layout books flow as text.

## License

Inkwell is free software under the [GNU General Public License v3.0 or later](LICENSE).
It uses PdfBox-Android (Apache License 2.0) and AndroidX libraries.
The interface uses the system font; edited PDF text uses the Figtree typeface by Erik Kennedy, under the SIL Open Font License 1.1, see [docs/licenses](docs/licenses).
