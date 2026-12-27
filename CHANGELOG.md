# Changelog

All notable changes to Inkwell are listed here. The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## [Unreleased]

### Fixed
- While writing, pressing Back twice very quickly leaves the page also on a slow device

## [2.1.1] - 2026-12-27

### Added
- Protection from accidental touches: while you write in a note or on a PDF, the navigation buttons are hidden, so that the hand resting on the screen cannot leave or switch the app. Swiping up from the bottom edge only shows them, and it takes a second touch to use one. Swipes from the sides of the page do nothing, and Back has to be pressed twice. It can be turned off under Settings, Pen and touch

## [2.1] - 2026-12-25

### Added
- Notes: a new tab for handwritten notes, with folders, favourites, search, sorting and a trash that keeps notes for 30 days
- Pens: ballpoint, fountain, brush, calligraphy and pencil, each with its own thickness, colour, line smoothing and solid, dashed or dotted lines. Lines follow the pressure and tilt of the pen
- Marker, an eraser that rubs out only what it touches or whole lines, shapes, typed text, pictures and a laser pointer
- Palm rejection: while you write with a pen, your hand can rest on the screen. It leaves no marks and does not move the page. Fingers scroll and zoom
- Line correction: smoothing for every pen, hold the pen still for a straight line or a clean circle, rectangle or triangle, and straighten handwriting you have selected
- Quick menu: press the button on the pen and pens, colours, thickness, eraser, lasso and undo open right at its tip. It can be turned off
- Lasso: circle anything to move, resize, turn, recolour, copy, duplicate or delete it, also from one note to another
- Colours: a palette, any colour you mix yourself, and favourite pens to switch between with one tap. On dark paper, dark colours turn light so that they can be read
- Paper: blank, lined, squared, dots, Cornell, to-do and music, in several colours, upright or sideways
- Write on a PDF: open a PDF and take the same pens to its pages. What you write is saved in the PDF as real annotations that other apps show, and Inkwell can change it again later. A PDF can also become a note, with blank pages between its own
- Notes can be shared or exported as a PDF, a page as a picture, and all notes can be backed up to one file and restored
- Pen and touch settings: whether a finger draws, and what the button on the pen does
- Google Drive: open files from your Drive and save files to it, from Home, the Files tab, every editor, the notes and the PDF tools. Files you opened from Drive are saved straight back there, and Google Docs, Sheets and Slides open as Word, Excel and PowerPoint copies. It works through the Drive app on the phone, so Inkwell needs no account and still has no access to the internet
- Spreadsheets: 220 functions instead of 50, in English and Turkish, with whole columns, names, arrays and references to other sheets
- Unsaved changes to a presentation are kept as a draft, as in documents and spreadsheets
- Zip archives with a password can be opened, also those made with strong (AES) encryption

### Changed
- Settings are now behind the gear on Home. Their place in the bottom bar went to Notes
- Word documents become PDF files the way Word prints them: the same pages, headers and footers, footnotes, table styles, columns and tab stops, page colours and borders, and double, dotted or dashed lines. Text boxes, shapes, charts and SmartArt are drawn as well, also WordArt, watermarks, text effects and the shapes of older Word versions. They stand where the document places them, and the text flows around them on both sides, also around frames and around tables that are longer than a page
- While you edit a Word document you see its shapes, text boxes, charts and the pictures beside its text, where there was only a label or a grey box before. Small pictures stay in their line
- Charts in OpenDocument spreadsheets (.ods) are shown, as those in Excel files are
- The spreadsheet shows merged cells, row heights, hidden rows and columns, theme colours and text that runs into the next cell
- Going to another open file and back no longer reads the file again
- Slides look as they were made in PowerPoint: all of its shapes, gradients, patterns, shadows, WordArt, picture backgrounds, table styles, charts and SmartArt, and text that is numbered, outlined, turned, set in columns or made smaller to fit. The same goes for slides that become a PDF
- Charts in documents and slides show their automatic titles, tables of values, labels and colours of single points, pies with depth and pulled-out slices, and keep the places their parts were given
- Presentations from PowerPoint 97 to 2003 (.ppt) show their backgrounds, shapes, groups, pictures, numbered lists, picture bullets, headers and footers as they were made
- Old Word files (.doc) open with everything Word 97 to 2003 put into them: fonts, colours, styles, numbered lists, tables, pictures, shapes, text boxes, WordArt, watermarks, page colours, headers and footers, footnotes, links, columns, sections, comments and tracked changes. All of it stays when they are saved as .docx
- OpenDocument presentations (.odp) can be edited and are saved as .pptx. They show their backgrounds, shapes, gradients, lists, tables, Fontwork, footers, charts and formulas as they were made
- Two fingers or a double tap enlarge a slide. The slide show uses the whole screen, keeps it on and leaves out hidden slides

### Fixed
- The small pictures of PDF pages show only the marks of their own page
- The bookmark button of a PDF can be seen in the dark themes
- A PDF opened from the Tools tab no longer opens that tool again each time you come back to the file
- Something changed less than a minute ago says "Just now" instead of "0 min. ago"
- PDFs and presentations opened from a file manager or from your folders are saved in place, as documents and spreadsheets are, instead of asking for a new file each time
- A file from another app that you changed and saved opens from the recent list with your changes, also after Android ended the access to it
- When a file cannot be written where it is, Inkwell offers to save it somewhere else
- In rare cases, opening a file could close the app, or a spreadsheet could lose its charts when it was saved
- Spreadsheets keep what you did not edit when they are saved: shared and array formulas, row heights, text with several formats in one cell, comments, links, tables, names and colours
- Inserting, deleting and sorting rows and columns takes formulas, merged cells, charts, filters and conditional formatting along; copied formulas point to the right cells
- Numbers, dates and amounts are typed and shown the way your language writes them, and very small numbers no longer become 0
- Files that say .xls or .doc but hold a web page, XML or text can be opened, and so can e-books with faulty markup
- Word documents keep list numbers, section ends, tracked changes and line breaks when they are saved, and show line spacing, borders and right-to-left text as Word does
- OpenDocument texts (.odt) keep everything you did not touch when they are saved: lists in lists, numbers, sections, comments, tracked changes, bookmarks and the look of the text
- RTF files keep everything when they are saved: pictures, links, tables, lists, fonts, spacing, headers and footnotes. Only what you changed is written anew. Their pictures, fonts and colours are shown
- Photos taken with the phone turned stand upright in documents
- Check boxes and drop-down lists of Word forms show what was chosen, and the fields stay whole when a form is edited
- What you type while a file is being saved is no longer lost or counted as saved
- Pictures in the old Windows formats (WMF and EMF), such as logos, clip art and charts, are shown in documents, spreadsheets and slides
- Quick changes to slides one after the other are all kept, undo knows what was saved, and after "Save as" you go on in the new file
- A new document that you saved comes back after the app is closed, and opening it from the list does not open it a second time
- Share, Print and "Open with" hand over what is on the screen, also when it is not saved yet, and tell the other app the right kind of file for .doc, .xls and .ppt
- Find scrolls to the place it found
- Lines to write or sign on that are made of underlined tabs are drawn in full
- Before a digitally signed PDF is overwritten, Inkwell says that changes make the signature invalid and offers to save a copy
- PDF forms show what is filled in, can be ticked and filled in by touching the page, and take Turkish, Arabic, Hindi and all other letters
- Stamps and notes that other apps left in a PDF are seen on its pages, in prints and in pictures of them
- A PDF with a password keeps it when you save, share or split it, and a draft of it is kept as well
- Links and the contents list of a PDF lead to the right place on the page; web addresses are shown before they open
- Zooming a PDF keeps the place between your fingers, goes up to 800% and stays sharp. One finger moves an enlarged page in every direction
- Searching a PDF marks what it found and goes to it, also in words that are split between two lines
- Pages taken out of a PDF leave nothing behind in the file: bookmarks, links and form fields follow the pages, and what was hidden is gone from the whole file
- A paragraph you are editing on a PDF page is no longer lost when you go back, save, share or print
- Changing a word on a PDF page keeps the font, the bold words and the colours of the rest. It also works on turned pages, with text that runs up or down, and in Arabic, Hindi, Chinese, Japanese and other scripts
- Lists, addresses and tables on a PDF page are edited line by line or cell by cell instead of as one paragraph, and tables are read aloud row by row
- The PDF tools ask for the password of each protected file, and what they make from it keeps that password
- Watermarks and page numbers stand upright on turned pages and can be written in every script. Margins are cut from the page as you see it and may have a decimal comma
- What a tool has made is kept until it is saved, also when the save dialog was closed or the storage was full, and long work can be cancelled
- Compressing a PDF leaves pictures with transparency or print colours as they are. Photos and scans keep their full colours when they become a PDF, and photos come out of one unchanged
- Comparing two PDFs also works for long documents and shows the places that differ
- Text of pages that lie on their side is found, copied and converted in whole words
- Scans: the paper turns white under any lamp, coloured headings and pictures keep their colours, and corners at the edge of a photo are easy to move
- Taking a photo of a scanned page again replaces the page only when there is a new photo, a page deleted by mistake can be brought back, and saving can be cancelled
- A scan in progress is no longer lost when the phone runs low on storage
- The signature pad follows the finger or pen from the first touch, with smooth lines, dots and palm rejection
- Read aloud speaks each text in its own language, waits during calls and pauses when the headphones are pulled out
- A file you rename keeps its bookmarks, the page you were on and what was not saved in it yet
- The search on Home also finds documents on the phone that you never opened in Inkwell. No search minds accents, capitals or the order of the words any more
- The grid on the Files tab also has your folders, private files, sorting and the menu of each file, and Inkwell remembers the view and the order you chose
- A draft is thrown away only after you confirm it
- Inkwell says so when a file could not be copied to your private files, and a file you move there takes its bookmarks and unsaved changes along
- Books: lists keep their bullets and numbers, tables are tables, and italic, centred and small text follow the style of the book. Links and notes lead to their place, and one tap takes you back
- Books full of pictures no longer fill the memory, books in Arabic, Persian, Hebrew and Urdu read from right to left, and text can be marked and copied
- A book that is copy-protected by its shop says so
- Archives: two files of the same name no longer replace each other, names in old archives have the right letters, pictures open in another app, and Back returns to the folder you were in
- A document you open out of an archive asks where to save it, because the archive itself stays as it is
- "Open with" and "Share" also work for private files and for files out of an archive
- The home-screen widget always shows the latest files, and files from other apps open from it and from the launcher as they do from the recent list
- A new file that could not be written, for example because the storage is full, no longer stays behind empty
- Android's backup holds your settings and notes, but no private files, drafts or signatures. They only go along when you move straight to a new phone
- Several files shared to Inkwell at once are all opened
- Pinned files stay in the recent list however many files you open after them
- The app lock also covers dialogs that were open, and the names of private files no longer show on Home or on the launcher
- If saving fails, for example because the storage is full, the old file stays as it was
- Damaged files end in a message or open as far as they can be read, and no longer freeze Inkwell when they are opened or saved

## [2.0.1] - 2026-12-22

### Fixed
- Files opened from another app (a chat, an e-mail, a file manager) open from the recent list again after Inkwell was closed. Android ends the access to such files, so Inkwell now keeps its own copy of files up to 50 MB for as long as they are on the list; changes to that copy are saved as a new file
- Files that were moved, renamed or deleted leave the recent list by themselves instead of showing an error. Files on a memory card that is not in the phone stay on the list
- A file renamed inside Inkwell keeps its access after the app is closed

## [2.0.0] - 2026-12-10

### Changed
- New "Midnight Pro" design: dark first, with a turquoise accent you can change (blue, violet, pink, orange, green or your wallpaper colours), the system font and bottom navigation with Home, Files, Tools and Settings. A + button creates documents, sheets, slides, scans and files from templates
- Settings are grouped into Appearance, Language, Documents, Security and About, each on its own page
- Tablets and foldables show the file list beside the open file
- Two builds from the same code: the open-source build for GitHub and Zapstore, and a Google Play build. Neither has ads or tracking, and neither connects to the internet

### Added
- Find all documents (optional): with your permission, Files lists every document on the phone by type, with sorting, search, rename and delete. Without it, Inkwell works as before
- Scanner: Inkwell's own scanner finds the page corners, lets you adjust them, straightens the page and offers colour, grey and black and white filters. The Play build uses Google's document scanner when it is available
- Text recognition (OCR) for English and Turkish, on the phone: scans can be saved as searchable PDFs, and the Image to text tool copies the words of a photo or PDF
- PDF markup: pen, marker, rectangles, ellipses, lines, arrows, text boxes, stamps and an eraser, saved as real PDF annotations that other apps show
- PDF page grid: drag pages to reorder them, bookmark pages, and reopen a PDF at the last page you read
- PDF reading: night and sepia page colours, and read aloud with the spoken sentence marked on the page
- Templates: CV, cover letter, letter, meeting notes, to-do list, invoice, budget and three slide themes, written in the app's language
- PowerPoint 97-2003 (.ppt): slides open with their text, formatting, pictures, shapes and speaker notes; edit them and save as .pptx
- RTF documents open, can be edited and are saved as RTF
- EPUB books: a reader with contents, text size, sepia and night pages, and it remembers where you stopped
- ZIP archives: browse the folders and open the documents inside
- App lock with a PIN, and fingerprint or face unlock. You choose when it locks again. With the lock on, the recent apps screen does not show your file
- Private files: a folder inside Inkwell, behind the app lock, that other apps and file managers cannot see. Its files stay out of the recent files list
- Home screen widget with Scan, New document and New sheet buttons and your latest files. File names are hidden while the app lock is on
- In the Play build, Google Play may ask for a rating, but only after several saved files, at most once in 90 days and three times in all

## [1.5.1] - 2026-12-03

### Added
- A short welcome tour on first start. Its first page lists the main settings with their current values, and Change opens each one in Settings; the next pages show what you can do with Word, Excel, PDF and slide files, the tools and drafts
- Settings and the Home menu have "Show the tour" to open it again

### Fixed
- A recent file that Inkwell may no longer read (Android gives only short-lived access to files opened from another app) no longer shows "file type not supported". Inkwell explains what happened and offers to choose the file again, this time keeping access, or to remove it from the list
- With one file at a time, the file you had open no longer comes back on Home after the app restarts

## [1.5.0] - 2026-11-23

### Changed
- New look across the app: a deep navy accent on a light grey page, white rounded cards, large bold titles, pill-shaped switches between Recent, Folders and Tools, and the Figtree typeface
- Editor tool bars float as rounded cards above the bottom edge
- Theme is picked with one control: System, Light, Dark or Black
- Tables are edited right in the document: tap a cell and type, and the row grows as you write. A bar moves between cells and adds or removes rows and columns

### Added
- Black (AMOLED) theme with a true black page and outlined cards
- Several files can be open at once. Back goes Home and leaves them open; an "Open files" card on Home leads back
- The number of open files sits in each editor's top bar and opens a list to switch, open another or close files
- Closing a file with unsaved changes asks whether to save, discard or keep it open
- Open files come back after the app is restarted
- Edit the text of a PDF on the page: tap a paragraph, type, and its lines rewrap in place. The old text is taken out of the file (not covered), the new text uses the paragraph's size, colour and alignment and the PDF's own font when it has the letters
- "Keep several files open" can be turned off in Settings; then one file is open at a time and Back closes it

### Fixed
- Pictures saved as TIFF are shown, for example university logos in the header of a form
- No more large empty space after tables and pictures in Word documents
- Formulas Excel saves with a prefix, such as XLOOKUP, are calculated
- Numbers like 1.250,50 or 1,250.50 in CSV files count as numbers and are shown as written

## [1.4.1] - 2026-11-21

### Added
- Documents are shown on a white sheet with their own colours, also in the dark theme (can be turned off in Settings)
- Tables look like the original: column widths, merged cells, borders, cell colours and formatted, aligned text, with rows as tall as their content
- The header and footer of the first page (for example a title block with logos) are shown above and below the text
- Page breaks are shown as a dashed line

### Fixed
- Text inside content controls (common in forms) is shown and can be edited; the controls are kept when saving
- Text boxes show their text instead of an empty frame

## [1.4.0] - 2026-11-13

### Added
- Word documents look like the original: fonts (closest available family), sizes, text colours, highlight, superscript and subscript, style-based headings, indents, line and paragraph spacing
- Lists show their real numbers and levels (1.1, a), i. and custom bullets)

### Fixed
- Saving no longer replaces a document's own heading styles with built-in ones
- Text that is explicitly not bold or italic inside a bold or italic style stays that way after saving
- Double, dotted and coloured underlines are kept when saving

## [1.3.2] - 2026-11-10

### Fixed
- Documents: the cursor and selection handles now appear where you tap, so text can be edited and deleted anywhere in a paragraph
- Lines of a wrapped title or heading no longer overlap

## [1.3.1] - 2026-11-09

### Added
- Open and edit old Word (.doc) and Excel (.xls) files. Saving creates a .docx or .xlsx copy and leaves the original file untouched; .xls formulas are kept as their values

## [1.3.0] - 2026-11-07

### Added
- Documents: tables and pictures appear in place; tap a table to edit cells or add and remove rows and columns; insert new tables and pictures
- PDF: long-press to select and copy text; Contents menu jumps to the document outline
- Spreadsheets: view charts from the file, freeze panes, filter rows by column values
- Presentations: add, duplicate, move and delete slides; create a new presentation
- OpenDocument: open and save .odt and .ods, view .odp
- Launcher shortcuts: new document, new spreadsheet, scan, tools and the last opened file

## [1.2.1] - 2026-11-06

### Changed
- New English store screenshots with sample documents
- Simpler wording in the store descriptions

## [1.2.0] - 2026-11-05

### Added
- Tools tab with 29 tools that work offline:
  - Organize: merge, split, organize pages (reorder, rotate, duplicate, delete, insert blank), rotate, delete pages
  - Optimize: compress, repair
  - Convert to PDF: images, camera scan with a document filter, Word, Excel/CSV, PowerPoint, text/Markdown
  - Convert from PDF: images (JPG/PNG), Word (text only), PowerPoint, text
  - Edit and secure: sign, watermark, page numbers, password protect (AES-256), unlock, redact, crop, fill form, flatten, properties, extract images, compare two PDFs

## [1.1.0] - 2026-11-04

### Added
- DOCX editing keeps images, tables, links, equations and styles intact
- XLSX cell formatting: bold, italic, colours, fill, borders, alignment, number and date formats
- 20+ new formulas, including VLOOKUP, XLOOKUP, INDEX/MATCH, SUMIFS, COUNTIFS, dates and TEXT
- PDF signatures, form filling and redaction (blur or black box; Inkwell deletes the hidden content from the file)
- PDF highlights and notes can be removed later
- PPTX: edit slide text and export slides to PDF
- Autosaved drafts with crash recovery; optional autosave straight to the file
- Folders tab to browse, rename and delete files
- Thumbnail grid on the home screen
- 20 more interface languages (22 in total)

### Changed
- Smaller APK
- New package name `com.inkwell.app`. Uninstall any earlier Inkwell build (package `com.office.app`) before installing this one

### Fixed
- Highlights and notes are now drawn in the PDF viewer, not only in other PDF apps

## [1.0.0] - 2026-11-04

### Added
- First release: open and edit DOCX, XLSX, CSV, TXT and Markdown; view, annotate, merge and split PDF; view and present PPTX
- Undo and redo in every editor
- Turkish and English interface; icon that follows the wallpaper palette
