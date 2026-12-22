package com.office.app.ink

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import org.robolectric.Shadows.shadowOf
import android.os.Looper
import java.time.Duration

/**
 * Makes the touch events of a pen and of fingers, the way a tablet sends them: each gets its own stream. Places are
 * those of [view] moved by [dx] and [dy], so that a whole window can get the events for one view in it.
 */
class Hands(private val view: View, private val dx: Float = 0f, private val dy: Float = 0f) {

    private class Contact(val id: Int, var x: Float, var y: Float, var size: Float)

    private val fingers = ArrayList<Contact>()
    private var fingerDown = 0L
    private var penDownTime = 0L
    var penTool = MotionEvent.TOOL_TYPE_STYLUS
    var buttons = 0

    val now: Long get() = SystemClock.uptimeMillis()

    /** Lets time pass; whatever waits on the main thread runs. */
    fun pause(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun send(e: MotionEvent) { view.dispatchTouchEvent(e); e.recycle() }

    // Pen

    fun pen(action: Int, x: Float, y: Float, pressure: Float = 0.5f, tool: Int = penTool) {
        if (action == MotionEvent.ACTION_DOWN) penDownTime = now
        val p = MotionEvent.PointerProperties().apply { id = 0; toolType = tool }
        val c = MotionEvent.PointerCoords().apply { this.x = x + dx; this.y = y + dy; this.pressure = pressure; size = 0.01f }
        send(MotionEvent.obtain(penDownTime, now, action, 1, arrayOf(p), arrayOf(c), 0, buttons, 1f, 1f, 7, 0, InputDevice.SOURCE_STYLUS or InputDevice.SOURCE_TOUCHSCREEN, 0))
    }

    fun penDown(x: Float, y: Float) = pen(MotionEvent.ACTION_DOWN, x, y)
    fun penUp(x: Float, y: Float) = pen(MotionEvent.ACTION_UP, x, y)

    /** Moves the pen along points, 8 ms apart. */
    fun penAlong(points: List<Pair<Float, Float>>) = points.forEach { (x, y) -> pause(8); pen(MotionEvent.ACTION_MOVE, x, y) }

    /** A whole line with the pen. */
    fun write(points: List<Pair<Float, Float>>) {
        penDown(points.first().first, points.first().second)
        penAlong(points.drop(1))
        pause(8)
        penUp(points.last().first, points.last().second)
    }

    fun hover(action: Int, x: Float, y: Float) {
        val p = MotionEvent.PointerProperties().apply { id = 0; toolType = penTool }
        val c = MotionEvent.PointerCoords().apply { this.x = x + dx; this.y = y + dy }
        val e = MotionEvent.obtain(now, now, action, 1, arrayOf(p), arrayOf(c), 0, buttons, 1f, 1f, 7, 0, InputDevice.SOURCE_STYLUS or InputDevice.SOURCE_TOUCHSCREEN, 0)
        view.dispatchGenericMotionEvent(e)
        e.recycle()
    }

    // Fingers and the palm

    private fun touch(action: Int, flags: Int = 0) {
        val props = fingers.map { f -> MotionEvent.PointerProperties().apply { id = f.id; toolType = MotionEvent.TOOL_TYPE_FINGER } }.toTypedArray()
        val at = fingers.map { f -> MotionEvent.PointerCoords().apply { x = f.x + dx; y = f.y + dy; pressure = 1f; touchMajor = f.size; size = 0.1f } }.toTypedArray()
        send(MotionEvent.obtain(fingerDown, now, action, fingers.size, props, at, 0, 0, 1f, 1f, 3, 0, InputDevice.SOURCE_TOUCHSCREEN, flags))
    }

    /** @param size how wide the contact is, in pixels: about 70 for a finger tip, 450 for a palm. */
    fun down(id: Int, x: Float, y: Float, size: Float = 70f) {
        if (fingers.isEmpty()) fingerDown = now
        fingers += Contact(id, x, y, size)
        val i = fingers.lastIndex
        touch(if (fingers.size == 1) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_POINTER_DOWN or (i shl MotionEvent.ACTION_POINTER_INDEX_SHIFT))
    }

    fun move(vararg to: Triple<Int, Float, Float>, size: Float? = null) {
        for ((id, x, y) in to) fingers.first { it.id == id }.let { f -> f.x = x; f.y = y; size?.let { f.size = it } }
        touch(MotionEvent.ACTION_MOVE)
    }

    fun up(id: Int, flags: Int = 0) {
        val i = fingers.indexOfFirst { it.id == id }
        touch(if (fingers.size == 1) MotionEvent.ACTION_UP else MotionEvent.ACTION_POINTER_UP or (i shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), flags)
        fingers.removeAt(i)
    }

    fun cancel() { touch(MotionEvent.ACTION_CANCEL); fingers.clear() }

    /** One finger along points, 8 ms apart. */
    fun finger(points: List<Pair<Float, Float>>, size: Float = 70f) {
        down(0, points.first().first, points.first().second, size)
        for ((x, y) in points.drop(1)) { pause(8); move(Triple(0, x, y)) }
        pause(8)
        up(0)
    }

    /** What Compose sends when it ends a gesture: a cancel that does not say whose. */
    fun namelessCancel() = send(MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0))

    companion object {
        fun line(x0: Float, y0: Float, x1: Float, y1: Float, n: Int = 24) = (0..n).map { i -> x0 + (x1 - x0) * i / n to y0 + (y1 - y0) * i / n }
        fun circle(cx: Float, cy: Float, r: Float, n: Int = 60) = (0..n).map { i ->
            val a = 2 * Math.PI * i / n
            cx + r * Math.cos(a).toFloat() * 1.02f to cy + r * Math.sin(a).toFloat() * 0.98f
        }
    }
}
