package com.office.core

/** The editors the app offers, chosen from a file's extension or MIME type. */
enum class FileKind(val extensions: List<String>, val mimeTypes: List<String>) {
    DOCUMENT(
        listOf("docx", "docm", "dotx", "odt", "doc", "rtf"),
        listOf(
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.ms-word.document.macroEnabled.12",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.template",
            "application/vnd.oasis.opendocument.text",
            "application/msword",
            "application/rtf",
            "text/rtf",
        ),
    ),
    TEXT(listOf("txt", "log", "ini", "json", "xml", "yaml", "yml"), listOf("text/plain", "application/json", "text/xml")),
    MARKDOWN(listOf("md", "markdown"), listOf("text/markdown", "text/x-markdown")),
    SPREADSHEET(
        listOf("xlsx", "xlsm", "xltx", "ods", "xls"),
        listOf(
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "application/vnd.ms-excel.sheet.macroEnabled.12",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.template",
            "application/vnd.oasis.opendocument.spreadsheet",
            "application/vnd.ms-excel",
        ),
    ),
    CSV(listOf("csv", "tsv"), listOf("text/csv", "text/comma-separated-values", "text/tab-separated-values", "application/csv")),
    PDF(listOf("pdf"), listOf("application/pdf")),
    EBOOK(listOf("epub"), listOf("application/epub+zip")),
    ARCHIVE(listOf("zip"), listOf("application/zip", "application/x-zip-compressed")),
    PRESENTATION(
        listOf("pptx", "ppsx", "potx", "odp"),
        listOf(
            "application/vnd.openxmlformats-officedocument.presentationml.presentation",
            "application/vnd.openxmlformats-officedocument.presentationml.slideshow",
            "application/vnd.openxmlformats-officedocument.presentationml.template",
            "application/vnd.oasis.opendocument.presentation",
        ),
    ),
    ;

    val primaryMime: String get() = mimeTypes.first()
    val primaryExtension: String get() = extensions.first()

    companion object {
        fun detect(fileName: String?, mimeType: String?): FileKind? {
            val ext = fileName?.substringAfterLast('.', "")?.lowercase().orEmpty()
            entries.firstOrNull { ext in it.extensions }?.let { return it }
            val mime = mimeType?.lowercase()?.substringBefore(';')?.trim() ?: return null
            entries.firstOrNull { mime in it.mimeTypes }?.let { return it }
            if (mime.startsWith("text/")) return TEXT
            return null
        }

        /** Legacy binary formats we recognise but cannot open, so we can explain why. */
        fun isLegacyBinary(fileName: String?): Boolean =
            fileName?.substringAfterLast('.', "")?.lowercase() == "ppt"

        /** All MIME types the app can open, for the system file picker. */
        val openableMimeTypes: Array<String> get() = entries.flatMap { it.mimeTypes }.distinct().toTypedArray()
    }
}
