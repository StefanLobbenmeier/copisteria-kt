package io.github.stefanlobbenmeier.copisteria

import java.nio.ByteBuffer
import java.nio.ByteOrder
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

    fun recognize(gray: ByteArray, width: Int, height: Int): Reading {
        val first = detect(gray, width, height, 2048)
        val boxSpace = first.filter { it.cls == "measure" && it.p >= .5 }
            .map { (it.box[3] - it.box[1]) / 4 }.sorted().let { if (it.isEmpty()) 0.0 else it[it.size / 2] }
        // Measure boxes are the detector's most reliable scale estimate.  The
        // first pass is retained when a page contains no detected measures.
        val inkSpace = 0.0
        val space = if (inkSpace <= 0 || boxSpace > 0 && abs(inkSpace / boxSpace - 1) > .25) boxSpace else inkSpace
        val imageSize = if (space <= 0) 2048 else ((max(width, height) * 10.6 / space / 32).roundToInt() * 32).coerceIn(640, 4096)
        val detections = if (imageSize == 2048) first else detect(gray, width, height, imageSize)
        val layout = layout(detections, width, height, space.takeIf { it > 0 } ?: 10.0)
        return Reading(layout, read(layout), emptyMap())
    }

    private fun detect(gray: ByteArray, width: Int, height: Int, imageSize: Int): List<Sym> {
        val scale = imageSize.toDouble() / max(width, height)
        val w = max(32, (width * scale).roundToInt())
        val h = max(32, (height * scale).roundToInt())
        val input = Tensor(Lanczos.prepare(ByteBuffer.wrap(gray), width, height, imageSize), longArrayOf(1, 1, ((h + 31) / 32 * 32).toLong(), ((w + 31) / 32 * 32).toLong()))
        val trunk = infer("trunk", mapOf("image" to input))
        val objTensor = trunk.getValue("obj")
        val obj = objTensor.floats()
        val oh = objTensor.shape[objTensor.shape.size - 2].toInt()
        val ow = objTensor.shape.last().toInt()
        val candidates = ArrayList<Pair<Int, Float>>()
        for (y in 0 until oh) for (x in 0 until ow) {
            val i = y * ow + x
            val value = sigmoid(obj[i])
            if (value <= .025f) continue
            var peak = true
            for (dy in -1..1) for (dx in -1..1) {
                val yy = y + dy; val xx = x + dx
                if (yy in 0 until oh && xx in 0 until ow && sigmoid(obj[yy * ow + xx]) > value) peak = false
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
            val bw = exp(r0) * stride; val bh = exp(r1) * stride
            val x = (cx[i] + r2) * stride; val y = (cy[i] + r3) * stride
            Candidate(i, cls, score, listOf((x - bw / 2) / scale, (y - bh / 2) / scale, (x + bw / 2) / scale, (y + bh / 2) / scale))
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
            Sym(index, classes[candidate.cls], mapOf(candidate.cls to candidate.score.toDouble()), round(candidate.score, 3), 1,
                candidate.box.map { round(it, 1) }, JsonObject(attrs), JsonObject(attrP), JsonObject(attrDist), -1, -1, false, candidate.row, false)
        }
    }

    private fun layout(input: List<Sym>, width: Int, height: Int, fallbackSpace: Double): Layout {
        val measures = input.filter { it.fam == "measure" && it.p >= .08 }.sortedWith(compareBy<Sym> { it.cy }.thenBy { it.cx })
        val rows = mutableListOf<MutableList<Sym>>()
        for (m in measures) {
            val row = rows.minByOrNull { abs(it.map(Sym::cy).average() - m.cy) }
            if (row != null && abs(row.map(Sym::cy).average() - m.cy) < max(fallbackSpace * 3, (m.box[3] - m.box[1]) * .7)) row += m else rows += mutableListOf(m)
        }
        if (rows.isEmpty()) rows += mutableListOf(Sym(input.size, "measure", emptyMap(), .5, 1,
            listOf(0.0, height * .45, width.toDouble(), height * .55), JsonObject(emptyMap()), JsonObject(emptyMap()), JsonObject(emptyMap()), -1, -1, true, -1, false))
        rows.forEach { it.sortBy(Sym::cx) }
        val all = input.toMutableList()
        val staves = rows.mapIndexed { staffIndex, bars ->
            val normalized = if (bars.size == 1) bars else bars
            val indices = normalized.map { bar ->
                val existing = all.indexOfFirst { it === bar }
                if (existing >= 0) existing else all.size.also { all += bar.copy(i = all.size) }
            }
            val y0 = normalized.minOf { it.box[1] }; val y1 = normalized.maxOf { it.box[3] }
            Staff(indices, max(1.0, (y1 - y0) / 4), y0, y1, normalized.minOf { it.box[0] }, normalized.maxOf { it.box[2] }, staffIndex, 0, null)
        }
        val assigned = all.mapIndexed { i, sym ->
            if (sym.fam == "measure") {
                val staff = staves.indexOfFirst { i in it.bars }
                sym.copy(i = i, staff = staff, bar = staves.getOrNull(staff)?.bars?.indexOf(i) ?: -1)
            } else {
                val staff = staves.indices.minBy { abs(staves[it].mid - sym.cy) }
                val bars = staves[staff].bars
                val bar = bars.indices.minBy { abs(all[bars[it]].cx - sym.cx) }
                sym.copy(i = i, staff = staff, bar = bar)
            }
        }
        val fixedStaves = staves.mapIndexed { i, st -> st.copy(system = i, pos = 0) }
        val systems = fixedStaves.indices.map { System(listOf(it), listOf(List(fixedStaves[it].bars.size) { b -> b })) }
        return Layout(assigned, fixedStaves, systems, fixedStaves.map(Staff::sp).average(), width.toDouble(), height.toDouble(), measures.isEmpty())
    }

    private fun read(layout: Layout): Map<Int, TokenReading> {
        val symbols = layout.syms.filter { it.staff >= 0 }
        if (symbols.isEmpty()) return emptyMap()
        val feeds = evidenceFeeds(layout, symbols)
        val output = infer("evidence", feeds)
        return symbols.mapIndexed { row, sym -> sym.i to decode(output, row, sym.cls) }.toMap()
    }

    private fun evidenceFeeds(layout: Layout, symbols: List<Sym>): Map<String, Tensor> {
        val n = symbols.size
        val fam = ShortArray(n); val ids = ShortArray(n * 3); val clsP = FloatArray(n * 3); val p = FloatArray(n)
        val geo = FloatArray(n * 13); val staffPos = ByteArray(n); val nstaves = ByteArray(n); val sys = ShortArray(n); val col = IntArray(n)
        val posV = ByteArray(n) { -99 }; val posP = FloatArray(n); val dots = FloatArray(n * 4); val voices = FloatArray(n * 4); val grace = FloatArray(n * 3); val stem = FloatArray(n * 3)
        symbols.forEachIndexed { t, s ->
            val st = layout.staves[s.staff]; val bar = layout.syms[st.bars[s.bar]]; val sp = if (bar.synthetic) st.sp else max(1.0, (bar.box[3] - bar.box[1]) / 4)
            fam[t] = familyIds.getValue(s.fam).toShort(); p[t] = if (s.synthetic) .5f else s.p.toFloat()
            s.post.entries.sortedByDescending { it.value }.take(3).forEachIndexed { k, e -> ids[t * 3 + k] = e.key.toShort(); clsP[t * 3 + k] = e.value.toFloat() }
            val x0=s.box[0]; val y0=s.box[1]; val x1=s.box[2]; val y1=s.box[3]; val bx0=bar.box[0]; val bx1=bar.box[2]
            val values = floatArrayOf(((s.cx-bx0)/sp/10).toFloat(),((s.cx-bx0)/max(1.0,bx1-bx0)).toFloat(),((st.mid-s.cy)/(sp/2)/10).toFloat(),((x1-x0)/sp/10).toFloat(),((y1-y0)/sp/10).toFloat(),((bx1-bx0)/sp/50).toFloat(),((s.cx-st.x0)/max(1.0,st.x1-st.x0)).toFloat(),0f,(if(s.bar==0)1 else 0).toFloat(),(if(s.bar==st.bars.lastIndex)1 else 0).toFloat(),(if(s.synthetic)1 else 0).toFloat(),min(s.n,4)/4f,1/64f)
            values.copyInto(geo,t*13); staffPos[t]=st.pos.toByte(); nstaves[t]=layout.systems[st.system].staves.size.toByte(); sys[t]=st.system.toShort(); col[t]=s.bar
            val position=s.attrs["staff_position"]?.jsonPrimitive?.content?.toIntOrNull(); if(position!=null&&abs(position)<22){posV[t]=position.toByte();posP[t]=s.attrP["staff_position"]?.jsonPrimitive?.float?:1f}
            dots[t*4+(s.attrs["dots"]?.jsonPrimitive?.content?.toIntOrNull()?:0).coerceIn(0,3)]=1f; voices[t*4]=1f; grace[t*3]=1f; stem[t*3]=1f
        }
        return mapOf("fam" to shorts(fam,1,n),"cls_ids" to shorts(ids,1,n,3),"cls_p" to floats(clsP,1,n,3),"p" to floats(p,1,n),"geo" to floats(geo,1,n,13),"staffpos" to bytes(staffPos,1,n),"nstaves" to bytes(nstaves,1,n),"sys" to shorts(sys,1,n),"col" to ints(col,1,n),"pos_v" to bytes(posV,1,n),"pos_p" to floats(posP,1,n),"dots_p" to floats(dots,1,n,4),"voice_p" to floats(voices,1,n,4),"grace_p" to floats(grace,1,n,3),"stem_p" to floats(stem,1,n,3),"cls_mask" to bytes(ByteArray(n),1,n),"attr_mask" to bytes(ByteArray(n),1,n),"pad" to bytes(ByteArray(n),1,n))
    }

    private fun decode(out: Map<String,Tensor>, row: Int, detectorClass: String): TokenReading {
        fun vector(name:String):FloatArray { val t=out.getValue(name); val w=t.shape.last().toInt(); return t.floats().copyOfRange(row*w,row*w+w) }
        fun scalar(name:String)=out.getValue(name).floats()[row]
        fun <T> head(name:String,vocab:List<T>):Head<T>{val z=vector(name);val i=z.indices.maxBy{z[it]};return Head(vocab[i],round(softmax(z,0,z.size)[i],4))}
        val cls=head("cls",classes); val fams=setOf(family(detectorClass),family(cls.v)); val prior=sigmoid(scalar("pri_real")); val real=sigmoid(scalar("real"))
        val dots=if(fams.any{it=="note"||it=="rest"})head("dots",listOf(0,1,2,3))else null
        val pos=if(fams.any{it=="note"||it=="rest"})head("pos",(-24..24).toList())else null
        val voice=if(fams.any{it=="note"||it=="rest"})head("voice",listOf(1,2,3,4))else null
        val tup=if(fams.any{it=="note"||it=="rest"})head("tup",listOf("none","3/2","2/3","5/4","6/4","4/3","7/4","other"))else null
        val alter: Head<JsonElement>? = if("note" in fams) head("alter",listOf<JsonElement>(JsonPrimitive("key"),JsonPrimitive(-2),JsonPrimitive(-1),JsonPrimitive(0),JsonPrimitive(1),JsonPrimitive(2))) else null
        val grace=if("note" in fams)head("grace",listOf("none","acc","unacc"))else null
        return TokenReading(Presence(round(prior,4),round(real,4),round(out["ev_real"]?.floats()?.get(row)?:0f,3)),cls,dots,pos,voice,tup,alter,grace,
            if("measure" in fams)head("key",(-7..7).map<Int,Int?>{it}+listOf(null))else null,
            if("measure" in fams)head("time",TIMES)else null,if("measure" in fams)head("clef",CLEFS)else null,
            if("measure" in fams)vector("time").let(::probabilities)else null,if("note" in fams)round(sigmoid(scalar("chord")),4)else null,if("note" in fams)round(sigmoid(scalar("tie")),4)else null)
    }

    private fun probabilities(z:FloatArray)=softmax(z,0,z.size).map{round(it,5)}
    private fun softmax(a:FloatArray,o:Int,n:Int):FloatArray{val m=(o until o+n).maxOf{a[it]};var s=0.0;val r=FloatArray(n){exp((a[o+it]-m).toDouble()).toFloat().also{s+=it}};for(i in r.indices)r[i]=(r[i]/s).toFloat();return r}
    private fun sigmoid(v:Float)=(1f/(1f+exp(-v)))
    private fun iou(a:List<Double>,b:List<Double>):Double{val w=min(a[2],b[2])-max(a[0],b[0]);val h=min(a[3],b[3])-max(a[1],b[1]);if(w<=0||h<=0)return 0.0;val x=w*h;return x/((a[2]-a[0])*(a[3]-a[1])+(b[2]-b[0])*(b[3]-b[1])-x)}
    private fun round(v:Number,n:Int):Double{val p=10.0.pow(n);return kotlin.math.round(v.toDouble()*p)/p}
    private fun family(cls:String)=cls.substringBefore('_')

    companion object {
        private val TIMES:List<String?> = listOf("2/2","3/2","4/2","2/4","3/4","4/4","5/4","6/4","7/4","3/8","5/8","6/8","7/8","9/8","12/8","1/4","1/8","2/8","4/8","8/8","9/4","12/16","other",null)
        private val CLEFS:List<String?> = listOf("G2","F4","C3","C4","C1","C2","C5","G1","F3","F5","G2_8b","G2_8a","G2_15b","G2_15a","F4_8b","F4_8a","F4_15b","F4_15a","perc","other",null)
    }
}

private fun bytes(a:ByteArray,vararg shape:Int)=Tensor(direct(a.size).put(a).flip(),shape.map(Int::toLong).toLongArray())
private fun shorts(a:ShortArray,vararg shape:Int)=Tensor(direct(a.size*2).also{it.asShortBuffer().put(a)},shape.map(Int::toLong).toLongArray())
private fun ints(a:IntArray,vararg shape:Int)=Tensor(direct(a.size*4).also{it.asIntBuffer().put(a)},shape.map(Int::toLong).toLongArray())
private fun longs(a:LongArray,vararg shape:Int)=Tensor(direct(a.size*8).also{it.asLongBuffer().put(a)},shape.map(Int::toLong).toLongArray())
private fun floats(a:FloatArray,vararg shape:Int)=Tensor(direct(a.size*4).also{it.asFloatBuffer().put(a)},shape.map(Int::toLong).toLongArray())

/** Deliberately small, standards-compliant writer; recognition remains available without XML. */
internal object MusicXmlWriter {
    fun write(reading:Reading):String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<score-partwise version=\"4.0\"><part-list><score-part id=\"P1\"><part-name>Music</part-name></score-part></part-list><part id=\"P1\">")
        val count=max(1,reading.layout.staves.maxOfOrNull{it.bars.size}?:1)
        for(i in 1..count) append("<measure number=\"").append(i).append("\">").apply{if(i==1)append("<attributes><divisions>1</divisions><key><fifths>0</fifths></key><time><beats>4</beats><beat-type>4</beat-type></time><clef><sign>G</sign><line>2</line></clef></attributes>")}.append("</measure>")
        append("</part></score-partwise>\n")
    }
}
