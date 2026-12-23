package com.office.core

/** The editors the app offers, chosen from a file's extension or MIME type. */
enum class FileKind(val extensions: List<String>, val mimeTypes: List<String>) {
    DOCUMENT(
        listOf("docx", "docm", "dotx", "dotm", "odt", "ott", "doc", "dot", "rtf"),
        listOf(
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.ms-word.document.macroEnabled.12",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.template",
            "application/vnd.ms-word.template.macroEnabled.12",
            "application/vnd.oasis.opendocument.text",
            "application/vnd.oasis.opendocument.text-template",
            "application/msword",
            "application/rtf",
            "text/rtf",
        ),
    ),
    TEXT(listOf("txt", "log", "ini", "json", "xml", "yaml", "yml", "conf", "cfg", "properties", "srt", "tex"), listOf("text/plain", "application/json", "text/xml")),
    MARKDOWN(listOf("md", "markdown"), listOf("text/markdown", "text/x-markdown")),
    SPREADSHEET(
        listOf("xlsx", "xlsm", "xltx", "xltm", "ods", "ots", "xls", "xlt"),
        listOf(
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "application/vnd.ms-excel.sheet.macroEnabled.12",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.template",
            "application/vnd.ms-excel.template.macroEnabled.12",
            "application/vnd.oasis.opendocument.spreadsheet",
            "application/vnd.oasis.opendocument.spreadsheet-template",
            "application/vnd.ms-excel",
        ),
    ),
    CSV(listOf("csv", "tsv", "tab"), listOf("text/csv", "text/comma-separated-values", "text/tab-separated-values", "application/csv")),
    PDF(listOf("pdf"), listOf("application/pdf")),
    EBOOK(listOf("epub"), listOf("application/epub+zip")),
    ARCHIVE(listOf("zip"), listOf("application/zip", "application/x-zip-compressed")),
    PRESENTATION(
        listOf("pptx", "ppsx", "potx", "pptm", "ppsm", "potm", "odp", "otp", "ppt", "pps", "pot"),
        listOf(
            "application/vnd.openxmlformats-officedocument.presentationml.presentation",
            "application/vnd.openxmlformats-officedocument.presentationml.slideshow",
            "application/vnd.openxmlformats-officedocument.presentationml.template",
            "application/vnd.ms-powerpoint.presentation.macroEnabled.12",
            "application/vnd.ms-powerpoint.slideshow.macroEnabled.12",
            "application/vnd.ms-powerpoint.template.macroEnabled.12",
            "application/vnd.oasis.opendocument.presentation",
            "application/vnd.oasis.opendocument.presentation-template",
            "application/vnd.ms-powerpoint",
        ),
    ),
    ;

    val primaryMime: String get() = mimeTypes.first()
    val primaryExtension: String get() = extensions.first()

    companion object {
        fun detect(fileName: String?, mimeType: String?): FileKind? {
            // Browsers and chats put a number behind the name of a file that is there already: "report.pdf (1)".
            val ext = fileName?.substringAfterLast('.', "")?.lowercase()?.substringBefore(' ').orEmpty()
            entries.firstOrNull { ext in it.extensions }?.let { return it }
            val mime = mimeType?.lowercase()?.substringBefore(';')?.trim() ?: return null
            entries.firstOrNull { k -> k.mimeTypes.any { it.equals(mime, ignoreCase = true) } }?.let { return it }
            if (mime.startsWith("text/")) return TEXT
            return null
        }

        /**
         * What a file is when its first bytes, [head] (64 KB are plenty), say something else than its name and type,
         * which led to [kind]. The whole file comes from [all] where they are not enough, or null when it is too big.
         */
        fun check(kind: FileKind?, head: ByteArray, all: () -> ByteArray?): FileKind? {
            fun starts(vararg b: Int) = head.size >= b.size && b.indices.all { head[it] == b[it].toByte() }
            val text = kind == TEXT || kind == CSV || kind == MARKDOWN
            return when {
                starts('%'.code, 'P'.code, 'D'.code, 'F'.code, '-'.code) -> PDF
                starts('{'.code, '\\'.code, 'r'.code, 't'.code, 'f'.code) -> DOCUMENT
                starts('P'.code, 'K'.code, 3, 4) -> if (kind == null || kind == PDF || text) inZip(all()) else kind
                starts(0xD0, 0xCF, 0x11, 0xE0) -> if (kind == null || kind == PDF || kind == EBOOK || kind == ARCHIVE || text) inCompound(all()) else kind
                kind != null -> kind
                String(head, 0, minOf(head.size, 1024), Charsets.ISO_8859_1).contains("%PDF-") -> PDF
                looksLikeText(head) -> TEXT
                else -> null
            }
        }

        private fun inZip(bytes: ByteArray?): FileKind {
            val pkg = bytes?.let { runCatching { com.office.core.zip.ZipPackage.read(it) }.getOrNull() } ?: return ARCHIVE
            pkg.bytes("mimetype")?.toString(Charsets.US_ASCII)?.trim()?.let { type -> entries.firstOrNull { type in it.mimeTypes }?.let { return it } }
            if ("[Content_Types].xml" !in pkg) return ARCHIVE
            fun has(folder: String) = pkg.entries.keys.any { it.startsWith(folder, ignoreCase = true) }
            return if (has("word/")) DOCUMENT else if (has("xl/")) SPREADSHEET else if (has("ppt/")) PRESENTATION else ARCHIVE
        }

        private fun inCompound(bytes: ByteArray?): FileKind? {
            val names = bytes?.let { runCatching { com.office.core.ole.Cfb.read(it).keys }.getOrNull() } ?: return null
            return when {
                "WordDocument" in names -> DOCUMENT
                "Workbook" in names || "Book" in names -> SPREADSHEET
                "PowerPoint Document" in names -> PRESENTATION
                // A newer file with a password; only the password tells which kind it is.
                "EncryptedPackage" in names -> DOCUMENT
                else -> null
            }
        }

        fun looksLikeText(bytes: ByteArray): Boolean {
            val text = com.office.core.text.TextFormat.read(bytes).first
            val odd = text.count { it < ' ' && it != '\n' && it != '\r' && it != '\t' && it != '\u000c' || it == '\ufffd' }
            return odd * 200 <= text.length
        }

        /** The exact type of a file, which its kind does not tell: an .odt is a [DOCUMENT] too, but not a Word file. */
        fun mimeOf(fileName: String): String? = TYPES[fileName.substringAfterLast('.', "").lowercase()]

        /** The ending that files of the type [mime] have. */
        fun extensionOf(mime: String): String? = TYPES.entries.firstOrNull { it.value.equals(mime, ignoreCase = true) }?.key

        private val TYPES: Map<String, String> = buildMap {
            // The types stand in the same order as the endings they belong to.
            for ((kind, count) in listOf(DOCUMENT to 6, SPREADSHEET to 6)) for (i in 0 until count) put(kind.extensions[i], kind.mimeTypes[i])
            put("pptx", PRESENTATION.mimeTypes[0]); put("ppsx", PRESENTATION.mimeTypes[1]); put("potx", PRESENTATION.mimeTypes[2])
            put("pptm", PRESENTATION.mimeTypes[3]); put("ppsm", PRESENTATION.mimeTypes[4]); put("potm", PRESENTATION.mimeTypes[5])
            put("odp", PRESENTATION.mimeTypes[6]); put("otp", PRESENTATION.mimeTypes[7])
            for (e in listOf("ppt", "pps", "pot")) put(e, "application/vnd.ms-powerpoint")
            for (e in listOf("doc", "dot")) put(e, "application/msword")
            for (e in listOf("xls", "xlt")) put(e, "application/vnd.ms-excel")
            put("rtf", "application/rtf")
            put("json", "application/json"); put("xml", "text/xml")
            for (e in TEXT.extensions) putIfAbsent(e, "text/plain")
            for (e in MARKDOWN.extensions) put(e, "text/markdown")
            put("csv", "text/csv"); put("tsv", "text/tab-separated-values"); put("tab", "text/tab-separated-values")
            for (k in listOf(PDF, EBOOK, ARCHIVE)) put(k.primaryExtension, k.primaryMime)
        }

        /** All MIME types the app can open, for the system file picker. */
        val openableMimeTypes: Array<String> get() = entries.flatMap { it.mimeTypes }.distinct().toTypedArray()
    }
}
