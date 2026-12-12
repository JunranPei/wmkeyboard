package com.wasimaster.wmkeyboard.core.input.composer

import com.wasimaster.wmkeyboard.core.input.composer.PinyinGlide.syllableAlignment
import java.io.File
import kotlin.math.ln

/** Single serialized owner of LibIME's model and dictionary. Loading runs off the UI thread. */
object LibimePinyin {
    private var handle = 0L
    private var loadedPaths: Pair<String, String>? = null
    private var syncedStoreRef: CjkUserHistory? = null
    private var syncedRevision: Long = -1L
    private var syncedPersonalRef: Any? = null
    private val syncedWordCounts = HashMap<String, Int>()
    private val syncedPairs = HashSet<String>()
    @Volatile var available: Boolean = false
        private set
    @Volatile var lastError: String? = null
        private set

    @Synchronized
    fun initialize(model: File, dictionary: File): Boolean {
        val paths = model.absolutePath to dictionary.absolutePath
        if (available && loadedPaths == paths) return true
        return try {
            val replacement = LibimeNative.open(paths.first, paths.second)
            check(replacement != 0L) { "LibIME returned an empty handle" }
            if (handle != 0L) LibimeNative.close(handle)
            handle = replacement
            loadedPaths = paths
            syncedStoreRef = null
            syncedRevision = -1L
            syncedPersonalRef = null
            syncedWordCounts.clear()
            syncedPairs.clear()
            available = true
            lastError = null
            CjkDictionaries.invalidate()
            true
        } catch (error: Exception) {
            lastError = error.message
            false
        } catch (error: LinkageError) {
            lastError = error.message
            false
        }
    }

    @Synchronized
    fun close() {
        if (handle != 0L) LibimeNative.close(handle)
        handle = 0
        available = false
        loadedPaths = null
        CjkDictionaries.invalidate()
    }

    /** Boundaries map a corrected spelling back to the original keys. */
    internal data class Spelling(val text: String, val offsets: IntArray, val penalty: Double = 0.0)

    internal fun spellings(
        buffer: String,
        strokes: List<PinyinGlide.Stroke>,
        repairs: List<PinyinGlide.Stroke>,
        lockedPrefixEnd: Int = 0,
    ): List<Spelling> {
        val raw = Spelling(buffer, IntArray(buffer.length + 1) { it })
        var paths = listOf(raw)
        val activeStrokes = ArrayList<PinyinGlide.Stroke>()
        for (stroke in strokes.filter { it.start >= lockedPrefixEnd && it.matches(buffer) }.sortedByDescending { it.start }) {
            if (activeStrokes.none { it.start < stroke.end && stroke.start < it.end }) activeStrokes.add(stroke)
        }
        // Process right to left so earlier offsets remain anchored to original input.
        for (stroke in activeStrokes) {
            val expanded = ArrayList<Spelling>()
            val leadSlot = stroke.slots.firstOrNull {
                it.start >= 0 && it.end <= stroke.typed.length && stroke.typed.startsWith(it.typed, it.start)
            }
            for (path in paths) {
                expanded.add(path)
                for (alternate in stroke.alternatives.filter { it.penalty.isFinite() && it.penalty <= 0 && it.spelling.all { c -> c in 'a'..'z' } }) {
                    if (alternate.spelling.isEmpty()) continue
                    expanded.add(replace(path, stroke, alternate))
                }
                if (leadSlot != null && leadSlot.alternatives.isNotEmpty()) {
                    val slotStroke = PinyinGlide.Stroke(stroke.start + leadSlot.start, leadSlot.typed, emptyList())
                    for (alternate in leadSlot.alternatives.filter { it.penalty.isFinite() && it.penalty <= 0 && it.spelling.all { c -> c in 'a'..'z' } }) {
                        if (alternate.spelling.isEmpty() || alternate.spelling == leadSlot.typed) continue
                        expanded.add(replace(path, slotStroke, alternate))
                    }
                }
            }
            paths = expanded.distinctBy { it.text }.sortedByDescending { it.penalty }.take(12)
        }
        // Repairs compete independently with literal input and trajectory alternatives,
        // never mutating already-locked syllables before lockedPrefixEnd.
        val fixes = repairs.filter {
            it.start >= lockedPrefixEnd && it.matches(buffer) &&
                activeStrokes.none { stroke -> stroke.start < it.end && it.start < stroke.end }
        }
            .flatMap { stroke -> paths.flatMap { path ->
                val start = path.offsets.indexOfLast { it == stroke.start }
                val end = path.offsets.indexOfLast { it == stroke.end }
                if (start < 0 || end <= start) emptyList() else stroke.alternatives
                    .filter { it.penalty.isFinite() && it.penalty <= 0 }
                    .map { replace(path, PinyinGlide.Stroke(start, path.text.substring(start, end), emptyList()), it) }
            } }
            .distinctBy { it.text }.sortedByDescending { it.penalty }.take(8)
        return (paths + fixes).distinctBy { it.text }.take(24)
    }

    private fun replace(path: Spelling, stroke: PinyinGlide.Stroke, alternate: PinyinGlide.Alternative): Spelling {
        val text = path.text.replaceRange(stroke.start, stroke.end, alternate.spelling)
        val alignedEnds = stroke.syllableAlignment(alternate.spelling, PinyinSyllables.valid)
            .associate { (original, replacement) -> replacement to path.offsets[stroke.start + original] }
        val offsets = path.offsets.take(stroke.start + 1) +
            List(alternate.spelling.length) { alignedEnds[it + 1] ?: -1 } + path.offsets.drop(stroke.end + 1)
        // Inside a syllable, use its end as the first safe offset to resume at.
        var next = path.offsets[stroke.end]
        val positions = offsets.toIntArray()
        for (i in stroke.start + alternate.spelling.length downTo stroke.start + 1) {
            if (positions[i] >= 0) next = positions[i] else positions[i] = next
        }
        return Spelling(text, positions, path.penalty + alternate.penalty)
    }

    private const val MAX_FULL_SENTENCES = 5
    private const val MAX_PREFIX_WORDS = 24
    private const val MAX_PER_PREFIX_SPAN = 8

    private fun hanTier(text: String): Int {
        if (text.isEmpty()) return 1
        val cp = text.codePointAt(0)
        val table = HanLevels.table
        if (!table.isEmpty) {
            return when (table.levelOf(cp)) {
                1 -> 1
                2 -> 2
                3 -> 3
                else -> 4
            }
        }
        // Fallback if HanLevels has not loaded yet: keep standard CJK BMP above Ext-A/B+ rare chars (e.g. 䒤 U+44A4).
        return if (cp in 0x4E00..0x9FFF) 1 else 4
    }

    private fun matchesLockedPrefix(reading: String, lockedSyllables: List<String>): Boolean {
        if (lockedSyllables.isEmpty()) return true
        val full = lockedSyllables.joinToString("")
        if (reading.startsWith(full)) return true
        var prefix = ""
        for (syl in lockedSyllables) {
            prefix += syl
            if (reading == prefix) return true
        }
        return false
    }

    /**
     * Incrementally syncs user-learned words ([CjkLearning]) and personal dictionary entries
     * ([PinyinPersonalWords]) into LibIME's native UserDict and UserLanguageModel history,
     * enabling O(1) trie lookup, Jianpin, fuzzy Pinyin, and in-sentence composition (e.g.
     * `woxihuanxyc` -> `我喜欢星语词`).
     */
    private fun syncUserHistoryLocked() {
        if (!available || handle == 0L) return
        val store = CjkLearning.store
        val rev = store?.currentRevision() ?: -1L
        val personal = PinyinPersonalWords.readings
        if (store === syncedStoreRef && rev == syncedRevision && personal === syncedPersonalRef) return
        val needsReset = store !== syncedStoreRef ||
            (store != null && store.isEmptyFor(PinyinLearning.NAMESPACE) && syncedWordCounts.isNotEmpty())
        syncedStoreRef = store
        syncedRevision = rev
        syncedPersonalRef = personal
        try {
            if (needsReset && (syncedWordCounts.isNotEmpty() || syncedPairs.isNotEmpty())) {
                LibimeNative.clearUserHistory(handle)
                syncedWordCounts.clear()
                syncedPairs.clear()
            }
            if (store != null && !store.isEmptyFor(PinyinLearning.NAMESPACE)) {
                for ((reading, word, count) in store.allPicksFor(PinyinLearning.NAMESPACE)) {
                    val key = "$reading\u0000$word"
                    val prevCount = syncedWordCounts[key] ?: 0
                    if (count > prevCount) {
                        val fullPy = PinyinComposer.segmentForLibime(reading)
                        if (fullPy.isNotEmpty()) {
                            LibimeNative.addUserWord(handle, fullPy, word, count - prevCount)
                            syncedWordCounts[key] = count
                        }
                    }
                }
                for ((prev, word) in store.allPairsFor(PinyinLearning.NAMESPACE)) {
                    val key = "$prev\u0000$word"
                    if (syncedPairs.add(key)) {
                        LibimeNative.addUserPair(handle, prev, word)
                    }
                }
            }
            for ((reading, words) in personal) {
                val fullPy = PinyinComposer.segmentForLibime(reading)
                if (fullPy.isEmpty()) continue
                for ((word, count) in words) {
                    val key = "$reading\u0000$word"
                    val prevCount = syncedWordCounts[key] ?: 0
                    if (count > prevCount) {
                        LibimeNative.addUserWord(handle, fullPy, word, (count - prevCount).coerceAtLeast(1))
                        syncedWordCounts[key] = count
                    }
                }
            }
        } catch (_: UnsatisfiedLinkError) {
            // Gracefully tolerate older native libraries that predate addUserWord/addUserPair.
        }
    }

    @Synchronized
    internal fun decode(
        buffer: String,
        context: String?,
        strokes: List<PinyinGlide.Stroke>,
        repairs: List<PinyinGlide.Stroke>,
        limit: Int,
        lockedPrefixEnd: Int = 0,
        lockedSyllables: List<String> = emptyList(),
    ): List<Lattice.Cand>? {
        if (!available || buffer.isEmpty() || buffer.length > 144 || buffer.any { it !in 'a'..'z' && it != '\'' }) return null
        syncUserHistoryLocked()
        return try {
            val words = context?.takeIf { it.isNotEmpty() }?.let { arrayOf(it) } ?: emptyArray()
            class Entry(val cand: Lattice.Cand, val pathRank: Int, val pathPenalty: Double, val itemRank: Int)
            val entries = ArrayList<Entry>()
            val trimmed = buffer.trim('\'')
            val singleValidTap = strokes.isEmpty() && '\'' !in trimmed && trimmed in PinyinSyllables.valid
            val allValidTap = strokes.isEmpty() && PinyinComposer.isAllValidSyllables(trimmed)
            val literalFlags = fuzzyFlags(allowTypoCorrection = false)
            val typoFlags = fuzzyFlags(allowTypoCorrection = true)
            val paths = spellings(buffer, strokes, repairs, lockedPrefixEnd)
            for ((pathRank, path) in paths.withIndex()) {
                val useFlags = when {
                    strokes.isNotEmpty() || singleValidTap -> literalFlags
                    !allValidTap || pathRank > 0 -> typoFlags
                    else -> {
                        // On 2+ valid tapped syllables, decode literally first; only enable
                        // keyboard-adjacency Correction/AdvancedTypo if the literal reading
                        // has no natural phrase (e.g. xunluan -> 寻乱, lianqibazao -> 连起八早).
                        val probe = LibimeNative.decode(handle, path.text, words, 1, literalFlags)
                        val sylCount = PinyinSyllables.segment(trimmed, PinyinSyllables.valid).size.coerceAtLeast(2)
                        val literalFullOk = probe.size >= 4 &&
                            probe[1].toInt().coerceIn(0, path.text.length) == path.text.length &&
                            probe[3].toDouble() >= -4.8 * sylCount
                        if (literalFullOk) literalFlags else typoFlags
                    }
                }
                val fields = LibimeNative.decode(handle, path.text, words, limit.coerceIn(1, 128), useFlags)
                for (index in fields.indices step 4) {
                    val end = fields[index + 1].toInt().coerceIn(0, path.text.length)
                    val consumed = path.offsets[end]
                    if (consumed == 0) continue
                    val reading = fields[index + 2].replace("'", "")
                    if (!matchesLockedPrefix(reading, lockedSyllables)) continue
                    val cand = Lattice.Cand(
                        fields[index],
                        consumed,
                        fields[index + 3].toDouble() * ln(10.0) + path.penalty,
                        reading,
                        path.text != buffer,
                        if (path.text != buffer) path.text.substring(end) else null,
                    )
                    entries.add(Entry(cand, pathRank, path.penalty, index / 4))
                }
            }
            // Full-buffer multi-char N-best sentences share the same LM score scale (with </s>),
            // so comparing score across spelling/repair paths is valid.
            // Match Gboard: keep only 1 full sentence for 4+ char inputs, 2 for 3-char inputs,
            // and up to MAX_FULL_SENTENCES (5) for 2-char words so long sentences do not crowd out
            // 2–3 char prefix words and single characters.
            val fullMultiAll = entries.filter {
                val c = it.cand
                (c.remainder?.isEmpty() ?: (c.consumed == buffer.length)) &&
                    c.text.codePointCount(0, c.text.length) > 1
            }.sortedByDescending { it.cand.score }
                .map { it.cand }
                .distinctBy { it.text }
            val topFullLen = fullMultiAll.firstOrNull()?.text?.let { it.codePointCount(0, it.length) } ?: 0
            val maxFullSentences = when {
                topFullLen >= 4 -> 1
                topFullLen == 3 -> 2
                else -> MAX_FULL_SENTENCES
            }
            val fullMulti = fullMultiAll.take(maxFullSentences)

            // Partial multi-char prefix words: prioritize 2–3 char dictionary words in LibIME's
            // native rank order (before any 4-char partial phrase) and suppress 5+ char partial sentences.
            val prefixCounts = HashMap<Int, Int>()
            val prefixMulti = ArrayList<Lattice.Cand>()
            val seenPrefix = HashSet<String>()
            var fourCharPrefixCount = 0
            for (entry in entries.filter {
                val c = it.cand
                val isFull = c.remainder?.isEmpty() ?: (c.consumed == buffer.length)
                val charLen = c.text.codePointCount(0, c.text.length)
                !isFull && charLen in 2..4
            }.sortedWith(
                compareBy<Entry> { if (it.cand.text.codePointCount(0, it.cand.text.length) >= 4) 1 else 0 }
                    .thenByDescending { it.pathPenalty }
                    .thenBy { it.itemRank }
                    .thenBy { it.pathRank },
            )) {
                if (!seenPrefix.add(entry.cand.text)) continue
                val charLen = entry.cand.text.codePointCount(0, entry.cand.text.length)
                if (charLen >= 4) {
                    if (fourCharPrefixCount >= 1) continue
                    fourCharPrefixCount++
                } else {
                    val spanCap = if (charLen == 3) 4 else MAX_PER_PREFIX_SPAN
                    val count = prefixCounts[entry.cand.consumed] ?: 0
                    if (count >= spanCap) continue
                    prefixCounts[entry.cand.consumed] = count + 1
                }
                prefixMulti.add(entry.cand)
                if (prefixMulti.size >= MAX_PREFIX_WORDS) break
            }

            // Single characters: LibIME's native rank order puts common characters first,
            // whereas raw scores differ in scale between N-best and non-N-best lattice nodes.
            // Preserve native rank order and tier by HanLevels (Simplified source before HanVariant).
            val singles = entries.filter { it.cand.text.codePointCount(0, it.cand.text.length) == 1 }
                .sortedWith(
                    compareByDescending<Entry> { it.cand.remainder?.isEmpty() ?: (it.cand.consumed == buffer.length) }
                        .thenByDescending { it.cand.consumed }
                        .thenBy { hanTier(it.cand.text) }
                        .thenByDescending { it.pathPenalty }
                        .thenBy { it.itemRank }
                        .thenBy { it.pathRank },
                )
                .map { it.cand }
                .distinctBy { it.text }

            // When the buffer is a single valid Pinyin syllable without an explicit apostrophe
            // (e.g. "bian", "nian", "xian", "tian"), preserve LibIME's native probability order
            // across single-syllable characters and Inner-split multi-char words (e.g. 变/边 before 彼岸),
            // while keeping rare non-Level-1 characters demoted via hanTier.
            val isSingleValidSyllable = '\'' !in trimmed && trimmed in PinyinSyllables.valid
            val ordered = if (isSingleValidSyllable && lockedSyllables.isEmpty()) {
                val fullAll = entries.filter {
                    it.cand.remainder?.isEmpty() ?: (it.cand.consumed == buffer.length)
                }.sortedWith(
                    compareBy<Entry> {
                        if (it.cand.text.codePointCount(0, it.cand.text.length) == 1) hanTier(it.cand.text) else 1
                    }
                        .thenByDescending { it.pathPenalty }
                        .thenBy { it.itemRank }
                        .thenBy { it.pathRank },
                ).map { it.cand }.distinctBy { it.text }
                val partialSingles = singles.filter { !(it.remainder?.isEmpty() ?: (it.consumed == buffer.length)) }
                fullAll + prefixMulti + partialSingles
            } else {
                fullMulti + prefixMulti + singles
            }
            ordered.distinctBy { it.text }.take(limit)
        } catch (error: Exception) {
            lastError = error.message
            null
        } catch (error: LinkageError) {
            lastError = error.message
            null
        }
    }

    /** Fast top-1 sentence log-probability (in nats) for rescoring multi-syllable glide paths. */
    @Synchronized
    internal fun sentenceScore(pinyin: String, context: String?): Double? {
        if (!available || pinyin.isEmpty() || pinyin.length > 144) return null
        return try {
            val words = context?.takeIf { it.isNotEmpty() }?.let { arrayOf(it) } ?: emptyArray()
            val fields = LibimeNative.decode(handle, pinyin, words, 1, 0)
            if (fields.size < 4) return null
            val end = fields[1].toInt().coerceIn(0, pinyin.length)
            if (end != pinyin.length) return null
            fields[3].toDouble() * ln(10.0)
        } catch (_: Exception) {
            null
        } catch (_: LinkageError) {
            null
        }
    }

    /** Exact single-syllable lookup preserving LibIME's native frequency order and HanLevels tiering. */
    @Synchronized
    internal fun decodeSingleSyllable(syllable: String, context: String?, limit: Int = 64): List<Lattice.Cand> {
        if (!available || syllable.isEmpty() || syllable.length > 8 || syllable.any { it !in 'a'..'z' }) return emptyList()
        return try {
            val words = context?.takeIf { it.isNotEmpty() }?.let { arrayOf(it) } ?: emptyArray()
            val fields = LibimeNative.decode(handle, syllable, words, limit.coerceIn(1, 128), 0)
            val out = ArrayList<Pair<Lattice.Cand, Int>>()
            val seen = HashSet<String>()
            for (index in fields.indices step 4) {
                val text = fields[index]
                if (text.codePointCount(0, text.length) != 1 || !seen.add(text)) continue
                val end = fields[index + 1].toInt().coerceIn(0, syllable.length)
                if (end != syllable.length) continue
                out.add(Lattice.Cand(text, syllable.length, fields[index + 3].toDouble() * ln(10.0), syllable) to (index / 4))
            }
            out.sortedWith(compareBy<Pair<Lattice.Cand, Int>> { hanTier(it.first.text) }.thenBy { it.second })
                .map { it.first }
                .take(limit)
        } catch (_: Exception) {
            emptyList()
        } catch (_: LinkageError) {
            emptyList()
        }
    }

    private fun fuzzyFlags(allowTypoCorrection: Boolean = true): Int {
        // Keep Inner (1<<14) and CommonTypo (1<<0); only enable keyboard-adjacency
        // Correction (1<<19) and AdvancedTypo (1<<18) when input is multi-syllable,
        // invalid/abbreviated, or glide-typed — never on a single valid tapped syllable.
        var flags = (1 shl 14) or 1
        if (allowTypoCorrection) {
            flags = flags or (1 shl 18) or (1 shl 19)
        }
        if (CjkConfig.fuzzyPinyin) {
            val bits = mapOf("an-ang" to 2, "en-eng" to 3, "ian-iang" to 4, "in-ing" to 5,
                "uan-uang" to 7, "ch-c" to 8, "f-h" to 9, "n-l" to 10, "sh-s" to 11, "zh-z" to 12, "r-l" to 20)
            for (pair in CjkConfig.fuzzyPinyinPairs) bits[pair]?.let { flags = flags or (1 shl it) }
        }
        return flags
    }
}

/** JNI ABI is kept explicitly in the shrinker configuration. */
internal object LibimeNative {
    init {
        val hostLibrary = System.getProperty("wmkeyboard.libime.lib")
        if (hostLibrary != null) System.load(hostLibrary) else System.loadLibrary("wm_libime")
    }
    external fun open(model: String, dictionary: String): Long
    external fun close(handle: Long)
    external fun addUserWord(handle: Long, fullPinyin: String, word: String, count: Int)
    external fun addUserPair(handle: Long, prevWord: String, word: String)
    external fun clearUserHistory(handle: Long)
    external fun decode(handle: Long, spelling: String, contextWords: Array<String>, limit: Int, flags: Int): Array<String>
}
