package com.wasimaster.wmkeyboard.core.input.composer

import com.wasimaster.wmkeyboard.core.input.composer.PinyinGlide.syllableAlignment
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import kotlin.math.ln

/** Owns the LibIME instances. Loading runs off the UI thread. */
object LibimePinyin {
    @Volatile internal var sentenceContext: PinyinSentenceContext? = null
    private const val SENTENCE_SCORE_CACHE_LIMIT = 1024

    private var handle = 0L
    // When both locks are needed, take the conversion lock first.
    private val sentenceLock = Any()
    private var sentenceHandle = 0L
    @Volatile private var modelRevision = 0L
    private val finalGlideWorker = Executors.newSingleThreadExecutor { Thread(it, "wmkb-pinyin-final") }
    private var loadedPaths: Pair<String, String>? = null
    private var syncedStoreRef: CjkUserHistory? = null
    private var syncedRevision: Long = -1L
    private var syncedPersonalRef: Any? = null
    private val syncedWordCounts = HashMap<String, Int>()
    private val syncedPairs = HashSet<String>()
    private data class CandidateQuery(val spelling: String, val context: String?, val limit: Int, val flags: Int)

    // Cache native output before mapping offsets back to this stroke. Different
    // trajectories can request the same spelling with different offset maps.
    private fun candidateCache(capacity: Int) = object : LinkedHashMap<CandidateQuery, Array<String>>(capacity, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CandidateQuery, Array<String>>): Boolean =
            size > capacity
    }
    private val glideResults = candidateCache(32)
    // The same short prefixes recur as a sentence grows. Keep their entries
    // independently of the full-stroke alternatives that change on each frame.
    private val shortResults = candidateCache(64)
    // Lookups can overlap native candidate conversion. Only the sentence lock
    // can insert, evict or swap this cache. NaN represents a missing score.
    @Volatile
    private var sentenceScores = ConcurrentHashMap<Pair<String, String?>, Double>()
    private val sentenceScoreOrder = ArrayDeque<Pair<String, String?>>()

    private fun resetSentenceScores() {
        sentenceScores = ConcurrentHashMap()
        sentenceScoreOrder.clear()
    }

    private fun replaceSentenceHandleLocked(replacement: Long) {
        if (sentenceHandle != 0L) LibimeNative.close(sentenceHandle)
        sentenceHandle = replacement
        resetSentenceScores()
    }

    private fun openSentenceHandle(paths: Pair<String, String>): Long = try {
        LibimeNative.open(paths.first, paths.second)
    } catch (_: Exception) {
        0L
    } catch (_: LinkageError) {
        0L
    }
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
            val scoring = openSentenceHandle(paths)
            modelRevision++
            synchronized(sentenceLock) { replaceSentenceHandleLocked(scoring) }
            if (handle != 0L) LibimeNative.close(handle)
            handle = replacement
            loadedPaths = paths
            syncedStoreRef = null
            syncedRevision = -1L
            syncedPersonalRef = null
            syncedWordCounts.clear()
            syncedPairs.clear()
            glideResults.clear()
            shortResults.clear()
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
        available = false
        synchronized(sentenceLock) { replaceSentenceHandleLocked(0L) }
        if (handle != 0L) LibimeNative.close(handle)
        handle = 0
        modelRevision++
        loadedPaths = null
        glideResults.clear()
        shortResults.clear()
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
            val alternatives = stroke.alternatives.filter(::validGlideAlternative).map {
                it to stroke.syllableAlignment(it.spelling, PinyinSyllables.valid)
            }
            val leadSlot = stroke.slots.firstOrNull {
                it.start >= 0 && it.end <= stroke.typed.length && stroke.typed.startsWith(it.typed, it.start)
            }
            val slotStroke = leadSlot?.let { PinyinGlide.Stroke(stroke.start + it.start, it.typed, emptyList()) }
            val slotAlternatives = if (leadSlot != null && slotStroke != null) {
                // A local edge has no evidence from the rest of the stroke. Keep a
                // slot-only path behind readings supported by the entire trajectory.
                val wholeStrokeFloor = alternatives.minOfOrNull { it.first.penalty } ?: 0.0
                leadSlot.alternatives.filter { it.spelling != leadSlot.typed && validGlideAlternative(it) }.map {
                    it.copy(penalty = minOf(it.penalty, wholeStrokeFloor)) to
                        slotStroke.syllableAlignment(it.spelling, PinyinSyllables.valid)
                }
            } else emptyList()
            for (path in paths) {
                expanded.add(path)
                for ((alternate, alignment) in alternatives) {
                    expanded.add(replace(path, stroke, alternate, alignment))
                }
                if (slotStroke != null) for ((alternate, alignment) in slotAlternatives) {
                    expanded.add(replace(path, slotStroke, alternate, alignment))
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

    private fun validGlideAlternative(alternate: PinyinGlide.Alternative): Boolean =
        alternate.penalty.isFinite() && alternate.penalty <= 0 &&
            alternate.spelling.isNotEmpty() && alternate.spelling.all { it in 'a'..'z' }

    private fun replace(
        path: Spelling,
        stroke: PinyinGlide.Stroke,
        alternate: PinyinGlide.Alternative,
        alignment: List<Pair<Int, Int>> = stroke.syllableAlignment(alternate.spelling, PinyinSyllables.valid),
    ): Spelling {
        val text = path.text.replaceRange(stroke.start, stroke.end, alternate.spelling)
        val replacementEnd = stroke.start + alternate.spelling.length
        val positions = IntArray(text.length + 1)
        path.offsets.copyInto(positions, endIndex = stroke.start + 1)
        path.offsets.copyInto(positions, destinationOffset = replacementEnd + 1, startIndex = stroke.end + 1)
        positions.fill(-1, fromIndex = stroke.start + 1, toIndex = replacementEnd + 1)
        for ((original, replacement) in alignment) {
            if (replacement in 1..alternate.spelling.length) {
                positions[stroke.start + replacement] = path.offsets[stroke.start + original]
            }
        }
        // Inside a syllable, use its end as the first safe offset to resume at.
        var next = path.offsets[stroke.end]
        for (i in replacementEnd downTo stroke.start + 1) {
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
        modelRevision++
        glideResults.clear()
        shortResults.clear()
        val needsReset = store !== syncedStoreRef ||
            (store != null && store.isEmptyFor(PinyinLearning.NAMESPACE) && syncedWordCounts.isNotEmpty())
        syncedStoreRef = store
        syncedRevision = rev
        syncedPersonalRef = personal
        synchronized(sentenceLock) {
            resetSentenceScores()
            try {
                if (needsReset && (syncedWordCounts.isNotEmpty() || syncedPairs.isNotEmpty())) {
                    updateNativeHistory(LibimeNative::clearUserHistory)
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
                                updateNativeHistory { LibimeNative.addUserWord(it, fullPy, word, count - prevCount) }
                                syncedWordCounts[key] = count
                            }
                        }
                    }
                    for ((prev, word) in store.allPairsFor(PinyinLearning.NAMESPACE)) {
                        val key = "$prev\u0000$word"
                        if (syncedPairs.add(key)) {
                            updateNativeHistory { LibimeNative.addUserPair(it, prev, word) }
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
                            updateNativeHistory { LibimeNative.addUserWord(it, fullPy, word, (count - prevCount).coerceAtLeast(1)) }
                            syncedWordCounts[key] = count
                        }
                    }
                }
            } catch (_: UnsatisfiedLinkError) {
                // Gracefully tolerate older native libraries that predate addUserWord/addUserPair.
            }
        }
    }

    private inline fun updateNativeHistory(update: (Long) -> Unit) {
        update(handle)
        if (sentenceHandle == 0L) return
        try {
            update(sentenceHandle)
        } catch (_: Exception) {
            replaceSentenceHandleLocked(0L)
        }
    }

    internal fun decode(
        buffer: String,
        context: String?,
        strokes: List<PinyinGlide.Stroke>,
        repairs: List<PinyinGlide.Stroke>,
        limit: Int,
        lockedPrefixEnd: Int = 0,
        lockedSyllables: List<String> = emptyList(),
        checkActive: (() -> Unit)? = null,
        finishingGlide: Boolean = false,
        warmNativeOnly: Boolean = false,
    ): List<Lattice.Cand>? {
        if (!available || buffer.isEmpty() || buffer.length > 144 || buffer.any { it !in 'a'..'z' && it != '\'' }) return null
        val revision = synchronized(this) {
            if (!available) return null
            syncUserHistoryLocked()
            modelRevision
        }
        return try {
            val words = context?.takeIf { it.isNotEmpty() }?.let { arrayOf(it) } ?: emptyArray()
            class Entry(val cand: Lattice.Cand, val pathRank: Int, val pathPenalty: Double, val itemRank: Int)
            val entries = ArrayList<Entry>()
            val trimmed = buffer.trim('\'')
            val singleValidTap = strokes.isEmpty() && '\'' !in trimmed && trimmed in PinyinSyllables.valid
            val allValidTap = strokes.isEmpty() && PinyinComposer.isAllValidSyllables(trimmed)
            val literalFlags = fuzzyFlags(allowTypoCorrection = false)
            val typoFlags = fuzzyFlags(allowTypoCorrection = true)
            val paths = if (strokes.isEmpty()) {
                spellings(buffer, strokes, repairs, lockedPrefixEnd)
            } else {
                android.os.Trace.beginSection("WM:pinyinGlide/hanziPaths")
                try {
                    spellings(buffer, strokes, repairs, lockedPrefixEnd)
                } finally {
                    android.os.Trace.endSection()
                }
            }
            val nativeLimit = limit.coerceIn(1, 128)
            if (finishingGlide && strokes.isNotEmpty() && buffer.length >= 32 && paths.size >= 4) {
                fillFinalGlideCache(paths, words, nativeLimit, literalFlags, revision, checkActive)
            }
            for ((pathRank, path) in paths.withIndex()) {
                checkActive?.invoke()
                // Let sentence scoring use LibIME between conversion paths.
                val fields = synchronized(this) {
                    checkActive?.invoke()
                    if (revision != modelRevision) return null
                    val useFlags = when {
                        strokes.isNotEmpty() || singleValidTap -> literalFlags
                        !allValidTap || pathRank > 0 -> typoFlags
                        else -> {
                            // Enable typo correction when literal decoding finds no natural phrase.
                            val probe = decodeCandidatesLocked(path.text, words, 1, literalFlags)
                            val sylCount = PinyinSyllables.segment(trimmed, PinyinSyllables.valid).size.coerceAtLeast(2)
                            val literalFullOk = probe.size >= 4 &&
                                probe[1].toInt().coerceIn(0, path.text.length) == path.text.length &&
                                probe[3].toDouble() >= -4.8 * sylCount
                            if (literalFullOk) literalFlags else typoFlags
                        }
                    }
                    decodeCandidatesLocked(path.text, words, nativeLimit, useFlags, glide = strokes.isNotEmpty())
                }
                if (warmNativeOnly) continue
                for (index in fields.indices step 4) {
                    val end = fields[index + 1].toInt().coerceIn(0, path.text.length)
                    val consumed = path.offsets[end]
                    if (consumed == 0) continue
                    val segmented = fields[index + 2]
                    val reading = segmented.replace("'", "")
                    if (!matchesLockedPrefix(reading, lockedSyllables)) continue
                    val cand = Lattice.Cand(
                        fields[index],
                        consumed,
                        fields[index + 3].toDouble() * ln(10.0) + path.penalty,
                        reading,
                        path.text != buffer,
                        if (path.text != buffer) path.text.substring(end) else null,
                        segmentedReading = segmented,
                    )
                    entries.add(Entry(cand, pathRank, path.penalty, index / 4))
                }
            }
            if (warmNativeOnly) return null
            // Full-buffer multi-char N-best sentences share the same LM score scale (with </s>),
            // so comparing score across spelling/repair paths is valid.
            // Match Gboard: keep only 1 full sentence for 4+ char inputs, 2 for 3-char inputs,
            // and up to MAX_FULL_SENTENCES (5) for 2-char words so long sentences do not crowd out
            // 2–3 char prefix words and single characters.
            var fullMultiAll = entries.filter {
                val c = it.cand
                (c.remainder?.isEmpty() ?: (c.consumed == buffer.length)) &&
                    c.text.codePointCount(0, c.text.length) > 1
            }.sortedByDescending { it.cand.score }
                .map { it.cand }
                .distinctBy { it.text }
            // For sparse collocations, compare one verified neighbouring
            // spelling using the same context, flags and score scale.
            val best = fullMultiAll.firstOrNull()
            val repair = if (strokes.isNotEmpty() && best != null) {
                sentenceContext?.repair(buffer, lockedPrefixEnd, best)
            } else null
            if (best != null && repair != null && repair.input.length <= 144 &&
                strokes.any { it.start <= repair.edit && repair.edit < it.end && it.matches(buffer) }
            ) {
                checkActive?.invoke()
                val fields = synchronized(this) {
                    if (revision != modelRevision) return null
                    decodeCandidatesLocked(repair.input, words, 1, literalFlags, glide = true)
                }
                if (fields.size >= 4 && fields[0] == repair.expected && fields[1].toInt() == repair.input.length &&
                    matchesLockedPrefix(fields[2].replace("'", ""), lockedSyllables)
                ) {
                    // Capped class backoff (4% vs ~0.085% corpus baseline)
                    // less the cost of editing one otherwise valid syllable.
                    val score = fields[3].toDouble() * ln(10.0) + ln(0.04 / 0.00085) - 1.8
                    if (score > best.score) {
                        fullMultiAll = listOf(Lattice.Cand(fields[0], buffer.length, score,
                            fields[2].replace("'", ""), corrected = true, segmentedReading = fields[2])) +
                            fullMultiAll.filterNot { it.text == fields[0] }
                    }
                }
            }
            fullMultiAll = sentenceContext?.rerank(fullMultiAll) ?: fullMultiAll
            checkActive?.invoke()
            // KenLM gets one preceding word. Pumpkin can use the whole Han suffix.
            CjkConfig.pinyinDecodingMode.wordChoiceModel?.let { model ->
                fullMultiAll = PumpkinReranker.rerank(fullMultiAll, CjkContext.before.ifEmpty { context }, model)
            }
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
            val result = ordered.distinctBy { it.text }.take(limit)
            // Only immutable Kotlin candidates remain. Native model writers invalidate
            // the revision before an update, so a scorer need not release its handle here.
            result.takeIf { available && revision == modelRevision }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            lastError = error.message
            null
        } catch (error: LinkageError) {
            lastError = error.message
            null
        }
    }

    private fun fillFinalGlideCache(
        paths: List<Spelling>,
        words: Array<String>,
        limit: Int,
        flags: Int,
        revision: Long,
        checkActive: (() -> Unit)?,
    ) {
        val missing = synchronized(this) {
            if (revision != modelRevision) return
            paths.map { CandidateQuery(it.text, words.firstOrNull(), limit, flags) }
                .filterNot(glideResults::containsKey)
        }
        if (missing.size < 4) return
        val otherPaths = missing.filterIndexed { index, _ -> index % 2 != 0 }
        val other = FutureTask {
            synchronized(sentenceLock) {
                if (sentenceHandle == 0L || revision != modelRevision) emptyMap() else {
                    otherPaths.associateWith { path ->
                        checkActive?.invoke()
                        android.os.Trace.beginSection("WM:pinyinGlide/nativeHanziParallel")
                        try {
                            LibimeNative.decodeGlide(sentenceHandle, path.spelling, words, limit, flags)
                        } finally {
                            android.os.Trace.endSection()
                        }
                    }
                }
            }
        }
        finalGlideWorker.execute(other)
        try {
            for (index in missing.indices step 2) {
                checkActive?.invoke()
                synchronized(this) {
                    if (revision != modelRevision) return
                    decodeCandidatesLocked(missing[index].spelling, words, limit, flags, glide = true)
                }
            }
            val converted = other.get()
            synchronized(this) {
                if (revision == modelRevision) glideResults.putAll(converted)
            }
        } catch (error: ExecutionException) {
            (error.cause as? CancellationException)?.let { throw it }
            // A scoring-instance failure leaves these paths to the conversion instance.
        } finally {
            other.cancel(false)
        }
    }

    private fun decodeCandidatesLocked(
        spelling: String,
        words: Array<String>,
        limit: Int,
        flags: Int,
        glide: Boolean = false,
    ): Array<String> {
        val cache = when {
            glide -> glideResults
            spelling.length <= 20 && limit <= 32 -> shortResults
            else -> return LibimeNative.decode(handle, spelling, words, limit, flags)
        }
        val key = CandidateQuery(spelling, words.firstOrNull(), limit, flags)
        // JNI applies the limit only after ranking, emitting four fields per
        // candidate. A prepared grid already contains the exact strip prefix.
        if (glide && limit < 128) {
            cache[key.copy(limit = 128)]?.let { wide ->
                return if (wide.size <= limit * 4) wide else wide.copyOfRange(0, limit * 4)
            }
        }
        return cache.getOrPut(key) {
            android.os.Trace.beginSection(if (glide) "WM:pinyinGlide/nativeHanzi" else "WM:pinyin/nativeShortQuery")
            try {
                if (glide) LibimeNative.decodeGlide(handle, spelling, words, limit, flags)
                else LibimeNative.decode(handle, spelling, words, limit, flags)
            } finally {
                android.os.Trace.endSection()
            }
        }
    }

    /** Fast top-1 sentence log-probability (in nats) for rescoring multi-syllable glide paths. */
    internal fun sentenceScore(pinyin: String, context: String?): Double? {
        if (!available || pinyin.isEmpty() || pinyin.length > PinyinSyllableGlideDecoder.MAX_STROKE_SYLLABLES * 7 - 1) return null
        val key = pinyin to context
        sentenceScores[key]?.let { return it.takeUnless(Double::isNaN) }
        synchronized(sentenceLock) {
            if (sentenceHandle != 0L) return sentenceScoreLocked(sentenceHandle, key)
        }
        return synchronized(this) {
            if (!available) return@synchronized null
            synchronized(sentenceLock) {
                sentenceScoreLocked(sentenceHandle.takeIf { it != 0L } ?: handle, key)
            }
        }
    }

    private fun sentenceScoreLocked(target: Long, key: Pair<String, String?>): Double? {
        sentenceScores[key]?.let { return it.takeUnless(Double::isNaN) }
        android.os.Trace.beginSection("WM:pinyinGlide/nativeSentenceScore")
        val score = try {
            readSentenceScore(target, key.first, key.second)
        } finally {
            android.os.Trace.endSection()
        }
        cacheSentenceScoreLocked(key, score ?: Double.NaN)
        return score
    }

    private fun cacheSentenceScoreLocked(key: Pair<String, String?>, score: Double) {
        if (sentenceScores.containsKey(key)) return
        if (sentenceScoreOrder.size == SENTENCE_SCORE_CACHE_LIMIT) {
            sentenceScores.remove(sentenceScoreOrder.removeFirst())
        }
        sentenceScoreOrder.addLast(key)
        sentenceScores[key] = score
    }

    internal fun sentenceScoresForGlide(
        sortedReadings: List<String>,
        context: String?,
        checkActive: (() -> Unit)?,
    ): Map<String, Double> {
        val cache = sentenceScores
        val revision = modelRevision
        val results = HashMap<String, Double>(sortedReadings.size)
        val missing = sortedReadings.filter { reading ->
            val score = cache[reading to context]
            if (score != null) results[reading] = score
            score == null
        }
        if (missing.size < 8 || synchronized(sentenceLock) { sentenceHandle == 0L }) return emptyMap()

        // Keep each half contiguous so both native lattices can reuse prefixes.
        val split = (missing.size + 1) / 2
        val other = FutureTask<Map<String, Double>> {
            val scores = HashMap<String, Double>(missing.size - split)
            for (index in split until missing.size) {
                checkActive?.invoke()
                val reading = missing[index]
                val score = synchronized(this) {
                    checkActive?.invoke()
                    if (!available || revision != modelRevision) return@FutureTask emptyMap()
                    android.os.Trace.beginSection("WM:pinyinGlide/nativeSentenceParallel")
                    try {
                        readSentenceScore(handle, reading, context)
                    } finally {
                        android.os.Trace.endSection()
                    }
                }
                scores[reading] = score ?: Double.NaN
            }
            scores
        }
        finalGlideWorker.execute(other)
        try {
            for (index in 0 until split) {
                checkActive?.invoke()
                val reading = missing[index]
                results[reading] = sentenceScore(reading, context) ?: Double.NaN
            }
            val otherScores = other.get()
            checkActive?.invoke()
            return synchronized(sentenceLock) {
                if (revision != modelRevision || cache !== sentenceScores) return@synchronized emptyMap()
                for ((reading, score) in otherScores) cacheSentenceScoreLocked(reading to context, score)
                results.putAll(otherScores)
                results
            }
        } catch (error: ExecutionException) {
            (error.cause as? CancellationException)?.let { throw it }
            return emptyMap()
        } finally {
            other.cancel(false)
        }
    }

    private fun readSentenceScore(target: Long, pinyin: String, context: String?): Double? {
        return try {
            val score = LibimeNative.scoreSentence(target, pinyin, context?.takeIf { it.isNotEmpty() })
            score.takeIf { it.isFinite() }?.times(ln(10.0))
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
    external fun scoreSentence(handle: Long, spelling: String, previousWord: String?): Double
    external fun decode(handle: Long, spelling: String, contextWords: Array<String>, limit: Int, flags: Int): Array<String>
    external fun decodeGlide(handle: Long, spelling: String, contextWords: Array<String>, limit: Int, flags: Int): Array<String>
}
