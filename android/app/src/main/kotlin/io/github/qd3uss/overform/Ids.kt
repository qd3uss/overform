package io.github.qd3uss.overform

/**
 * Element numbers for the screen list. Usually in sequence, but the key "7" or the day "26" gets
 * its own number: otherwise "tap 7" would mean both the digit and the seventh element of the list.
 */
fun numberElements(labels: List<String>, live: (Int) -> Boolean = { true }): IntArray {
    val own = HashMap<Int, Int>()
    labels.forEachIndexed { i, s ->
        val n = if (s.length in 1..3 && s.all { it in '0'..'9' }) s.toInt() else -1
        // A number in the result display or a greyed-out day of the previous month is not a key.
        if (n >= 0 && n.toString() == s && live(i)) own.putIfAbsent(n, i)
    }
    // A lone digit is a counter badge, not a keypad: not worth breaking the order for.
    if (own.size < 3) own.clear()
    val ids = IntArray(labels.size) { -1 }
    own.forEach { (n, i) -> ids[i] = n }
    var next = 1
    for (i in ids.indices) if (ids[i] < 0) { while (next in own) next++; ids[i] = next++ }
    return ids
}
