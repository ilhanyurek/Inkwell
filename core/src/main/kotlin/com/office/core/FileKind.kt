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

        /** All MIME types the app can open, for the system file picker. */
        val openableMimeTypes: Array<String> get() = entries.flatMap { it.mimeTypes }.distinct().toTypedArray()
    }
}
