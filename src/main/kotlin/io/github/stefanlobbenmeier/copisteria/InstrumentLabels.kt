package io.github.stefanlobbenmeier.copisteria

// Instrument label matching ported from KobiMusic Copisteria, instruments.py. See NOTICE.
internal class InstrumentLabels(context: List<String>) {
    data class Match(val id: String, val kind: MatchKind)
    enum class MatchKind { EXACT, SUBSET, FUZZY }

    private val normalizedContext = context.filter { it.isNotEmpty() }.map(::normalize)
    private val words = normalizedContext.joinToString(" ").split(' ').toSet()
    private val hasSaxes = words.any { it in saxContext }
    private val hasChoir = words.any { it in choirContext }
    private val isBrassBand = woodwindSigns.none { word -> normalizedContext.any { word in it } } &&
        brassBandSigns.count { sign -> normalizedContext.any { sign in it } } >= 2

    fun match(label: String): Match? {
        val original = normalize(label).split(' ')
            .filterNot { ordinal.matches(it) || it in roleWords }.joinToString(" ")
        if (original.isEmpty()) return null
        find(original, null)?.let { return it }
        val (base, key) = splitKey(original)
        if (base.isEmpty()) return null
        find(base, key)?.let { return it }
        val tokens = base.split(' ').toSet()
        val subset = index.keys.asSequence().filter { candidate ->
            candidate.length > 2 && candidate.split(' ').all { it in tokens }
        }.maxByOrNull { it.length }
        if (subset != null) return Match(finish(index.getValue(subset), key), MatchKind.SUBSET)
        val close = (index.keys.asSequence() + voiceWords.keys.asSequence()).mapNotNull { candidate ->
            val maximumRatio = 2.0 * minOf(candidate.length, base.length) / (candidate.length + base.length)
            if (maximumRatio < 0.85) return@mapNotNull null
            val ratio = 2.0 * matchingLength(candidate, base) / (candidate.length + base.length)
            if (ratio >= 0.85) candidate to ratio else null
        }.sortedWith(compareByDescending<Pair<String, Double>> { it.second }.thenByDescending { it.first })
            .take(3).firstOrNull { it.first.first() == base.first() }
        return close?.let { (candidate, _) -> find(candidate, key, MatchKind.FUZZY) }
    }

    private fun find(label: String, key: String?, kind: MatchKind = MatchKind.EXACT): Match? {
        val voice = voiceWords[label]
        val instrument = if (voice == null) index[label] else {
            val (sax, choir, default) = voice
            when {
                hasSaxes -> sax
                hasChoir -> if (choir in ids) choir else sax
                else -> default
            }
        }
        return instrument?.let { Match(finish(it, key), if (voice == null) kind else MatchKind.EXACT) }
    }

    private fun finish(instrument: String, key: String?): String {
        val keyed = if (key == null) instrument else {
            val base = keyInId.replaceFirst(instrument, "")
            listOf("$key-$base", "$key-$instrument").firstOrNull { it in ids } ?: instrument
        }
        return if (isBrassBand) brassBandOverrides.getOrDefault(keyed, keyed) else keyed
    }

    private companion object {
        val ordinal = Regex("(?U)(?:\\d+|[il|]{1,3})(?:st|nd|rd|th)?|iv|v|vi{1,3}")
        val roleWords = setOf("solo", "principal", "asst", "assistant", "lead")
        val keyIn = Regex("(?U)\\bin\\s+([a-g])\\s*(b|#|flat|sharp)?\\b")
        val keyPrefix = Regex("(?U)^([a-g])(b|#)\\s+")
        val keyInId = Regex("^(bb|eb|ab|db|gb|f#|c#|[a-g])-")
        val punctuation = Regex("(?U)[^\\p{L}\\p{N}_#\\s]")
        val spaces = Regex("(?U)\\s+")
        val voiceWords = mapOf(
            "soprano" to Triple("soprano-saxophone", "soprano", "soprano-saxophone"),
            "alto" to Triple("alto-saxophone", "alto", "alto-saxophone"),
            "tenor" to Triple("tenor-saxophone", "tenor", "tenor-saxophone"),
            "baritone" to Triple("baritone-saxophone", "baritone", "baritone-horn"),
            "bari" to Triple("baritone-saxophone", "baritone", "baritone-saxophone"),
        )
        val saxContext = setOf("sax", "saxes", "saxophone", "saxophones", "reeds")
        val choirContext = setOf("choir", "chorus", "voice", "voices", "vocal", "vocals", "satb")
        val brassBandSigns = listOf("cornet", "repiano", "eb bass", "bb bass")
        val woodwindSigns = listOf("flute", "clarinet", "sax", "oboe", "bassoon", "piccolo")
        val brassBandOverrides = mapOf("horn" to "eb-alto-horn", "acoustic-bass" to "bb-tuba")
        val catalogue = checkNotNull(InstrumentLabels::class.java.getResourceAsStream("instrument-labels.tsv"))
            .bufferedReader().useLines { lines ->
                val ids = mutableSetOf<String>()
                val index = linkedMapOf<String, String>()
                for (line in lines) {
                    if (line.startsWith('#')) continue
                    val fields = line.split('\t', limit = 2)
                    if (fields.size == 1) ids += fields[0] else index[fields[0]] = fields[1]
                }
                ids to index
            }
        val ids = catalogue.first
        val index = catalogue.second

        fun normalize(text: String): String =
            spaces.replace(punctuation.replace(text.lowercase().replace("♭", "b").replace("♯", "#").replace("♮", ""), " "), " ").trim()

        fun splitKey(label: String): Pair<String, String?> {
            keyIn.find(label)?.let {
                val accidental = when (it.groupValues[2]) {
                    "b", "flat" -> "b"
                    "#", "sharp" -> "#"
                    else -> ""
                }
                return label.removeRange(it.range).trim() to (it.groupValues[1] + accidental)
            }
            keyPrefix.find(label)?.let {
                return label.substring(it.range.last + 1).trim() to (it.groupValues[1] + it.groupValues[2])
            }
            return label to null
        }

        // difflib.SequenceMatcher sums ordered matching blocks, splitting at the longest block first.
        fun matchingLength(candidate: String, label: String): Int {
            data class Span(val candidateRange: IntRange, val labelRange: IntRange)
            val popular = if (label.length < 200) emptySet() else
                label.groupingBy { it }.eachCount().filterValues { it > label.length / 100 + 1 }.keys
            val pending = ArrayDeque<Span>()
            pending.add(Span(candidate.indices, label.indices))
            var total = 0
            while (pending.isNotEmpty()) {
                val (left, right) = pending.removeLast()
                var startLeft = left.first
                var startRight = right.first
                var size = 0
                var previous = IntArray(right.count() + 1)
                var current = IntArray(previous.size)
                for (i in left) {
                    for (j in right) {
                        val k = j - right.first + 1
                        val length = if (candidate[i] == label[j] && label[j] !in popular) previous[k - 1] + 1 else 0
                        current[k] = length
                        if (length > size) {
                            size = length
                            startLeft = i - length + 1
                            startRight = j - length + 1
                        }
                    }
                    val swap = previous
                    previous = current
                    current = swap
                }
                while (startLeft > left.first && startRight > right.first && candidate[startLeft - 1] == label[startRight - 1]) {
                    startLeft--
                    startRight--
                    size++
                }
                while (startLeft + size <= left.last && startRight + size <= right.last &&
                    candidate[startLeft + size] == label[startRight + size]) {
                    size++
                }
                if (size == 0) continue
                total += size
                if (startLeft > left.first && startRight > right.first) {
                    pending.add(Span(left.first until startLeft, right.first until startRight))
                }
                if (startLeft + size <= left.last && startRight + size <= right.last) {
                    pending.add(Span(startLeft + size..left.last, startRight + size..right.last))
                }
            }
            return total
        }
    }
}
