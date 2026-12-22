package com.office.app.ui.ink

import androidx.compose.ui.graphics.vector.ImageVector
import com.office.app.ui.design.lineIcon

/** Line icons of the writing tools that the annotation tools do not have. */
internal object InkIcons {
    val Lasso: ImageVector by lazy {
        lineIcon(
            "Lasso", "M7 22a5 5 0 0 1-2-4", "M3.3 14A6.8 6.8 0 0 1 2 10c0-4.4 4.5-8 10-8s10 3.6 10 8-4.5 8-10 8a12 12 0 0 1-5-1",
            "M5 18a2 2 0 1 0 0-4 2 2 0 0 0 0 4z",
        )
    }
    val Picture: ImageVector by lazy {
        lineIcon("Picture", "M5 3h14a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2z", "M11 9a2 2 0 1 1-4 0a2 2 0 1 1 4 0z", "m21 15-3.1-3.1a2 2 0 0 0-2.8 0L6 21")
    }
    val Laser: ImageVector by lazy { lineIcon("Laser", "M15 4V2M15 16v-2M8 9h2M20 9h2M17.8 11.8 19 13M15 9h.01M17.8 6.2 19 5M3 21l9-9M12.2 6.2 11 5") }
    val Auto: ImageVector by lazy {
        lineIcon("Auto", "M11 4.5 12.8 10a2 2 0 0 0 1.2 1.2L19.5 13 14 14.8a2 2 0 0 0-1.2 1.2L11 21.5 9.2 16A2 2 0 0 0 8 14.8L2.5 13 8 11.2A2 2 0 0 0 9.2 10z", "M19 2.5v5M21.5 5h-5")
    }
    val Triangle: ImageVector by lazy { lineIcon("Triangle", "M12 4 21 20H3z") }
    val Filled: ImageVector by lazy { lineIcon("Filled", "M5 4h14a1 1 0 0 1 1 1v14a1 1 0 0 1-1 1H5a1 1 0 0 1-1-1V5a1 1 0 0 1 1-1z", "M8.5 15.5l7-7M8 11l3-3M13 16l3-3") }
    val Solid: ImageVector by lazy { lineIcon("Solid", "M3 12h18") }
    val Dashed: ImageVector by lazy { lineIcon("Dashed", "M3 12h4M10 12h4M17 12h4") }
    val Dotted: ImageVector by lazy { lineIcon("Dotted", "M4 12h.01M9.3 12h.01M14.7 12h.01M20 12h.01") }
    val Straighten: ImageVector by lazy { lineIcon("Straighten", "M3 20h18", "M5 15 9 6l4 9M6.3 12h5.4", "M17 15a2 2 0 1 0 0-4 2 2 0 0 0 0 4zM19 10.5V15") }
    val Cut: ImageVector by lazy { lineIcon("Cut", "M9 6a3 3 0 1 1-6 0 3 3 0 1 1 6 0zM9 18a3 3 0 1 1-6 0 3 3 0 1 1 6 0z", "M20 4 8.1 15.9M14.5 14.5 20 20M8.1 8.1 12 12") }
    val Copy: ImageVector by lazy { lineIcon("Copy", "M10 8h10a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H10a2 2 0 0 1-2-2V10a2 2 0 0 1 2-2z", "M4 16a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h10a2 2 0 0 1 2 2") }
    val Twin: ImageVector by lazy { lineIcon("Twin", "M10 8h10a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H10a2 2 0 0 1-2-2V10a2 2 0 0 1 2-2z", "M4 16a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h10a2 2 0 0 1 2 2", "M15 12v6M12 15h6") }
    val Trash: ImageVector by lazy { lineIcon("Trash", "M3 6h18M19 6v14a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V6M8 6V4a2 2 0 0 1 2-2h4a2 2 0 0 1 2 2v2M10 11v6M14 11v6") }
    val Read: ImageVector by lazy { lineIcon("Read", "M12 7v14", "M3 18a1 1 0 0 1-1-1V4a1 1 0 0 1 1-1h5a4 4 0 0 1 4 4 4 4 0 0 1 4-4h5a1 1 0 0 1 1 1v13a1 1 0 0 1-1 1h-6a3 3 0 0 0-3 3 3 3 0 0 0-3-3z") }
    val Edit: ImageVector by lazy { lineIcon("Edit", "M12 20h9", "M16.4 3.6a1 1 0 0 1 3 3L7.4 18.6a2 2 0 0 1-.9.5l-2.9.9a.5.5 0 0 1-.6-.6l.9-2.9a2 2 0 0 1 .5-.9z") }
    val Drop: ImageVector by lazy { lineIcon("Drop", "M12 22a7 7 0 0 0 7-7c0-2-1-3.9-3-5.5s-3.5-4-4-6.5c-.5 2.5-2 4.9-4 6.5C6 11.1 5 13 5 15a7 7 0 0 0 7 7z") }
    val Star: ImageVector by lazy { lineIcon("Star", "m12 3 2.7 5.6 6.1.8-4.5 4.3 1.1 6.1L12 16.9 6.6 19.8l1.1-6.1L3.2 9.4l6.1-.8z") }
    val Plus: ImageVector by lazy { lineIcon("Plus", "M12 5v14M5 12h14") }
    val Minus: ImageVector by lazy { lineIcon("Minus", "M5 12h14") }
    val Thinner: ImageVector by lazy { lineIcon("Thinner", "M3 19 13 5", "M16 12h6") }
    val Thicker: ImageVector by lazy { lineIcon("Thicker", "M3 19 13 5M5.5 19 15 6M4.2 19 14 5.5", "M16 13h6M19 10v6") }
    val Camera: ImageVector by lazy { lineIcon("Camera", "M14.5 4h-5L7 7H4a2 2 0 0 0-2 2v9a2 2 0 0 0 2 2h16a2 2 0 0 0 2-2V9a2 2 0 0 0-2-2h-3z", "M15 13a3 3 0 1 1-6 0 3 3 0 1 1 6 0z") }
}
