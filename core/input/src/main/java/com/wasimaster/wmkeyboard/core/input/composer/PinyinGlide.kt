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

    /** Character boundaries for the syllables on the original and alternate paths. */
    internal fun Stroke.syllableAlignment(spelling: String, valid: Set<String>): List<Pair<Int, Int>> {
        val original = if (slots.isNotEmpty() && slots.joinToString("") { it.typed } == typed) {
            slots.map { it.end }
        } else {
            syllableEnds(typed, valid)
        }
        val alternate = syllableEnds(spelling, valid)
        if (original.isEmpty() || alternate.isEmpty()) return emptyList()
        if (original.size == alternate.size) return original.zip(alternate)
        // One path may split a syllable in two. Keep the boundaries of the
        // unchanged prefix and suffix on either side of that split.
        val prefix = typed.commonPrefixWith(spelling).length
        val suffix = typed.commonSuffixWith(spelling).length
        return original.mapNotNull { end ->
            val alignedEnd = when {
                end == typed.length -> spelling.length
                end <= prefix && end in alternate -> end
                typed.length - end <= suffix -> spelling.length - (typed.length - end)
                else -> return@mapNotNull null
            }
            (end to alignedEnd).takeIf { alignedEnd in alternate }
        }
    }

    private fun syllableEnds(spelling: String, valid: Set<String>): List<Int> {
        var end = 0
        val ends = PinyinSyllables.segment(spelling, valid).map {
            end += it.inputLen
            end
        }
        return if (end == spelling.length) ends else emptyList()
    }

    /** Re-anchor the unresolved syllables when a pick rewrites part of this stroke. */
    internal fun Stroke.remaining(cut: Int, start: Int, rest: String, valid: Set<String>): Stroke? {
        val rawTail = typed.substring(cut)
        if (rawTail.isEmpty() || rest.isEmpty()) return null
        val alignment = syllableAlignment(typed.take(cut) + rest, valid)
        val alignedTail = alignment.filter { it.first > cut }
        val restStartsAt = if (cut == 0) 0 else alignment.firstOrNull { it.first == cut }?.second
        val spans = when {
            rawTail == rest -> slots.filter { it.start >= cut }.map { it.copy(start = it.start - cut) }
            restStartsAt == cut && alignedTail.isNotEmpty() -> {
                val ends = mapOf(cut to 0) + alignedTail.associate { it.first to (it.second - cut) }
                slots.mapNotNull { slot ->
                    val from = ends[slot.start] ?: return@mapNotNull null
                    val to = ends[slot.end] ?: return@mapNotNull null
                    val newTyped = rest.substring(from, to).takeIf { it in valid } ?: return@mapNotNull null
                    val alternatives = slot.alternatives + Alternative(slot.typed, -0.5)
                    Slot(from, newTyped, alternatives.filter { it.spelling != newTyped }.distinctBy { it.spelling })
                }
            }
            else -> emptyList()
        }
        val tails = (listOf(Alternative(typed, -0.5)) + alternatives).mapNotNull { alt ->
            val end = when {
                alt.spelling.startsWith(typed.take(cut)) -> cut
                else -> syllableAlignment(alt.spelling, valid).firstOrNull { it.first == cut }?.second
            } ?: return@mapNotNull null
            val tail = alt.spelling.substring(end)
            if (tail.isEmpty() || tail == rest) null else Alternative(tail, alt.penalty)
        }.distinctBy { it.spelling }
        return if (tails.isEmpty() && spans.isEmpty()) null else Stroke(start, rest, tails, spans)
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
