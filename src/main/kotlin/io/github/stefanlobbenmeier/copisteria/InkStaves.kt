package io.github.stefanlobbenmeier.copisteria

import kotlin.math.abs

// Staff selection on original and de-shaded pages. See NOTICE.
internal object InkStaves {
    fun find(page: PageInk, symbols: List<Sym>): List<Staff> {
        val confident = symbols.filter { it.fam == "measure" && it.p >= 0.5 }
        val spaces = confident.map { (it.box[3] - it.box[1]) / 4 }.sorted()
        val boxSpace = spaces.getOrNull(spaces.size / 2)
        val notes = symbols.filter { (it.fam == "note" || it.fam == "rest") && it.p >= 0.5 }
        val measures = symbols.filter { it.fam == "measure" && it.p >= 0.08 }
        val boxRows = MeasureRows.group(measures.filter { it.p >= 0.25 })
        fun candidate(gray: ByteArray): List<Staff> {
            val detected = StaffFinder.find(gray, page.width, page.height).filter {
                boxSpace == null || it.sp in (0.6 * boxSpace)..(1.6 * boxSpace)
            }
            if (detected.isEmpty() || boxSpace != null && detected.size < 0.8 * boxRows.size) return emptyList()
            val bars = List(detected.size) { mutableListOf<Int>() }
            val claimed = mutableSetOf<Int>()
            for (symbol in measures) {
                fun overlap(staff: Staff) = minOf(symbol.box[3], staff.y1) - maxOf(symbol.box[1], staff.y0)
                val index = detected.indices.maxBy { overlap(detected[it]) }
                val staff = detected[index]
                if (overlap(staff) >= 0.5 * minOf(symbol.box[3] - symbol.box[1], staff.y1 - staff.y0)) {
                    bars[index] += symbol.i
                    claimed += symbol.i
                }
            }
            val combined = detected.mapIndexedTo(mutableListOf()) { i, staff ->
                staff.copy(sp = maxOf(1.0, staff.sp), bars = bars[i])
            }
            val remaining = confident.filter { it.i !in claimed && MeasureRows.wide(it) }
            for (staff in MeasureRows.group(remaining)) {
                if (combined.none { abs(staff.mid - it.mid) < 6 * it.sp }) combined += staff
            }
            return combined.filter { staff ->
                staff.bars.isNotEmpty() || notes.count {
                    it.cy in (staff.y0 - staff.sp)..(staff.y1 + staff.sp) && it.cx in staff.x0..staff.x1
                } >= 2
            }.map { staff -> staff.copy(bars = staff.bars.sortedBy { symbols[it].cx }) }.sortedBy(Staff::mid)
        }
        val scoreable = confident + notes
        fun score(staves: List<Staff>) = scoreable.count { symbol ->
            staves.any {
                symbol.cy in (it.y0 - 0.5 * it.sp)..(it.y1 + 0.5 * it.sp) &&
                    symbol.cx in (it.x0 - it.sp)..(it.x1 + it.sp)
            }
        }
        val raw = candidate(page.levels)
        val clean = candidate(page.cleaned())
        val selected = if (clean.isNotEmpty() && (raw.isEmpty() || score(clean) > 1.02 * score(raw))) clean else raw
        if (selected.isEmpty()) return selected
        val starts = StaffFinder.find(page.levels, page.width, page.height, 0.04)
        return selected.map { staff -> staff.copy(lineX0 = starts.firstOrNull { abs(it.mid - staff.mid) < staff.sp }?.x0) }
    }
}
