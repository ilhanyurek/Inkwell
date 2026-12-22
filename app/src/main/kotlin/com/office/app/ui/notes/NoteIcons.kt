package com.office.app.ui.notes

import androidx.compose.ui.graphics.vector.ImageVector
import com.office.app.ui.design.lineIcon

/** Line icons of the notes. */
internal object NoteIcons {
    val OnPdf: ImageVector by lazy {
        lineIcon(
            "OnPdf", "M12.5 22H18a2 2 0 0 0 2-2V7l-5-5H6a2 2 0 0 0-2 2v9.5", "M14 2v4a2 2 0 0 0 2 2h4",
            "M13.4 15.6a1 1 0 1 0-3-3l-5 5a2 2 0 0 0-.5.9l-.8 2.9a.5.5 0 0 0 .6.6l2.9-.8a2 2 0 0 0 .9-.5z",
        )
    }
    val Sort: ImageVector by lazy { lineIcon("Sort", "m3 16 4 4 4-4M7 20V4M11 4h10M11 8h7M11 12h4") }
    val Folder: ImageVector by lazy { lineIcon("Folder", "M20 20a2 2 0 0 0 2-2V8a2 2 0 0 0-2-2h-7.9a2 2 0 0 1-1.7-.9L9.6 3.9A2 2 0 0 0 7.9 3H4a2 2 0 0 0-2 2v13a2 2 0 0 0 2 2z") }
    val NewFolder: ImageVector by lazy { lineIcon("NewFolder", "M20 20a2 2 0 0 0 2-2V8a2 2 0 0 0-2-2h-7.9a2 2 0 0 1-1.7-.9L9.6 3.9A2 2 0 0 0 7.9 3H4a2 2 0 0 0-2 2v13a2 2 0 0 0 2 2zM12 10v6M9 13h6") }
}
