package io.github.stefanlobbenmeier.copisteria

// Missed-barline detection adapted from Copisteria and MusicOCR. See NOTICE.
internal object BarRevision {
    // A multiple of every supported tuplet, dot, and meter denominator.
    private const val TICKS = 107_520L
    private data class Event(val symbol: Sym, val duration: Long)

    fun cuts(reading: Reading, page: PageInk): Map<Int, List<Double>> {
        val layout = reading.layout
        if (!layout.ink) return emptyMap()
        val byBar = layout.syms.groupBy { it.staff to it.bar }
        var meter: Long? = null
        val cuts = linkedMapOf<Int, MutableSet<Double>>()
        for (system in layout.systems) {
            val staves = system.staves.map(layout.staves::get)
            val lastColumn = system.columns.flatten().maxOrNull() ?: 0
            val lengths = (0..lastColumn).map { column ->
                staves.forEachIndexed { pos, staff ->
                    staff.bars.forEachIndexed { index, bar ->
                        if (system.columns[pos][index] == column) {
                            meter = length(reading.tok[bar]?.time?.v) ?: meter
                        }
                    }
                }
                meter
            }
            staves.forEachIndexed { pos, staff ->
                val staffId = system.staves[pos]
                for (bar in staff.bars.indices) {
                    val expected = lengths[system.columns[pos][bar]] ?: continue
                    val heads = mutableListOf<Box>()
                    val voices = linkedMapOf<Int, MutableList<Event>>()
                    for (symbol in byBar[staffId to bar].orEmpty()) {
                        val token = reading.tok[symbol.i] ?: continue
                        if (token.real.p < 0.5) continue
                        when (token.cls.v.substringBefore('_')) {
                            "note" -> {
                                heads += symbol.box
                                if ((token.chord ?: 0.0) > 0.5 || (token.grace?.v ?: "none") != "none") continue
                            }
                            "rest" -> Unit
                            else -> continue
                        }
                        val voice = token.voice?.v ?: continue
                        voices.getOrPut(voice) { mutableListOf() } += Event(symbol, duration(token))
                    }
                    for (events in voices.values) {
                        if (4 * events.sumOf(Event::duration) < 7 * expected) continue
                        events.sortBy { it.symbol.cx }
                        var elapsed = 0L
                        for ((a, b) in events.zipWithNext()) {
                            elapsed += a.duration
                            if (elapsed % expected != 0L) continue
                            val clear = (a.symbol.box[2].toInt()..b.symbol.box[0].toInt()).filter { x ->
                                page.run(x.toDouble(), staff.y0 + 1, staff.y1 - 1, 1) >= 0.9 &&
                                    heads.none { x.toDouble() in (it[0] - 0.4 * staff.sp)..(it[2] + 0.4 * staff.sp) }
                            }
                            val x = clear.getOrNull(clear.size / 2)?.toDouble() ?: continue
                            val matching = staves.indices.count { peer ->
                                peer != pos && page.run(x, staves[peer].y0 + 1, staves[peer].y1 - 1) >= 0.9
                            }
                            if (2 * matching >= staves.size - 1) {
                                cuts.getOrPut(system.staves.first()) { mutableSetOf() }.add(x)
                            }
                        }
                    }
                }
            }
        }
        return cuts.mapValues { it.value.sorted() }
    }

    private fun length(time: String?): Long? {
        val (beats, unit) = ratio(time) ?: return null
        return (4 * TICKS * beats / unit).takeIf { it > 0 }
    }

    private fun duration(token: TokenReading): Long {
        val (numerator, denominator) = ratio(token.tup?.v) ?: (1 to 1)
        val dots = 1L shl (token.dots?.v ?: 0)
        val power = TYPES.indexOf(token.cls.v.substringAfter('_'))
        val base = if (power < 0) TICKS else (16 * TICKS) shr power
        return base * (2 * dots - 1) * denominator / (dots * numerator)
    }

    private fun ratio(value: String?): Pair<Int, Int>? {
        val fields = value?.split('/') ?: return null
        if (fields.size != 2) return null
        val first = fields[0].toIntOrNull()?.takeIf { it > 0 } ?: return null
        val second = fields[1].toIntOrNull()?.takeIf { it > 0 } ?: return null
        return first to second
    }

    private val TYPES = listOf("long", "breve", "whole", "half", "quarter", "eighth", "16th", "32nd", "64th", "128th", "256", "512")
}
