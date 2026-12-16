package com.wasimaster.wmkeyboard.core.input.composer

/** Supplemental corpus statistics for ambiguous full sentences. */
internal class PinyinSentenceContext(lines: Sequence<String>) {
    private val places = HashMap<String, String>()
    private val names = HashSet<String>()
    private val followers = HashMap<String, String>()
    private val continuations = HashMap<String, Double>()

    init {
        for (line in lines) {
            if (line.startsWith('#') || line.isBlank()) continue
            val (kind, spelling, word) = line.split('\t')
            if (kind == "place") {
                places[spelling] = word
                names.add(word)
            } else if (kind == "next") followers[spelling] = word
            else if (kind == "de") continuations[spelling] = word.toDouble()
        }
    }

    // Compare only homophones with identical surroundings. A different
    // preceding character can be part of the same two-character word.
    fun rerank(sentences: List<Lattice.Cand>): List<Lattice.Cand> {
        val first = sentences.firstOrNull() ?: return sentences
        val reading = first.segmentedReading ?: return sentences
        if (sentences.size < 2 || "de'" !in reading || first.score - sentences[1].score >= 1.25) return sentences
        val syllables = reading.split("'")
        val text = first.text
        if (syllables.size != text.length) return sentences
        var best = first
        for (i in 1 until text.lastIndex) {
            if (syllables[i] != "de") continue
            val previous = continuations[text.substring(i, i + 2)] ?: continue
            for (other in sentences.drop(1)) {
                if (first.score - other.score >= 1.25) break
                val alt = other.text
                if (other.segmentedReading != reading || alt.length != text.length || text[i] == alt[i] ||
                    !alt.regionMatches(0, text, 0, i - 1) ||
                    !alt.regionMatches(i + 1, text, i + 1, text.lastIndex - i)) continue
                val next = continuations[alt.substring(i, i + 2)] ?: continue
                // Discount overlapping LM evidence. Never stack adjustments.
                val adjusted = other.score + ((next - previous) * 0.65).coerceAtMost(1.25)
                if (adjusted > best.score) best = other.copy(score = adjusted)
            }
        }
        return if (best === first) sentences else listOf(best) + sentences.filterNot { it.text == best.text }
    }

    data class Repair(val input: String, val expected: String, val edit: Int)

    // Pool sparse place/word pairs over country names. The decoder must
    // independently produce the expected pair and preserve the prefix.
    fun repair(buffer: String, lockedEnd: Int, best: Lattice.Cand): Repair? {
        if (best.text.length < 4 || best.consumed != buffer.length) return null
        val reading = best.segmentedReading ?: return null
        val last = reading.lastIndexOf('\'')
        if (last <= 0) return null
        val penultimate = reading.lastIndexOf('\'', last - 1)
        if (penultimate <= 0) return null
        val head = reading.substring(penultimate + 1, last)
        val tail = reading.substring(last + 1)
        val stem = best.text.dropLast(2)
        val pair = head + tail
        val changed = when {
            head.endsWith("ng") -> head.dropLast(1)
            head.endsWith('n') -> head + "g"
            else -> null
        }
        // A final nasal confusion in the word following a recognised place.
        if (changed != null && buffer.endsWith(pair) && buffer.length - pair.length >= lockedEnd) {
            val word = followers[changed + tail]
            if (word != null && names.any(stem::endsWith)) {
                return Repair(buffer.dropLast(pair.length) + changed + tail, stem + word, buffer.length - tail.length - 1)
            }
        }
        // A rounded vowel in the last syllable of the place name. Require
        // the following word to be attested in the pooled context too.
        val word = followers[pair] ?: return null
        if (!buffer.endsWith(pair) || buffer.length <= pair.length + lockedEnd) return null
        val prefix = buffer.dropLast(pair.length)
        val vowel = when (prefix.last()) {
            'u' -> 'o'
            'o' -> 'u'
            else -> return null
        }
        val fixed = prefix.dropLast(1) + vowel
        val spelling = fixed.replace("'", "")
        for (len in minOf(spelling.length, 32) downTo 4) {
            val place = places[spelling.takeLast(len)] ?: continue
            if (stem.length < place.length || stem.endsWith(place)) return null
            return Repair(fixed + pair, stem.dropLast(place.length) + place + word, prefix.lastIndex)
        }
        return null
    }
}
