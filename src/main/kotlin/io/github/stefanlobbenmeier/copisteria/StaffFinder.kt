package io.github.stefanlobbenmeier.copisteria

import kotlin.math.abs

// Staff-line grouping adapted from MusicOCR and Copisteria. See NOTICE.
internal object StaffFinder {
    private data class Line(val y: Double, val left: Double, val right: Double, val thickness: Int, val score: Double)

    fun spacing(gray: ByteArray, width: Int, height: Int): Double {
        val spaces = find(gray, width, height).map(Staff::sp).sorted()
        return spaces.getOrElse(spaces.size / 2) { 0.0 }
    }

    fun find(gray: ByteArray, width: Int, height: Int, paperTolerance: Double = 0.0): List<Staff> {
        val profile = StaffProfile.compute(gray, width, height, 2, maxOf(8, (0.05 * width).toInt()), paperTolerance).asDoubleBuffer()
        val coverage = DoubleArray(height) { profile[it] }
        val sorted = coverage.sortedArray()
        val rank = (height - 1) * 95.0 / 100
        val lower = rank.toInt()
        val upper = minOf(height - 1, lower + 1)
        val fraction = rank - lower
        val delta = sorted[upper] - sorted[lower]
        val percentile = if (fraction >= 0.5) sorted[upper] - delta * (1 - fraction) else sorted[lower] + delta * fraction
        val minimum = maxOf(0.05, 0.7 * percentile)
        val lines = mutableListOf<Line>()
        var row = 0
        while (row < height) {
            if (coverage[row] < minimum) {
                row++
                continue
            }
            val start = row
            var left = Double.POSITIVE_INFINITY
            var right = Double.NEGATIVE_INFINITY
            var score = 0.0
            while (row < height && coverage[row] >= minimum) {
                val value = coverage[row]
                left = minOf(left, profile[height + row])
                right = maxOf(right, profile[2 * height + row])
                score = maxOf(score, value)
                row++
            }
            lines += Line(lineCenter(coverage, start, row), left, right, row - start, score)
        }
        if (lines.size < 5) return emptyList()
        val splitThreshold = 0.3 * typicalGap(lines)
        val joined = mutableListOf(lines.first())
        for (line in lines.drop(1)) {
            val previous = joined.last()
            if (line.y - previous.y >= splitThreshold) {
                joined += line
            } else {
                val a = previous.score * previous.thickness
                val b = line.score * line.thickness
                joined[joined.lastIndex] = Line(
                    (previous.y * a + line.y * b) / (a + b),
                    minOf(previous.left, line.left), maxOf(previous.right, line.right),
                    previous.thickness + line.thickness, maxOf(previous.score, line.score),
                )
            }
        }
        if (joined.size < 5) return emptyList()
        val typical = typicalGap(joined)
        val candidates = linkedMapOf<List<Int>, Double>()
        for (top in joined.indices) {
            for (other in top + 1 until minOf(top + 9, joined.size)) {
                for (gap in 1..4) {
                    val trial = (joined[other].y - joined[top].y) / gap
                    if (trial < 0.6 * typical || trial > 1.5 * typical) continue
                    val members = staffAt(joined, top, trial) ?: continue
                    if (members.minOf { joined[it].right } <= members.maxOf { joined[it].left }) continue
                    candidates.putIfAbsent(members, members.sumOf { joined[it].score })
                }
            }
        }
        val used = mutableSetOf<Int>()
        val staves = mutableListOf<Staff>()
        for (members in candidates.keys.sortedByDescending { candidates.getValue(it) }) {
            if (members.any { it in used }) continue
            used.addAll(members)
            val top = joined[members.first()].y
            val bottom = joined[members.last()].y
            staves += Staff(emptyList(), (bottom - top) / 4, top, bottom,
                members.minOf { joined[it].left }, members.maxOf { joined[it].right }, -1, -1, null)
        }
        return staves.sortedBy(Staff::y0)
    }

    fun lineCenter(coverage: DoubleArray, start: Int, end: Int): Double =
        pairwiseSum(start, end) { row -> row * coverage[row] } / pairwiseSum(start, end) { coverage[it] }

    // Keep NumPy's grouping of additions so the resulting staff coordinates match the Python worker.
    // Adapted from loops_utils.h.src. See LICENSE-NUMPY.
    private fun pairwiseSum(start: Int, end: Int, value: (Int) -> Double): Double {
        val length = end - start
        if (length < 8) {
            var sum = -0.0
            for (i in start until end) sum += value(i)
            return sum
        }
        if (length > 128) {
            val middle = start + length / 16 * 8
            return pairwiseSum(start, middle, value) + pairwiseSum(middle, end, value)
        }
        val lanes = DoubleArray(8) { value(start + it) }
        val tail = end - length % lanes.size
        for (block in start + lanes.size until tail step lanes.size) {
            for (lane in lanes.indices) lanes[lane] += value(block + lane)
        }
        val firstHalf = (lanes[0] + lanes[1]) + (lanes[2] + lanes[3])
        val secondHalf = (lanes[4] + lanes[5]) + (lanes[6] + lanes[7])
        var sum = firstHalf + secondHalf
        for (i in tail until end) sum += value(i)
        return sum
    }

    private fun typicalGap(lines: List<Line>): Double {
        val gaps = lines.zipWithNext { a, b -> b.y - a.y }.sorted()
        return (gaps[(gaps.size - 1) / 2] + gaps[gaps.size / 2]) / 2
    }

    private fun staffAt(lines: List<Line>, top: Int, spacing: Double): List<Int>? {
        val members = mutableListOf(top)
        for (step in 1..4) {
            val target = lines[top].y + step * spacing
            val nearest = (top + 1..lines.lastIndex).minByOrNull { abs(lines[it].y - target) } ?: return null
            if (abs(lines[nearest].y - target) > 0.25 * spacing || nearest in members) return null
            members += nearest
        }
        return members
    }
}
