package io.github.stefanlobbenmeier.copisteria

import kotlin.math.abs

// Measure-box fallback adapted from Copisteria and MusicOCR. See NOTICE.
internal object BoxMeasures {
    fun fill(
        symbols: MutableList<Sym>, staves: List<Staff>, assigned: List<Sym>, measureClass: Int,
    ): List<Staff> = staves.mapIndexed { index, staff ->
        val boxes = staff.bars.map { symbols[it].box }
        val loose = assigned.filter { symbol ->
            symbol.staff == index && (symbol.fam == "note" || symbol.fam == "rest") && symbol.p >= 0.25 &&
                boxes.none { symbol.cx in (it[0] - 0.5 * staff.sp)..(it[2] + 0.5 * staff.sp) }
        }
        if (loose.isEmpty()) return@mapIndexed staff
        val gaps = listOf(Double.NEGATIVE_INFINITY to boxes.first()[0]) +
            boxes.zipWithNext { a, b -> a[2] to b[0] } +
            listOf(boxes.last()[2] to Double.POSITIVE_INFINITY)
        val added = mutableListOf<Int>()
        for ((left, right) in gaps) {
            val inside = loose.filter { it.cx in left..right }
            if (inside.isEmpty()) continue
            val first = if (left.isFinite()) left else inside.minOf { it.box[0] } - 1.5 * staff.sp
            val last = if (right.isFinite()) right else inside.maxOf { it.box[2] } + 1.5 * staff.sp
            if (last - first < 1.5 * staff.sp) continue
            val cuts = assigned.filter {
                it.staff == index && it.fam == "barLine" && it.p >= 0.5 &&
                    it.cx > first + staff.sp && it.cx < last - staff.sp
            }.map(Sym::cx).sorted()
            for ((a, b) in (listOf(first) + cuts + last).zipWithNext()) {
                if (inside.none { it.cx in a..b }) continue
                val x = (a + b) / 2
                val nearest = staff.bars.map(symbols::get).minBy { maxOf(0.0, it.box[0] - x, x - it.box[2]) }
                val top = if (nearest.synthetic) staff.y0 else nearest.box[1]
                val bottom = if (nearest.synthetic) staff.y1 else nearest.box[3]
                added += syntheticMeasure(symbols, measureClass, listOf(a, top, b, bottom))
            }
        }
        if (added.isEmpty()) return@mapIndexed staff
        val bars = (staff.bars + added).sortedBy { symbols[it].cx }
        staff.copy(bars = bars, x0 = minOf(staff.x0, symbols[bars.first()].box[0]),
            x1 = maxOf(staff.x1, symbols[bars.last()].box[2]))
    }

    fun snap(symbols: MutableList<Sym>, staves: List<Staff>): List<Staff> {
        val lines = symbols.filter { it.fam == "barLine" && it.p >= 0.4 }
        return staves.map { staff ->
            for ((left, right) in staff.bars.zipWithNext()) {
                val a = symbols[left]
                val b = symbols[right]
                val lo = minOf(a.box[2], b.box[0]) - 4 * staff.sp
                val hi = maxOf(a.box[2], b.box[0]) + 4 * staff.sp
                val middle = (a.box[2] + b.box[0]) / 2
                val line = lines.filter {
                    it.cx in lo..hi && it.cy in (staff.y0 - staff.sp)..(staff.y1 + staff.sp)
                }.minByOrNull { abs(it.cx - middle) }
                val cut = line?.cx ?: if (a.box[2] > b.box[0]) middle else continue
                if (cut > a.box[0] && cut < b.box[2]) {
                    symbols[left] = a.copy(box = listOf(a.box[0], a.box[1], cut, a.box[3]))
                    symbols[right] = b.copy(box = listOf(cut, b.box[1], b.box[2], b.box[3]))
                }
            }
            val bars = staff.bars.filterIndexed { index, id ->
                val bar = symbols[id]
                if (!bar.synthetic || bar.box[2] - bar.box[0] >= 1.5 * staff.sp || index == staff.bars.lastIndex) {
                    true
                } else {
                    val next = symbols[staff.bars[index + 1]]
                    symbols[next.i] = next.copy(box = listOf(bar.box[0], next.box[1], next.box[2], next.box[3]))
                    false
                }
            }
            staff.copy(bars = bars)
        }
    }

    fun join(symbols: MutableList<Sym>, staves: List<Staff>, page: PageInk, measureClass: Int): List<Staff> {
        val space = staves.map(Staff::sp).average()
        val left = staves.minOf { symbols[it.bars.first()].box[0] }
        val right = staves.maxOf { symbols[it.bars.last()].box[2] }
        val candidates = staves.flatMapIndexed { index, staff ->
            val edges = staff.bars.dropLast(1).map(symbols::get).filterNot(Sym::synthetic).map { it.box[2] }
            val lines = symbols.filter {
                it.fam == "barLine" && it.p >= 0.4 && it.cy in (staff.y0 - space)..(staff.y1 + space)
            }.map(Sym::cx)
            (edges + lines).map { it to index }
        }.filter { it.first > left + 3 * space && it.first < right - 1.5 * space }
            .sortedWith(compareBy({ it.first }, { it.second }))
        val clusters = mutableListOf<MutableList<Pair<Double, Int>>>()
        for (candidate in candidates) {
            val last = clusters.lastOrNull()
            if (last == null || candidate.first - last.last().first > space) {
                clusters += mutableListOf(candidate)
            } else {
                last += candidate
            }
        }
        val cuts = clusters.mapNotNull { cluster ->
            val x = cluster[cluster.size / 2].first
            val seen = cluster.map { it.second }.toSet()
            val votes = staves.indices.count { i ->
                i in seen || page.run(x, staves[i].y0 + 1, staves[i].y1 - 1, 1) >= 0.9
            }
            x.takeIf { votes >= maxOf(2.0, 0.75 * staves.size) }
        }
        return staves.map { staff ->
            val bars = (listOf(left) + cuts + right).zipWithNext { a, b ->
                val old = staff.bars.map(symbols::get)
                val matching = old.firstOrNull {
                    !it.synthetic && abs(it.box[0] - a) < 1.5 * space && abs(it.box[2] - b) < 1.5 * space
                }
                if (matching != null) {
                    symbols[matching.i] = matching.copy(box = listOf(a, matching.box[1], b, matching.box[3]))
                    matching.i
                } else {
                    val band = old.filter { it.box[0] < b && it.box[2] > a }.ifEmpty { old }
                    val top = band.map { it.box[1] }.sorted()[band.size / 2]
                    val bottom = band.map { it.box[3] }.sorted()[band.size / 2]
                    syntheticMeasure(symbols, measureClass, listOf(a, top, b, bottom))
                }
            }
            staff.copy(bars = bars, x0 = left, x1 = right)
        }
    }
}

internal fun syntheticMeasure(symbols: MutableList<Sym>, measureClass: Int, box: Box): Int {
    val id = symbols.size
    val empty = kotlinx.serialization.json.JsonObject(emptyMap())
    symbols += Sym(id, "measure", mapOf(measureClass to 1.0), 0.0, 0, box,
        empty, empty, empty, -1, -1, true, -1, false)
    return id
}
