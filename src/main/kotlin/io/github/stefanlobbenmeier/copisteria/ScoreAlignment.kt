package io.github.stefanlobbenmeier.copisteria

import kotlin.math.abs

// Staff alignment across systems adapted from Copisteria and MusicOCR. See NOTICE.
internal object ScoreAlignment {
    fun align(reading: Reading, template: List<Int>, plans: List<List<Int>>, texts: List<TextBox>): List<Map<Int, Int>> {
        val size = template.size
        val layout = reading.layout
        val pairs = plans.filter { it.size == 2 }.map { it.first() }.toSet()
        val braces = layout.syms.filter { ScoreEvents.real(reading, it.i) && reading.tok[it.i]?.cls?.v == "grpSym_brace" }
        val systemBraces = layout.systems.map { system ->
            braces.mapNotNull { brace ->
                val covered = system.staves.indices.filter {
                    val staff = layout.staves[system.staves[it]]
                    staff.mid in (brace.box[1] - staff.sp)..(brace.box[3] + staff.sp)
                }
                covered.firstOrNull()?.takeIf { covered.size == 2 && covered[1] == it + 1 }
            }.toSet()
        }
        val labels = staffLabels(layout, systemBraces, texts)
        fun clef(staff: Int) = layout.staves[staff].bars.firstOrNull()?.let { reading.tok[it]?.clef?.v }
        val reference = template.map(::clef)
        val referenceLabels = template.map(labels::get)
        return layout.systems.mapIndexed { systemIndex, system ->
            val staves = system.staves
            val count = staves.size
            val own = systemBraces[systemIndex]
            if (count == size || count == 0 || own.isNotEmpty() && pairs.isEmpty()) {
                return@mapIndexed staves.withIndex().associate { it.index to it.value }
            }
            val clefs = staves.map(::clef)
            fun unary(i: Int, position: Int): Double {
                var weight = -0.01 * abs(position - i)
                if (clefs[i] != null && reference[position] != null) {
                    weight += if (clefs[i] == reference[position]) 1.0 else -1.0
                }
                val label = labels[staves[i]]
                if (label != null && referenceLabels[position] != null) {
                    weight += if (label == referenceLabels[position]) 3.0 else -3.0
                }
                return weight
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

    private fun staffLabels(layout: Layout, systemBraces: List<Set<Int>>, texts: List<TextBox>): Map<Int, String> {
        val candidates = texts.filter { it.text.isNotBlank() && it.role !in excludedRoles && it.xyxy.size == 4 }
        if (candidates.isEmpty()) return emptyMap()
        val firstSymbols = layout.syms.filter { it.staff >= 0 && it.fam in openingSymbols && it.p >= 0.5 }
            .groupBy { it.staff }.mapValues { (_, symbols) -> symbols.minOf { it.box[0] } }
        val units = buildList {
            for ((system, braces) in layout.systems.zip(systemBraces)) {
                var i = 0
                while (i < system.staves.size) {
                    val count = if (i in braces) 2 else 1
                    add(system.staves.subList(i, i + count))
                    i += count
                }
            }
        }
        if (units.isEmpty()) return emptyMap()
        val matcher = InstrumentLabels(texts.filter { it.role in labelRoles }.map { it.text })
        val geometries = units.map { ids ->
            val staves = ids.map(layout.staves::get)
            val left = ids.minOf { firstSymbols[it] ?: layout.staves[it].x0 }
            val top = staves.minOf { it.y0 }
            val bottom = staves.maxOf { it.y1 }
            val space = maxOf(1.0, staves.map { it.sp }.sorted()[staves.size / 2])
            LabelGeometry(ids, left, top, maxOf(1.0, bottom - top), space)
        }
        return buildMap {
            for (text in candidates) {
                val id = matcher.match(text.text) ?: continue
                val best = geometries.maxBy { it.score(text) }
                if (best.score(text) >= -2.0) {
                    for (staff in best.staves) put(staff, id)
                }
            }
        }
    }

    private data class LabelGeometry(
        val staves: List<Int>, val left: Double, val top: Double, val height: Double, val space: Double,
    ) {
        fun score(text: TextBox): Double {
            val (_, y0, x1, y1) = text.xyxy
            val gap = (left - x1) / space
            val center = ((y0 + y1) / 2 - top) / height
            val horizontal = (gap - 3.5) / if (gap >= 0) 2.5 else 0.5
            val vertical = (center - 0.5) / 0.3
            return -0.5 * (horizontal * horizontal) - 0.5 * (vertical * vertical)
        }
    }

    private val labelRoles = setOf("label", "labelAbbr")
    private val excludedRoles = setOf("pgHead_title", "pgHead_composer", "pgHead_subtitle", "pgFoot")
    private val openingSymbols = setOf("clef", "keySig", "meterSig", "note", "rest")
}
