package io.github.stefanlobbenmeier.copisteria

// Measure-box staff grouping adapted from Copisteria and MusicOCR. See NOTICE.
internal object MeasureRows {
    fun wide(symbol: Sym) = symbol.box[2] - symbol.box[0] >= (symbol.box[3] - symbol.box[1]) / 2

    fun group(bars: List<Sym>): List<Staff> {
        val parent = IntArray(bars.size) { it }
        fun root(index: Int): Int {
            var i = index
            while (parent[i] != i) {
                parent[i] = parent[parent[i]]
                i = parent[i]
            }
            return i
        }
        for (i in bars.indices) {
            val a = bars[i].box
            for (j in i + 1 until bars.size) {
                val b = bars[j].box
                val vertical = minOf(a[3], b[3]) - maxOf(a[1], b[1])
                if (vertical < 0.5 * minOf(a[3] - a[1], b[3] - b[1])) continue
                val horizontal = minOf(a[2], b[2]) - maxOf(a[0], b[0])
                if (horizontal < 0.5 * minOf(a[2] - a[0], b[2] - b[0])) parent[root(i)] = root(j)
            }
        }
        return bars.indices.groupBy(::root).values.map { ids ->
            val kept = mutableListOf<Sym>()
            for (symbol in ids.map(bars::get).sortedBy(Sym::cx)) {
                val previous = kept.lastOrNull()
                if (previous != null) {
                    val a = previous.box
                    val b = symbol.box
                    val overlap = minOf(a[2], b[2]) - maxOf(a[0], b[0])
                    if (overlap > 0.5 * minOf(a[2] - a[0], b[2] - b[0])) {
                        if (symbol.p > previous.p) kept[kept.lastIndex] = symbol
                        continue
                    }
                }
                kept += symbol
            }
            val top = kept.map { it.box[1] }.sorted()[kept.size / 2]
            val bottom = kept.map { it.box[3] }.sorted()[kept.size / 2]
            Staff(kept.map(Sym::i), maxOf(1.0, (bottom - top) / 4), top, bottom,
                kept.first().box[0], kept.last().box[2], -1, -1, null)
        }.sortedBy(Staff::mid)
    }

    fun find(symbols: List<Sym>): List<Staff> {
        val measures = symbols.filter { it.fam == "measure" && wide(it) }
        val strong = group(measures.filter { it.p >= 0.25 })
        val weak = measures.filter { symbol ->
            symbol.p >= 0.08 && symbol.p < 0.25 &&
                strong.none { kotlin.math.abs(symbol.cy - it.mid) < 5 * it.sp }
        }
        val recovered = group(weak).filter { staff ->
            symbols.count {
                it.fam in SUPPORT && it.p >= 0.3 && it.cx in staff.x0..staff.x1 &&
                    it.cy in (staff.y0 - 0.5 * staff.sp)..(staff.y1 + 0.5 * staff.sp)
            } >= 3
        }
        return (strong + recovered).sortedBy(Staff::mid)
    }

    private val SUPPORT = setOf("note", "rest", "clef")
}
