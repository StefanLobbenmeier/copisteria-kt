package io.github.stefanlobbenmeier.copisteria

import kotlin.math.abs
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.jsonPrimitive

@Serializable
data class ParallelVoiceCorrection(val staff: Int, val bar: Int, val symbol: Int, val source: Int, val target: Int)

@Serializable
data class SlurRecovery(
    val symbol: Int, val staff: Int, val box: Box,
    @SerialName("start_symbol") val startSymbol: Int,
    @SerialName("end_symbol") val endSymbol: Int,
    val probability: Double,
    val decision: String = "recovered",
    val reason: String = "adjacent-note-endpoints",
)

/** Conservative evidence overrides. The original model reading stays available for inspection. */
internal class NotationRecovery(source: Reading) {
    val parallel: List<ParallelVoiceCorrection>
    val reading: Reading
    val slurs = mutableListOf<SlurRecovery>()

    init {
        val notes = source.layout.syms.mapNotNull { symbol ->
            if (symbol.fam != "note" || symbol.staff !in source.layout.staves.indices) return@mapNotNull null
            val token = source.tok[symbol.i]?.takeIf { it.real.p >= 0.9 } ?: return@mapNotNull null
            val voice = token.voice ?: return@mapNotNull null
            val detected = voice.det ?: return@mapNotNull null
            val stem = symbol.attrs["stem_dir"]?.jsonPrimitive?.content?.takeIf { it == "up" || it == "down" }
                ?: return@mapNotNull null
            VoiceEvidence(symbol, token, voice, detected, stem)
        }.groupBy { it.symbol.staff to it.symbol.bar }
        parallel = buildList {
            for ((location, bar) in notes) {
                val (staff, measure) = location
                val spacing = source.layout.staves[staff].sp
                val supporting = mutableSetOf<Pair<String, Int>>()
                for ((i, a) in bar.withIndex()) for (j in i + 1 until bar.size) {
                    val b = bar[j]
                    if (a.stem == b.stem || a.voice.v != b.voice.v || a.detected == b.detected) continue
                    if (abs(a.symbol.cx - b.symbol.cx) > 0.35 * spacing) continue
                    if ((a.token.onsetP ?: 0.0) < 0.9 || (b.token.onsetP ?: 0.0) < 0.9 || a.token.onset != b.token.onset) continue
                    supporting += a.stem to a.detected
                    supporting += b.stem to b.detected
                }
                for (note in bar) {
                    if (note.voice.v != note.detected && (note.stem to note.detected) in supporting) {
                        add(ParallelVoiceCorrection(staff, measure, note.symbol.i, note.voice.v, note.detected))
                    }
                }
            }
        }
        reading = if (parallel.isEmpty()) source else source.copy(tok = source.tok.toMutableMap().apply {
            for (decision in parallel) {
                val token = getValue(decision.symbol)
                put(decision.symbol, token.copy(voice = token.voice!!.copy(v = decision.target)))
            }
        })
    }

    /** Find only adjacent, unambiguous endpoints before admitting a weak glyph to normal attachment. */
    fun admitCurves(notes: Map<Int, List<ScoreEvents.Event>>): Set<Int> {
        val layout = reading.layout
        for (curve in layout.syms) {
            if (curve.cls != "curve" || curve.staff !in layout.staves.indices) continue
            val token = reading.tok[curve.i] ?: continue
            val probability = token.real.p
            if (token.cls.v != "curve" || token.cls.p < 0.8 || probability < 0.35 || probability >= 0.5) continue
            val space = layout.staves[curve.staff].sp
            val (left, top, right, bottom) = curve.box
            if (right - left !in (1.5 * space)..(12 * space)) continue
            val candidates = notes[curve.staff].orEmpty().filter { abs(it.symbol.cy - curve.cy) <= 4 * space }
            if (candidates.size < 2) continue
            val nearby = candidates.filter { it.symbol.cx in (left - space)..(right + space) }.map { it.symbol.cy }.sorted()
            if (nearby.isEmpty()) continue
            val y = if (curve.cy < nearby[nearby.size / 2]) bottom else top
            fun endpoint(x: Double) = candidates.minBy { abs(it.symbol.cx - x) + 0.5 * abs(it.symbol.cy - y) }
            val a = endpoint(left)
            val b = endpoint(right)
            if (a === b || a.voice != b.voice || a.symbol.cx >= b.symbol.cx) continue
            if (listOf(a to left, b to right).any { (note, x) ->
                    abs(note.symbol.cx - x) > 1.25 * space || abs(note.symbol.cy - y) > 2 * space || note.token.real.p < 0.9
                }) continue
            if (candidates.any { it !== a && it !== b && it.symbol.cx in a.symbol.cx..b.symbol.cx }) continue
            slurs += SlurRecovery(curve.i, curve.staff, curve.box, a.symbol.i, b.symbol.i, probability)
        }
        return slurs.map { it.symbol }.toSet()
    }

    private data class VoiceEvidence(
        val symbol: Sym, val token: TokenReading, val voice: Head<Int>, val detected: Int, val stem: String,
    )
}
