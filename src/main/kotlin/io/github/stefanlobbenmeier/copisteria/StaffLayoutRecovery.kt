package io.github.stefanlobbenmeier.copisteria

import kotlin.math.abs
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.jsonPrimitive

@Serializable
data class StaffLayoutDecision(
    val decision: String,
    val staff: Int? = null,
    @SerialName("old_start") val oldStart: Double? = null,
    @SerialName("line_start") val lineStart: Double? = null,
    val top: Double? = null,
    val bottom: Double? = null,
    @SerialName("supporting_columns") val supportingColumns: Int? = null,
)

internal object StaffLayoutRecovery {
    fun recover(symbols: List<Sym>, base: List<Staff>, decisions: MutableList<StaffLayoutDecision>): List<Staff> {
        if (base.isEmpty()) return base
        val sorted = base.map { it.sp }.sorted()
        val spacing = (sorted[(sorted.size - 1) / 2] + sorted[sorted.size / 2]) / 2
        val recovered = base.toMutableList()
        val measures = symbols.filter {
            it.fam == "measure" && it.p >= 0.05 && it.p < 0.08 &&
                (it.box[3] - it.box[1]) / 4 in (0.75 * spacing)..(1.25 * spacing) &&
                it.box[2] - it.box[0] >= 2 * spacing &&
                base.none { staff -> abs(it.cy - staff.mid) < 5 * staff.sp }
        }
        for (staff in MeasureRows.group(measures)) {
            if (recovered.any { abs(staff.mid - it.mid) < 5 * it.sp }) continue
            val supported = mutableListOf<Double>()
            for (note in symbols) {
                if (note.fam != "note" || note.p < 0.8 || note.cx !in staff.x0..staff.x1) continue
                val position = note.attrs["staff_position"]?.jsonPrimitive?.content?.toIntOrNull() ?: continue
                val confidence = note.attrP["staff_position"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: 0.0
                if (abs(position) >= 20 || confidence < 0.9) continue
                val bar = staff.bars.map(symbols::get).minBy { maxOf(0.0, it.box[0] - note.cx, note.cx - it.box[2]) }
                val top = if (bar.synthetic) staff.y0 else bar.box[1]
                val bottom = if (bar.synthetic) staff.y1 else bar.box[3]
                val space = if (bar.synthetic) staff.sp else maxOf(1.0, (bottom - top) / 4)
                val center = (top + bottom) / 2 - position * space / 2
                if (abs(center - note.cy) <= space && supported.all { abs(note.cx - it) > space }) supported += note.cx
            }
            if (supported.size >= 3) {
                recovered += staff
                decisions += StaffLayoutDecision("recovered", top = staff.y0, bottom = staff.y1, supportingColumns = supported.size)
            }
        }
        return recovered.sortedBy(Staff::mid)
    }

    fun restoreStarts(symbols: List<Sym>, staves: List<Staff>, decisions: MutableList<StaffLayoutDecision>): List<Staff> =
        staves.mapIndexed { index, staff ->
            val start = staff.lineX0 ?: return@mapIndexed staff
            if (start - staff.x0 <= 3 * staff.sp) return@mapIndexed staff
            val content = symbols.any {
                it.fam in music && it.p >= 0.8 && it.cy in (staff.y0 - staff.sp)..(staff.y1 + staff.sp) &&
                    it.cx >= staff.x0 && it.cx < start - staff.sp
            }
            decisions += StaffLayoutDecision(if (content) "review" else "applied", index, staff.x0, start)
            if (content) staff else staff.copy(x0 = start)
        }

    private val music = setOf("note", "rest", "clef")
}
