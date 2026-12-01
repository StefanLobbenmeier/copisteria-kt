package io.github.stefanlobbenmeier.copisteria

import kotlin.math.ln

// Part label geometry and scoring ported from KobiMusic Copisteria, write.py. See NOTICE.
internal class ScoreLabels(private val layout: Layout, texts: List<TextBox>) {
    val candidates = texts.filter {
        it.text.isNotBlank() && it.role !in excludedRoles && it.xyxy.size == 4 && it.xyxy.all(Double::isFinite)
    }
    val matcher by lazy { InstrumentLabels(texts.filter { it.role in labelRoles }.map { it.text }) }
    private val firstSymbols by lazy {
        layout.syms.filter { it.staff >= 0 && it.fam in openingSymbols && it.p >= 0.5 }
            .groupBy { it.staff }.mapValues { (_, symbols) -> symbols.minOf { it.box[0] } }
    }

    fun geometry(ids: List<Int>): Geometry {
        val staves = ids.map(layout.staves::get)
        val left = ids.minOf { firstSymbols[it] ?: layout.staves[it].x0 }
        val top = staves.minOf { it.y0 }
        val bottom = staves.maxOf { it.y1 }
        val space = maxOf(1.0, staves.map { it.sp }.sorted()[staves.size / 2])
        return Geometry(left, top, maxOf(1.0, bottom - top), space)
    }

    fun partNames(plans: List<List<Int>>, placement: List<Map<Int, Int>>): List<String?> {
        if (plans.isEmpty() || candidates.isEmpty()) return List(plans.size) { null }
        val textCount = candidates.size
        val textScores = candidates.map { text ->
            val name = when (matcher.match(text.text)?.kind) {
                InstrumentLabels.MatchKind.EXACT -> 0.0
                InstrumentLabels.MatchKind.SUBSET -> ln(0.9)
                InstrumentLabels.MatchKind.FUZZY -> ln(0.7)
                null -> ln(0.01)
            }
            val role = when (text.role) {
                "label" -> 0.0
                "labelAbbr" -> ln(0.7)
                else -> ln(0.05)
            }
            name + role
        }
        val costs = Array(plans.size) { part ->
            val row = DoubleArray(textCount + plans.size) { 1e9 }
            row[textCount + part] = -ln(0.02)
            for (system in placement) {
                val staves = plans[part].mapNotNull(system::get)
                if (staves.isEmpty()) continue
                val geometry = geometry(staves)
                for ((index, text) in candidates.withIndex()) {
                    row[index] = minOf(row[index], -(geometry.score(text) + textScores[index]))
                }
            }
            row
        }
        return minimumCostColumns(costs).map { candidates.getOrNull(it)?.text?.trim()?.let { name -> ocrOrdinal.replace(name, "1") } }
    }

    data class Geometry(val left: Double, val top: Double, val height: Double, val space: Double) {
        fun score(text: TextBox): Double {
            val (_, y0, x1, y1) = text.xyxy
            val gap = (left - x1) / space
            val center = ((y0 + y1) / 2 - top) / height
            val horizontal = (gap - 3.5) / if (gap >= 0) 2.5 else 0.5
            val vertical = (center - 0.5) / 0.3
            return -0.5 * (horizontal * horizontal) - 0.5 * (vertical * vertical)
        }
    }

    private companion object {
        val labelRoles = setOf("label", "labelAbbr")
        val excludedRoles = setOf("pgHead_title", "pgHead_composer", "pgHead_subtitle", "pgFoot")
        val openingSymbols = setOf("clef", "keySig", "meterSig", "note", "rest")
        val ocrOrdinal = Regex("(?U)(?<!\\w)[Ili|](?=(st|ST)\\b)")
    }
}
