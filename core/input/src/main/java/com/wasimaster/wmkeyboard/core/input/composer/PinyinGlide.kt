package com.wasimaster.wmkeyboard.core.input.composer

/**
 * What a swipe over the Pinyin board can spell (#580): every reading in the
 * pinyin table, and the initials of every reading of two syllables or more,
 * each with the frequency of the commonest word behind it.
 *
 * A swipe on a Latin board decodes into a word; here it decodes into a
 * *reading* — `nihao`, or `wbxh` for a run of initials — which goes into the
 * composing buffer exactly as if it had been typed, and the candidate strip
 * converts it the usual way. So the glide decoder needs no idea of Hanzi at
 * all, only of which letter sequences people spell, and how often.
 */
object PinyinGlide {

    const val READING_POOL = 16
    const val MAX_SCORE_GAP = 6.0

    data class Alternative(val spelling: String, val penalty: Double)

    /** Independent confusion-network slot for one syllable of a glide stroke. */
    data class Slot(
        val start: Int,
        val typed: String,
        val alternatives: List<Alternative>,
    ) {
        val end: Int get() = start + typed.length
    }

    /** Alternate readings of one stroke, anchored to the letters shown to the user. */
    data class Stroke(
        val start: Int,
        val typed: String,
        val alternatives: List<Alternative>,
        val slots: List<Slot> = emptyList(),
    ) {
        val end: Int get() = start + typed.length

        fun matches(buffer: String): Boolean = buffer.startsWith(typed, start)
    }

    /** Keep a bounded set of readings, using score differences within the same stroke. */
    fun alternatives(words: List<String>, scores: List<Double>, typed: String): List<Alternative> {
        val top = scores.firstOrNull()
        return words.withIndex().drop(1).asSequence()
            .map { (index, word) ->
                val spelling = word.lowercase().filter { it in 'a'..'z' }
                val gap = scores.getOrNull(index)?.let { score -> top?.minus(score) }
                val penalty = -(gap?.takeIf { it.isFinite() } ?: index.toDouble()).coerceAtLeast(0.5)
                Alternative(spelling, penalty)
            }
            .filter { it.spelling.isNotEmpty() && it.spelling != typed && it.penalty >= -MAX_SCORE_GAP }
            .sortedByDescending { it.penalty }
            .distinctBy { it.spelling }
            .take(READING_POOL - 1)
            .toList()
    }

    /** A small, diverse beam for feedback while another stroke can arrive. */
    fun liveAlternatives(stroke: Stroke, valid: Set<String>): Stroke {
        val closest = stroke.alternatives.takeWhile { it.penalty >= -3.5 }.take(6)
            .ifEmpty { stroke.alternatives.take(1) }
        fun units(reading: String): Int = PinyinSyllables.segment(reading, valid).size
        val counts = (closest.map { units(it.spelling) } + units(stroke.typed)).toSet()
        val different = stroke.alternatives.firstOrNull { units(it.spelling) !in counts }
        return stroke.copy(alternatives = (closest + listOfNotNull(different)).distinct())
    }

    /**
     * The spellings and their weights, from [dict] read with [syllables] for
     * the initials. Readings of one syllable are kept: they are the commonest
     * thing typed, and `ni`, `wo` are swiped as often as tapped.
     */
    fun spellings(dict: ConversionDictionary, syllables: Set<String>): List<Pair<String, Int>> {
        if (dict.isEmpty) return emptyList()
        val best = HashMap<String, Int>(dict.size)
        fun keep(spelling: String, freq: Int) {
            if (spelling.isEmpty() || !spelling.all { it in 'a'..'z' }) return
            if ((best[spelling] ?: -1) < freq) best[spelling] = freq
        }
        dict.forEachRow { reading, wordLength, frequency ->
            val freq = frequency.coerceAtLeast(1)
            keep(reading, freq)
            if (wordLength < 2 || syllables.isEmpty()) return@forEachRow
            val segs = PinyinSyllables.segment(reading, syllables)
            // Only a reading the inventory spells whole has initials to take.
            if (segs.size < 2 || segs.sumOf { it.inputLen } != reading.length) return@forEachRow
            keep(segs.joinToString("") { it.syllable.take(1) }, freq)
        }
        return best.entries.map { it.key to it.value }
    }
}
