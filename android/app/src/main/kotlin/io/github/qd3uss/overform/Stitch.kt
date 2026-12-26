package io.github.qd3uss.overform

import kotlin.math.abs

/** A list row and its place on the screen. */
data class Row(val text: String, val top: Int, val bottom: Int, /** A tile: another one stands next to it at the same height. */ val tile: Boolean = false)
/** A visible piece of the list and its edges. */
data class Page(val rows: List<Row>, val top: Int, val bottom: Int)

/** A piece of the list on the screen: place and width. */
data class Spot(val left: Int, val top: Int, val right: Int, val bottom: Int)

/** Which of the pieces stand as tiles rather than full-width rows. */
fun tiled(b: List<Spot>, width: Int, height: Int): BooleanArray {
    val narrow = b.map { (it.right - it.left) * 5 <= width * 3 }
    val big = b.indices.map { i -> narrow[i] && b.indices.any { j -> j != i && narrow[j] && (b[i].right <= b[j].left || b[j].right <= b[i].left)
        && (minOf(b[i].bottom, b[j].bottom) - maxOf(b[i].top, b[j].top)) * 10 >= (b[i].bottom - b[i].top) * 6 && (b[i].bottom - b[i].top) * 100 >= height * 12 } }
    // Small things inside tiles ("Tomorrow" under a product) belong to them too.
    return BooleanArray(b.size) { i -> big[i] || narrow[i] && b.indices.any { j -> big[j] && b[i].top >= b[j].top - 4 && b[i].bottom <= b[j].bottom + 4 } }
}

/**
 * The list proper is over and a shop window has begun: below the cart and the orders shops show products endlessly, always as tiles in two columns.
 * We think so only if the list began with full-width rows and then two pages in a row are taken up by tiles alone.
 */
class Shelf(first: Page) {
    val plain = first.rows.firstOrNull { it.tile }.let { it == null || (it.top - first.top) * 100 >= (first.bottom - first.top) * 45 } && first.rows.isNotEmpty()
    private var run = 0
    /** The tape row where the shop window began. */
    var from = -1; private set
    init { see(first, first.rows.size) }

    /** A page made entirely of tiles. */
    fun only(p: Page) = plain && p.rows.size > 1 && p.rows.filter { !it.tile }.sumOf { it.bottom - it.top } * 10 <= p.bottom - p.top && p.rows.any { it.tile }

    /** true: no point in reading further. size: how many rows the tape has including this page. */
    fun see(p: Page, size: Int): Boolean {
        if (!plain) return false
        val tail = p.rows.takeLastWhile { it.tile }.size
        if (tail == 0) { from = -1; run = 0; return false }
        if (only(p)) run++ else { run = 0; from = -1 }
        if (from < 0) from = size - tail
        return run >= 2
    }
}

/**
 * The tape: pages of a scrolled list stitched into one. Neighbouring pages overlap, and how far the list has moved
 * can be seen from the places of the rows: all the old rows shifted equally. Text alone is not enough: order cards are made of identical
 * pieces ("Delivery to a pickup point"), and going by them it is easy to attach a page in the wrong place and lose real rows.
 * down = false: reading upwards, then it is all the same in a mirror.
 */
class Tape(private val down: Boolean = true) {
    private val all = ArrayList<String>()
    private var last = emptyList<Row>()
    private var was = Page(emptyList(), 0, 0)
    private var now = was
    /** How much places may drift: a page is captured while the list is still coasting, and the upper rows are read before the lower ones. */
    private var near = 14
    /** Which tape rows the rows of the last page correspond to. */
    private var at = IntArray(0)
    val size get() = all.size
    val rows: List<String> get() = if (down) all.toList() else all.reversed()

    /** true: the tape gained rows. */
    fun add(shown: Page): Boolean {
        now = if (down) shown else Page(shown.rows.asReversed().map { Row(it.text, -it.bottom, -it.top) }, -shown.bottom, -shown.top)
        val page = now.rows
        if (page.isEmpty() || page == last) return false
        val had = all.size
        if (last.isEmpty()) { page.mapTo(all) { it.text }; at = IntArray(page.size) { it } } else {
            near = listOf(was, now).flatMap { p -> p.rows.filter { it.top > p.top + 2 && it.bottom < p.bottom - 2 } }.minOfOrNull { (it.bottom - it.top) * 2 / 5 }?.coerceIn(10, 45) ?: 14
            val same = Same(last.map { it.text } + page.map { it.text })
            val like = Array(page.size) { j -> BooleanArray(last.size) { i -> same(last[i].text, page[j].text) } }
            // In the same place one shared trait is enough: "In 11 min" could become "In 10 min", and the edge could cut off half of the row.
            val kin = Array(page.size) { j -> BooleanArray(last.size) { i -> like[j][i] || same.kin(last[i].text, page[j].text) } }
            // A sticky header moves with the screen, not with the list: it comes first and stays in the same place.
            val stuck = page.indices.takeWhile { j -> j < last.size && last[j].text == page[j].text && abs(last[j].top - page[j].top) <= 2 && abs(last[j].bottom - page[j].bottom) <= 2 }.size
            val by = shift(page, like, kin, same, 0)?.let { a -> if (stuck in 1 until page.size) listOfNotNull(a, shift(page, like, kin, same, stuck)).maxBy { it.second } else a }
            val head = if (by != null && by.first > near) stuck else 0
            at = if (by != null) lay(page, like, kin, by.first, head) else follow(page, like, same, stuck.takeIf { it < page.size } ?: 0)
        }
        last = page; was = now
        return all.size > had
    }

    /** How far the list has moved: the shift at which most of the old rows are in their places and the fewest strangers are in theirs. */
    private fun shift(page: List<Row>, like: Array<BooleanArray>, kin: Array<BooleanArray>, same: Same, skip: Int): Pair<Int, Double>? {
        if (skip >= last.size || skip >= page.size) return null
        val tries = HashSet<Int>()
        for (j in skip until page.size) for (i in skip until last.size) if (like[j][i]) { if (tops(last[i], page[j])) tries += last[i].top - page[j].top; if (feet(last[i], page[j])) tries += last[i].bottom - page[j].bottom }
        val from = last.drop(skip).minOf { it.top }; val to = last.maxOf { it.bottom }
        val start = page.drop(skip).minOf { it.top }
        return tries.filter { it >= -near }.map { dy ->
            var score = 0.0; var sure = false; var clash = 0; var exact = true
            val met = BooleanArray(last.size)
            for (j in skip until page.size) {
                val r = page[j]; val i = place(r, dy, like[j], kin[j], skip)
                if (i >= 0 && like[j][i]) { met[i] = true; val w = same.mark(last[i].text, r.text); score += w; if (w == 1.0) sure = true; if (last[i].text != r.text) exact = false }
                else if (i >= 0 && kin[j][i]) { met[i] = true; exact = false }
                else if (i >= 0) { met[i] = true; clash++; score -= if (same.rare(r.text) == 1.0 || same.rare(last[i].text) == 1.0) 1.5 else 0.5 }
                else if (r.top + dy >= from - near && r.bottom + dy <= to - near) { clash++; score -= 0.5 }
            }
            for (i in skip until last.size) if (!met[i] && last[i].top - dy >= start + near) { clash++; score -= 0.5 }
            // Cards in a list are built alike: shared pieces will also match when shifted by a whole card. At least one row that exists only here is needed.
            dy to if (sure || clash == 0 && exact) score else 0.0
        }.filter { it.second > 0 }.maxByOrNull { it.second }
    }

    /** The edge of a row is real only if the edge of the list did not cut it off. */
    private fun tops(a: Row, b: Row) = a.top > was.top + 2 && b.top > now.top + 2 || a.top - was.top in -2..2 && b.top - now.top in -2..2 && a.bottom < was.bottom - 2 && abs(a.bottom - b.bottom) <= 2
    private fun feet(a: Row, b: Row) = a.bottom < was.bottom - 2 && b.bottom < now.bottom - 2

    /** The old row in the same place. For one cut by the edge only one side matches. */
    private fun place(r: Row, dy: Int, like: BooleanArray, kin: BooleanArray, skip: Int): Int {
        var any = -1
        for (i in skip until last.size) if (abs(last[i].top - r.top - dy) <= near && tops(last[i], r) || abs(last[i].bottom - r.bottom - dy) <= near && feet(last[i], r)) { if (like[i]) return i; if (any < 0 || kin[i] && !kin[any]) any = i }
        return any
    }

    private fun lay(page: List<Row>, like: Array<BooleanArray>, kin: Array<BooleanArray>, dy: Int, head: Int): IntArray {
        val to = last.maxOf { it.bottom }; val out = IntArray(page.size) { -1 }
        for (j in 0 until head) out[j] = at[j]
        for (j in head until page.size) {
            val r = page[j]; val i = place(r, dy, like[j], kin[j], head); val tail = last.lastIndex
            out[j] = when {
                i >= 0 && at[i] >= 0 && (like[j][i] || kin[j][i]) -> at[i].also { if (r.text.length > all[it].length) all[it] = r.text }
                // A row taller than the screen: its beginning was on the previous page, now its continuation is visible.
                j == head && at[tail] >= 0 && last[tail].bottom >= to - near && r.top + dy < to - near && last[tail].top <= r.top + dy -> at[tail].also { all[it] = whole(all[it], r.text) }
                r.bottom + dy > to + near || r.top + dy >= to - near -> { all += r.text; all.lastIndex }
                // Appeared inside what was already read: it loaded later than its neighbours.
                else -> {
                    val k = (last.indices.lastOrNull { at[it] >= 0 && last[it].bottom <= r.top + dy + near }?.let { at[it] } ?: ((at.filter { it >= 0 }.minOrNull() ?: 0) - 1)) + 1
                    all.add(k, r.text)
                    for (x in at.indices) if (at[x] >= k) at[x]++
                    for (x in 0 until j) if (out[x] >= k) out[x]++
                    k
                }
            }
        }
        return out
    }

    /** No places in common: the list jumped by a whole page or was redrawn at a different size. Look for the seam by text, but only an unmistakable one. */
    private fun follow(page: List<Row>, like: Array<BooleanArray>, same: Same, head: Int): IntArray {
        val fresh = page.size - head
        val k = (minOf(fresh, last.size) downTo 1).firstOrNull { k -> (0 until k).all { like[head + it][last.size - k + it] } && (0 until k).any { same.rare(page[head + it].text) == 1.0 } } ?: 0
        // One row at the seam: its top stayed on the previous page, its bottom is on this one. The two halves together are no taller than a whole row, otherwise they are neighbours.
        val tall = listOf(was, now).flatMap { p -> p.rows.filter { it.top > p.top + 2 && it.bottom < p.bottom - 2 } }.maxOfOrNull { it.bottom - it.top }
        val sum = last.last().let { it.bottom - it.top } + page[head].let { it.bottom - it.top }
        val x = last.last().text.split(" · "); val y = page[head].text.split(" · "); val inside = y.containsAll(x) || x.containsAll(y)
        val split = k < 2 && (tall == null || sum <= tall * 5 / 4 || inside || same.kin(last.last().text, page[head].text)) && last.last().bottom >= was.bottom - 2 && page[head].top <= now.top + 2 && !full(page[head]) && (!full(last.last()) || last.last().text.split(" · ").containsAll(page[head].text.split(" · ")))
        return IntArray(page.size) { j ->
            when {
                j < head -> at[j]
                j == head && split && at.last() >= 0 -> at.last().also { all[it] = whole(all[it], page[j].text) }
                j < head + k -> at[last.size - k + j - head].also { if (it >= 0 && page[j].text.length > all[it].length) all[it] = page[j].text }
                else -> { all += page[j].text; all.lastIndex }
            }
        }
    }

    /** Exactly as tall as the whole rows nearby: so it is whole too, the edge of the list just ran right along its border. */
    private fun full(r: Row) = listOf(was, now).any { p -> p.rows.any { it.top > p.top + 2 && it.bottom < p.bottom - 2 && abs(it.bottom - it.top - r.bottom + r.top) <= 1 } }

    private fun whole(old: String, new: String): String { val a = if (down) old else new; val b = if (down) new else old; val x = a.split(" · "); return (x + b.split(" · ").filter { it !in x }).joinToString(" · ") }

    
}

/** Are the rows alike: rare parts matter more than those repeated in every row. */
private class Same(rows: List<String>) {
    private fun parts(s: String) = s.split(" · ").toSet()
    private val count = HashMap<String, Int>().apply { rows.forEach { r -> parts(r).forEach { merge(it, 1, Int::plus) } } }
    private fun weight(p: String): Double { val c = count[p] ?: 1; return 1.0 / (c * c) }
    /** How recognisable a row is: its own one occurs once per page, while "Rate item" is at every step. */
    fun rare(r: String): Double = 2.0 / maxOf(2, parts(r).minOf { count[it] ?: 1 })
    /** How distinctive the thing the rows share is: the scrap "usually platform 1" fits any train. */
    fun mark(a: String, b: String): Double { val y = parts(b); return 2.0 / maxOf(2, parts(a).filter { it in y }.minOfOrNull { count[it]!! } ?: 99) }
    fun kin(a: String, b: String): Boolean { val y = parts(b); return parts(a).any { it in y && count[it]!! <= 2 } }
    operator fun invoke(a: String, b: String): Boolean {
        if (a == b) return true
        val x = parts(a); val y = parts(b)
        val shared = x.intersect(y).sumOf(::weight)
        if (shared == 0.0) return false
        return shared / minOf(x.sumOf(::weight), y.sumOf(::weight)) >= 0.6
    }
}
