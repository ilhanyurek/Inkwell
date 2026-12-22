package com.office.core.sheet

import java.util.TreeMap

/**
 * Something for each cell, kept in blocks of rows. [copy] shares the blocks, and a block is duplicated only when one of
 * the two maps changes it. So an undo step or a save in the background costs next to nothing, even for a big sheet, and
 * a copy can be read on another thread while the original is being edited.
 */
class CellMap<V : Any> : AbstractMutableMap<CellRef, V>() {

    private class Block<V>(var owner: Any, val cells: HashMap<CellRef, V>)

    private var blocks = TreeMap<Int, Block<V>>()
    /** Blocks that carry this mark belong to this map alone and may be changed in place. */
    private var mark = Any()
    private var count = 0
    private var changes = 0
    private var maxColAt = -1
    private var maxColValue = -1

    fun copy(): CellMap<V> {
        val c = CellMap<V>()
        c.blocks = TreeMap(blocks)
        c.count = count
        c.maxColAt = if (maxColAt == changes) 0 else -1
        c.maxColValue = maxColValue
        mark = Any()
        return c
    }

    /** Cells that this map does not share with a copy: what it costs to keep it. */
    fun ownCells(): Int = blocks.values.sumOf { if (it.owner === mark) it.cells.size else 0 }

    private fun writable(index: Int): Block<V> {
        val b = blocks[index]
        if (b != null && b.owner === mark) return b
        return Block(mark, b?.let { HashMap(it.cells) } ?: HashMap()).also { blocks[index] = it }
    }

    override val size: Int get() = count

    override fun isEmpty() = count == 0

    override fun containsKey(key: CellRef): Boolean = blocks[key.row shr SHIFT]?.cells?.containsKey(key) == true

    override fun get(key: CellRef): V? = blocks[key.row shr SHIFT]?.cells?.get(key)

    override fun put(key: CellRef, value: V): V? {
        val old = writable(key.row shr SHIFT).cells.put(key, value)
        if (old == null) { count++; changes++ }
        return old
    }

    override fun remove(key: CellRef): V? {
        if (!containsKey(key)) return null
        val index = key.row shr SHIFT
        val b = writable(index)
        val old = b.cells.remove(key)
        if (b.cells.isEmpty()) blocks.remove(index)
        count--
        changes++
        return old
    }

    override fun clear() {
        blocks = TreeMap()
        count = 0
        changes++
    }

    val maxRow: Int get() = blocks.lastEntry()?.value?.cells?.keys?.maxOf { it.row } ?: -1

    val maxCol: Int
        get() {
            if (maxColAt != changes) {
                var max = -1
                for (b in blocks.values) for (k in b.cells.keys) if (k.col > max) max = k.col
                maxColValue = max
                maxColAt = changes
            }
            return maxColValue
        }

    /** All cells row by row, and from left to right within a row. */
    fun sorted(): Sequence<Map.Entry<CellRef, V>> =
        blocks.values.asSequence().flatMap { b -> b.cells.entries.sortedBy { it.key }.asSequence() }

    /** The cells of the rows [from]..[to], in no particular order. */
    fun inRows(from: Int, to: Int): Sequence<Map.Entry<CellRef, V>> =
        blocks.subMap(from shr SHIFT, true, maxOf(from, to) shr SHIFT, true).values.asSequence()
            .flatMap { it.cells.entries.asSequence() }.filter { it.key.row in from..to }

    /** A map with every cell moved by [where]; cells it gives null for are left out. */
    fun moved(where: (CellRef) -> CellRef?): CellMap<V> {
        val out = CellMap<V>()
        for (b in blocks.values) for ((k, v) in b.cells) where(k)?.let { out[it] = v }
        return out
    }

    /** Rows or columns inserted or removed; the blocks above the change stay shared. */
    fun edited(edit: StructureEdit): CellMap<V> {
        if (!edit.rows) return moved(edit::map)
        val first = edit.at shr SHIFT
        val out = CellMap<V>()
        for ((i, b) in blocks) {
            if (i < first) {
                out.blocks[i] = b
                out.count += b.cells.size
            } else {
                for ((k, v) in b.cells) edit.map(k)?.let { out[it] = v }
            }
        }
        // The shared blocks may belong to this map: from now on they belong to nobody.
        mark = Any()
        return out
    }

    override val entries: MutableSet<MutableMap.MutableEntry<CellRef, V>> = object : AbstractMutableSet<MutableMap.MutableEntry<CellRef, V>>() {
        override val size: Int get() = count
        override fun add(element: MutableMap.MutableEntry<CellRef, V>): Boolean = put(element.key, element.value) != element.value
        override fun iterator() = Cells()
    }

    private inner class Cells : MutableIterator<MutableMap.MutableEntry<CellRef, V>> {
        private val indexes = blocks.keys.toIntArray()
        private var next = 0
        private var inner: Iterator<Map.Entry<CellRef, V>>? = null
        private var last: CellRef? = null

        override fun hasNext(): Boolean {
            while (inner?.hasNext() != true) {
                if (next >= indexes.size) return false
                val b = blocks[indexes[next++]] ?: continue
                // Removing or changing cells on the way must not disturb the walk.
                b.owner = SHARED
                inner = b.cells.entries.iterator()
            }
            return true
        }

        override fun next(): MutableMap.MutableEntry<CellRef, V> {
            if (!hasNext()) throw NoSuchElementException()
            val e = inner!!.next()
            last = e.key
            return Cell(e.key, e.value)
        }

        override fun remove() {
            this@CellMap.remove(last ?: throw IllegalStateException())
        }
    }

    private inner class Cell(override val key: CellRef, override var value: V) : MutableMap.MutableEntry<CellRef, V> {
        override fun setValue(newValue: V): V {
            val old = value
            value = newValue
            put(key, newValue)
            return old
        }

        override fun equals(other: Any?) = other is Map.Entry<*, *> && other.key == key && other.value == value
        override fun hashCode() = key.hashCode() xor value.hashCode()
        override fun toString() = "$key=$value"
    }

    private companion object {
        const val SHIFT = 5
        val SHARED = Any()
    }
}
