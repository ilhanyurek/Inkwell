package com.office.core.ink

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * Follows the pen while it draws. It evens out the shake of the hand, works out how thick the line is from the
 * pressure, speed, direction and tilt, and hands over the finished stroke when the pen lifts.
 *
 * Smoothing makes the line trail the pen a little; [tail] always fills the gap up to the tip, so nothing seems to lag.
 */
class StrokeBuilder(
    private val pen: Pen,
    private val width: Float,
    /** Screen dp per page point: speed and small distances are judged as the hand sees them, at any zoom. */
    private val dpPerPt: Float,
    /** 0 to 1: how strongly the shake of the hand is evened out. */
    smoothing: Float = 0.2f,
    /** The pen reports real pressure; otherwise it is guessed from the speed. */
    private val pressure: Boolean = false,
) {
    /** The filter's memory, in milliseconds. */
    private val tau = smoothing.coerceIn(0f, 1f).pow(1.5f) * 70f
    private val minStep = 0.35f / dpPerPt
    private val taper = when (pen) {
        Pen.FOUNTAIN -> 2.2f * width
        Pen.BRUSH -> 4f * width
        else -> 0f
    }

    private class State {
        var ax = 0f; var ay = 0f
        var bx = 0f; var by = 0f
        var force = 0f
        var speed = 0f
        var waited = 0f
        var ex = 0f; var ey = 0f
        var w = 0f
        var dirX = 0f; var dirY = 0f
        var travelled = 0f

        fun set(o: State) {
            ax = o.ax; ay = o.ay; bx = o.bx; by = o.by; force = o.force; speed = o.speed; waited = o.waited
            ex = o.ex; ey = o.ey; w = o.w; dirX = o.dirX; dirY = o.dirY; travelled = o.travelled
        }
    }

    private val state = State()
    private val ahead = State()
    private val body = Floats(384)
    private var started = false
    private var rawX = 0f
    private var rawY = 0f
    private var rawForce = 0f
    private var rawTilt = 0f
    private var lastTime = 0L

    /** The settled part of the line so far: x, y, thickness. */
    val points: FloatArray get() = body.data
    val count: Int get() = body.size / 3

    /** The way the pen itself went, to recognise shapes in. */
    private val track = Floats(384)
    fun track(): FloatArray = track.toArray()

    /** How far the pen has moved, in screen dp. */
    var length = 0f
        private set

    fun add(x: Float, y: Float, force: Float, tilt: Float, timeMs: Long) {
        val f = force.coerceIn(0f, 1f)
        track.add(x, y, width)
        if (!started) {
            started = true
            state.ax = x; state.ay = y; state.bx = x; state.by = y; state.ex = x; state.ey = y
            state.force = f
            rawTilt = tilt
            state.w = thickness(state, tilt)
            body.add(x, y, state.w * entry(0f))
        } else {
            length += hypot(x - rawX, y - rawY) * dpPerPt
            step(state, x, y, f, tilt, (timeMs - lastTime).coerceIn(1, 60).toFloat(), body)
        }
        rawX = x
        rawY = y
        rawForce = f
        rawTilt = tilt
        lastTime = timeMs
    }

    private fun step(s: State, x: Float, y: Float, f: Float, tilt: Float, dt: Float, out: Floats) {
        val k = if (tau < 0.5f) 1f else 1f - exp(-dt / (tau / 2))
        s.ax += (x - s.ax) * k
        s.ay += (y - s.ay) * k
        s.bx += (s.ax - s.bx) * k
        s.by += (s.ay - s.by) * k
        s.force += (f - s.force) * (1f - exp(-dt / 10f))
        s.waited += dt
        val dx = s.bx - s.ex
        val dy = s.by - s.ey
        val d = hypot(dx, dy)
        if (d < minStep) return
        val v = d * dpPerPt / s.waited
        s.speed += (v - s.speed) * (1f - exp(-d * dpPerPt / 5f))
        val kd = 1f - exp(-d / (0.5f * width + minStep))
        s.dirX += (dx / d - s.dirX) * kd
        s.dirY += (dy / d - s.dirY) * kd
        s.w += (thickness(s, tilt) - s.w) * (1f - exp(-d / (0.7f * width + minStep)))
        s.travelled += d
        out.add(s.bx, s.by, s.w * entry(s.travelled))
        s.ex = s.bx
        s.ey = s.by
        s.waited = 0f
    }

    /** How hard the pen presses, 0 to 1; without a pressure sensor, slow counts as pressing and fast as light. */
    private fun press(s: State): Float = if (pressure) s.force else 0.62f - 0.42f * s.speed / (s.speed + 0.8f)

    private fun thickness(s: State, tilt: Float): Float = width * when (pen) {
        Pen.BALLPOINT, Pen.HIGHLIGHTER -> 1f
        Pen.FOUNTAIN -> 0.42f + 1.25f * press(s).pow(0.9f)
        Pen.BRUSH -> 0.12f + 2.1f * press(s).pow(1.35f)
        Pen.CALLIGRAPHY -> {
            val steady = min(1f, hypot(s.dirX, s.dirY) * 1.4f)
            val across = if (steady < 0.05f) 0.5f else abs(sin(atan2(s.dirY, s.dirX) + NIB))
            (0.24f + 1.06f * across) * (0.86f + 0.3f * press(s))
        }
        Pen.PENCIL -> {
            val t = ((tilt - 0.65f) / 0.6f).coerceIn(0f, 1f)
            (0.72f + 0.6f * press(s)) * (1f + 5f * t * t * (3 - 2 * t))
        }
    }

    /** A guessed pressure starts light, as a real pen does. */
    private fun entry(travelled: Float): Float =
        if (pressure || taper <= 0f) 1f else 0.5f + 0.5f * (travelled / (taper * 0.6f)).coerceIn(0f, 1f)

    /**
     * What to draw after [points] now: the way from the settled line to the tip of the pen, and on along [predicted]
     * (x, y, force and milliseconds per point), where the pen is expected to be when the screen shows it.
     */
    fun tail(out: Floats, predicted: FloatArray? = null) {
        if (!started) return
        ahead.set(state)
        if (predicted != null) {
            var i = 0
            while (i + 3 < predicted.size) {
                step(ahead, predicted[i], predicted[i + 1], predicted[i + 2], rawTilt, predicted[i + 3].coerceAtLeast(1f), out)
                i += 4
            }
            val m = predicted.size
            if (m >= 4) settle(ahead, predicted[m - 4], predicted[m - 3], predicted[m - 2], out) else settle(ahead, rawX, rawY, rawForce, out)
        } else {
            settle(ahead, rawX, rawY, rawForce, out)
        }
    }

    /** Lets the filter run on until the line reaches ([x], [y]). */
    private fun settle(s: State, x: Float, y: Float, f: Float, out: Floats) {
        var guard = 0
        while (hypot(s.bx - x, s.by - y) > minStep && guard++ < 60) step(s, x, y, f, rawTilt, 3f, out)
        val dx = x - s.ex
        val dy = y - s.ey
        if (hypot(dx, dy) > minStep * 0.25f) {
            s.travelled += hypot(dx, dy)
            out.add(x, y, s.w * entry(s.travelled))
            s.ex = x
            s.ey = y
        }
    }

    /** The finished stroke; null when nothing was drawn. */
    fun finish(color: Int, dash: Dash = Dash.SOLID): Stroke? {
        if (!started) return null
        settle(state, rawX, rawY, rawForce, body)
        val p = body.toArray()
        val n = p.size / 3
        var total = 0f
        var thickest = 0f
        for (i in 0 until n) {
            if (i > 0) total += hypot(p[3 * i] - p[3 * i - 3], p[3 * i + 1] - p[3 * i - 2])
            thickest = max(thickest, p[3 * i + 2])
        }
        // The dot of an i: the pen hardly moved, or not at all.
        if (total < 0.45f * width) {
            val even = pen.even || pen == Pen.PENCIL
            return Stroke(pen, color, width, floatArrayOf(p[3 * (n / 2)], p[3 * (n / 2) + 1], if (even) thickest else max(thickest, 0.95f * width)))
        }
        if (taper > 0f) leave(p, n, total)
        return Stroke(pen, color, width, InkPaths.simplify(p, 0.1f / dpPerPt), dash = dash)
    }

    /** Points the end of the line: more after a quick flick than after a slow stop. */
    private fun leave(p: FloatArray, n: Int, total: Float) {
        val flick = (state.speed / 0.6f).coerceIn(0f, 1f)
        val end = if (pen == Pen.BRUSH) 0.62f - 0.54f * flick else 0.85f - 0.5f * flick
        val reach = min(taper, total * 0.4f)
        var d = 0f
        for (i in n - 1 downTo 0) {
            if (i < n - 1) d += hypot(p[3 * i] - p[3 * i + 3], p[3 * i + 1] - p[3 * i + 4])
            if (d >= reach) break
            p[3 * i + 2] *= end + (1f - end) * (d / reach).pow(0.8f)
        }
    }

    private companion object {
        /** The flat nib is held at about 40 degrees. */
        const val NIB = 0.7f
    }
}
