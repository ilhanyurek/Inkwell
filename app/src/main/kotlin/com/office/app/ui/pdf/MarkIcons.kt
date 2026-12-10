package com.office.app.ui.pdf

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/** Line icons of the annotation tools, drawn like the rest of the Midnight Pro set (24 grid, 2 wide, round ends). */
internal object MarkIcons {
    val Pen: ImageVector by lazy { icon("Pen", "m15 5 4 4L8 20H4v-4z") }
    val Marker: ImageVector by lazy { icon("Marker", "m9 11 6-6 4 4-6 6M9 11l-4 4v4h4l4-4M3 21h8") }
    val Shapes: ImageVector by lazy {
        icon("Shapes", "M4 3h8a1 1 0 0 1 1 1v8a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1V4a1 1 0 0 1 1-1z", "M21 16a5 5 0 1 1-10 0a5 5 0 1 1 10 0z")
    }
    val TextBox: ImageVector by lazy { icon("TextBox", "M5 6V4h14v2M12 4v16M9 20h6") }
    val Stamp: ImageVector by lazy { icon("Stamp", "M9 3h6v6l3 3v3H6v-3l3-3zM5 19h14v2H5z") }
    val Sign: ImageVector by lazy { icon("Sign", "M3 17c3-6 5-9 7-7s-4 8-1 8 5-6 7-6-1 6 2 6 3-2 3-2") }
    val Erase: ImageVector by lazy { icon("Erase", "m7 21-4-4L14 6l4 4L9 19M21 21H7") }
    val Undo: ImageVector by lazy { icon("Undo", "M9 14 4 9l5-5M4 9h10a6 6 0 0 1 0 12h-3") }
    val Redo: ImageVector by lazy { icon("Redo", "M15 14l5-5-5-5M20 9H10a6 6 0 0 0 0 12h3") }
    val Rectangle: ImageVector by lazy { icon("Rectangle", "M4 6h16v12H4z") }
    val Ellipse: ImageVector by lazy { icon("Ellipse", "M21 12a9 6.5 0 1 1-18 0a9 6.5 0 1 1 18 0z") }
    val Line: ImageVector by lazy { icon("Line", "M5 19 19 5") }
    val Arrow: ImageVector by lazy { icon("Arrow", "M5 19 19 5M10 5h9v9") }
    val Highlight: ImageVector by lazy { icon("Highlight", "M7 17 11 6h2l4 11M8.5 13h7M3 21h18") }
    val Underline: ImageVector by lazy { icon("Underline", "M7 4v6a5 5 0 0 0 10 0V4M5 21h14") }
    val Strike: ImageVector by lazy { icon("Strike", "M17 7a4 3 0 0 0-5-2.5C9 4.5 7.5 6 7.5 7.5 7.5 11 17 10 17 14.5c0 2-2 4-5 4a5 4 0 0 1-5-3M4 12h16") }
    val Squiggly: ImageVector by lazy { icon("Squiggly", "M7 4v6a5 5 0 0 0 10 0V4M3 20l2.25-2 2.25 2 2.25-2 2.25 2 2.25-2 2.25 2 2.25-2 2.25 2") }
    val Freehand: ImageVector by lazy { icon("Freehand", "M3 15c2-4 4-6 6-5s-1 6 2 6 4-8 7-8 2 5 3 5") }
    val Box: ImageVector by lazy { icon("Box", "M4 5h16v14H4zM8 10h8M8 14h5") }
    val Calendar: ImageVector by lazy { icon("Calendar", "M4 6h16v14H4zM4 10h16M8 3v4M16 3v4") }

    private fun icon(name: String, vararg paths: String): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            paths.forEach { d ->
                addPath(
                    pathData = PathParser().parsePathString(d).toNodes(),
                    fill = null,
                    stroke = SolidColor(Color.Black),
                    strokeLineWidth = 2f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                )
            }
        }.build()
}
