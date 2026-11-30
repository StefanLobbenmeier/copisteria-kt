package io.github.stefanlobbenmeier.copisteria

import kotlin.math.ln

// Joint onset and tuplet decoding adapted from Copisteria and MusicOCR. See NOTICE.
internal object ScoreRhythm {
    const val GRID = ScoreEvents.QUARTER / 48
    private const val STATES = 16 * 48
    private val gap = ln(0.02)
    private val sameOnset = ln(0.05)
    private val pastBar = ln(0.01)
    private val tuplets = listOf("none", "3/2", "2/3", "5/4", "6/4", "4/3", "7/4", "other")
    private data class Transition(val source: Int, val tuplet: String)

    fun decode(order: List<ScoreEvents.Event>, strict: Boolean, meter: Long): Double? {
        val events = order.filter {
            !it.chord && it.grace == "none" && (it.kind == "note" || it.kind == "rest") &&
                it.token.onsetBeatP != null && it.token.onsetFracP != null
        }
        if (events.isEmpty()) return null
        val end = (meter / GRID).toInt()
        fun emissions(event: ScoreEvents.Event): DoubleArray {
            val beat = event.token.onsetBeatP.orEmpty().map { ln(it.coerceIn(1e-6, 1.0)) }
            val fraction = event.token.onsetFracP.orEmpty().map { ln(it.coerceIn(1e-6, 1.0)) }
            val result = DoubleArray(STATES)
            for (b in beat.indices) for (f in fraction.indices) {
                val index = b * fraction.size + f
                if (index < STATES) result[index] = beat[b] + fraction[f]
            }
            for (k in end until STATES) result[k] += pastBar
            return result
        }
        val last = events.last()
        val duration = gridDuration(last, last.tuplet)
        fun over(k: Int) = if (duration != null && k + duration > end) pastBar else 0.0
        fun short(k: Int) = if (duration != null && k + duration < end) gap else 0.0
        var scores = emissions(events.first())
        if (events.size == 1) return scores.indices.maxOf { scores[it] + over(it) + short(it) }
        val history = mutableListOf<Array<Transition?>>()
        for (i in 1 until events.size) {
            val previous = events[i - 1]
            val prefix = IntArray(STATES)
            for (k in 1 until STATES) prefix[k] = if (scores[k] >= scores[prefix[k - 1]]) k else prefix[k - 1]
            val suffix = IntArray(STATES)
            suffix[STATES - 1] = STATES - 1
            for (k in STATES - 2 downTo 0) suffix[k] = if (scores[k] >= scores[suffix[k + 1]]) k else suffix[k + 1]
            val best = DoubleArray(STATES) { -1e18 }
            val back = arrayOfNulls<Transition>(STATES)
            for (tuplet in listOf("none", "3/2", previous.tuplet).distinct()) {
                val step = gridDuration(previous, tuplet) ?: continue
                if (step <= 0 || step >= STATES) continue
                val distribution = previous.token.tupP
                val probability = if (distribution == null) {
                    if (tuplet == previous.tuplet) 0.0 else sameOnset
                } else ln(maxOf(1e-6, distribution[tuplets.indexOf(tuplet)]))
                fun consider(target: Int, source: Int, score: Double) {
                    if (score > best[target]) {
                        best[target] = score
                        back[target] = Transition(source, tuplet)
                    }
                }
                for (j in step until STATES) consider(j, j - step, scores[j - step] + probability)
                for (j in step + 1 until STATES) {
                    val source = prefix[j - step - 1]
                    consider(j, source, scores[source] + probability + gap)
                }
                if (!strict) for (j in 0 until STATES) {
                    val source = suffix[(j - step + 1).coerceIn(0, STATES - 1)]
                    val overlap = scores[source] + probability + gap
                    val simultaneous = scores[j] + probability + sameOnset
                    if (simultaneous > overlap) consider(j, j, simultaneous) else consider(j, source, overlap)
                }
            }
            val emission = emissions(events[i])
            scores = DoubleArray(STATES) { best[it] + emission[it] }
            history += back
        }
        val best = scores.indices.maxBy { scores[it] + over(it) }
        val total = scores[best] + over(best) + short(best)
        var state = best
        val onsets = LongArray(events.size)
        val choices = arrayOfNulls<String>(events.size)
        for (i in events.lastIndex downTo 1) {
            onsets[i] = state * GRID
            val transition = history[i - 1][state] ?: return total
            choices[i - 1] = transition.tuplet
            state = transition.source
        }
        onsets[0] = state * GRID
        events.forEachIndexed { index, event ->
            event.onset = onsets[index]
            event.onsetConfidence = 1.0
            choices[index]?.let { event.tuplet = it }
            event.duration = ScoreEvents.duration(event.type, event.dots, event.tuplet)
        }
        return total
    }

    private fun gridDuration(event: ScoreEvents.Event, tuplet: String): Int? {
        if (tuplet == "other") return null
        val value = ScoreEvents.duration(event.type, event.dots, tuplet)
        return (value / GRID).toInt().takeIf { value % GRID == 0L }
    }
}
