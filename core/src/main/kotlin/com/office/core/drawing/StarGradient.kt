package com.office.core.drawing

import kotlin.math.hypot
import kotlin.math.max

/** Colours that turn into each other, the way OpenOffice and its descendants describe them. */
object StarGradient {

    /**
     * [kind] is "linear", "axial", "radial", "ellipsoid", "square" or "rectangular"; [angle] is in degrees against the clock, [border] is how
     * much of the way still has the first colour, and [x] and [y] are where the middle is. [w] and [h] are those of what is filled.
     */
    fun of(kind: String?, angle: Double, border: Float, x: Double, y: Double, stops: List<Pair<Float, Long>>, w: Double, h: Double): Fill.Gradient {
        // Without a turn the colours go from the top to the bottom.
        val way = (90 - angle).mod(360.0).toFloat()
        return when (kind) {
            "axial" -> {
                // Begins in the middle and goes to both sides.
                val half = (1 - border) / 2
                val there = stops.map { (at, c) -> 0.5f + at * half to c }
                val back = stops.asReversed().map { (at, c) -> 0.5f - at * half to c }
                Fill.Gradient(whole(back + there.drop(if (stops[0].first == 0f) 1 else 0)), angle = way)
            }
            "radial", "ellipsoid", "square", "rectangular" -> {
                val round = kind == "radial" || kind == "ellipsoid"
                // The colours begin outside and end in the middle. Their circle goes through the corners when it stands in the middle, and is not larger elsewhere.
                val reach = if (round) hypot(w, h) / 2 / hypot(max(x, 1 - x) * w, max(y, 1 - y) * h).coerceAtLeast(1.0) else 1.0
                val far = ((1 - border) * reach).toFloat().coerceIn(0.01f, 1f)
                Fill.Gradient(whole(stops.asReversed().map { (at, c) -> (1 - at) * far to c }), if (round) Fill.Gradient.Kind.ROUND else Fill.Gradient.Kind.RECTANGLE, centerX = x.toFloat(), centerY = y.toFloat())
            }
            // The first colour also has the room that the border takes.
            else -> Fill.Gradient(whole(stops.map { (at, c) -> border + at * (1 - border) to c }), angle = way)
        }
    }

    private fun whole(stops: List<Pair<Float, Long>>): List<Pair<Float, Long>> =
        (if (stops.first().first > 0f) listOf(0f to stops.first().second) else emptyList()) + stops + if (stops.last().first < 1f) listOf(1f to stops.last().second) else emptyList()
}
