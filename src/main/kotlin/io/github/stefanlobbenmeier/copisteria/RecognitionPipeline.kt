package io.github.stefanlobbenmeier.copisteria

import java.math.BigDecimal
import java.math.RoundingMode
import java.nio.ByteBuffer
import kotlin.math.*
import kotlinx.serialization.json.*

/** Pure Kotlin implementation of the detector decoding and reading stages. */
internal class RecognitionPipeline(
    private val metadata: JsonObject,
    detector: Detector,
    private val infer: (String, Map<String, Tensor>) -> Map<String, Tensor>,
) {
    private val detectorMeta = metadata.getValue("detectors").jsonObject.getValue(detector.upstreamName).jsonObject
    private val classes = metadata.getValue("classes").jsonArray.map(JsonElement::jsonPrimitive).map(JsonPrimitive::content)
    private val classIds = classes.withIndex().associate { it.value to it.index }
    private val families = classes.map(::family).distinct().sorted()
    private val familyIds = families.withIndex().associate { it.value to it.index }

    data class Result(
        val reading: Reading, val detections: List<Detection>, val detectorImageSize: Int,
        val staffLayoutDecisions: List<StaffLayoutDecision>,
    )
    private data class Detected(val symbol: Sym, val evidence: Detection)

    fun recognize(gray: ByteArray, width: Int, height: Int, correctStaffLayout: Boolean): Result {
        val first = detect(gray, width, height, 2048)
        val boxSpace = first.map { it.symbol }.filter { it.cls == "measure" && it.p >= .5 }
            .map { (it.box[3] - it.box[1]) / 4 }.sorted().let { if (it.isEmpty()) 0.0 else it[it.size / 2] }
        val inkSpace = StaffFinder.spacing(gray, width, height)
        val space = if (inkSpace <= 0 || boxSpace > 0 && abs(inkSpace / boxSpace - 1) > .25) boxSpace else inkSpace
        val imageSize = if (space <= 0) 2048 else (round(max(width, height) * 10.6 / space / 32).toInt() * 32).coerceIn(640, 4096)
        val detections = if (imageSize == 2048) first else detect(gray, width, height, imageSize)
        val page = PageInk(width, height, gray)
        val symbols = merge(detections.map { it.symbol })
        val decisions = if (correctStaffLayout) mutableListOf<StaffLayoutDecision>() else null
        fun readPage(cuts: Map<Int, List<Double>>): Reading {
            decisions?.clear()
            val layout = layout(symbols, page, cuts, decisions)
            return Reading(layout, read(layout).toSortedMap(), emptyMap())
        }
        val firstReading = readPage(emptyMap())
        val cuts = BarRevision.cuts(firstReading, page)
        val reading = if (cuts.isEmpty()) firstReading else readPage(cuts)
        return Result(reading, detections.map { it.evidence }, imageSize, decisions.orEmpty())
    }

    private fun detect(gray: ByteArray, width: Int, height: Int, imageSize: Int): List<Detected> {
        val scale = imageSize.toDouble() / max(width, height)
        val w = max(32, round(width * scale).toInt())
        val h = max(32, round(height * scale).toInt())
        val input = Tensor(Lanczos.prepare(ByteBuffer.wrap(gray), width, height, imageSize), longArrayOf(1, 1, ((h + 31) / 32 * 32).toLong(), ((w + 31) / 32 * 32).toLong()))
        val trunk = infer("trunk", mapOf("image" to input))
        val objTensor = trunk.getValue("obj")
        val obj = objTensor.floats().apply {
            for (i in indices) this[i] = sigmoid(this[i]).toFloat()
        }
        val oh = objTensor.shape[objTensor.shape.size - 2].toInt()
        val ow = objTensor.shape.last().toInt()
        val candidates = ArrayList<Pair<Int, Float>>()
        for (y in 0 until oh) for (x in 0 until ow) {
            val i = y * ow + x
            val value = obj[i]
            if (value <= .025f) continue
            var peak = true
            for (dy in -1..1) for (dx in -1..1) {
                val yy = y + dy; val xx = x + dx
                if (yy in 0 until oh && xx in 0 until ow && obj[yy * ow + xx] > value) peak = false
            }
            if (peak) candidates += i to value
        }
        val found = candidates.sortedWith(compareByDescending<Pair<Int, Float>> { it.second }.thenBy { it.first })
            .take(detectorMeta.getValue("kInfer").jsonPrimitive.int)
        if (found.isEmpty()) return emptyList()
        val cy = LongArray(found.size) { found[it].first / ow.toLong() }
        val cx = LongArray(found.size) { found[it].first % ow.toLong() }
        val verifier = infer("verifier", mapOf(
            "f" to trunk.getValue("f"), "reg" to trunk.getValue("reg"),
            "cy" to longs(cy, 1, cy.size), "cx" to longs(cx, 1, cx.size),
        ))
        val clsLogits = verifier.getValue("cls").floats()
        val refine = verifier.getValue("refine").floats()
        val regression = verifier.getValue("r").floats()
        val attr = verifier.getValue("attr").floats()
        val attrWidth = verifier.getValue("attr").shape.last().toInt()
        val stride = detectorMeta.getValue("stride").jsonPrimitive.float
        data class Candidate(val row: Int, val cls: Int, val score: Float, val box: List<Double>)
        val decoded = found.indices.mapNotNull { i ->
            val probabilities = softmax(clsLogits, i * (classes.size + 1), classes.size + 1)
            val cls = (0 until classes.size).maxBy { probabilities[it] }
            val score = found[i].second * probabilities[cls]
            if (score <= .05f) return@mapNotNull null
            val r0 = regression[i * 4] + refine[i * 4 + 2]
            val r1 = regression[i * 4 + 1] + refine[i * 4 + 3]
            val r2 = regression[i * 4 + 2] + refine[i * 4]
            val r3 = regression[i * 4 + 3] + refine[i * 4 + 1]
            val bw = (exp(r0.toDouble()) * stride).toFloat().toDouble()
            val bh = (exp(r1.toDouble()) * stride).toFloat().toDouble()
            val x = ((cx[i] + r2.toDouble()) * stride).toFloat().toDouble()
            val y = ((cy[i] + r3.toDouble()) * stride).toFloat().toDouble()
            val box = listOf(x - bw / 2, y - bh / 2, x + bw / 2, y + bh / 2)
            Candidate(i, cls, score, box.map { it.toFloat() / scale })
        }
        val keep = mutableListOf<Candidate>()
        for (candidate in decoded.sortedByDescending { it.score }) {
            if (keep.none { it.cls == candidate.cls && iou(it.box, candidate.box) > .7 }) keep += candidate
        }
        val attrPrefixes = metadata["attrClassPrefixes"]?.jsonArray?.map { it.jsonPrimitive.content }?.toSet().orEmpty()
        val attrSpecs = metadata["attrs"]?.jsonArray.orEmpty().map { it.jsonObject }
        return keep.mapIndexed { index, candidate ->
            val attrs = mutableMapOf<String, JsonElement>(); val attrP = mutableMapOf<String, JsonElement>(); val attrDist = mutableMapOf<String, JsonElement>()
            if (family(classes[candidate.cls]) in attrPrefixes) for (spec in attrSpecs) {
                val name = spec.getValue("name").jsonPrimitive.content
                val offset = spec.getValue("offset").jsonPrimitive.int
                val size = spec.getValue("size").jsonPrimitive.int
                val vocab = spec.getValue("vocab").jsonArray
                val p = softmax(attr, candidate.row * attrWidth + offset, size)
                val best = p.indices.maxBy { p[it] }
                attrs[name] = vocab[best]
                attrP[name] = JsonPrimitive(round(p[best], 4))
                if (vocab.size <= 12) attrDist[name] = JsonObject(p.indices.filter { p[it] >= .005 }.associate { vocab[it].jsonPrimitive.content to JsonPrimitive(round(p[it], 4)) })
            }
            val cls = classes[candidate.cls]
            val confidence = round(candidate.score, 3)
            val bounds = candidate.box.map { round(it, 1) }
            val (left, top, right, bottom) = candidate.box
            val attributes = JsonObject(attrs)
            val scores = JsonObject(attrP)
            val distributions = JsonObject(attrDist)
            val symbol = Sym(index, cls, emptyMap(), confidence, 1, bounds, attributes, scores, distributions,
                -1, -1, false, index, false)
            val detection = Detection(cls, confidence, bounds, listOf(left, top, right - left, bottom - top),
                attributes.takeIf { it.isNotEmpty() }, scores.takeIf { it.isNotEmpty() }, distributions.takeIf { it.isNotEmpty() })
            Detected(symbol, detection)
        }
    }

    private fun merge(detections: List<Sym>): List<Sym> {
        val groups = mutableListOf<MutableList<Sym>>()
        for (detection in detections.sortedByDescending { it.p }) {
            val matching = groups.firstOrNull {
                val head = it.first()
                head.fam == detection.fam && iou(head.box, detection.box) >= 0.5
            }
            if (matching == null) groups += mutableListOf(detection) else matching += detection
        }
        return groups.mapIndexed { index, group ->
            val mass = linkedMapOf<Int, Double>()
            var miss = 1.0
            for (detection in group) {
                val id = classIds.getValue(detection.cls)
                mass[id] = (mass[id] ?: 0.0) + detection.p
                miss *= 1 - minOf(detection.p, 0.999)
            }
            val total = mass.values.sum()
            val bestClass = mass.maxBy { it.value }.key
            group.first().copy(i = index, cls = classes[bestClass], post = mass.mapValues { it.value / total },
                p = 1 - miss, n = group.size)
        }
    }

    private fun layout(
        input: List<Sym>, page: PageInk, cuts: Map<Int, List<Double>>, decisions: MutableList<StaffLayoutDecision>?,
    ): Layout {
        val width = page.width
        val height = page.height
        val all = input.toMutableList()
        val inkStaves = InkStaves.find(page, all)
        val ink = inkStaves.isNotEmpty()
        val measureClass = classIds.getValue("measure")
        val initial = inkStaves.ifEmpty {
            val detected = MeasureRows.find(all)
            val boxes = decisions?.let { StaffLayoutRecovery.recover(all, detected, it) } ?: detected
            if (boxes.isEmpty()) boxes else BoxMeasures.snap(all, BoxMeasures.fill(all, boxes, assign(all, boxes), measureClass))
        }
        val staves = decisions?.let { StaffLayoutRecovery.restoreStarts(all, initial, it) } ?: initial
        if (staves.isEmpty()) return Layout(all, emptyList(), emptyList(), 10.0, width.toDouble(), height.toDouble(), false)
        val weights = metadata["links"]?.jsonObject?.get("w")?.jsonArray?.map { it.jsonPrimitive.double }
        val fixedStaves = staves.toMutableList()
        val uncertain = decisions.orEmpty().filter { it.decision == "review" }.mapNotNull { it.staff }.toSet()
        val systems = StaffLinks.groups(all, staves, weights, page, localStarts = decisions != null, uncertain = uncertain).mapIndexed { index, members ->
            if (ink || members.size > 1) {
                val group = members.map(staves::get)
                val segmented = if (ink) {
                    InkMeasures.segment(all, group, page, measureClass, cuts[members.first()].orEmpty())
                } else {
                    BoxMeasures.join(all, group, page, measureClass)
                }
                segmented.forEachIndexed { pos, staff -> fixedStaves[members[pos]] = staff.copy(system = index, pos = pos) }
                return@mapIndexed System(members, segmented.map { it.bars.indices.toList() })
            }
            val reference = members.maxWith(
                compareBy<Int> { staff -> staves[staff].bars.count { !all[it].synthetic } }
                    .thenByDescending { staff -> staves[staff].bars.count { all[it].synthetic } },
            )
            val referenceBars = staves[reference].bars.map { all[it].box }
            val columns = members.mapIndexed { position, staff ->
                fixedStaves[staff] = staves[staff].copy(system = index, pos = position)
                staves[staff].bars.map { bar ->
                    val box = all[bar].box
                    referenceBars.indices.maxBy { column ->
                        val target = referenceBars[column]
                        minOf(box[2], target[2]) - maxOf(box[0], target[0])
                    }
                }
            }
            System(members, columns)
        }
        val spacing = fixedStaves.map(Staff::sp).sorted()[fixedStaves.size / 2]
        return Layout(assign(all, fixedStaves), fixedStaves, systems, spacing, width.toDouble(), height.toDouble(), ink)
    }

    private fun assign(symbols: List<Sym>, staves: List<Staff>): List<Sym> {
        val left = staves.minOf(Staff::x0)
        val right = staves.maxOf(Staff::x1)
        val barLocations = buildMap {
            staves.forEachIndexed { staff, value ->
                value.bars.forEachIndexed { bar, symbol -> put(symbol, staff to bar) }
            }
        }
        return symbols.map { symbol ->
            val location = barLocations[symbol.i]
            if (location != null) return@map symbol.copy(staff = location.first, bar = location.second)
            if (symbol.fam == "measure") return@map symbol
            val x = if (symbol.cls == "barLine_repeat_start") symbol.box[2] else symbol.cx
            val position = if (symbol.fam == "note") {
                symbol.attrs["staff_position"]?.jsonPrimitive?.content?.trim()?.toIntOrNull()?.takeIf {
                    it in -19..19 && (symbol.attrP["staff_position"]?.jsonPrimitive?.double ?: 1.0) >= 0.5
                }
            } else null
            var nearestStaff = -1
            var nearestBar = -1
            var distance = Double.POSITIVE_INFINITY
            staves.forEachIndexed { staffIndex, staff ->
                if (x !in (left - 4 * staff.sp)..(right + 4 * staff.sp)) return@forEachIndexed
                val barIndex = staff.bars.indices.minBy { bar ->
                    val box = symbols[staff.bars[bar]].box
                    maxOf(0.0, box[0] - x, x - box[2])
                }
                val bar = symbols[staff.bars[barIndex]]
                val top = if (bar.synthetic) staff.y0 else bar.box[1]
                val bottom = if (bar.synthetic) staff.y1 else bar.box[3]
                val space = if (bar.synthetic) staff.sp else maxOf(1.0, (bottom - top) / 4)
                val outside = maxOf(0.0, top - symbol.cy, symbol.cy - bottom) / space
                val cost = if (position == null) outside else {
                    val implied = ((top + bottom) / 2 - symbol.cy) / (space / 2)
                    val difference = abs(implied - position) / 2
                    if (outside > 0) minOf(outside + 1, difference) else difference
                }
                if (cost < distance) {
                    nearestStaff = staffIndex
                    nearestBar = barIndex
                    distance = cost
                }
            }
            if (distance <= 10) symbol.copy(staff = nearestStaff, bar = nearestBar) else symbol
        }
    }

    private fun read(layout: Layout): Map<Int, TokenReading> {
        val symbols = layout.syms.filter { it.staff >= 0 }.sortedWith(
            compareBy<Sym> { layout.staves[it.staff].system }
                .thenBy { layout.staves[it.staff].pos }
                .thenBy { it.bar }.thenBy { it.fam != "measure" }
                .thenBy { it.cx }.thenBy { it.cy },
        )
        val maxTokens = metadata.getValue("maxTokens").jsonPrimitive.int
        val barCounts = symbols.groupingBy { it.staff to it.bar }.eachCount()
        var offset = 0
        val systemOffsets = layout.systems.map { system ->
            val start = offset
            offset += 1 + (system.columns.flatten().maxOrNull() ?: 0)
            start
        }
        fun systemOf(symbol: Sym) = layout.staves[symbol.staff].system
        return buildMap {
            for (system in layout.systems.indices) {
                var first = maxOf(0, system - 1)
                var window = symbols.filter { systemOf(it) in first..system + 1 }
                if (window.size > maxTokens) {
                    first = system
                    window = window.filter { systemOf(it) == system }
                }
                for (chunk in window.chunked(maxTokens)) {
                    val output = infer("evidence", evidenceFeeds(layout, chunk, first, barCounts, systemOffsets))
                        .mapValues { (_, tensor) -> EvidenceOutput(tensor.floats(), tensor.shape.last().toInt()) }
                    chunk.forEachIndexed { row, symbol ->
                        if (systemOf(symbol) == system) put(symbol.i, decode(output, row, symbol.cls))
                    }
                }
            }
        }
    }

    private fun evidenceFeeds(
        layout: Layout,
        symbols: List<Sym>,
        firstSystem: Int,
        barCounts: Map<Pair<Int, Int>, Int>,
        systemOffsets: List<Int>,
    ): Map<String, Tensor> {
        val n = symbols.size
        val fam = ShortArray(n)
        val ids = ShortArray(n * 3)
        val clsP = FloatArray(n * 3)
        val p = FloatArray(n)
        val geo = FloatArray(n * 13)
        val staffPos = ByteArray(n)
        val nstaves = ByteArray(n)
        val sys = ShortArray(n)
        val col = IntArray(n)
        val posV = ByteArray(n) { -99 }
        val posP = FloatArray(n)
        val dots = FloatArray(n * 4)
        val voices = FloatArray(n * 4)
        val grace = FloatArray(n * 3)
        val stem = FloatArray(n * 3)
        val bounds = layout.systems.map { system ->
            val staves = system.staves.map(layout.staves::get)
            listOf(staves.minOf { it.x0 }, staves.minOf { it.y0 },
                staves.maxOf { it.x1 }, staves.maxOf { it.y1 })
        }
        symbols.forEachIndexed { row, symbol ->
            val staff = layout.staves[symbol.staff]
            val bar = layout.syms[staff.bars[symbol.bar]]
            val (barLeft, barTop, barRight, barBottom) = bar.box
            val space = if (bar.synthetic) staff.sp else maxOf(1.0, (barBottom - barTop) / 4)
            val middle = if (bar.synthetic) staff.mid else (barTop + barBottom) / 2
            fam[row] = familyIds.getValue(symbol.fam).toShort()
            p[row] = if (symbol.synthetic) 0.5f else symbol.p.toFloat()
            symbol.post.entries.sortedByDescending { it.value }.take(3).forEachIndexed { slot, entry ->
                ids[row * 3 + slot] = entry.key.toShort()
                clsP[row * 3 + slot] = entry.value.toFloat()
            }
            val (left, top, right, bottom) = symbol.box
            val (systemLeft, systemTop, systemRight, systemBottom) = bounds[staff.system]
            val features = doubleArrayOf(
                (symbol.cx - barLeft) / space / 10,
                (symbol.cx - barLeft) / maxOf(1.0, barRight - barLeft),
                (middle - symbol.cy) / (space / 2) / 10,
                (right - left) / space / 10, (bottom - top) / space / 10,
                (barRight - barLeft) / space / 50,
                (symbol.cx - systemLeft) / maxOf(1.0, systemRight - systemLeft),
                if (systemBottom > systemTop) (symbol.cy - systemTop) / maxOf(1.0, systemBottom - systemTop) else 0.0,
                if (symbol.bar == 0) 1.0 else 0.0,
                if (symbol.bar == staff.bars.lastIndex) 1.0 else 0.0,
                if (symbol.synthetic) 1.0 else 0.0,
                minOf(symbol.n, 4) / 4.0,
                minOf(barCounts.getValue(symbol.staff to symbol.bar), 64) / 64.0,
            )
            features.forEachIndexed { i, value -> geo[row * 13 + i] = value.toFloat() }
            staffPos[row] = minOf(staff.pos, 15).toByte()
            nstaves[row] = minOf(layout.systems[staff.system].staves.size, 16).toByte()
            sys[row] = (staff.system - firstSystem).toShort()
            col[row] = systemOffsets[staff.system] + layout.column(symbol.staff, symbol.bar)
            if (symbol.fam == "note" || symbol.fam == "rest") {
                val position = symbol.attrs["staff_position"]?.jsonPrimitive?.content?.trim()?.toIntOrNull()
                if (position != null && position in -21..21) {
                    posV[row] = position.toByte()
                    posP[row] = symbol.attrP["staff_position"]?.jsonPrimitive?.float ?: 1f
                }
                distribution(symbol, "dots", "<na>", DOTS_FOLD, 4).copyInto(dots, row * 4)
                distribution(symbol, "voice_slot", "1", VOICE_FOLD, 4).copyInto(voices, row * 4)
                distribution(symbol, "grace", "<na>", GRACE_FOLD, 3).copyInto(grace, row * 3)
                distribution(symbol, "stem_dir", "<na>", STEM_FOLD, 3).copyInto(stem, row * 3)
            }
        }
        val firstColumn = col.min()
        for (i in col.indices) col[i] -= firstColumn
        return mapOf(
            "fam" to shorts(fam, 1, n), "cls_ids" to shorts(ids, 1, n, 3),
            "cls_p" to floats(clsP, 1, n, 3), "p" to floats(p, 1, n), "geo" to floats(geo, 1, n, 13),
            "staffpos" to bytes(staffPos, 1, n), "nstaves" to bytes(nstaves, 1, n),
            "sys" to shorts(sys, 1, n), "col" to ints(col, 1, n),
            "pos_v" to bytes(posV, 1, n), "pos_p" to floats(posP, 1, n),
            "dots_p" to floats(dots, 1, n, 4), "voice_p" to floats(voices, 1, n, 4),
            "grace_p" to floats(grace, 1, n, 3), "stem_p" to floats(stem, 1, n, 3),
            "cls_mask" to bytes(ByteArray(n), 1, n), "attr_mask" to bytes(ByteArray(n), 1, n),
            "pad" to bytes(ByteArray(n), 1, n),
        )
    }

    private fun distribution(symbol: Sym, name: String, fallback: String, fold: Map<String, Int>, width: Int): FloatArray {
        val raw = symbol.attrDist[name]?.jsonObject?.takeIf { it.isNotEmpty() }
        val probabilities = raw?.mapValues { it.value.jsonPrimitive.double }
            ?: mapOf((symbol.attrs[name]?.jsonPrimitive?.contentOrNull?.ifEmpty { fallback } ?: fallback) to 1.0)
        val values = DoubleArray(width)
        for ((key, value) in probabilities) fold[key]?.let { values[it] += value }
        val sum = values.sum()
        return FloatArray(width) { if (sum > 0) (values[it] / sum).toFloat() else 0f }
    }

    private data class EvidenceOutput(val values: FloatArray, val width: Int) {
        fun row(index: Int) = values.copyOfRange(index * width, (index + 1) * width)
    }

    private fun decode(output: Map<String, EvidenceOutput>, row: Int, detectorClass: String): TokenReading {
        fun vector(name: String) = output.getValue(name).row(row)
        fun scalar(name: String) = output.getValue(name).values[row]
        fun best(values: FloatArray) = values.indices.maxBy { values[it] }
        fun <T> head(name: String, vocabulary: List<T>): Head<T> {
            val logits = vector(name)
            val index = best(logits)
            val probability = round(probabilities(logits)[index], 4)
            val prior = if (name in PRIOR_HEADS) vector("pri_$name").takeIf { values -> values.any { it != 0f } } else null
            if (prior == null) return Head(vocabulary[index], probability)
            val previous = best(prior)
            val evidence = vector("ev_$name")
            return Head(vocabulary[index], probability, vocabulary[previous],
                round(evidence[index].toDouble() - evidence[previous], 3))
        }
        val cls = head("cls", classes)
        val families = setOf(family(detectorClass), family(cls.v))
        val note = "note" in families
        val rhythmic = note || "rest" in families
        val measure = "measure" in families
        val trained = rhythmic && metadata["evidence"]?.jsonObject?.get("onsetTrained")?.jsonPrimitive?.booleanOrNull == true
        val beat = if (trained) vector("onset_beat") else null
        val fraction = if (trained) vector("onset_frac") else null
        val beatP = beat?.let(::probabilities)
        val fracP = fraction?.let(::probabilities)
        fun rounded(values: DoubleArray) = values.map { round(it, 5) }
        return TokenReading(
            real = Presence(round(sigmoid(scalar("pri_real")), 4), round(sigmoid(scalar("real")), 4), round(scalar("ev_real"), 3)),
            cls = cls,
            dots = if (rhythmic) head("dots", (0..3).toList()) else null,
            pos = if (rhythmic) head("pos", (-24..24).toList()) else null,
            voice = if (rhythmic) head("voice", (1..4).toList()) else null,
            tup = if (rhythmic) head("tup", TUPLETS) else null,
            alter = if (note) head("alter", ALTERS) else null,
            grace = if (note) head("grace", listOf("none", "acc", "unacc")) else null,
            key = if (measure) head("key", KEYS) else null,
            time = if (measure) head("time", TIMES) else null,
            clef = if (measure) head("clef", CLEFS) else null,
            timeP = if (measure) rounded(probabilities(vector("time"))) else null,
            chord = if (note) round(sigmoid(scalar("chord")), 4) else null,
            tie = if (note) round(sigmoid(scalar("tie")), 4) else null,
            onset = if (beat != null && fraction != null) round(best(beat) + best(fraction).toDouble() / fraction.size, 4) else null,
            onsetP = if (beatP != null && fracP != null) round(beatP.max() * fracP.max(), 4) else null,
            onsetBeatP = beatP?.let(::rounded),
            onsetFracP = fracP?.let(::rounded),
            tupP = if (trained) rounded(probabilities(vector("tup"))) else null,
        )
    }

    private fun probabilities(logits: FloatArray): DoubleArray {
        val maximum = logits.max().toDouble()
        val values = DoubleArray(logits.size) { exp(logits[it] - maximum) }
        val sum = values.sum()
        return DoubleArray(values.size) { values[it] / sum }
    }
    private fun softmax(logits: FloatArray, offset: Int, size: Int): FloatArray {
        val maximum = (offset until offset + size).maxOf { logits[it] }.toDouble()
        val result = FloatArray(size) { exp(logits[offset + it] - maximum).toFloat() }
        val sum = result.sumOf { it.toDouble() }
        for (i in result.indices) result[i] = (result[i] / sum).toFloat()
        return result
    }
    private fun sigmoid(v: Float) = 1 / (1 + exp(-v.toDouble()))
    private fun iou(a:List<Double>,b:List<Double>):Double{val w=min(a[2],b[2])-max(a[0],b[0]);val h=min(a[3],b[3])-max(a[1],b[1]);if(w<=0||h<=0)return 0.0;val x=w*h;return x/((a[2]-a[0])*(a[3]-a[1])+(b[2]-b[0])*(b[3]-b[1])-x)}
    private fun family(cls:String)=cls.substringBefore('_')

    companion object {
        fun round(value: Number, digits: Int): Double {
            val number = value.toDouble()
            // Python rounds the binary input to the nearest decimal, with exact ties to even.
            val rounded = BigDecimal(number).setScale(digits, RoundingMode.HALF_EVEN).toDouble()
            return Math.copySign(rounded, number)
        }

        private val PRIOR_HEADS = setOf("cls", "dots", "pos", "voice", "grace")
        private val DOTS_FOLD = mapOf("<na>" to 0, "1" to 1, "2" to 2, "3" to 3, "4" to 3)
        private val VOICE_FOLD = (1..8).associate { it.toString() to minOf(4, it) - 1 }
        private val GRACE_FOLD = mapOf("<na>" to 0, "acc" to 1, "unacc" to 2)
        private val STEM_FOLD = mapOf("down" to 0, "up" to 1, "both" to 2)
        private val TUPLETS = listOf("none", "3/2", "2/3", "5/4", "6/4", "4/3", "7/4", "other")
        private val ALTERS: List<JsonElement> = listOf(JsonPrimitive("key")) + (-2..2).map(::JsonPrimitive)
        private val KEYS: List<Int?> = (-7..7).toList() + listOf(null)
        private val TIMES:List<String?> = listOf("2/2","3/2","4/2","2/4","3/4","4/4","5/4","6/4","7/4","3/8","5/8","6/8","7/8","9/8","12/8","1/4","1/8","2/8","4/8","8/8","9/4","12/16","other",null)
        private val CLEFS:List<String?> = listOf("G2","F4","C3","C4","C1","C2","C5","G1","F3","F5","G2_8b","G2_8a","G2_15b","G2_15a","F4_8b","F4_8a","F4_15b","F4_15a","perc","other",null)
    }
}

private fun bytes(a:ByteArray,vararg shape:Int)=Tensor(direct(a.size).put(a).flip(),shape.map(Int::toLong).toLongArray())
private fun shorts(a:ShortArray,vararg shape:Int)=Tensor(direct(a.size*2).also{it.asShortBuffer().put(a)},shape.map(Int::toLong).toLongArray())
private fun ints(a:IntArray,vararg shape:Int)=Tensor(direct(a.size*4).also{it.asIntBuffer().put(a)},shape.map(Int::toLong).toLongArray())
private fun longs(a:LongArray,vararg shape:Int)=Tensor(direct(a.size*8).also{it.asLongBuffer().put(a)},shape.map(Int::toLong).toLongArray())
private fun floats(a:FloatArray,vararg shape:Int)=Tensor(direct(a.size*4).also{it.asFloatBuffer().put(a)},shape.map(Int::toLong).toLongArray())
