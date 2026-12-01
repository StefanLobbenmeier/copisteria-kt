package io.github.stefanlobbenmeier.copisteria

import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.abs
import kotlin.math.round

// Score-event decoding adapted from Copisteria and MusicOCR. See NOTICE.
internal object ScoreEvents {
    const val QUARTER = 107_520L
    data class State(val key: Int = 0, val time: String = "4/4", val clef: String = "G2")
    data class Clef(val sign: String, val line: Int?, val octave: Int, val middle: Int)
    data class Event(
        val symbol: Sym, val token: TokenReading, val kind: String, var type: String,
        var dots: Int, val voice: Int, var chord: Boolean, val grace: String, var tuplet: String,
        val step: Char, var octave: Int, var alter: Int, var stem: String?, val unpitched: Boolean,
        var duration: Long, var tie: Boolean, var tieStop: Boolean = false, var accidental: String? = null,
        val beams: MutableMap<Int, String> = linkedMapOf(),
        val slurs: MutableList<Pair<String, Int>> = mutableListOf(),
        var onset: Long? = token.onset?.let { round(it * 48).toLong() * ScoreRhythm.GRID },
        var onsetConfidence: Double = token.onsetP ?: 0.0,
        var gapBefore: Long = 0,
        var start: Long = 0,
        val before: MutableList<Direction> = mutableListOf(),
        val after: MutableList<Direction> = mutableListOf(),
        val marks: MutableList<String> = mutableListOf(),
        var arpeggiate: Boolean = false,
        var tupletMark: String? = null,
        val copied: Boolean = false,
    )
    data class Direction(val x: Double, val kind: String, val value: String = "", val below: Boolean = false, val size: Int = 0)
    data class Bar(
        val staff: Int, val state: State, val meterPrinted: Boolean, val events: List<Event>,
        val right: String?, val repeatStart: Boolean, val endClef: String?,
        val directions: List<Direction>, val endings: List<String>, val multiRest: Boolean, val repeatBar: Boolean,
    )

    fun bar(
        reading: Reading, staff: Int, bar: Int, previous: State, opening: String?, fixed: State? = null,
        octaveClefs: OctaveClefCorrection? = null,
    ): Bar {
        val layout = reading.layout
        val row = layout.staves[staff]
        val evidence = reading.tok[row.bars[bar]]
        val decoded = fixed ?: State(evidence?.key?.v ?: previous.key, opening ?: evidence?.time?.v ?: previous.time,
            evidence?.clef?.v ?: previous.clef)
        val symbols = layout.syms.filter {
            it.staff == staff && it.bar == bar && it.fam != "measure" && real(reading, it.i)
        }.sortedBy(Sym::cx)
        val firstNote = symbols.firstOrNull { family(reading.tok.getValue(it.i).cls.v) in setOf("note", "rest") }?.cx
            ?: Double.POSITIVE_INFINITY
        val clefAtStart = octaveClefs?.resolve(staff, bar, symbols, firstNote, previous.clef, decoded.clef)
        val state = if (clefAtStart == null || clefAtStart == decoded.clef) decoded else decoded.copy(clef = clefAtStart)
        val clefs = symbols.mapNotNull {
            val name = reading.tok.getValue(it.i).cls.v
            if (it.cx > firstNote && name.startsWith("clef_")) it.cx to name.substringAfter('_') else null
        }
        val events = symbols.mapNotNull { symbol ->
            val token = reading.tok.getValue(symbol.i)
            val family = family(token.cls.v)
            if (family !in RHYTHMIC) return@mapNotNull null
            val clef = clefs.lastOrNull { it.first < symbol.cx }?.second ?: state.clef
            val pitch = clef(clef).middle + (token.pos?.v ?: 0)
            val step = "CDEFGAB"[pitch.mod(7)]
            val type = token.cls.v.substringAfter('_').takeIf { it in TYPES } ?: "quarter"
            val grace = if (family == "note") token.grace?.v ?: "none" else "none"
            val dots = token.dots?.v ?: 0
            val tuplet = token.tup?.v ?: "none"
            Event(symbol, token, if (family == "multiRest") "mRest" else family, type, dots, token.voice?.v ?: 1,
                family == "note" && (token.chord ?: 0.0) > 0.5, grace, tuplet, step, Math.floorDiv(pitch, 7),
                token.alter?.v?.jsonPrimitive?.intOrNull ?: keyAlter(step, state.key),
                symbol.attrs["stem_dir"]?.jsonPrimitive?.content?.takeIf { it == "up" || it == "down" },
                clef == "perc", if (grace == "none") duration(type, dots, tuplet) else 0,
                family == "note" && (token.tie ?: 0.0) > 0.5)
        }
        decodeAccidentals(reading, symbols, events, row.sp)
        val directions = mutableListOf<Direction>()
        val endings = mutableListOf<String>()
        var multiRest = false
        var repeatBar = false
        for (symbol in symbols) {
            val name = reading.tok.getValue(symbol.i).cls.v
            val below = symbol.cy > row.mid
            when {
                name.startsWith("dynam_") && name.substringAfter('_') in DYNAMICS ->
                    directions += Direction(symbol.cx, "dyn", name.substringAfter('_'), below)
                name == "hairpin_cres" || name == "hairpin_dim" -> {
                    directions += Direction(symbol.box[0], "wedge", if (name == "hairpin_cres") "crescendo" else "diminuendo", below)
                    directions += Direction(symbol.box[2], "wedge", "stop", below)
                }
                name in ARTICULATIONS || name in TECHNIQUES || name in ORNAMENTS || name == "fermata" ->
                    events.filter { it.kind == "note" && abs(it.symbol.cx - symbol.cx) < 1.5 * row.sp }
                        .minByOrNull { abs(it.symbol.cx - symbol.cx) }?.marks?.add(name)
                name in AFTER_MARKS ->
                    events.lastOrNull { it.kind == "note" && symbol.cx - it.symbol.cx > 0 && symbol.cx - it.symbol.cx < 5 * row.sp }
                        ?.marks?.add(name)
                name.startsWith("ending_") -> endings += name.substringAfter('_')
                family(name) == "multiRest" -> multiRest = true
                family(name) in setOf("mRpt", "multiRpt") -> repeatBar = true
            }
        }
        directions += clefs.map { (x, name) -> Direction(x, "clef", name) }
        val right = symbols.lastOrNull {
            reading.tok.getValue(it.i).cls.v in BAR_STYLES && it.cx >= layout.syms[row.bars[it.bar]].cx
        }?.let { reading.tok.getValue(it.i).cls.v }
        val repeat = symbols.any {
            reading.tok.getValue(it.i).cls.v == "barLine_repeat_start" && it.cx < layout.syms[row.bars[it.bar]].cx
        }
        return Bar(staff, state, symbols.any { family(reading.tok.getValue(it.i).cls.v) == "meterSig" },
            events, right, repeat, clefs.lastOrNull()?.second,
            directions.sortedWith(compareBy(Direction::x, Direction::kind, Direction::value)), endings, multiRest, repeatBar)
    }

    private data class Accidental(val score: Double, val glyph: Int, val note: Int, val kind: String)

    private fun decodeAccidentals(reading: Reading, symbols: List<Sym>, events: List<Event>, space: Double) {
        val heads = events.filter { it.kind == "note" && !it.unpitched }
        val candidates = mutableListOf<Accidental>()
        for (symbol in symbols) {
            val label = reading.tok.getValue(symbol.i).cls.v
            val kind = label.substringAfter("accid_", "")
            if (kind !in ACCIDENTALS) continue
            val y = symbol.cy + if (kind in FLAT_ANCHOR) 0.46 * space else 0.0
            for (event in heads) {
                val gap = event.symbol.box[0] - symbol.box[2]
                val dy = abs(event.symbol.cy - y)
                if (gap > -0.5 * space && gap < 5 * space && dy < 0.4 * space) {
                    candidates += Accidental((3 * dy + maxOf(0.0, gap)) / space, symbol.i, event.symbol.i, kind)
                }
            }
        }
        val used = mutableSetOf<Int>()
        val attached = mutableMapOf<Int, String>()
        for (pair in candidates.sortedWith(compareBy(Accidental::score, Accidental::glyph, Accidental::note))) {
            if (pair.glyph in used || pair.note in attached) continue
            used += pair.glyph
            attached[pair.note] = pair.kind
        }
        val held = mutableMapOf<Pair<Char, Int>, Int>()
        for (event in heads) {
            val line = event.step to event.octave
            val kind = attached[event.symbol.i]
            val value = if (kind == null) held[line] else ACCIDENTALS.getValue(kind).first.also { held[line] = it }
            if (value != null && (event.token.alter?.p ?: 0.0) < 0.97) event.alter = value
            if (kind != null && event.alter == value) event.accidental = ACCIDENTALS.getValue(kind).second
        }
    }

    fun real(reading: Reading, id: Int) = (reading.tok[id]?.real?.p ?: 0.0) >= 0.5
    fun family(cls: String) = cls.substringBefore('_')
    fun clef(name: String) = CLEFS[name] ?: CLEFS.getValue("G2")

    fun duration(type: String, dots: Int, tuplet: String): Long {
        val base = (16 * QUARTER) shr TYPES.indexOf(type).takeIf { it >= 0 }.let { it ?: 4 }
        val factor = 1L shl dots
        val ratio = tuplet.split('/').mapNotNull(String::toIntOrNull)
        val (actual, normal) = if (ratio.size == 2) ratio else listOf(1, 1)
        return base * (2 * factor - 1) * normal / (factor * actual)
    }

    fun meter(time: String): Long {
        val fields = time.split('/').mapNotNull(String::toIntOrNull)
        return if (fields.size == 2 && fields[1] > 0) 4 * QUARTER * fields[0] / fields[1] else 4 * QUARTER
    }

    private fun keyAlter(step: Char, key: Int): Int = when {
        key > 0 && step in "FCGDAEB".take(key) -> 1
        key < 0 && step in "BEADGCF".take(-key) -> -1
        else -> 0
    }

    val BAR_STYLES = mapOf("barLine_dashed" to "dashed", "barLine_dotted" to "dotted",
        "barLine_double" to "light-light", "barLine_final" to "light-heavy", "barLine_repeat_end" to "light-heavy")
    private val RHYTHMIC = setOf("note", "rest", "mRest", "multiRest")
    private val DYNAMICS = "p pp ppp pppp ppppp mp mf f ff fff ffff fffff fp fz sf sfz sffz sfp sfpp rf rfz pf".split(' ').toSet()
    val ARTICULATIONS = mapOf("artic_stacc" to "staccato", "artic_acc" to "accent", "artic_ten" to "tenuto",
        "artic_marc" to "strong-accent", "artic_stacciss" to "staccatissimo", "artic_acc-soft" to "soft-accent")
    val TECHNIQUES = mapOf("artic_upbow" to "up-bow", "artic_dnbow" to "down-bow", "artic_harm" to "harmonic",
        "artic_open" to "open-string", "artic_stop" to "stopped", "artic_snap" to "snap-pizzicato")
    val ORNAMENTS = mapOf("trill" to "trill-mark", "mordent" to "mordent")
    val AFTER_MARKS = mapOf("breath" to "breath-mark", "caesura" to "caesura")
    val TYPES = listOf("long", "breve", "whole", "half", "quarter", "eighth", "16th", "32nd", "64th", "128th", "256", "512")
    private val FLAT_ANCHOR = setOf("flat", "dflat", "natflat")
    private val ACCIDENTALS = mapOf("flat" to (-1 to "flat"), "sharp" to (1 to "sharp"),
        "natural" to (0 to "natural"), "dflat" to (-2 to "flat-flat"), "dsharp" to (2 to "double-sharp"),
        "natflat" to (-1 to "natural-flat"), "natsharp" to (1 to "natural-sharp"))
    private val CLEFS = mapOf(
        "G2" to Clef("G", 2, 0, 34), "G1" to Clef("G", 1, 0, 36),
        "F4" to Clef("F", 4, 0, 22), "F3" to Clef("F", 3, 0, 24), "F5" to Clef("F", 5, 0, 20),
        "C1" to Clef("C", 1, 0, 32), "C2" to Clef("C", 2, 0, 30), "C3" to Clef("C", 3, 0, 28),
        "C4" to Clef("C", 4, 0, 26), "C5" to Clef("C", 5, 0, 24), "perc" to Clef("percussion", null, 0, 34),
        "G2_8b" to Clef("G", 2, -1, 27), "G2_8a" to Clef("G", 2, 1, 41),
        "G2_15b" to Clef("G", 2, -2, 20), "G2_15a" to Clef("G", 2, 2, 48),
        "F4_8b" to Clef("F", 4, -1, 15), "F4_8a" to Clef("F", 4, 1, 29),
        "F4_15b" to Clef("F", 4, -2, 8), "F4_15a" to Clef("F", 4, 2, 36),
    )
}
