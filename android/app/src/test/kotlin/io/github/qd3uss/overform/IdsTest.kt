package io.github.qd3uss.overform

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class IdsTest {
    @Test fun plainScreenIsNumberedInOrder() = assertArrayEquals(intArrayOf(1, 2, 3), numberElements(listOf("Search", "", "Cart")))

    @Test fun digitKeysKeepTheirOwnNumber() {
        val keys = listOf("C", "7", "8", "9", "×", "4", "1", "0", "=")
        val ids = numberElements(keys)
        keys.forEachIndexed { i, k -> k.toIntOrNull()?.let { assertEquals(it, ids[i]) } }
        assertEquals(keys.size, ids.toSet().size)
        assertArrayEquals(intArrayOf(2, 7, 8, 9, 3, 4, 1, 0, 5), ids)
    }

    @Test fun repeatedNumberStaysUnique() {
        val ids = numberElements(listOf("30", "1", "30", "007", "1234", "31"))
        assertArrayEquals(intArrayOf(30, 1, 2, 3, 4, 31), ids)
    }

    @Test fun resultWindowAndGreyDaysDoNotTakeTheNumber() {
        val all = listOf("5", "4", "5", "6")
        assertArrayEquals(intArrayOf(1, 4, 5, 6), numberElements(all) { it != 0 })
    }

    @Test fun loneCounterDoesNotBreakTheOrder() {
        assertArrayEquals(intArrayOf(1, 2, 3, 4), numberElements(listOf("Menu", "Discount", "4", "Profile")))
    }
}
