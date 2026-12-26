package io.github.qd3uss.overform

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StitchTest {
    @Test fun `below the list proper there is a shop window in tiles`() {
        fun page(vararg b: Spot) = tiled(b.toList(), 1080, 2000).let { t -> Page(b.mapIndexed { i, s -> Row("r$i ${s.left} ${s.top}", s.top, s.bottom, t[i]) }, 0, 2000) }
        val cart = page(Spot(0, 0, 1080, 200), Spot(0, 200, 1080, 900), Spot(0, 900, 1080, 1500))
        val turn = page(Spot(0, 0, 1080, 400), Spot(0, 410, 535, 1500), Spot(545, 410, 1080, 1500), Spot(10, 1300, 500, 1400))
        val shop = page(Spot(0, 0, 535, 1100), Spot(545, 0, 1080, 1100), Spot(0, 1110, 535, 2000), Spot(545, 1110, 1080, 2000))
        assertEquals(listOf(false, true, true, true), turn.rows.map { it.tile })
        val s = Shelf(cart)
        assertEquals(false, s.see(turn, 7)); assertEquals(4, s.from)
        assertEquals(false, s.see(shop, 11)); assertEquals(true, s.see(shop, 15)); assertEquals(4, s.from)
        // A catalogue in tiles from the very start is exactly what we were asked to read.
        val c = Shelf(shop); assertEquals(false, c.see(shop, 8)); assertEquals(false, c.see(shop, 12))
        // An advertising strip of tiles in the middle of a list does not cut it off.
        val m = Shelf(cart); m.see(turn, 7); m.see(shop, 11); assertEquals(false, m.see(cart, 14)); assertEquals(-1, m.from)
    }

    private fun train(i: Int) = "%02d:%02d · 30 minutes · %02d:%02d · usually platform 1 · Standard plus · ${6000 + i} Millfield — Oakbridge · 100 ₽".format(5 + i / 4, i % 4 * 15 + 1, 5 + i / 4, i % 4 * 15 + 11)
    private val list = List(40) { train(it) }

    /** A realistic screen: rows of different heights, cut at the edges, and their cut parts are not read. */
    private class Screen(val rows: List<String>, val view: Int, val tall: (Int) -> Int = { 100 }) {
        val tops = rows.indices.runningFold(0) { y, i -> y + tall(i) }
        val end = maxOf(0, tops.last() - view)
        fun at(y: Int) = Page(rows.indices.mapNotNull { i ->
            val a = maxOf(tops[i] - y, 0); val b = minOf(tops[i + 1] - y, view)
            if (b - a < 4) null else {
                val p = rows[i].split(" · "); val h = tops[i + 1] - tops[i]
                val seen = p.filterIndexed { k, _ -> (h * (2 * k + 1) / (2 * p.size) + tops[i] - y) in 0..view }
                if (seen.isEmpty()) null else Row(seen.joinToString(" · "), a + 200, b + 200)
            }
        }, 200, 200 + view)
        fun read(step: Int, edit: (Int, List<Row>) -> List<Row> = { _, p -> p }): List<String> {
            val t = Tape(); var y = 0; var n = 0
            t.add(at(0).let { it.copy(rows = edit(n, it.rows)) })
            while (y < end) { y = minOf(y + step, end); n++; t.add(at(y).let { it.copy(rows = edit(n, it.rows)) }) }
            return t.rows
        }
    }

    @Test fun anyStep() { for (step in listOf(130, 370, 500, 555, 590)) assertEquals("step $step", list, Screen(list, 600).read(step)) }

    /** An order card is scattered into pieces, and almost all of them are the same for every order. */
    private val orders = List(24) { i -> listOfNotNull("Received ${30 - i} November", if (i % 3 == 0) "Delivered by courier at 1$i:00" else "Delivery to a pickup point", "${200 + i * 37 % 90} ₽ · 239 ₽", if (i % 2 == 0) "Rate items" else null) }.flatten()
    private fun height(i: Int) = when { orders[i].startsWith("Received") -> 70; orders[i].contains("₽") -> 330; else -> 60 }

    @Test fun ordersOfEqualPieces() { for (step in listOf(400, 900, 1300, 1700, 1790)) assertEquals("step $step", orders, Screen(orders, 1800, ::height).read(step)) }

    @Test fun periodicCards() {
        // All cards are built alike and the list scrolls by exactly one screen: there is no overlap, and pieces of neighbouring cards land on each other.
        val cards = List(30) { i -> listOf("Received on day ${60 - i}", "Delivery to a pickup point", "${200 + i * 37 % 90} ₽", "Rate item") }.flatten()
        val h = listOf(70, 60, 330, 60)
        for (view in 1300..2200 step 7) for (step in listOf(view, view - 12, view * 9 / 10, view * 6 / 10)) {
            val got = Screen(cards, view) { h[it % 4] }.read(step)
            val lost = cards.filterIndexed { i, r -> i % 2 == 0 && got.none { r in it } }
            assertTrue("screen $view, step $step, lost $lost", lost.isEmpty())
            // Extra rows are possible only at the seam, the order is kept.
            val dates = got.filter { it.startsWith("Received") }.map { it.substringBefore(" · ") }.distinct()
            assertEquals("screen $view, step $step", cards.filter { it.startsWith("Received") }, dates)
            assertTrue("screen $view, step $step: ${got.size}", got.size <= cards.size + 12)
        }
    }

    @Test fun trainsOnTheMove() {
        // A realistic list: different trains share "30 min", "platform 5 or 6" and "Fernhill — Oakbridge". Pages are captured on the move, with almost no overlap.
        val from = listOf("Westbrook", "Fernhill", "Millfield", "Riverside (Line 4)", "Ashford", "Three Stations Square")
        val rows = List(36) { i -> "${if (i % 5 == 3) "platform 5 or 6" else "usually platform 1"} · %02d:%02d · ${27 + i * 7 % 6} min · %02d:%02d · Single ticket · 100 ₽ · Standard plus${if (i % 3 == 0) "/Express" else ""} · ${from[i * 5 % 6]} — Oakbridge".format(4 + i / 2, i * 13 % 60, 5 + i / 2, (i * 13 + 30) % 60) }
        for (view in 1500..2000 step 11) for (step in listOf(view, view - 40, view - 72, view * 9 / 10)) {
            val got = Screen(rows, view) { if (it % 6 == 4) 406 else 355 }.read(step) { n, p -> p.mapIndexed { i, r -> if (n == 0) r else r.copy(top = r.top - i * 7, bottom = r.bottom - i * 7) } }
            for (r in rows) { val t = r.split(" · ")[1]; assertTrue("screen $view, step $step, lost $t", got.any { t in it.split(" · ") }) }
            assertTrue("screen $view, step $step: ${got.size}", got.size <= rows.size + 10)
        }
    }

    @Test fun whileStillMoving() {
        // The page was captured on the move: places drift a little.
        val got = Screen(orders, 1800, ::height).read(1500) { n, p -> p.mapIndexed { i, r -> r.copy(top = r.top + (i + n) % 5, bottom = r.bottom + (i + n) % 5) } }
        assertEquals(orders, got)
    }

    @Test fun changingWords() {
        // "In 11 min" became "In 10 min" between pages.
        val got = Screen(list, 600).read(400) { n, p -> p.mapIndexed { i, r -> if (i < 3) r.copy(text = "In ${20 - n + i} min · ${r.text}") else r } }
        assertEquals(list, got.map { it.substringAfter(" min · ") })
    }

    @Test fun stickyHeader() {
        for (step in listOf(400, 560)) {
            val got = Screen(list, 600).read(step) { _, p -> listOf(Row("Today, 26 Dec, Sat", 200, 260)) + p }
            assertEquals(listOf("Today, 26 Dec, Sat") + list, got)
        }
    }

    @Test fun stand() {
        val s = Screen(list, 600); val t = Tape()
        assertTrue(t.add(s.at(0))); assertFalse(t.add(s.at(0))); assertEquals(6, t.size)
        // More loaded at the bottom, the list did not move.
        assertTrue(Tape().run { add(s.at(0).let { it.copy(rows = it.rows.take(3)) }); add(s.at(0)) && rows == list.take(6) })
    }

    @Test fun lateRow() {
        // A row inside the page loaded later than its neighbours.
        val s = Screen(list, 600); val t = Tape()
        t.add(s.at(0).let { it.copy(rows = it.rows.filterIndexed { i, _ -> i != 3 }) }); t.add(s.at(100)); assertEquals(list.take(7), t.rows)
    }

    @Test fun up() {
        for (step in listOf(150, 450, 590)) {
            val s = Screen(orders, 1800, ::height); val t = Tape(down = false); var y = s.end
            t.add(s.at(y)); while (y > 0) { y = maxOf(0, y - step * 3); t.add(s.at(y)) }
            assertEquals("step $step", orders, t.rows)
        }
    }

    @Test fun sameMessages() {
        // Real identical rows are not lost.
        val chat = listOf("yes", "ok", "ok", "hi", "how are you", "ok", "ok", "bye", "ok", "ok")
        assertEquals(chat, Screen(chat, 500).read(300))
    }

    @Test fun tallRow() {
        val post = listOf("title", List(30) { "paragraph $it" }.joinToString(" · "), "footer")
        val got = Screen(post, 600) { if (it == 1) 1500 else 100 }.read(500)
        assertEquals(post, got)
    }

    @Test fun noOverlap() {
        val s = Screen(list, 500); val t = Tape(); t.add(s.at(0)); t.add(s.at(500)); assertEquals(list.take(10), t.rows)
    }

    @Test fun nights() {
        assertEquals(listOf(278, 1421, 1570), times(listOf(listOf("04:38"), listOf("23:41"), listOf("02:10"))))
        assertEquals(null, times(listOf(listOf("14 November"), listOf("2 August"))))
    }
}
