package com.office.core.ink

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random

/** Lines as a hand draws them: not quite straight, rounded at the corners, ends that miss each other. */
class HandDrawn(seed: Int) {
    private val rnd = Random(seed)

    private fun between(a: Float, b: Float) = a + (b - a) * rnd.nextFloat()

    /**
     * Walks along the [corners] (x, y pairs) with a slow wobble of [wobble] and a tremor of [jitter]; corners are
     * rounded over [round]. Ends with the pen resting, as when a shape is held.
     */
    fun draw(corners: FloatArray, wobble: Float, jitter: Float = 0.15f, round: Float = 2f, rest: Int = 12): FloatArray {
        val dense = ArrayList<Pair<Float, Float>>()
        for (i in 2 until corners.size step 2) {
            val d = hypot(corners[i] - corners[i - 2], corners[i + 1] - corners[i - 1])
            val n = (d / 0.5f).toInt().coerceAtLeast(1)
            for (k in 0 until n) {
                val t = k / n.toFloat()
                dense += (corners[i - 2] + (corners[i] - corners[i - 2]) * t) to (corners[i - 1] + (corners[i + 1] - corners[i - 1]) * t)
            }
        }
        dense += corners[corners.size - 2] to corners[corners.size - 1]
        val r = (round / 0.5f).toInt()
        val soft = dense.indices.map { i ->
            val a = (i - r).coerceAtLeast(0)
            val b = (i + r).coerceAtMost(dense.size - 1)
            var x = 0f
            var y = 0f
            for (k in a..b) { x += dense[k].first; y += dense[k].second }
            (x / (b - a + 1)) to (y / (b - a + 1))
        }
        val waves = List(3) { floatArrayOf(between(30f, 110f), between(0f, 6.28f), between(0f, 6.28f), wobble * between(0.3f, 0.8f)) }
        val out = Floats()
        var i = 0
        while (i < soft.size) {
            val s = i * 0.5f
            var x = soft[i].first + between(-jitter, jitter)
            var y = soft[i].second + between(-jitter, jitter)
            for (w in waves) {
                x += w[3] * sin(2 * PI.toFloat() * s / w[0] + w[1])
                y += w[3] * sin(2 * PI.toFloat() * s / w[0] + w[2])
            }
            out.add(x, y, 1f)
            i += rnd.nextInt(2, 9)
        }
        val lx = out.data[out.size - 3]
        val ly = out.data[out.size - 2]
        repeat(rest) { out.add(lx + between(-0.6f, 0.6f), ly + between(-0.6f, 0.6f), 1f) }
        return out.toArray()
    }

    fun polygon(n: Int, cx: Float, cy: Float, rx: Float, ry: Float, turn: Float, gap: Float = 0f): FloatArray {
        val c = FloatArray(2 * n + 2)
        for (i in 0..n) {
            val a = turn + 2 * PI.toFloat() * i / n
            c[2 * i] = cx + rx * cos(a)
            c[2 * i + 1] = cy + ry * sin(a)
        }
        // The end stops short of the start, or passes it.
        val k = 2 * n
        c[k] = c[k] + (c[k - 2] - c[k]) * gap
        c[k + 1] = c[k + 1] + (c[k - 1] - c[k + 1]) * gap
        return c
    }

    fun rectangle(cx: Float, cy: Float, w: Float, h: Float, turn: Float, gap: Float = 0f): FloatArray {
        val xs = floatArrayOf(-w / 2, w / 2, w / 2, -w / 2, -w / 2)
        val ys = floatArrayOf(-h / 2, -h / 2, h / 2, h / 2, -h / 2 + h * gap)
        return FloatArray(10) { i ->
            val x = xs[i / 2]
            val y = ys[i / 2]
            if (i % 2 == 0) cx + x * cos(turn) - y * sin(turn) else cy + x * sin(turn) + y * cos(turn)
        }
    }

    fun ellipse(cx: Float, cy: Float, rx: Float, ry: Float, turn: Float, from: Float = 0f, sweep: Float = 1f): FloatArray {
        val n = 90
        return FloatArray(2 * n + 2) { i ->
            val a = from + 2 * PI.toFloat() * sweep * (i / 2) / n
            val x = rx * cos(a)
            val y = ry * sin(a)
            if (i % 2 == 0) cx + x * cos(turn) - y * sin(turn) else cy + x * sin(turn) + y * cos(turn)
        }
    }
}
