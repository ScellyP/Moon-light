package com.scell.moonlight.player

import java.util.Collections
import java.util.Random

enum class Repeat { OFF, ALL, ONE }

/**
 * The play order: which song is next, shuffle, repeat. Pure Kotlin (no Android classes), so it can be
 * unit-tested on a plain JVM. It reproduces the behaviour of the WebView player's queue:
 *
 *  - Shuffle works in rounds. Every song is played once, in random order, before any repeats. The queue is
 *    always [songs already played this round] + [songs not played yet, shuffled], so turning shuffle on
 *    mid-song keeps that song first.
 *  - Repeat ALL at the end of a shuffled queue starts a new round whose first song is never the last one played.
 *  - Songs are identified by id (the file path); the queue never holds Track objects.
 */
class PlayQueue(private val random: Random = Random()) {

    private var original: List<String> = emptyList()      // the selection in its own order
    private val played = LinkedHashSet<String>()           // songs already played in this shuffle round
    private var pending: List<String>? = null              // next round, worked out once

    /** The order songs play in. */
    var order: List<String> = emptyList()
        private set
    var index: Int = -1
        private set
    var shuffle: Boolean = false
        private set
    var repeat: Repeat = Repeat.OFF
        private set

    val current: String? get() = order.getOrNull(index)

    /** What a song list shows: with shuffle on the list keeps the selection's own order. */
    val displayOrder: List<String> get() = if (shuffle && original.isNotEmpty()) original else order

    /** Starts a new queue from [ids]. [currentId] (when in the list) becomes the current song. */
    fun buildFrom(ids: List<String>, currentId: String? = null) {
        original = ids.toList()
        pending = null
        if (shuffle) {
            shuffleInto(original, currentId)
        } else {
            order = original
            index = if (ids.isEmpty()) -1 else (currentId?.let { ids.indexOf(it) }?.takeIf { it >= 0 } ?: 0)
        }
    }

    fun setShuffle(enabled: Boolean, currentId: String?) {
        shuffle = enabled
        pending = null
        if (enabled) {
            shuffleInto(original, currentId)
        } else {
            // The playing song may not be part of the list (it was started from elsewhere): it then leads the queue.
            if (currentId != null && currentId !in original) original = listOf(currentId) + original
            order = original
            index = when {
                order.isEmpty() -> -1
                currentId != null -> order.indexOf(currentId)
                else -> 0
            }
        }
    }

    /** The shuffle button: a brand-new shuffle that never opens with [before] when there is a choice. */
    fun startNewShuffle(ids: List<String>, before: String?): String? {
        if (ids.isEmpty()) return null
        shuffle = true
        played.clear()
        buildFrom(ids, null)
        if (order.size > 1 && order[0] == before) {
            val k = 1 + random.nextInt(order.size - 1)
            val m = order.toMutableList()
            Collections.swap(m, 0, k)
            order = m
        }
        index = 0
        return current
    }

    /** Drag and drop: the song at [from] goes to [to] in the play order. The current song stays current. */
    fun move(from: Int, to: Int): Boolean {
        if (from == to || from !in order.indices || to !in order.indices) return false
        val m = order.toMutableList()
        m.add(to, m.removeAt(from))
        index = when {
            index == from -> to
            from < index && to >= index -> index - 1
            from > index && to <= index -> index + 1
            else -> index
        }
        order = m
        if (!shuffle) original = m
        pending = null
        return true
    }

    fun cycleRepeat() {
        repeat = when (repeat) {
            Repeat.OFF -> Repeat.ALL
            Repeat.ALL -> Repeat.ONE
            Repeat.ONE -> Repeat.OFF
        }
    }

    /** Everything needed to bring the queue back after a restart, including which songs this shuffle round has played. */
    class Snapshot(
        val original: List<String>, val order: List<String>, val played: List<String>,
        val shuffle: Boolean, val repeat: Repeat,
    )

    fun snapshot() = Snapshot(original, order, played.toList(), shuffle, repeat)

    /** Puts a saved queue back. Songs that are no longer in [valid] (deleted meanwhile) are dropped; [currentId] becomes current. */
    fun restore(s: Snapshot, valid: Set<String>, currentId: String?) {
        original = s.original.filter { it in valid }
        order = s.order.filter { it in valid }
        played.clear()
        played.addAll(s.played.filter { it in valid })
        shuffle = s.shuffle
        repeat = s.repeat
        pending = null
        index = if (order.isEmpty()) -1 else (currentId?.let { order.indexOf(it) }?.takeIf { it >= 0 } ?: 0)
    }

    /** Called when a song starts: with shuffle on it now counts as played this round. */
    fun noteStarted(id: String) {
        if (shuffle) played.add(id)
    }

    /**
     * Moves to the next song and returns it (null at the end of the queue with repeat off).
     * [ignoreRepeatOne]: a tap on Next moves on even when "repeat one" is set; only a song that ended repeats.
     */
    fun advance(ignoreRepeatOne: Boolean = false): String? {
        if (repeat == Repeat.ONE && !ignoreRepeatOne) return current
        val next = index + 1
        if (next < order.size) {
            index = next
        } else if ((repeat == Repeat.ALL || repeat == Repeat.ONE) && order.isNotEmpty()) {
            if (pendingRound() != null) adoptPending() else index = 0
        } else {
            return null
        }
        return current
    }

    /** The song [advance] would move to (null at the end of the queue, or on repeat-one), without moving. */
    fun peekNext(): String? {
        if (repeat == Repeat.ONE) return null
        order.getOrNull(index + 1)?.let { return it }
        if (repeat != Repeat.ALL || order.isEmpty()) return null
        return pendingRound()?.firstOrNull() ?: order.first()
    }

    /** Moves to the previous song (wraps with repeat ALL) and returns the song now current. */
    fun previous(): String? {
        if (index > 0) {
            index -= 1
        } else if (repeat == Repeat.ALL && order.isNotEmpty()) {
            index = order.size - 1
        }
        return current
    }

    /** Makes [id] the current song. With shuffle on, a song still ahead moves up to "next". */
    fun jumpTo(id: String): String? {
        val p = pending
        if (p != null && index == order.size - 1 && id == p.firstOrNull()) {
            adoptPending()
            return current
        }
        val idx = order.indexOf(id)
        if (idx != -1) {
            if (shuffle && index >= 0 && idx > index + 1) {
                val m = order.toMutableList()
                m.removeAt(idx)
                m.add(index + 1, id)
                order = m
                index += 1
            } else {
                index = idx
            }
        }
        return current
    }

    /** Makes the song at position [i] of the play order current (the cover pager uses this). */
    fun seekIndex(i: Int): String? {
        if (i in order.indices) index = i
        return current
    }

    /** "Add to Queue": [id] plays right after the current song. False when it is the current song. */
    fun addNext(id: String): Boolean {
        if (current == id) return false
        val m = order.toMutableList()
        val old = m.indexOf(id)
        if (old != -1) {
            m.removeAt(old)
            if (old < index) index--
        }
        m.add((index + 1).coerceIn(0, m.size), id)
        order = m
        if (!original.contains(id)) original = original + id    // turning shuffle off keeps it
        return true
    }

    /** Takes [id] out of the queue (swipe in the queue list). The current song cannot be removed. */
    fun remove(id: String): Boolean {
        val i = order.indexOf(id)
        if (i == -1 || i == index) return false
        val m = order.toMutableList()
        m.removeAt(i)
        if (i < index) index--
        order = m
        original = original - id
        return true
    }

    /** Re-orders the queue by hand. [newIds] must hold exactly the songs of the queue; the current song stays current. */
    fun setOrder(newIds: List<String>): Boolean {
        if (newIds.size != order.size || newIds.sorted() != order.sorted()) return false
        val cur = current
        order = newIds.toList()
        index = if (cur != null) order.indexOf(cur) else index
        return true
    }

    // ---- shuffle rounds ----------------------------------------------------------------------------

    private fun shuffled(list: List<String>): List<String> =
        list.toMutableList().also { Collections.shuffle(it, random) }

    private fun newRound(ids: List<String>, lastId: String?): List<String> {
        val round = shuffled(ids).toMutableList()
        if (round.size > 1 && round[0] == lastId) {
            Collections.swap(round, 0, 1 + random.nextInt(round.size - 1))
        }
        return round
    }

    private fun shuffleInto(ids: List<String>, currentId: String?) {
        val inSelection = ids.toHashSet()
        val done = LinkedHashSet<String>()
        played.filterTo(done) { it in inSelection }
        val cur = currentId?.takeIf { it in inSelection }
        if (cur != null) done.add(cur)
        var rest = ids.filter { it !in done }
        var head = done.toList()
        if (rest.isEmpty() && ids.isNotEmpty() && cur == null) {
            // Round complete and nothing loaded: begin a new one that does not open with the last song played.
            val last = head.lastOrNull()
            head = emptyList()
            rest = newRound(ids, last)
        } else {
            rest = shuffled(rest)
        }
        played.clear()
        played.addAll(head)
        order = head + rest
        index = when {
            order.isEmpty() -> -1
            cur != null -> head.indexOf(cur)
            else -> minOf(head.size, order.size - 1)
        }
        pending = null
    }

    /** Shuffle + repeat at the end of the queue: the next round, worked out once so peek and advance agree. */
    private fun pendingRound(): List<String>? {
        if (!shuffle || order.isEmpty()) return null
        return pending ?: newRound(order, order.last()).also { pending = it }
    }

    private fun adoptPending() {
        order = pending ?: return
        index = 0
        pending = null
        played.clear()
    }
}
