package io.github.stefanlobbenmeier.copisteria

import java.awt.image.BufferedImage
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.round

// Score reconstruction adapted from Copisteria and MusicOCR. See NOTICE.
internal object MusicXmlWriter {
    private data class Group(val first: Int, val last: Int, val symbol: String)
    private data class Measure(val staves: List<ScoreEvents.Bar?>)

    fun partLayout(reading: Reading, texts: List<TextBox> = emptyList()): ScorePartLayout {
        val template = reading.layout.systems.maxByOrNull { it.staves.size }?.staves.orEmpty()
        val plans = parts(reading, template)
        return ScorePartLayout(template, plans, ScoreAlignment.align(reading, template, plans, texts))
    }

    fun write(
        reading: Reading, partLayout: ScorePartLayout? = null,
        octaveClefs: OctaveClefCorrection? = null, recovery: NotationRecovery? = null,
        texts: List<TextBox> = emptyList(), legacyTies: Boolean = recovery != null,
        partNames: List<String?>? = null, image: BufferedImage? = null, noteId: ((Sym) -> String)? = null,
    ): String {
        val layout = reading.layout
        val (template, plans, placement) = partLayout ?: partLayout(reading, texts)
        val names = partNames ?: ScoreLabels(layout, texts).partNames(plans, placement)
        val groups = groups(reading, template, plans)
        fun build(opening: String?, fit: MutableList<Double>?) =
            plans.map { buildPart(reading, it, placement, opening, fit, octaveClefs) }
        val opening = pageMeter(reading) { meter -> mutableListOf<Double>().also { build(meter, it) } }
        val built = build(opening, null)
        attachTies(built, reading, legacy = legacyTies)
        attachNotation(built, reading, plans, placement, recovery, texts, image)
        val lengths = columnLengths(built)
        val initialDivisions = divisions(built, lengths)
        val parts = built.map { part -> part.mapIndexed { i, measure ->
            Measure(measure.staves.map { bar ->
                if (bar == null || lengths[i] == null) bar else bar.copy(events = chop(bar.events, lengths[i]!!))
            })
        } }
        val div = divisions(parts, lengths, initialDivisions).coerceAtMost(10080)
        val score = MusicXmlElement("score-partwise", attributes = mapOf("version" to "4.0"))
        val title = texts.firstOrNull { it.role == "pgHead_title" }?.text
        if (!title.isNullOrEmpty()) score.sub("work").sub("work-title", title)
        val identification = score.sub("identification")
        val composer = texts.firstOrNull { it.role == "pgHead_composer" }?.text
        if (!composer.isNullOrEmpty()) identification.sub("creator", composer, "type" to "composer")
        identification.sub("encoding").sub("software", "copisteria")
        val list = score.sub("part-list")
        plans.forEachIndexed { index, _ ->
            groups.forEachIndexed { i, group ->
                if (group.first == index) list.sub("part-group", null, "type" to "start", "number" to i + 1)
                    .sub("group-symbol", group.symbol)
            }
            list.sub("score-part", null, "id" to "P${index + 1}").sub("part-name", names[index] ?: "Part ${index + 1}")
            groups.forEachIndexed { i, group ->
                if (group.last == index) list.sub("part-group", null, "type" to "stop", "number" to i + 1)
            }
        }
        parts.forEachIndexed { index, measures ->
            emitPart(
                score.sub("part", null, "id" to "P${index + 1}"),
                measures, plans[index].size, lengths, div, reading.layout, parts.size == 1, texts, noteId,
            )
        }
        return score.document()
    }

    private fun parts(reading: Reading, template: List<Int>): List<List<Int>> {
        val taken = mutableSetOf<Int>()
        val parts = mutableListOf<List<Int>>()
        for (symbol in reading.layout.syms) {
            if (!ScoreEvents.real(reading, symbol.i) || reading.tok[symbol.i]?.cls?.v != "grpSym_brace") continue
            val positions = covered(reading, template, symbol)
            if (positions.size == 2 && positions[1] == positions[0] + 1 && positions.none { it in taken }) {
                taken.addAll(positions)
                parts += positions
            }
        }
        parts += template.indices.filterNot { it in taken }.map { listOf(it) }
        return parts.sortedBy { it.first() }
    }

    private fun groups(reading: Reading, template: List<Int>, plans: List<List<Int>>): List<Group> {
        val out = mutableListOf<Group>()
        for (symbol in reading.layout.syms) {
            if (!ScoreEvents.real(reading, symbol.i) ||
                reading.tok[symbol.i]?.cls?.v !in setOf("grpSym_brace", "grpSym_bracket")
            ) continue
            val positions = covered(reading, template, symbol)
            val members = plans.indices.filter { i -> plans[i].any { it in positions } }
            if (members.size >= 2 && out.none { it.first == members.first() && it.last == members.last() }) {
                out += Group(members.first(), members.last(), if (symbol.cls.endsWith("bracket")) "bracket" else "brace")
            }
        }
        return out
    }

    private fun covered(reading: Reading, template: List<Int>, symbol: Sym) = template.indices.filter { position ->
        val staff = reading.layout.staves[template[position]]
        staff.mid in (symbol.box[1] - staff.sp)..(symbol.box[3] + staff.sp)
    }

    private fun pageMeter(reading: Reading, fit: (String) -> List<Double>): String? {
        val first = reading.layout.systems.firstOrNull() ?: return null
        val distributions = first.staves.mapNotNull { staff ->
            reading.layout.staves[staff].bars.firstOrNull()?.let { reading.tok[it]?.timeP }
        }
        if (distributions.isEmpty()) return null
        val candidates = TIMES.mapIndexed { i, time ->
            time to distributions.map { it[i] }.average()
        }
        val bestMeters = candidates.sortedByDescending { it.second }.distinctBy { ScoreEvents.meter(it.first) }.take(6)
        val scores = bestMeters.associate { (time, _) -> ScoreEvents.meter(time) to fit(time) }
        val runs = scores.values.minOf { it.size }
        val average = scores.mapValues { (_, run) ->
            (0 until runs).sumOf { i -> maxOf(run[i] - scores.values.maxOf { it[i] }, ln(0.01)) }
        }
        val total = candidates.sumOf { it.second }.takeIf { it > 0 } ?: 1.0
        return candidates.filter { ScoreEvents.meter(it.first) in average }.maxBy { (time, p) ->
            ln(maxOf(p / total, 1e-9)) + average.getValue(ScoreEvents.meter(time))
        }.first
    }

    private fun buildPart(
        reading: Reading, positions: List<Int>, placement: List<Map<Int, Int>>,
        opening: String?, fit: MutableList<Double>?, octaveClefs: OctaveClefCorrection?,
    ): List<Measure> {
        val states = MutableList(positions.size) { ScoreEvents.State() }
        val first = BooleanArray(positions.size) { true }
        val previous = arrayOfNulls<List<ScoreEvents.Event>>(positions.size)
        return buildList {
            for ((systemIndex, system) in reading.layout.systems.withIndex()) {
                val lastColumn = system.columns.flatten().maxOrNull() ?: continue
                for (column in 0..lastColumn) {
                    val staves = positions.mapIndexed { index, position ->
                        val staff = placement[systemIndex][position] ?: return@mapIndexed null
                        val columns = system.columns[system.staves.indexOf(staff)]
                        val bars = columns.indices.filter { columns[it] == column }
                        if (bars.isEmpty()) return@mapIndexed null
                        val head = ScoreEvents.bar(reading, staff, bars.first(), states[index], opening.takeIf { first[index] },
                            octaveClefs = octaveClefs)
                        val bar = bars.drop(1).fold(head) { result, next ->
                            val additional = ScoreEvents.bar(reading, staff, next, head.state, null, head.state)
                            result.copy(
                                events = result.events + additional.events,
                                directions = result.directions + additional.directions,
                                right = additional.right ?: result.right,
                                endings = result.endings + additional.endings,
                                endClef = additional.endClef ?: result.endClef,
                                repeatBar = result.repeatBar || additional.repeatBar,
                            )
                        }
                        first[index] = false
                        states[index] = bar.state.copy(clef = bar.endClef ?: bar.state.clef)
                        val raw = if (bar.repeatBar && bar.events.isEmpty()) {
                            previous[index].orEmpty().map { event ->
                                event.copy(tie = false, tieStop = false, marks = mutableListOf(), beams = linkedMapOf(),
                                    slurs = mutableListOf(), before = mutableListOf(), after = mutableListOf(), copied = true)
                            }
                        } else bar.events
                        val events = orderChords(
                            raw, reading.layout.staves[staff].sp, positions.size == 1,
                            ScoreEvents.meter(bar.state.time), fit,
                        )
                        if (raw.isNotEmpty()) previous[index] = raw
                        bar.copy(events = events)
                    }
                    add(Measure(staves))
                }
            }
        }
    }

    private fun orderChords(
        events: List<ScoreEvents.Event>, space: Double, singleStaff: Boolean, meter: Long, fit: MutableList<Double>?,
    ): List<ScoreEvents.Event> =
        events.sortedBy { it.symbol.cx }.groupBy { it.voice }.values.flatMap { voice ->
            val roots = voice.filter { it.kind == "note" && it.grace == "none" && !it.chord }
            val members = mutableMapOf<Int, MutableList<ScoreEvents.Event>>()
            val ordered = mutableListOf<ScoreEvents.Event>()
            for (event in voice) {
                val root = if (event.chord && event.grace == "none") {
                    roots.filter { abs(it.symbol.cx - event.symbol.cx) <= 1.5 * space }.minByOrNull {
                        abs(it.symbol.cx - event.symbol.cx)
                    }
                } else null
                if (root == null) {
                    if (event.grace == "none") event.chord = false
                    ordered += event
                } else {
                    event.duration = root.duration
                    event.tuplet = root.tuplet
                    members.getOrPut(root.symbol.i) { mutableListOf() } += event
                }
            }
            val score = ScoreRhythm.decode(ordered, singleStaff && events.all { it.voice == voice.first().voice }, meter)
            if (score != null) fit?.add(score)
            var cursor = 0L
            val expanded = ordered.flatMap { root ->
                val onset = root.onset?.takeIf { root.grace == "none" && root.onsetConfidence >= 0.6 } ?: cursor
                root.gapBefore = onset - cursor
                // Decode gaps using the nominal value. placeVoice expands measure rests to the bar length later.
                cursor = onset + root.duration
                val chord = members[root.symbol.i].orEmpty()
                for (event in chord) {
                    event.duration = root.duration
                    event.tuplet = root.tuplet
                }
                listOf(root) + chord
            }
            markTuplets(ordered)
            expanded
        }

    private fun markTuplets(events: List<ScoreEvents.Event>) {
        val run = mutableListOf<ScoreEvents.Event>()
        var nominal = 0L
        var target = 0L
        fun close() {
            if (run.size > 1) run.last().tupletMark = "stop" else run.firstOrNull()?.tupletMark = null
            run.clear()
            nominal = 0
        }
        for (event in events) {
            if (event.grace != "none") continue
            // Python inserts a gap event when onset decoding moves the cursor.
            if (event.gapBefore != 0L) close()
            val actual = event.tuplet.substringBefore('/').toIntOrNull()
            if (actual == null) {
                close()
                continue
            }
            if (run.firstOrNull()?.tuplet != event.tuplet) {
                close()
                target = ScoreEvents.duration(event.type, 0, "none") * actual
                event.tupletMark = "start"
            }
            run += event
            nominal += ScoreEvents.duration(event.type, event.dots, "none")
            if (nominal >= target) close()
        }
        close()
    }

    private data class Tie(val from: ScoreEvents.Event, val to: ScoreEvents.Event?, val adjacent: Boolean)
    private data class TieEdge(val cost: Double, val pair: Int, val curve: Int)

    private fun attachTies(parts: List<List<Measure>>, reading: Reading, legacy: Boolean) {
        val pairs = mutableListOf<Tie>()
        for (measures in parts) {
            val count = measures.maxOfOrNull { it.staves.size } ?: 0
            for (staff in 0 until count) {
                val streams = measures.flatMap { it.staves[staff]?.events.orEmpty() }.groupBy { it.voice }
                for (voice in streams.values) {
                    var group = -1
                    val groups = voice.map { if (!it.chord) group++; group }
                    voice.forEachIndexed { index, event ->
                        if (event.kind != "note" || !event.tie) return@forEachIndexed
                        val next = (index + 1 until minOf(index + 12, voice.size)).firstOrNull {
                            val candidate = voice[it]
                            candidate.kind == "note" && candidate.step == event.step && candidate.octave == event.octave
                        }
                        pairs += Tie(event, next?.let(voice::get), next != null && groups[next] == groups[index] + 1)
                    }
                }
            }
        }
        fun retain(pair: Tie, valid: Boolean) {
            val to = pair.to
            pair.from.tie = valid && to != null
            if (pair.from.tie && to != null) {
                to.tieStop = true
                to.alter = pair.from.alter
            }
        }
        if (legacy) {
            // The pinned worker carries the accidental to the matching continuation.
            // Its tie head does not require independent curve corroboration.
            pairs.forEach { retain(it, true) }
            return
        }
        val layout = reading.layout
        val curves = layout.syms.filter { it.staff >= 0 && ScoreEvents.real(reading, it.i) && reading.tok[it.i]?.cls?.v == "curve" }
        fun beside(curve: Sym, note: Sym, space: Double, reach: Double): Boolean =
            maxOf(curve.box[1] - note.cy, note.cy - curve.box[3]) <= 2 * space &&
                curve.box[0] in (note.box[0] - reach * space)..(note.box[2] + 1.5 * space)

        val edges = pairs.flatMapIndexed { index, pair ->
            val to = pair.to?.symbol ?: return@flatMapIndexed emptyList()
            val from = pair.from.symbol
            val staff = layout.staves[from.staff]
            val space = staff.sp
            val across = layout.staves[to.staff].system != staff.system
            curves.mapNotNull { curve ->
                if (curve.staff != from.staff || !beside(curve, from, space, 0.5)) return@mapNotNull null
                if (across && curve.box[2] < staff.x1 - 3 * space) return@mapNotNull null
                if (!across && curve.box[2] !in (to.box[0] - 1.5 * space)..(to.box[2] + 0.5 * space)) return@mapNotNull null
                TieEdge((abs(curve.cy - from.cy) + abs(curve.box[0] - from.box[2])) / space, index, curve.i)
            }
        }.sortedWith(compareBy(TieEdge::cost, TieEdge::pair, TieEdge::curve))
        val kept = mutableSetOf<Int>()
        val used = mutableSetOf<Int>()
        for (edge in edges) {
            if (edge.pair in kept || edge.curve in used) continue
            kept += edge.pair
            used += edge.curve
        }
        for ((index, pair) in pairs.withIndex()) {
            val from = pair.from.symbol
            val to = pair.to
            val staff = layout.staves[from.staff]
            val slur = curves.any { it.i !in used && it.staff == from.staff && beside(it, from, staff.sp, 1.5) }
            val far = to != null && (layout.staves[to.symbol.staff].system != staff.system ||
                to.symbol.box[0] - from.box[2] > 6 * staff.sp)
            retain(pair, index in kept || (!far || pair.adjacent) && !slur)
        }
    }

    private fun attachNotation(
        parts: List<List<Measure>>, reading: Reading, plans: List<List<Int>>, placement: List<Map<Int, Int>>,
        recovery: NotationRecovery?, texts: List<TextBox>, image: BufferedImage?,
    ) {
        val layout = reading.layout
        val byStaff = parts.flatten().flatMap { it.staves.filterNotNull() }.flatMap { it.events }
            .filter { it.kind == "note" && !it.copied }.groupBy { it.symbol.staff }
        val curves = recovery?.admitCurves(byStaff).orEmpty()
        val notes = byStaff.mapValues { (_, events) -> events.sortedBy { it.symbol.cx } }
        val real = layout.syms.filter { it.staff >= 0 && (ScoreEvents.real(reading, it.i) || it.i in curves) }
        val slots = placement.flatMap { it.entries }.associate { it.value to it.key }
        val partAt = plans.flatMapIndexed { index, positions -> positions.map { it to index } }.toMap()
        fun part(staff: Int) = partAt[slots[staff]]
        val claimed = mutableSetOf<Int>()
        for (beam in real.filter { reading.tok[it.i]?.cls?.v == "beam" }.sortedBy { it.box[0] }) {
            val sp = layout.staves[beam.staff].sp
            val peers = listOf(beam.staff) + listOf(beam.staff - 1, beam.staff + 1).filter {
                val peer = layout.staves.getOrNull(it)
                peer != null && peer.system == layout.staves[beam.staff].system && part(it) != null && part(it) == part(beam.staff)
            }
            val under = peers.flatMap { notes[it].orEmpty() }.filter {
                val head = it.symbol
                val x = if (beam.cy < head.cy) head.box[2] else head.box[0]
                !it.chord && it.grace == "none" && head.i !in claimed && it.type in BEAM_LEVEL &&
                    x in (beam.box[0] - 0.7 * sp)..(beam.box[2] + 0.7 * sp) &&
                    abs(head.cy - beam.cy) <= (if (head.staff == beam.staff) 8.0 else 4.5) * sp
            }
            val run = under.groupBy { it.voice }.toSortedMap().values.maxByOrNull { it.size }.orEmpty().sortedBy { it.symbol.cx }
            if (run.size < 2) continue
            val levels = run.map { BEAM_LEVEL.getValue(it.type) }
            for (level in 1..levels.max()) {
                run.forEachIndexed { index, event ->
                    if (levels[index] < level) return@forEachIndexed
                    val prev = levels.getOrElse(index - 1) { 0 } >= level
                    val next = levels.getOrElse(index + 1) { 0 } >= level
                    event.beams[level] = when {
                        prev && next -> "continue"
                        next -> "begin"
                        prev -> "end"
                        level == 1 -> if (index == 0) "begin" else "end"
                        index < run.lastIndex -> "forward hook"
                        else -> "backward hook"
                    }
                }
            }
            for (event in run) {
                claimed += event.symbol.i
                if (event.stem == null) event.stem = if (beam.cy < event.symbol.cy) "up" else "down"
            }
        }
        val spanning = mutableMapOf<Int, MutableList<Pair<ScoreEvents.Event, Int>>>()
        val order = compareBy<ScoreEvents.Event> { layout.staves[it.symbol.staff].system }.thenBy { it.symbol.cx }
        for (curve in real.filter { reading.tok[it.i]?.cls?.v == "curve" }
            .sortedWith(compareBy<Sym> { it.staff }.thenBy { it.box[0] })
        ) {
            val staff = layout.staves[curve.staff]
            val sp = staff.sp
            val candidates = notes[curve.staff].orEmpty().filter { abs(it.symbol.cy - curve.cy) <= 7 * sp }
            if (candidates.isEmpty()) continue
            val near = candidates.filter { it.symbol.cx in (curve.box[0] - sp)..(curve.box[2] + sp) }
                .map { it.symbol.cy }.sorted()
            val above = near.isNotEmpty() && curve.cy < near[near.size / 2]
            val y = if (above) curve.box[3] else curve.box[1]
            fun nearest(x: Double) = candidates.minBy { abs(it.symbol.cx - x) / sp + 0.5 * abs(it.symbol.cy - y) / sp }
            val a = nearest(curve.box[0])
            if (abs(a.symbol.cx - curve.box[0]) > 2.5 * sp) continue
            var z = nearest(curve.box[2])
            if (abs(z.symbol.cx - curve.box[2]) > 2.5 * sp) {
                if (curve.box[2] < staff.x1 - 3 * sp) continue
                val peer = placement.getOrNull(staff.system + 1)?.get(slots[curve.staff]) ?: continue
                z = notes[peer]?.firstOrNull() ?: continue
            }
            if (a === z || a.tie && a.step == z.step && a.octave == z.octave) continue
            val spans = spanning.getOrPut(curve.staff) { mutableListOf() }
            val busy = spans.filter { order.compare(it.first, a) >= 0 }.map { it.second }
            val number = (1..6).firstOrNull { it !in busy } ?: 1
            spans += z to number
            a.slurs += "start" to number
            z.slurs += "stop" to number
        }
        for (symbol in real) {
            val kind = reading.tok[symbol.i]?.cls?.v
            val staff = layout.staves[symbol.staff]
            val events = notes[symbol.staff].orEmpty()
            val inside = events.filter { it.symbol.cx in (symbol.box[0] - staff.sp)..(symbol.box[2] + staff.sp) }
            when (kind) {
                "repeatMark_segno", "repeatMark_coda" -> events.minByOrNull { abs(it.symbol.cx - symbol.cx) }
                    ?.before?.add(ScoreEvents.Direction(symbol.cx, kind.substringAfter('_')))
                "arpeg" -> events.filter {
                    it.symbol.cx in (symbol.box[2] - 0.5 * staff.sp)..(symbol.box[2] + 3 * staff.sp) &&
                        it.symbol.cy in (symbol.box[1] - staff.sp)..(symbol.box[3] + staff.sp)
                }.forEach { it.arpeggiate = true }
                "octave_8", "octave_8a", "octave_8b", "octave_15a", "octave_15b" -> if (inside.isNotEmpty()) {
                    val below = kind.endsWith('b') || kind == "octave_8" && symbol.cy >= staff.mid
                    val size = if ("15" in kind) 15 else 8
                    val shift = (if (below) -1 else 1) * (if (size == 15) 2 else 1)
                    for (event in inside) event.octave += shift
                    inside.first().before += ScoreEvents.Direction(symbol.cx, "octave", if (below) "up" else "down", below, size)
                    inside.last().after += ScoreEvents.Direction(symbol.cx, "octave", "stop", below, size)
                }
                "pedal" -> if (inside.isNotEmpty()) {
                    inside.first().before += ScoreEvents.Direction(symbol.cx, "pedal", "start", true)
                    inside.last().after += ScoreEvents.Direction(symbol.cx, "pedal", "stop", true)
                }
            }
        }
        ExpressionDirections.attach(layout, notes, texts, image)
    }

    private fun columnLengths(parts: List<List<Measure>>): List<Long?> {
        val count = parts.maxOfOrNull { it.size } ?: 0
        return List(count) { index ->
            val votes = mutableMapOf<Long, Int>()
            val meters = mutableSetOf<Long>()
            for (part in parts) {
                val measure = part.getOrNull(index) ?: continue
                val first = measure.staves.firstNotNullOfOrNull { it } ?: continue
                val meter = ScoreEvents.meter(first.state.time)
                meters += meter
                val short = index == 0 && first.meterPrinted || first.right in SHORT_RIGHT
                for (bar in measure.staves.filterNotNull()) {
                    val end = bar.events.groupBy { it.voice }.values.maxOfOrNull { placeVoice(it, meter) } ?: meter
                    val length = if (short) end else maxOf(end, meter)
                    votes[length] = (votes[length] ?: 0) + 1
                }
            }
            votes.keys.maxWithOrNull(compareBy<Long> { votes.getValue(it) }.thenBy { it in meters }.thenByDescending { it })
        }
    }

    private fun placeVoice(voice: List<ScoreEvents.Event>, measureRestLength: Long): Long {
        var cursor = 0L
        var root = 0L
        var end = 0L
        for (event in voice) {
            if (!event.chord) {
                cursor += event.gapBefore
                root = cursor
                cursor += if (event.kind == "mRest") measureRestLength else event.duration
                end = maxOf(end, cursor)
            }
            event.start = root
        }
        return end
    }

    private fun chop(events: List<ScoreEvents.Event>, cut: Long): List<ScoreEvents.Event> =
        events.groupBy { it.voice }.values.flatMap { voice ->
            if (placeVoice(voice, cut) <= cut) {
                return@flatMap voice
            }
            val kept = mutableListOf<ScoreEvents.Event>()
            val dropped = mutableListOf<ScoreEvents.Event>()
            var root: ScoreEvents.Event? = null
            var shortened = false
            for (event in voice) {
                if (event.chord) {
                    val parent = root
                    if (parent == null) {
                        dropped += event
                        continue
                    }
                    if (shortened) {
                        event.type = parent.type
                        event.dots = parent.dots
                        event.duration = parent.duration
                        event.beams.clear()
                    }
                    kept += event
                    continue
                }
                root = null
                shortened = false
                if (event.start >= cut) {
                    dropped += event
                    continue
                }
                val duration = if (event.kind == "mRest") cut else event.duration
                if (event.start + duration > cut) {
                    val remaining = cut - event.start
                    val fit = if (event.kind in setOf("note", "rest") && event.tuplet in setOf("none", "other")) {
                        ScoreEvents.TYPES.firstNotNullOfOrNull { type ->
                            (0..2).firstOrNull { ScoreEvents.duration(type, it, "none") == remaining }?.let { type to it }
                        }
                    } else null
                    if (fit == null) {
                        dropped += event
                        continue
                    }
                    event.type = fit.first
                    event.dots = fit.second
                    event.duration = remaining
                    event.beams.clear()
                    shortened = true
                }
                root = event
                kept += event
            }
            var cursor = 0L
            for (event in kept) {
                if (!event.chord) {
                    event.gapBefore = event.start - cursor
                    cursor = event.start + if (event.kind == "mRest") cut else event.duration
                }
            }
            val notes = kept.filter { it.kind == "note" }
            for (event in dropped) {
                if (event.tieStop) notes.lastOrNull { it.tie && it.step == event.step && it.octave == event.octave }?.tie = false
                for ((type, number) in event.slurs) {
                    if (type != "stop" || notes.isEmpty()) continue
                    val last = notes.lastOrNull { !it.chord } ?: notes.last()
                    if (!last.slurs.remove("start" to number)) last.slurs += "stop" to number
                }
            }
            val heads = notes.filter { !it.chord && it.grace == "none" }
            for (level in heads.flatMap { it.beams.keys }.distinct().sorted()) {
                val group = mutableListOf<ScoreEvents.Event>()
                for (head in heads) {
                    when (head.beams[level]) {
                        "begin" -> { group.clear(); group += head }
                        "continue" -> {
                            if (group.isEmpty()) head.beams[level] = "begin"
                            group += head
                        }
                        "end" -> {
                            if (group.isEmpty()) head.beams.keys.removeAll { it >= level }
                            group.clear()
                        }
                    }
                }
                if (group.size > 1) group.last().beams[level] = "end"
                else group.firstOrNull()?.beams?.keys?.removeAll { it >= level }
            }
            val tuplet = mutableListOf<ScoreEvents.Event>()
            for (event in kept) {
                if (event.kind !in setOf("note", "rest") || event.chord || event.grace != "none") continue
                if (event.tupletMark == "start") {
                    tuplet.clear()
                    tuplet += event
                } else if (tuplet.firstOrNull()?.tuplet == event.tuplet) {
                    tuplet += event
                    if (event.tupletMark == "stop") tuplet.clear()
                } else {
                    tuplet.clear()
                }
            }
            if (tuplet.size > 1) tuplet.last().tupletMark = "stop" else tuplet.firstOrNull()?.tupletMark = null
            kept
        }

    private fun divisions(parts: List<List<Measure>>, lengths: List<Long?>, initial: Long = 1): Long {
        fun gcd(a: Long, b: Long): Long = if (b == 0L) a else gcd(b, a % b)
        var div = initial
        fun include(value: Long) {
            if (value != 0L) {
                val denom = ScoreEvents.QUARTER / gcd(ScoreEvents.QUARTER, value)
                div = div / gcd(div, denom) * denom
            }
        }
        lengths.filterNotNull().forEach(::include)
        for (bar in parts.flatten().flatMap { it.staves.filterNotNull() }) {
            include(ScoreEvents.meter(bar.state.time))
            for (event in bar.events) {
                include(event.duration)
                if (!event.chord) include(abs(event.gapBefore))
            }
        }
        return div
    }

    private fun emitPart(
        part: MusicXmlElement, measures: List<Measure>, staffCount: Int, lengths: List<Long?>, div: Long, layout: Layout,
        singlePart: Boolean, texts: List<TextBox>, noteId: ((Sym) -> String)?,
    ) {
        var number = 0
        var previous: ScoreEvents.State? = null
        var previousClefs = List<String?>(staffCount) { null }
        var printed = false
        val multi = staffCount > 1
        fun units(ticks: Long) = round(ticks.toDouble() * div / ScoreEvents.QUARTER).toLong()
        for ((index, measure) in measures.withIndex()) {
            val xml = part.sub("measure", null, "number" to ++number)
            val first = measure.staves.firstOrNull { it != null }
            if (first == null) {
                if (index == 0) {
                    val attributes = xml.sub("attributes")
                    attributes.sub("divisions", div)
                    if (multi) attributes.sub("staves", staffCount)
                }
                continue
            }
            val state = first.state
            val clefs = measure.staves.mapIndexed { i, bar -> bar?.state?.clef ?: previousClefs[i] }
            val restCount = if (singlePart && first.multiRest) multipleRestCount(first, layout, texts) else 1
            if (index == 0 || state.key != previous?.key || state.time != previous.time || clefs != previousClefs || first.multiRest) {
                val attributes = xml.sub("attributes")
                if (index == 0) attributes.sub("divisions", div)
                if (state.key != previous?.key) attributes.sub("key").sub("fifths", state.key)
                if (state.time != previous?.time && state.time != "other") {
                    printed = measure.staves.any { it?.meterPrinted == true }
                    val time = if (printed) attributes.sub("time") else attributes.sub("time", null, "print_object" to "no")
                    time.sub("beats", state.time.substringBefore('/'))
                    time.sub("beat-type", state.time.substringAfter('/'))
                }
                if (index == 0 && multi) attributes.sub("staves", staffCount)
                clefs.forEachIndexed { i, clef ->
                    if (clef != null && clef != previousClefs[i]) emitClef(attributes, clef, if (multi) i + 1 else null)
                }
                if (restCount > 1) attributes.sub("measure-style").sub("multiple-rest", restCount)
            }
            previous = state
            previousClefs = measure.staves.mapIndexed { i, bar -> bar?.endClef ?: clefs[i] }
            if (first.repeatStart || first.endings.isNotEmpty()) {
                val line = xml.sub("barline", null, "location" to "left")
                if (first.repeatStart) line.sub("bar-style", "heavy-light")
                first.endings.firstOrNull()?.let { line.sub("ending", null, "number" to it, "type" to "start") }
                if (first.repeatStart) line.sub("repeat", null, "direction" to "forward")
            }
            val meter = ScoreEvents.meter(state.time)
            val barEnd = lengths[index] ?: meter
            val opening = index == 0 && first.meterPrinted
            val keepShort = opening || first.right in SHORT_RIGHT
            var cursor = 0L
            var end = 0L
            measure.staves.forEachIndexed { staffIndex, bar ->
                if (bar == null) return@forEachIndexed
                val staff = (staffIndex + 1).takeIf { multi }
                val voices = bar.events.groupBy { it.voice }.toSortedMap()
                if (voices.isEmpty()) {
                    if (cursor > 0) xml.sub("backup").sub("duration", units(cursor))
                    val forward = xml.sub("forward")
                    forward.sub("duration", units(barEnd))
                    staff?.let { forward.sub("staff", it) }
                    cursor = barEnd
                }
                voices.entries.forEachIndexed { voiceIndex, (v, events) ->
                    if (cursor > 0) xml.sub("backup").sub("duration", units(cursor))
                    cursor = 0
                    val voice = v + 4 * staffIndex
                    val directions = if (voiceIndex == 0) {
                        ArrayDeque(bar.directions.sortedWith(compareBy(ScoreEvents.Direction::x, ScoreEvents.Direction::kind, ScoreEvents.Direction::value)))
                    } else ArrayDeque()
                    arrangeChordDirections(events)
                    for (event in events) {
                        while (!event.chord && directions.firstOrNull()?.let {
                                it.x <= event.symbol.cx + 0.5 * layout.staves[bar.staff].sp
                            } == true
                        ) emitDirection(xml, directions.removeFirst(), staff)
                        if (!event.chord && event.start != cursor) {
                            if (event.start > cursor) {
                                val forward = xml.sub("forward")
                                forward.sub("duration", units(event.start - cursor))
                                forward.sub("voice", voice)
                                staff?.let { forward.sub("staff", it) }
                            } else {
                                xml.sub("backup").sub("duration", units(cursor - event.start))
                            }
                            cursor = event.start
                        }
                        event.before.forEach { emitDirection(xml, it, staff) }
                        val duration = if (event.kind == "mRest") barEnd else event.duration
                        val note = emitNote(xml, event, units(duration), voice, staff, !printed)
                        if (noteId != null && event.kind == "note" && event.symbol.i >= 0 && !event.copied) {
                            note.set("id", noteId(event.symbol))
                        }
                        event.after.forEach { emitDirection(xml, it, staff) }
                        if (!event.chord) cursor += duration
                    }
                    if (voiceIndex == 0 && cursor < barEnd && !keepShort) {
                        val rest = xml.sub("note", null, "print_object" to "no")
                        rest.sub("rest")
                        rest.sub("duration", units(barEnd - cursor))
                        rest.sub("voice", voice)
                        staff?.let { rest.sub("staff", it) }
                        cursor = barEnd
                    }
                    end = maxOf(end, cursor)
                    directions.forEach { emitDirection(xml, it, staff) }
                }
            }
            if (opening && end in 1 until meter) xml.set("implicit", "yes")
            val right = first.right
            if (right != null || first.endings.isNotEmpty()) {
                val line = xml.sub("barline", null, "location" to "right")
                if (right != null) line.sub("bar-style", ScoreEvents.BAR_STYLES.getValue(right))
                first.endings.firstOrNull()?.let { line.sub("ending", null, "number" to it, "type" to "stop") }
                if (right == "barLine_repeat_end") line.sub("repeat", null, "direction" to "backward")
            }
            repeat(restCount - 1) {
                val rest = part.sub("measure", null, "number" to ++number).sub("note")
                rest.sub("rest", null, "measure" to "yes")
                rest.sub("duration", units(meter))
                rest.sub("voice", 1)
            }
        }
    }

    private fun multipleRestCount(bar: ScoreEvents.Bar, layout: Layout, texts: List<TextBox>): Int {
        val rest = bar.events.lastOrNull { it.kind == "mRest" && it.token.cls.v.substringBefore('_') == "multiRest" }
            ?.symbol ?: return 1
        val space = layout.staves[bar.staff].sp
        return texts.firstNotNullOfOrNull { text ->
            if (text.xyxy.size != 4) return@firstNotNullOfOrNull null
            val (left, top, right, bottom) = text.xyxy
            val label = text.text.trim()
            val center = (top + bottom) / 2
            if (label.matches(restNumber) && right > rest.box[0] && left < rest.box[2] &&
                center > rest.box[1] - 6 * space && center < rest.cy) label.toInt().coerceAtLeast(1)
            else null
        } ?: 1
    }

    private val restNumber = Regex("[0-9]{1,3}")

    private fun emitClef(attributes: MusicXmlElement, name: String, staff: Int?) {
        val clef = ScoreEvents.clef(name)
        val xml = if (staff == null) attributes.sub("clef") else attributes.sub("clef", null, "number" to staff)
        xml.sub("sign", clef.sign)
        clef.line?.let { xml.sub("line", it) }
        if (clef.octave != 0) xml.sub("clef-octave-change", clef.octave)
    }

    private fun arrangeChordDirections(events: List<ScoreEvents.Event>) {
        var root: ScoreEvents.Event? = null
        val members = mutableListOf<ScoreEvents.Event>()
        for (event in events + listOf(null)) {
            val head = root
            if (event != null && event.chord && head != null) {
                head.before += event.before
                event.before.clear()
                members += event
                continue
            }
            if (head != null && members.isNotEmpty()) {
                val directions = head.after + members.flatMap { it.after }
                head.after.clear()
                members.forEach { it.after.clear() }
                members.last().after += directions
                members.clear()
            }
            root = event?.takeIf { it.kind == "note" || it.kind == "rest" }
        }
    }

    private fun emitDirection(xml: MusicXmlElement, mark: ScoreEvents.Direction, staff: Int?) {
        if (mark.kind == "clef") {
            emitClef(xml.sub("attributes"), mark.value, staff)
            return
        }
        val direction = xml.sub("direction", null, "placement" to if (mark.below) "below" else "above")
        val types = direction.sub("direction-type")
        when (mark.kind) {
            "dyn" -> types.sub("dynamics").sub(mark.value)
            "wedge" -> types.sub("wedge", null, "type" to mark.value)
            "octave" -> types.sub("octave-shift", null, "type" to mark.value, "size" to mark.size)
            "pedal" -> types.sub("pedal", null, "type" to mark.value, "line" to "yes")
            "segno", "coda" -> types.sub(mark.kind)
            "words" -> types.sub("words", mark.value)
            "words_dashes" -> {
                types.sub("words", mark.value)
                direction.sub("direction-type").sub("dashes", null, "type" to "start", "number" to 1)
            }
            "dashes_stop" -> types.sub("dashes", null, "type" to "stop", "number" to 1)
        }
        staff?.let { direction.sub("staff", it) }
    }

    private fun emitNote(
        measure: MusicXmlElement, event: ScoreEvents.Event, duration: Long, voice: Int, staff: Int?, wholeRest: Boolean,
    ): MusicXmlElement {
        val note = measure.sub("note")
        when (event.grace) {
            "none" -> Unit
            "unacc" -> note.sub("grace", null, "slash" to "yes")
            else -> note.sub("grace")
        }
        if (event.chord) note.sub("chord")
        when {
            event.kind == "rest" -> note.sub("rest")
            event.kind == "mRest" -> note.sub("rest", null, "measure" to "yes")
            event.unpitched -> note.sub("unpitched").apply {
                sub("display-step", event.step)
                sub("display-octave", event.octave)
            }
            else -> note.sub("pitch").apply {
                sub("step", event.step)
                if (event.alter != 0) sub("alter", event.alter)
                sub("octave", event.octave)
            }
        }
        if (event.grace == "none") note.sub("duration", duration)
        if (event.tieStop) note.sub("tie", null, "type" to "stop")
        if (event.tie) note.sub("tie", null, "type" to "start")
        note.sub("voice", voice)
        if (event.kind != "mRest") {
            note.sub("type", if (event.type in setOf("256", "512")) "${event.type}th" else event.type)
            repeat(event.dots) { note.sub("dot") }
        } else if (wholeRest) note.sub("type", "whole")
        event.accidental?.let { note.sub("accidental", it) }
        if ('/' in event.tuplet && event.grace == "none") {
            val modification = note.sub("time-modification")
            modification.sub("actual-notes", event.tuplet.substringBefore('/'))
            modification.sub("normal-notes", event.tuplet.substringAfter('/'))
        }
        if (event.kind == "note") event.stem?.let { note.sub("stem", it) }
        staff?.let { note.sub("staff", it) }
        event.beams.forEach { (level, value) -> note.sub("beam", value, "number" to level) }
        if (event.tieStop || event.tie || event.slurs.isNotEmpty() || event.tupletMark != null ||
            event.arpeggiate || event.marks.isNotEmpty()
        ) {
            val notations = note.sub("notations")
            if (event.tieStop) notations.sub("tied", null, "type" to "stop")
            if (event.tie) notations.sub("tied", null, "type" to "start")
            event.slurs.forEach { (type, number) -> notations.sub("slur", null, "type" to type, "number" to number) }
            event.tupletMark?.let { notations.sub("tuplet", null, "type" to it) }
            if (event.arpeggiate) notations.sub("arpeggiate")
            fun marks(tag: String, names: List<String>) {
                if (names.isNotEmpty()) {
                    val container = notations.sub(tag)
                    names.forEach { container.sub(it) }
                }
            }
            marks("ornaments", event.marks.mapNotNull { ScoreEvents.ORNAMENTS[it] })
            marks("articulations", event.marks.mapNotNull { ScoreEvents.ARTICULATIONS[it] } +
                event.marks.mapNotNull { ScoreEvents.AFTER_MARKS[it] })
            marks("technical", event.marks.mapNotNull { ScoreEvents.TECHNIQUES[it] })
            if ("fermata" in event.marks) notations.sub("fermata")
        }
        return note
    }

    private val BEAM_LEVEL = mapOf("eighth" to 1, "16th" to 2, "32nd" to 3, "64th" to 4, "128th" to 5)
    private val SHORT_RIGHT = setOf("barLine_final", "barLine_repeat_end")
    private val TIMES = listOf("2/2", "3/2", "4/2", "2/4", "3/4", "4/4", "5/4", "6/4", "7/4", "3/8", "5/8",
        "6/8", "7/8", "9/8", "12/8", "1/4", "1/8", "2/8", "4/8", "8/8", "9/4", "12/16")
}
