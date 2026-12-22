package com.office.app.ui.ink

import android.view.MotionEvent

/**
 * Tells the pen from the hand that holds it. A hand resting on the screen makes touches of its own: before the pen
 * comes down, while it writes, and just after it lifts. None of them may draw, scroll or zoom.
 */
class PalmGuard(
    /** Millimetres per pixel of the touch size the screen reports. */
    private val mmPerPx: Float,
) {
    var penDown = false
        private set
    private var hovering = false
    private var lastPen = NEVER

    /** The pen touched or is near the screen. */
    fun pen(now: Long, down: Boolean) { penDown = down; hovering = false; lastPen = now }
    fun hover(now: Long, near: Boolean) { hovering = near; lastPen = maxOf(lastPen, now) }

    /** The pen is gone without a word. */
    fun lost() { penDown = false; hovering = false }

    /** Whether a touch that starts now belongs to the hand with the pen. */
    fun blocks(now: Long): Boolean = penDown || (hovering && now - lastPen < HOVER_LOST) || (lastPen != NEVER && now - lastPen < AFTER)

    /** Whether the touch is far too large for a finger tip. */
    fun large(e: MotionEvent, index: Int): Boolean {
        if (e.getToolType(index) == TOOL_TYPE_PALM) return true
        val mm = e.getTouchMajor(index) * mmPerPx
        // Screens that do not measure the size report nothing, or something absurd.
        return mm > PALM_MM && mm < 200f
    }

    companion object {
        private const val NEVER = Long.MIN_VALUE

        /** The hand often lifts a moment after the pen, or shifts between two words. */
        const val AFTER = 500L

        /** Hovering ends with an event; should it get lost, touches must not stay dead. */
        private const val HOVER_LOST = 3000L

        /** Some screens tell a palm from a finger themselves. */
        private const val TOOL_TYPE_PALM = 5

        /** A thumb pressed flat reaches about 20 mm. */
        private const val PALM_MM = 23f
    }
}

/**
 * Where the pen is, heard from the window itself. Compose loses track of a hovering pen when hand and pen take turns,
 * and it says nothing to the page of a pen that is over the controls while the hand already lies on the page.
 */
object PenWatch {
    private val listeners = ArrayList<(MotionEvent) -> Unit>()

    fun add(listener: (MotionEvent) -> Unit) { listeners += listener }
    fun remove(listener: (MotionEvent) -> Unit) { listeners -= listener }

    fun tell(e: MotionEvent) {
        val tool = e.getToolType(0)
        if (tool == MotionEvent.TOOL_TYPE_STYLUS || tool == MotionEvent.TOOL_TYPE_ERASER) for (i in listeners.indices.reversed()) listeners[i](e)
    }
}

/**
 * Samsung sends numbers of its own while the button of the S Pen is held: 211 instead of "down", 212 "up", 213 "move"
 * and 214 "cancel". Nothing else understands them, so the window puts them right before anybody sees them.
 */
object SPen {
    /** The button is held. */
    var button = false
        private set

    fun normal(e: MotionEvent) {
        val usual = when (e.actionMasked) {
            211 -> MotionEvent.ACTION_DOWN
            212 -> MotionEvent.ACTION_UP
            213 -> MotionEvent.ACTION_MOVE
            214 -> MotionEvent.ACTION_CANCEL
            MotionEvent.ACTION_DOWN -> { button = false; return }
            else -> return
        }
        button = true
        e.action = usual
    }
}
