package io.github.stefanlobbenmeier.copisteria

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.ln1p

// Staff-pair model and uniform-system decoder, adapted from MusicOCR. See NOTICE.
internal object StaffLinks {
    fun groups(
        symbols: List<Sym>, staves: List<Staff>, weights: List<Double>?, page: PageInk,
        localStarts: Boolean = false, uncertain: Set<Int> = emptySet(),
    ): List<List<Int>> {
        if (staves.size < 2) return staves.indices.map { listOf(it) }
        val medianGap = upperMedian(staves.zipWithNext { a, b -> (b.y0 - a.y1) / a.sp })
        val features = staves.zipWithNext { a, b -> features(symbols, a, b, medianGap, staves.size) }
        val linked = if (weights == null) {
            features.map { it[0] == 1.0 || it[14] == 1.0 }
        } else {
            decode(features.map { row -> 1 / (1 + exp(-weights.indices.sumOf { weights[it] * row[it] })) })
        }
        val pageLeft = staves.minOf(Staff::x0)
        val groups = mutableListOf(mutableListOf(0))
        for (i in linked.indices) {
            val a = staves[i]
            val b = staves[i + 1]
            val space = (a.sp + b.sp) / 2
            val start = if (localStarts && i !in uncertain && i + 1 !in uncertain && a.lineX0 != null && b.lineX0 != null)
                minOf(a.lineX0, b.lineX0) else null
            val from = maxOf(0, ((start ?: pageLeft) - 3 * space).toInt())
            val to = ((start ?: minOf(a.x0, b.x0)) + space).toInt()
            val top = a.y1 + 1
            val bottom = b.y0 - 1
            val left = (from..to step 2).maxOfOrNull { page.run(it.toDouble(), top, bottom) } ?: 0.0
            val lines = symbols.filter {
                it.fam == "barLine" && it.p >= 0.5 && it.staff < 0 &&
                    it.cy in (a.y0 - space)..(a.y1 + space) && it.cx in maxOf(a.x0, b.x0)..minOf(a.x1, b.x1)
            }
            val bars = if (lines.isEmpty()) 0.0 else lines.count { page.run(it.cx, top, bottom) >= 0.85 }.toDouble() / lines.size
            val lineEnd = if (start != null) to else
                (minOf(maxOf(a.x0, a.lineX0 ?: a.x0), maxOf(b.x0, b.lineX0 ?: b.x0)) + space).toInt()
            val opening = left < 0.85 && bars < 0.5 &&
                ((to + 1..lineEnd step 2).any { page.run(it.toDouble(), top, bottom) >= 0.85 } ||
                    page.paleLine(((start ?: pageLeft) - 3 * space).toInt(), lineEnd, top, bottom, space) >= 0.85)
            val connected = when {
                left >= 0.85 || bars >= 0.5 || opening -> true
                left < 0.4 && bars < 0.1 -> false
                features[i][0] == 1.0 -> true
                else -> linked[i]
            }
            if (connected) groups.last().add(i + 1) else groups.add(mutableListOf(i + 1))
        }
        return groups
    }

    private fun features(symbols: List<Sym>, a: Staff, b: Staff, medianGap: Double, count: Int): DoubleArray {
        val space = (a.sp + b.sp) / 2
        val left = maxOf(a.x0, b.x0) - space
        val right = minOf(a.x1, b.x1) + space
        fun edges(staff: Staff) = staff.bars.dropLast(1).map(symbols::get)
            .filter { !it.synthetic && it.box[2] in left..right }.map { it.box[2] }
        val upper = edges(a)
        val lower = edges(b)
        val tolerance = 2 * space
        val differences = if (lower.isEmpty()) emptyList() else upper.map { x ->
            lower.minBy { abs(x - it) } - x
        }.filter { abs(it) <= tolerance }
        val lowerHits = lower.count { y -> upper.any { x -> abs(x - y) <= tolerance } }
        val median = if (differences.isEmpty()) 0.0 else upperMedian(differences)
        val maximumDeviation = differences.maxOfOrNull { abs(it - median) } ?: 0.0
        val spread = when (differences.size) {
            0 -> 3.0
            1 -> 1.5
            else -> minOf(3.0, maximumDeviation / space)
        }
        val aligned = differences.isNotEmpty() && differences.size >= 0.7 * upper.size &&
            lowerHits >= 0.7 * lower.size && if (differences.size == 1) {
                abs(differences.single()) <= 0.5 * space
            } else {
                maximumDeviation <= 0.6 * space
            }
        val staffLeft = minOf(a.x0, b.x0)
        val braced = symbols.any {
            it.fam == "grpSym" && it.p >= 0.3 && it.box[1] <= a.mid + a.sp &&
                it.box[3] >= b.mid - b.sp && it.box[2] >= staffLeft - 6 * a.sp &&
                it.box[0] <= staffLeft + 3 * a.sp
        }
        val hitUpper = if (upper.isEmpty()) 0.0 else differences.size.toDouble() / upper.size
        val hitLower = if (lower.isEmpty()) 0.0 else lowerHits.toDouble() / lower.size
        val gap = (b.y0 - a.y1) / space
        return doubleArrayOf(
            flag(braced), ln1p(upper.size.toDouble()), ln1p(lower.size.toDouble()),
            hitUpper, hitLower, spread, if (differences.isEmpty()) 3.0 else minOf(3.0, abs(median) / space),
            minOf(gap, 30.0) / 10, minOf(gap / maxOf(medianGap, 0.001), 5.0),
            minOf(abs(a.x0 - b.x0) / space, 10.0) / 5,
            minOf(abs(a.x1 - b.x1) / space, 10.0) / 5,
            flag(a.bars.size == b.bars.size), flag(a.bars.size <= 2 || b.bars.size <= 2),
            ln(count.toDouble()), flag(aligned), flag(spread <= 0.6), minOf(hitUpper, hitLower), 1.0,
        )
    }

    private fun decode(probabilities: List<Double>): List<Boolean> {
        fun score(links: List<Boolean>) = probabilities.indices.sumOf { i ->
            ln(maxOf(1e-9, if (links[i]) probabilities[i] else 1 - probabilities[i]))
        }
        val free = probabilities.map { it >= 0.5 }
        val minimum = score(free) - 3
        val count = probabilities.size + 1
        var best = free
        var bestUniform = Double.NEGATIVE_INFINITY
        for (size in 1..count) {
            if (count % size != 0) continue
            val links = List(count - 1) { (it + 1) % size != 0 }
            val likelihood = score(links)
            if (likelihood >= minimum && likelihood > bestUniform) {
                best = links
                bestUniform = likelihood
            }
        }
        return best
    }

    private fun flag(value: Boolean) = if (value) 1.0 else 0.0
    private fun upperMedian(values: List<Double>) = values.sorted()[values.size / 2]
}
