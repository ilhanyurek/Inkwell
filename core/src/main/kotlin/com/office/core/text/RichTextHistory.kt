package com.office.core.text

/**
 * The steps back (or forward) of an editor. Only the newest one is kept as a whole; of the others just what differs
 * from the one above is, so that a long history of a long text does not fill the memory.
 */
class RichTextHistory<T>(private val limit: Int = 200) {
    private class Step<T>(var whole: RichText?, var patch: RichText.Patch?, val extra: T)

    private val steps = ArrayDeque<Step<T>>()

    val isEmpty: Boolean get() = steps.isEmpty()

    /** Remembers [model] together with whatever else belongs to that moment, such as the selection. */
    fun push(model: RichText, extra: T) {
        steps.lastOrNull()?.let { below ->
            below.patch = below.whole?.since(model)
            below.whole = null
        }
        steps.addLast(Step(model, null, extra))
        if (steps.size > limit) steps.removeFirst()
    }

    fun pop(): Pair<RichText, T>? {
        val top = steps.removeLastOrNull() ?: return null
        val model = top.whole ?: return null
        steps.lastOrNull()?.let { below ->
            below.whole = below.patch?.let(model::patched)
            below.patch = null
        }
        return model to top.extra
    }

    fun clear() = steps.clear()
}
