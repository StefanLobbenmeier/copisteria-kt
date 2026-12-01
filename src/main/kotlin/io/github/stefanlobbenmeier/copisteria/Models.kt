package io.github.stefanlobbenmeier.copisteria

import java.nio.file.Path
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** A rasterized page. For PDF inputs, the path is valid until the reader closes. */
data class Page(
    val stem: String,
    val source: String,
    val path: Path,
    val dpi: Int,
    val width: Int,
    val height: Int,
)

/**
 * A page score and its emitted note IDs linked to source symbols in raster pixels.
 * [partNames] contains inferred names in part order, with null for each unnamed part.
 */
data class PageTranscription(
    val musicXml: String,
    val reading: Reading,
    val noteSources: Map<String, Sym>,
    val partLayout: ScorePartLayout,
    val clefCorrections: List<ClefCorrection> = emptyList(),
    val detections: List<Detection> = emptyList(),
    val detectorImageSize: Int = 0,
    val parallelVoiceCorrections: List<ParallelVoiceCorrection> = emptyList(),
    val slurRecoveries: List<SlurRecovery> = emptyList(),
    val staffLayoutDecisions: List<StaffLayoutDecision> = emptyList(),
    val partNames: List<String?> = emptyList(),
)

/** Post-suppression detector output in raster coordinates, before layout merging. */
@Serializable
data class Detection(
    val cls: String,
    val conf: Double,
    val xyxy: Box,
    val bbox: Box,
    val attrs: JsonObject? = null,
    @SerialName("attr_p") val attrP: JsonObject? = null,
    @SerialName("attr_dist") val attrDist: JsonObject? = null,
)

/** Maps logical part positions to the physical staves present in each printed system. */
data class ScorePartLayout(
    val template: List<Int>,
    val parts: List<List<Int>>,
    val systems: List<Map<Int, Int>>,
)

/** Layout and positioned text supplied to the page writer after recognition. */
data class PageWritingOptions(
    val partLayout: ScorePartLayout,
    val texts: List<TextBox> = emptyList(),
)

enum class Detector(val upstreamName: String) {
    Copista28m("28m"),
    Copista2m("2m"),
}

/** Rectangle coordinates in pixels, in x0, y0, x1, y1 order. */
typealias Box = List<Double>

@Serializable
data class Sym(
    val i: Int,
    val cls: String,
    val post: Map<Int, Double>,
    val p: Double,
    val n: Int,
    val box: Box,
    val attrs: JsonObject,
    val attrP: JsonObject,
    val attrDist: JsonObject,
    val staff: Int,
    val bar: Int,
    val synthetic: Boolean,
    val det: Int,
    val cand: Boolean,
) {
    val fam: String get() = cls.substringBefore('_')
    val cx: Double get() = (box[0] + box[2]) / 2
    val cy: Double get() = (box[1] + box[3]) / 2
}

@Serializable
data class Staff(
    val bars: List<Int>,
    val sp: Double,
    val y0: Double,
    val y1: Double,
    val x0: Double,
    val x1: Double,
    val system: Int,
    val pos: Int,
    val lineX0: Double?,
) {
    val mid: Double get() = (y0 + y1) / 2
}

@Serializable
data class System(val staves: List<Int>, val columns: List<List<Int>>)

@Serializable
data class Layout(
    val syms: List<Sym>,
    val staves: List<Staff>,
    val systems: List<System>,
    val sp: Double,
    val width: Double,
    val height: Double,
    val ink: Boolean,
) {
    fun barBox(staff: Int, bar: Int): Box = syms[staves[staff].bars[bar]].box

    fun column(staff: Int, bar: Int): Int {
        val row = staves[staff]
        return systems[row.system].columns[row.pos][bar]
    }
}

@Serializable
data class Reading(
    val layout: Layout,
    val tok: Map<Int, TokenReading>,
    val attn: Map<Int, List<List<Double>>>,
)

@Serializable
data class TokenReading(
    val real: Presence,
    val cls: Head<String>,
    val dots: Head<Int>? = null,
    val pos: Head<Int>? = null,
    val voice: Head<Int>? = null,
    val tup: Head<String>? = null,
    val alter: Head<JsonElement>? = null,
    val grace: Head<String>? = null,
    val key: Head<Int?>? = null,
    val time: Head<String?>? = null,
    val clef: Head<String?>? = null,
    @SerialName("time_p") val timeP: List<Double>? = null,
    val chord: Double? = null,
    val tie: Double? = null,
    val onset: Double? = null,
    @SerialName("onset_p") val onsetP: Double? = null,
    @SerialName("onset_beat_p") val onsetBeatP: List<Double>? = null,
    @SerialName("onset_frac_p") val onsetFracP: List<Double>? = null,
    @SerialName("tup_p") val tupP: List<Double>? = null,
)

@Serializable
data class Presence(val det: Double, val p: Double, val ev: Double)

@Serializable
data class Head<T>(val v: T, val p: Double, val det: T? = null, val ev: Double? = null)

@Serializable
data class TextBox(val text: String, val xyxy: Box, val role: String)

@Serializable
data class PageResult(
    val page: String,
    val symbols: Int,
    val changes: Int,
    val staves: Int,
    val systems: Int,
)
