package io.github.stefanlobbenmeier.copisteria

import kotlin.math.abs

// Staff alignment across systems adapted from Copisteria and MusicOCR. See NOTICE.
internal object ScoreAlignment {
    fun align(reading: Reading, template: List<Int>, plans: List<List<Int>>): List<Map<Int, Int>> {
        val size = template.size
        val layout = reading.layout
        val pairs = plans.filter { it.size == 2 }.map { it.first() }.toSet()
        val braces = layout.syms.filter { ScoreEvents.real(reading, it.i) && reading.tok[it.i]?.cls?.v == "grpSym_brace" }
        fun clef(staff: Int) = layout.staves[staff].bars.firstOrNull()?.let { reading.tok[it]?.clef?.v }
        val reference = template.map(::clef)
        return layout.systems.map { system ->
            val staves = system.staves
            val count = staves.size
            val own = braces.mapNotNull { brace ->
                val covered = staves.indices.filter {
                    val staff = layout.staves[staves[it]]
                    staff.mid in (brace.box[1] - staff.sp)..(brace.box[3] + staff.sp)
                }
                covered.firstOrNull()?.takeIf { covered.size == 2 && covered[1] == it + 1 }
            }.toSet()
            if (count == size || count == 0 || own.isNotEmpty() && pairs.isEmpty()) {
                return@map staves.withIndex().associate { it.index to it.value }
            }
            val clefs = staves.map(::clef)
            fun unary(i: Int, position: Int): Double {
                val matching = if (clefs[i] == null || reference[position] == null) 0.0
                    else if (clefs[i] == reference[position]) 1.0 else -1.0
                return matching - 0.01 * abs(position - i)
            }
            fun link(i: Int, previous: Int, position: Int): Double {
                var weight = 0.0
                if (i - 1 in own) {
                    if (position != previous + 1) weight -= 2 else if (previous in pairs) weight += 2
                }
                if (previous in pairs && position != previous + 1) weight -= 2
                if (position - 1 in pairs && previous != position - 1) weight -= 2
                return weight
            }
            val best = Array(count) { DoubleArray(size) { Double.NEGATIVE_INFINITY } }
            val back = Array(count) { IntArray(size) { -1 } }
            for (p in 0..size - count) best[0][p] = unary(0, p) - if (p - 1 in pairs) 2 else 0
            for (i in 1 until count) {
                for (p in i..size - count + i) {
                    for (q in i - 1 until p) {
                        val score = best[i - 1][q] + link(i, q, p)
                        if (score > best[i][p]) {
                            best[i][p] = score
                            back[i][p] = q
                        }
                    }
                    best[i][p] += unary(i, p)
                }
            }
            var p = (count - 1 until size).maxBy { best[count - 1][it] - if (it in pairs) 2 else 0 }
            val positions = IntArray(count)
            for (i in count - 1 downTo 0) {
                positions[i] = p
                p = back[i][p]
            }
            staves.indices.associate { positions[it] to staves[it] }
        }
    }
}
