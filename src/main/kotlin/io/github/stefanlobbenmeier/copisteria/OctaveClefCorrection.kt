package io.github.stefanlobbenmeier.copisteria

import java.awt.image.BufferedImage
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class ClefVisualMark(val box: List<Int>, val method: String = "two-counters-two-thresholds-v1")

@Serializable
data class ClefCorrection(
    val staff: Int,
    val bar: Int,
    val from: String,
    val to: String,
    val reason: String,
    val decision: String = "applied",
    val symbol: Int? = null,
    val box: Box? = null,
    @SerialName("symbol_clef") val symbolClef: String? = null,
    @SerialName("real_score") val realScore: Double? = null,
    @SerialName("class_score") val classScore: Double? = null,
    @SerialName("visual_mark") val visualMark: ClefVisualMark? = null,
    @SerialName("model_class") val modelClass: String? = null,
    @SerialName("model_class_score") val modelClassScore: Double? = null,
)

internal class OctaveClefCorrection(original: Reading, image: BufferedImage) {
    private val visual = mutableMapOf<Int, ClefVisualMark>()
    private val rasterDecisions = mutableListOf<ClefCorrection>()
    private data class StateChange(val staff: Int, val bar: Int, val from: String, val to: String, val decision: String)
    private val barDecisions = linkedMapOf<StateChange, ClefCorrection>()
    val decisions get() = rasterDecisions + barDecisions.values
    val reading: Reading

    init {
        var changed: MutableMap<Int, TokenReading>? = null
        for (symbol in original.layout.syms) {
            val token = original.tok[symbol.i] ?: continue
            if (symbol.staff < 0 || token.real.p < 0.8 || token.cls.v != "clef_G2") continue
            val mark = ClefRaster.eightBelow(image, symbol, original.layout.staves[symbol.staff]) ?: continue
            val tokens = changed ?: original.tok.toMutableMap().also { changed = it }
            tokens[symbol.i] = token.copy(cls = Head("clef_G2_8b", 0.0))
            visual[symbol.i] = mark
            rasterDecisions += ClefCorrection(
                symbol.staff, symbol.bar, "G2", "G2_8b", "eight-below-clef-in-raster",
                symbol = symbol.i, box = symbol.box, visualMark = mark,
                modelClass = token.cls.v, modelClassScore = token.cls.p,
            )
        }
        reading = changed?.let { original.copy(tok = it) } ?: original
    }

    fun resolve(staff: Int, bar: Int, symbols: List<Sym>, firstNote: Double, previous: String, decoded: String): String {
        val clefs = symbols.filter { reading.tok.getValue(it.i).cls.v.startsWith("clef_") }
        val source = clefs.lastOrNull { it.cx <= firstNote }
        var after = decoded
        var decision = "applied"
        val token = source?.let { reading.tok.getValue(it.i) }
        val explicit = token?.cls?.v?.removePrefix("clef_")
        val reason = when {
            source != null && token != null && explicit != null -> {
                val octave = explicit == "G2_8b" && decoded.startsWith("G2")
                val reset = explicit == "G2" && decoded == "G2_8b" && previous == "G2_8b"
                if (explicit == decoded || !(octave || reset)) return decoded
                if (source.i in visual || token.real.p >= 0.8 && token.cls.p >= 0.8) {
                    after = explicit
                } else decision = "review"
                "explicit-clef-over-measure-head"
            }
            clefs.isNotEmpty() && decoded != previous -> {
                after = previous
                "midbar-clef-starts-after-first-note"
            }
            previous == "G2_8b" && decoded != "G2_8b" && decoded.startsWith("G2") -> {
                after = "G2_8b"
                "carry-until-explicit-clef-change"
            }
            else -> return decoded
        }
        val key = StateChange(staff, bar, decoded, after, decision)
        barDecisions[key] = ClefCorrection(
            staff, bar, decoded, after, reason, decision, source?.i, source?.box,
            explicit, token?.real?.p, token?.cls?.p, source?.let { visual[it.i] },
        )
        return after
    }
}
