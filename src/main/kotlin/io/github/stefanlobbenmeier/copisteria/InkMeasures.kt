package io.github.stefanlobbenmeier.copisteria

import kotlin.math.abs

// Shared bar segmentation adapted from MusicOCR and Copisteria. See NOTICE.
internal object InkMeasures {
    private enum class Kind { EDGE, INK, LINE }
    private data class Candidate(val x: Double, val staff: Int, val kind: Kind, val confidence: Double)

    fun segment(
        symbols: MutableList<Sym>, staves: List<Staff>, page: PageInk, measureClass: Int, forced: List<Double>,
    ): List<Staff> {
        val space = staves.map(Staff::sp).average()
        val left = staves.minOf(Staff::x0)
        val right = staves.maxOf(Staff::x1)
        val candidates = mutableListOf<Candidate>()
        staves.forEachIndexed { index, staff ->
            for (id in staff.bars) {
                val bar = symbols[id]
                if (bar.p < 0.6 || bar.synthetic) continue
                candidates += Candidate(bar.box[0], index, Kind.EDGE, bar.p)
                candidates += Candidate(bar.box[2], index, Kind.EDGE, bar.p)
            }
            for (symbol in symbols) {
                if (symbol.fam == "barLine" && symbol.p >= 0.3 && symbol.cy in (staff.y0 - space)..(staff.y1 + space)) {
                    candidates += Candidate(symbol.cx, index, Kind.LINE, symbol.p)
                }
            }
        }
        val firstColumn = (left + 2 * space).toInt()
        val lastColumn = (right - 1.5 * space).toInt()
        if (staves.size >= 2 && lastColumn > firstColumn) {
            val coverage = staves.mapTo(mutableListOf()) {
                page.columnMeans(it.y0.toInt() + 1, it.y1.toInt(), firstColumn, lastColumn)
            }
            if (staves.size == 2) {
                coverage += page.columnMeans(staves[0].y1.toInt() + 1, staves[1].y0.toInt(), firstColumn, lastColumn)
            }
            var start: Int? = null
            for (column in 0 until lastColumn - firstColumn) {
                val solid = coverage.all { it[column] >= 0.97 }
                if (solid && start == null) start = column
                if ((!solid || column == lastColumn - firstColumn - 1) && start != null) {
                    candidates += Candidate(firstColumn + (start + column - 1) / 2.0, -1, Kind.INK, 1.0)
                    start = null
                }
            }
        }
        val sorted = candidates.filter { it.x > left + 2 * space && it.x < right - 1.5 * space }
            .sortedWith(compareBy(Candidate::x, Candidate::staff, Candidate::kind, Candidate::confidence))
        val clusters = mutableListOf<MutableList<Candidate>>()
        for (candidate in sorted) {
            val last = clusters.lastOrNull()
            if (last == null || candidate.x - last.last().x > space) {
                clusters += mutableListOf(candidate)
            } else {
                last += candidate
            }
        }
        val cuts = clusters.mapNotNull { cluster ->
            val lines = cluster.filter { it.kind == Kind.LINE }
            val pool = lines.ifEmpty { cluster }
            val from = (pool.first().x - 0.5 * space).toInt()
            val to = (pool.last().x + 0.5 * space).toInt()
            val inkCount = staves.count { staff ->
                (from..to step 2).any { page.run(it.toDouble(), staff.y0 + 1, staff.y1 - 1) >= 0.9 }
            }
            val withLine = lines.map(Candidate::staff).distinct().size
            val firm = lines.maxOfOrNull(Candidate::confidence) ?: 0.0
            val count = staves.size
            val accepted = if (count >= 2) {
                (withLine >= maxOf(1.0, count / 2.0) && inkCount >= 0.75 * count) ||
                    withLine >= 0.75 * count || cluster.any { it.kind == Kind.INK }
            } else {
                (inkCount == 1 && (firm >= 0.5 || cluster.count { it.kind == Kind.EDGE } >= 2)) || firm >= 0.85
            }
            if (accepted) pool[pool.size / 2].x else null
        }
        val boundaries = (listOf(left) + (cuts + forced).sorted() + right).toMutableList()
        while (boundaries.size > 2) {
            val widths = boundaries.zipWithNext { a, b -> b - a }
            val narrowest = widths.indices.minBy { widths[it] }
            if (widths[narrowest] >= 2 * space) break
            boundaries.removeAt(maxOf(1, narrowest))
        }
        val top = staves.first().y0 - 4 * space
        val bottom = staves.last().y1 + 4 * space
        val music = symbols.filter { it.fam in MUSIC && it.p >= 0.4 && it.cy in top..bottom }
        fun empty(a: Double, b: Double) = music.none { it.cx in a..b }
        while (boundaries.size > 2 && empty(boundaries[boundaries.lastIndex - 1], boundaries.last())) {
            boundaries.removeAt(boundaries.lastIndex - 1)
        }
        while (boundaries.size > 2 && empty(boundaries[0], boundaries[1])) boundaries.removeAt(1)
        var index = 1
        while (index < boundaries.size - 2) {
            val a = boundaries[index]
            val b = boundaries[index + 1]
            if (b - a < 4 * space && empty(a, b)) {
                boundaries[index] = (a + b) / 2
                boundaries.removeAt(index + 1)
            } else {
                index++
            }
        }
        return staves.map { staff ->
            val existing = staff.bars.map(symbols::get).filterNot(Sym::synthetic)
            val bars = boundaries.zipWithNext { a, b ->
                val match = existing.asSequence().map { symbols[it.i] }.filter {
                    abs(it.box[0] - a) < 1.5 * space && abs(it.box[2] - b) < 1.5 * space
                }.maxByOrNull(Sym::p)
                if (match == null) {
                    syntheticMeasure(symbols, measureClass, listOf(a, staff.y0, b, staff.y1))
                } else {
                    symbols[match.i] = match.copy(box = listOf(a, match.box[1], b, match.box[3]))
                    match.i
                }
            }
            staff.copy(bars = bars, x0 = left, x1 = right)
        }
    }

    private val MUSIC = setOf("note", "rest", "mRest", "multiRest", "mRpt", "multiRpt")
}
