package io.github.qd3uss.overform

import io.github.qd3uss.overform.Coop.Verdict.*
import org.junit.Assert.*
import org.junit.Test

class CoopTest {
    private fun v(live: Boolean = true, danger: Boolean = false, moved: Boolean = false, messy: Boolean = false, swipe: Boolean = false) = Coop.verdict(live, danger, moved, messy, swipe)

    @Test fun `pressing a button is help`() = assertEquals(PASS, v())
    @Test fun `a touch on an empty spot is tried first`() = assertEquals(TRY, v(live = false))
    @Test fun `scrolling is help, even if it began on a dangerous button`() = assertEquals(PASS, v(danger = true, swipe = true))
    @Test fun `the irreversible is not pressed from one touch`() = assertEquals(MIND, v(danger = true))
    @Test fun `the screen changed under the finger, the touch does not get through`() { assertEquals(AGAIN, v(moved = true)); assertEquals(AGAIN, v(moved = true, danger = true)); assertEquals(AGAIN, v(messy = true, swipe = true)) }

    @Test fun `an empty spot on a screen that has just changed is a stop`() {
        assertEquals(STOP, Coop.verdict(live = false, danger = false, moved = true, messy = false, swipe = false, was = false))
        assertEquals(AGAIN, Coop.verdict(live = false, danger = false, moved = true, messy = false, swipe = false, was = true))
    }

    @Test fun `a touch on the agent is a word to it, whatever lies under it`() {
        for (live in listOf(true, false)) for (danger in listOf(true, false)) for (moved in listOf(true, false)) for (messy in listOf(true, false))
            assertEquals(TALK, Coop.verdict(live, danger, moved, messy, swipe = false, agent = true))
    }

    @Test fun `patience grows and has a limit`() {
        assertEquals(3000, Coop.patience(1, false, false, false)); assertEquals(3600, Coop.patience(2, false, false, false)); assertEquals(5400, Coop.patience(50, false, false, false))
    }
    @Test fun `while the person is typing we wait longer`() = assertEquals(8000, Coop.patience(1, false, true, false))
    @Test fun `a closed screen is waited for with no limit`() = assertEquals(0, Coop.patience(3, false, false, true))
    @Test fun `asked to do it by hand, but the person has not started yet`() { assertEquals(0, Coop.patience(0, true, false, false)); assertEquals(5000, Coop.patience(1, true, false, false)) }

    @Test fun `the list of what was done has no repeats`() {
        val d = ArrayList<String>()
        Coop.note(d, "pressed \"Tom Baker · tom\""); Coop.note(d, "pressed \"Tom Baker · tom\""); Coop.note(d, ""); Coop.note(d, "typed in \"Search\"")
        assertEquals(listOf("pressed \"Tom Baker · tom\"", "typed in \"Search\""), d)
    }

    @Test fun `a trembling finger is not scrolling`() {
        val t = Trace(1000, 100f, 100f); t.add(104f, 103f, 1050); assertFalse(t.far(24f)); assertEquals(50, t.ms)
        t.add(100f, 300f, 1120); assertTrue(t.far(24f))
    }
}
