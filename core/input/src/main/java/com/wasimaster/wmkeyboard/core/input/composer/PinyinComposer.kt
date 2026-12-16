package com.wasimaster.wmkeyboard.core.input.composer

import com.wasimaster.wmkeyboard.core.input.composer.PinyinGlide.remaining
import kotlin.math.ln

/**
 * Chinese Pinyin input. The roman buffer is toneless pinyin (or Double Pinyin
 * key codes), shown in the composing region, and the strip offers Hanzi/word
 * candidates from the pinyin→Hanzi pack ([isConversion] + [candidates]).
 *
 * The buffer is split into syllables so a multi-syllable reading like `nihao`
 * offers both the whole-phrase 你好 and the leading-syllable 你/尼/…, each
 * remembering how many *input* chars it consumed ([consumedFor]) so the service
 * commits that prefix and re-converts the tail. Three [CjkConfig] knobs feed in
 * at call time: Double Pinyin ([DoublePinyin]) changes how the buffer segments,
 * Jianpin ([Jianpin]) lets a bare initial stand in for a whole syllable, and
 * Fuzzy Pinyin ([PinyinFuzzy]) widens each syllable's lookup. With no dictionary
 * match the raw pinyin commits, so the buffer never traps the user.
 *
 * Beyond the reading itself: the word before the caret ([CjkContext]) is
 * the context the first word is scored after; phrases the user built pick by
 * pick are learned as words, and what they write after what as word pairs
 * ([PinyinLearning]);
 * `rq`, `sj`, `xq` and `v` + a number type dates and numerals
 * ([PinyinShortcuts]); a backtick and stroke letters (`` `hs ``) narrow the
 * list to characters written with those first strokes; and once a buffer is
 * committed, [predictions] offers what usually comes next.
 */
object PinyinComposer : Composer {

    override val isTransliterating: Boolean get() = true
    override val isConversion: Boolean get() = true
    override val missingPack: String? get() = if (libimeDecoding && LibimePinyin.available) null else CjkDictionaries.missingPinyin
    override val improvingPack: String? get() = if (libimeDecoding && LibimePinyin.available) null else CjkDictionaries.missingPinyinNgrams
    override val readsLatinLetters: Boolean get() = true

    /** A mistyped letter in the middle is fixed where it is (#1106). */
    override val editsReadingInPlace: Boolean get() = true

    private const val NAMESPACE = PinyinLearning.NAMESPACE

    private const val LIMIT = 12

    /**
     * How deep [consumedFor] ranks. The expanded grid shows far more than the
     * strip, and a candidate the user can tap but the ranking cannot find would
     * fall through to "consumed the whole buffer" and swallow their text.
     */
    private const val LOOKUP_LIMIT = 128
    private const val EXPANDED_LIMIT = 512
    private const val MAX_EXPANDED_GROUPS = 12
    private const val MAX_GROUP_SINGLE_CHARS = 64
    private const val GLIDE_STRIP_LIMIT = 16
    private const val RAIL_TAIL_LIMIT = 48

    /** Fuzzy variants offered per syllable, beyond the one actually typed. */
    private const val FUZZY_VARIANTS = 2

    /**
     * What a fuzzy syllable costs, per syllable that differs from what was typed.
     * An exact match therefore loses only to a fuzzy word about seven times more
     * probable, and a one-syllable slip outranks a three-syllable one.
     */
    private val FUZZY_PENALTY = ln(0.15)

    /**
     * What an abbreviated syllable costs. Most of the time this decides nothing
     * — a bare `h` has no exact reading, so every option pays the same — and the
     * real ordering comes from the decoder's word cost: a phrase covering N
     * units always beats N stitched single characters, and a unit typed in full
     * pays nothing at all, which is what puts exact > mixed > pure jianpin. It
     * only discriminates on `a`, `e` and `o`, which are both a syllable and an
     * initial: typed alone, the exact 啊 should lead the abbreviated 爱.
     */
    private val PARTIAL_PENALTY = ln(0.15)

    /** Stitched whole-buffer readings offered beyond the best path (#405). */
    private const val STITCH_CANDIDATES = 3

    /**
     * Shortest buffer worth stitching, in units, and only where it is
     * abbreviated. A fully spelled-out buffer is already decoded correctly —
     * offering 呢好 under 你好 for `nihao` would be noise — and at two units
     * the alternatives are worth less than the strip slots they would cost:
     * `bj` means 北京 and `zg` means 中国, and stitching two single characters
     * there pushes those down for 不就 and 在个. From three units the
     * dictionary runs out of whole phrases and stitching is the only way to
     * reach 我的妈妈 or 我不喜欢你 without a word-pair model.
     */
    private const val MIN_STITCH_UNITS = 3

    /**
     * What reading a mistyped key as its neighbour costs (#580): `xiqn` is
     * `xian` with the `a` missed, and a stretch typed that way also reads as
     * initials, which is worth keeping. At ln(0.05) the repair wins only where
     * the initials make nothing likelier.
     */
    private val TYPO_PENALTY = ln(0.05)

    /**
     * Two keys typed the wrong way round (`qign`): a likelier slip than a
     * wrong key, libime's "advanced typo", so it costs half as much.
     */
    private val SWAP_PENALTY = ln(0.1)

    /**
     * A letter over the space bar typed for it, between two syllables
     * (#1107): `nihaobwoshi`. Likelier than a wrong key in a syllable, since
     * the thumb was aiming at the widest key on the board, and still enough
     * that a reading of the letter as an initial wins where it makes sense.
     */
    private val SLIP_PENALTY = ln(0.1)

    /** One key too many (`zhonng`) or one too few (`zhng`): the least likely repair. */
    private val EXTRA_PENALTY = ln(0.03)

    /**
     * Another spelling of a syllable ([PinyinSpellings.aliases]): `lue`,
     * `jv`, `liou`, `bagn`. Deliberate or nearly so, so it costs little; only
     * enough that where the same letters also spell real syllables, those lead.
     */
    private val ALIAS_PENALTY = ln(0.6)

    /** Marks a stroke filter in the buffer: `nihao` + `` ` `` + strokes. */
    private const val STROKE_MARK = '`'

    /** The letter under each digit of the number row, `0` first: every pinyin layout here is QWERTY. */
    private const val NUMBER_ROW_LETTERS = "pqwertyuio"

    /**
     * Stroke letters after [STROKE_MARK], to the stroke table's digits:
     * 横 h, 竖 s, 撇 p, 点 d or n (捺), 折 z — the letters fcitx and Sogou use.
     */
    private val STROKE_LETTERS = mapOf('h' to '1', 's' to '2', 'p' to '3', 'd' to '4', 'n' to '4', 'z' to '5')

    /** How the composing region draws each stroke digit. */
    private const val STROKE_GLYPHS = "一丨丿丶乙"

    /** Longest context suffix [predictions] looks a follower up for. */
    private const val PREDICT_CONTEXT = 4

    /**
     * What finishing a word costs against a word that follows one (无 → 聊
     * from 无聊 against 无 → 法), in nats: a completion is half the evidence.
     */
    private val COMPLETION_COST = ln(0.5)

    /**
     * Buffer length, in syllables, past which the lattice gives way to plain
     * prefix lookup. Nobody types two dozen syllables without committing, and the
     * bound is what keeps a pathological buffer off the frame budget.
     */
    private const val MAX_LATTICE_UNITS = 24

    /**
     * The composing region shows the pinyin — translated from key codes in
     * Double Pinyin — and a stroke filter as the strokes themselves.
     */
    override fun composeBuffer(buffer: String): String {
        val cut = buffer.indexOf(STROKE_MARK)
        if (cut >= 0) {
            val strokes = strokeDigits(buffer.substring(cut + 1)).map { STROKE_GLYPHS[it - '1'] }.joinToString("")
            return composeBuffer(buffer.substring(0, cut)) + " " + strokes
        }
        val table = doublePinyinTable()
        if (table != null) return DoublePinyin.translate(buffer.lowercase(), table, PinyinSyllables.valid)
        val lower = buffer.lowercase()
        if (lower.isEmpty() || (CjkConfig.pinyinShortcuts && PinyinShortcuts.isNumber(lower))) return lower
        val (locked, unlocked) = previewParts(lower)
        return when {
            locked.isEmpty() -> unlocked.ifEmpty { lower }
            unlocked.isEmpty() -> locked
            else -> "$locked'$unlocked"
        }
    }

    /**
     * Splits the current composing buffer into (lockedSyllablesPreview, unlockedSyllablesPreview)
     * with `'` syllable boundaries so the composing preview bar can highlight locked syllables
     * separately from the remaining decoded syllables.
     */
    fun previewParts(buffer: String): Pair<String, String> {
        val lower = buffer.lowercase()
        if (lower.isEmpty() || !fullPinyin) return "" to lower
        if (CjkConfig.pinyinShortcuts && PinyinShortcuts.isNumber(lower)) return "" to lower
        val cut = lower.indexOf(STROKE_MARK)
        val raw = if (cut >= 0) lower.substring(0, cut) else lower
        val (curLockedEnd, locked) = activeLockFor(raw)
        val lockedText = locked.joinToString("'")
        val tail = raw.substring(curLockedEnd).trimStart('\'')
        if (tail.isEmpty()) return lockedText to ""
        // Prefer the top-1 decoded candidate's reading ONLY when the entire unlocked tail
        // comes from glide strokes (full Pinyin). Any tapped letters (pure tap or mixed
        // tap + glide, before or after a glide) stay literal until the user picks a syllable/word.
        val matchingStrokes = if (enhancedDecoding) glideStrokes.filter { it.matches(raw) } else emptyList()
        val tailOffset = raw.length - tail.length
        val tailFullyGlided = matchingStrokes.isNotEmpty() && (tailOffset until raw.length).all { idx ->
            raw[idx] == '\'' || matchingStrokes.any { idx in it.start until it.end }
        }
        val tailReading = if (tailFullyGlided) {
            val topCand = ranked(raw, expanded = false).firstOrNull { !it.special }
            val topReading = if (topCand != null && topCand.consumed >= raw.length && topCand.remainder.isNullOrEmpty()) {
                topCand.segmentedReading ?: topCand.reading
            } else {
                ""
            }
            val lockedJoined = if (topCand?.segmentedReading != null) lockedText else locked.joinToString("")
            if (lockedJoined.isNotEmpty() && topReading.startsWith(lockedJoined)) {
                topReading.substring(lockedJoined.length)
            } else if (lockedJoined.isEmpty()) {
                topReading
            } else {
                ""
            }
        } else {
            ""
        }
        val segmentedTail = segmentForPreview(tailReading.ifEmpty { tail })
        return lockedText to segmentedTail
    }

    /**
     * Segments a contiguous lowercase Pinyin chunk into valid syllables, preferring
     * fewer syllables and consonant-initial splits (e.g. `de'ne` over `den'e`).
     * Unmatched initials/typos (e.g. `w`, `q`, `sh`) step forward individually rather
     * than leaving the entire remainder unsegmented.
     */
    private fun segmentFullPinyinDp(part: String, valid: Set<String>): List<String> {
        val n = part.length
        if (n == 0) return emptyList()
        val bestScore = IntArray(n + 1) { Int.MAX_VALUE }
        val prevIdx = IntArray(n + 1) { -1 }
        bestScore[0] = 0
        for (i in 0 until n) {
            val cur = bestScore[i]
            if (cur == Int.MAX_VALUE) continue
            for (len in 1..minOf(6, n - i)) {
                val syl = part.substring(i, i + len)
                if (syl !in valid) continue
                val bareVowelPenalty = if (syl[0] in "aeo") 1 else 0
                val cand = cur + 100 + bareVowelPenalty
                if (cand < bestScore[i + len]) {
                    bestScore[i + len] = cand
                    prevIdx[i + len] = i
                }
            }
            // Allow digraph initial (`zh`/`ch`/`sh`) or single-letter fallback so mid-buffer
            // initials/typos (e.g. `nihaoshge`, `wbxh`, `liqnbijiaoda`) never collapse the tail.
            if (i + 2 <= n) {
                val di = part.substring(i, i + 2)
                if (di == "zh" || di == "ch" || di == "sh") {
                    val cand = cur + 15_000
                    if (cand < bestScore[i + 2]) {
                        bestScore[i + 2] = cand
                        prevIdx[i + 2] = i
                    }
                }
            }
            val singleCand = cur + 10_000
            if (singleCand < bestScore[i + 1]) {
                bestScore[i + 1] = singleCand
                prevIdx[i + 1] = i
            }
        }
        val segs = ArrayList<String>()
        var pos = n
        while (pos > 0 && prevIdx[pos] >= 0) {
            segs.add(part.substring(prevIdx[pos], pos))
            pos = prevIdx[pos]
        }
        segs.reverse()
        return segs
    }

    internal fun segmentForLibime(text: String): String = segmentForPreview(text.lowercase())

    /** Formats a live mid-glide Pinyin spelling into space-separated syllables for the preview pill. */
    fun formatLiveGlidePreview(spelling: String): String =
        segmentForPreview(spelling.lowercase()).replace('\'', ' ').trim()

    private fun segmentForPreview(text: String): String {
        if (text.isEmpty()) return ""
        val parts = text.split('\'').filter { it.isNotEmpty() }
        val out = ArrayList<String>()
        val valid = PinyinSyllables.valid
        for (part in parts) {
            out.addAll(segmentFullPinyinDp(part, valid))
        }
        return if (out.isEmpty()) text else out.joinToString("'")
    }

    /**
     * A backtick after a reading starts a stroke filter, and a `v` number
     * takes its digits and one decimal point.
     */
    override fun buffersChar(c: Char, composing: CharSequence): Boolean = when {
        c == STROKE_MARK -> composing.isNotEmpty() && STROKE_MARK !in composing && !PinyinShortcuts.isNumber(composing.toString())
        CjkConfig.pinyinShortcuts && PinyinShortcuts.continuesNumber(composing, c) -> true
        else -> false
    }

    override fun backspaceBuffer(buffer: String): String =
        if (takesSyllables(buffer) || takesFullPinyinSyllables(buffer)) {
            backspaceReading(buffer, buffer.length).first
        } else {
            super.backspaceBuffer(buffer)
        }

    /**
     * With Double Pinyin syllable backspace on, a press takes the Double Pinyin
     * syllable before [caret]. In full Pinyin at the end of the reading (when no
     * locked syllables remain, handled by the service), a press removes the last
     * previewed syllable instead of a single letter. A stroke filter is typed a
     * stroke at a time, so past its mark a press takes one character as ever.
     */
    override fun backspaceReading(buffer: String, caret: Int): Pair<String, Int> {
        val mark = buffer.indexOf(STROKE_MARK)
        val reading = if (mark < 0) buffer.length else mark
        if (caret > reading) {
            return buffer.removeRange(maxOf(caret - 1, 0), caret) to maxOf(caret - 1, 0)
        }
        if (takesSyllables(buffer)) {
            val (left, at) = DoublePinyin.backspaceSyllable(buffer.substring(0, reading), caret)
            return (if (left.isEmpty()) "" else left + buffer.substring(reading)) to at
        }
        if (takesFullPinyinSyllables(buffer) && caret == reading && reading > 0) {
            val left = backspaceFullPinyinSyllable(buffer.substring(0, reading))
            return (if (left.isEmpty()) "" else left + buffer.substring(reading)) to left.length
        }
        return buffer.removeRange(maxOf(caret - 1, 0), caret) to maxOf(caret - 1, 0)
    }

    /** Whether [buffer] is Double Pinyin with [CjkConfig.doublePinyinBackspace] on: not a `v` number. */
    private fun takesSyllables(buffer: String): Boolean =
        CjkConfig.doublePinyinBackspace && doublePinyinTable() != null &&
            !(CjkConfig.pinyinShortcuts && PinyinShortcuts.isNumber(buffer))

    /** Whether [buffer] is full Pinyin (not a `v` number) eligible for last-syllable backspace. */
    private fun takesFullPinyinSyllables(buffer: String): Boolean =
        fullPinyin && !(CjkConfig.pinyinShortcuts && PinyinShortcuts.isNumber(buffer))

    /** Drops the last syllable (or trailing unfinished fragment) from a full Pinyin reading. */
    private fun backspaceFullPinyinSyllable(raw: String): String {
        val trimmed = raw.trimEnd('\'')
        if (trimmed.isEmpty()) return ""
        val sep = trimmed.lastIndexOf('\'')
        val prefix = if (sep >= 0) trimmed.substring(0, sep + 1) else ""
        val tail = if (sep >= 0) trimmed.substring(sep + 1) else trimmed
        val lowerTail = tail.lowercase()
        val valid = PinyinSyllables.valid
        // Prefer the top decoded candidate's final valid syllable boundary when available.
        val topReading = if (libimeDecoding && LibimePinyin.available) {
            ranked(trimmed.lowercase(), expanded = false).firstOrNull { !it.special }
                ?.let { it.segmentedReading ?: it.reading }.orEmpty()
        } else ""
        if (topReading.isNotEmpty()) {
            val segTail = segmentForPreview(topReading)
            val lastSyl = segTail.substringAfterLast('\'')
            if (lastSyl.isNotEmpty() && lastSyl in valid && lowerTail.endsWith(lastSyl)) {
                return (prefix + tail.substring(0, tail.length - lastSyl.length)).trimEnd('\'')
            }
        }
        // Fallback: DP segmentation with single-letter/digraph fallback so mid-buffer
        // initials or typos never cause a single backspace to delete multiple syllables.
        val segs = segmentFullPinyinDp(lowerTail, valid)
        val dropLen = segs.lastOrNull()?.length?.coerceIn(1, tail.length) ?: 1
        return (prefix + tail.substring(0, tail.length - dropLen)).trimEnd('\'')
    }

    /** The stroke digits a filter's letters spell; anything else is dropped. */
    private fun strokeDigits(letters: String): String =
        letters.lowercase().mapNotNull { STROKE_LETTERS[it] ?: it.takeIf { d -> d in '1'..'5' } }.joinToString("")

    /**
     * The keys as pressed. In Double Pinyin the composing region shows the
     * pinyin they spell (`nihc` as *nihao*), but Enter is "write what I typed",
     * so it is what goes in (#514). In full pinyin the two are the same.
     */
    override fun typedReading(buffer: String): String = buffer

    override fun candidates(buffer: String): List<String> = candidates(buffer, LIMIT)

    override fun candidates(buffer: String, limit: Int): List<String> =
        ranked(buffer.lowercase(), expanded = limit > GLIDE_STRIP_LIMIT).take(limit).map { it.text }

    /** Rank a stroke in progress without storing it in the composing session. */
    fun previewGlideCandidates(
        buffer: String,
        stroke: PinyinGlide.Stroke,
        checkActive: (() -> Unit)? = null,
    ): List<String> =
        ranked(buffer.lowercase(), pendingStroke = stroke.takeIf { it.end == buffer.length }, checkActive = checkActive)
            .take(GLIDE_STRIP_LIMIT).map { it.text }

    val fullPinyin: Boolean get() = doublePinyinTable() == null
    val enhancedDecoding: Boolean get() = fullPinyin && CjkConfig.pinyinDecodingMode != PinyinDecodingMode.ORIGINAL
    private val libimeDecoding: Boolean get() = enhancedDecoding && CjkConfig.pinyinDecodingMode.let {
        it == PinyinDecodingMode.LIBIME || it.wordChoiceModel != null
    }
    val expandedCandidateLimit: Int get() = EXPANDED_LIMIT
    val quickCandidateLimit: Int get() = GLIDE_STRIP_LIMIT
    fun hasGlideEvidence(buffer: String): Boolean = enhancedDecoding && glideStrokes.any { it.matches(buffer) }

    private fun initialSyllableOf(
        candidate: Cand,
        singleCharacters: MutableMap<String, Set<String>>,
    ): String? {
        if (candidate.special || candidate.source.isEmpty()) return null
        if (candidate.initialReading != null) return candidate.initialReading
        candidate.segmentedReading?.substringBefore("'")?.takeIf { it in PinyinSyllables.valid }?.let { return it }
        val dictionary = CjkDictionaries.pinyin
        val first = candidate.source.substring(0, candidate.source.offsetByCodePoints(0, 1))
        val reading = candidate.reading.substringBefore('\'')
        // The decoder returns a joined reading: xi + an and xian are both
        // "xian". The first Hanzi distinguishes 西 from 先 in that case.
        val syllables = (minOf(6, reading.length) downTo 1)
            .map { reading.take(it) }
            .filter { it in PinyinSyllables.valid }
        return syllables.firstOrNull { syllable ->
            first in singleCharacters.getOrPut(syllable) {
                dictionary.exact(syllable).filter { it.codePointCount(0, it.length) == 1 }.toSet()
            }
        } ?: syllables.firstOrNull()
    }

    /** The leading syllable beside each candidate in the expanded full Pinyin panel. */
    fun candidateInitialReadings(buffer: String, limit: Int): List<String?> {
        if (!fullPinyin) return emptyList()
        val lower = buffer.lowercase()
        val locked = activeLockFor(lower).second
        val singleCharacters = HashMap<String, Set<String>>()
        return ranked(lower, expanded = limit > GLIDE_STRIP_LIMIT).take(limit).map { candidate ->
            if (locked.isEmpty()) initialSyllableOf(candidate, singleCharacters)
            else nextUnlockedSyllable(candidate, locked)
        }
    }

    private fun nextUnlockedSyllable(candidate: Cand, locked: List<String>): String? {
        if (candidate.special) return null
        val valid = PinyinSyllables.valid
        candidate.segmentedReading?.let { reading ->
            // Keep the decoder's xi'an distinct from xian after each lock.
            val parts = reading.split("'")
            if (parts.take(locked.size) != locked) return null
            return parts.getOrNull(locked.size)?.takeIf { it in valid }
        }
        val reading = candidate.reading.replace("'", "")
        val prefix = locked.joinToString("")
        if (!reading.startsWith(prefix)) return null
        return segmentFullPinyinDp(reading.substring(prefix.length), valid).firstOrNull()?.takeIf { it in valid }
    }

    /** Leading syllables for the first UNLOCKED syllable of [buffer], ordered by probability descending. */
    override fun readings(buffer: String): List<String> {
        if (!fullPinyin || buffer.isEmpty()) return emptyList()
        val lower = buffer.lowercase()
        if (STROKE_MARK in lower || (CjkConfig.pinyinShortcuts && PinyinShortcuts.isNumber(lower))) return emptyList()
        val (curLockedEnd, lockedSyllables) = activeLockFor(lower)
        if (curLockedEnd >= lower.length) return emptyList()
        val tail = lower.substring(curLockedEnd).trimStart('\'')
        if (tail.isEmpty()) return emptyList()
        val offset = lower.length - tail.length
        val shiftedStrokes = if (enhancedDecoding) {
            glideStrokes.filter { it.start >= offset }.map { it.copy(start = it.start - offset) }.filter { it.matches(tail) }
        } else emptyList()
        val valid = PinyinSyllables.valid
        val leadStroke = shiftedStrokes.firstOrNull { it.start == 0 }
        val leadSlot = leadStroke?.slots?.firstOrNull { it.start == 0 }
        val strokeReadings = if (leadStroke == null) emptyList() else {
            listOfNotNull(leadSlot?.typed) + leadSlot?.alternatives.orEmpty().map { it.spelling } +
                leadStroke.alternatives.mapNotNull { segmentFullPinyinDp(it.spelling, valid).firstOrNull() }
        }
        if (lockedSyllables.isEmpty()) {
            val groups = candidateInitialGroups(lower, GLIDE_STRIP_LIMIT)
            return (groups + strokeReadings.filter { it in valid }).distinct()
        }
        val shiftedTaps = tapEvidence?.takeIf { enhancedDecoding && it.buffer == lower }?.penalties
            ?.filterKeys { it >= offset }?.mapKeys { (k, _) -> k - offset }.orEmpty()
        val tailRanked = rank(tail, decodingContextWord(), shiftedStrokes, shiftedTaps, RAIL_TAIL_LIMIT, 0, emptyList())
        val fullRanked = ranked(lower, expanded = false)
        val singleCharacters = HashMap<String, Set<String>>()
        class GroupRank(var consumed: Int, var score: Double, val firstIndex: Int)
        val ranks = LinkedHashMap<String, GroupRank>()
        var topSyllable: String? = null
        // First collect the next unlocked syllable from full-buffer candidates (e.g. 决定 -> ding
        // under locked jue'dong) so the left rail always agrees with the preview bar and top strip.
        fullRanked.forEachIndexed { index, candidate ->
            val syl = nextUnlockedSyllable(candidate, lockedSyllables) ?: return@forEachIndexed
            if (topSyllable == null) topSyllable = syl
            val existing = ranks[syl]
            if (existing == null) {
                ranks[syl] = GroupRank(candidate.consumed, candidate.score, index)
            } else if (candidate.consumed > existing.consumed ||
                (candidate.consumed == existing.consumed && candidate.score > existing.score)
            ) {
                existing.consumed = candidate.consumed
                existing.score = candidate.score
            }
        }
        val baseIndex = fullRanked.size
        tailRanked.forEachIndexed { index, candidate ->
            val syllable = initialSyllableOf(candidate, singleCharacters) ?: return@forEachIndexed
            if (topSyllable == null && !candidate.special) topSyllable = syllable
            val existing = ranks[syllable]
            if (existing == null) {
                ranks[syllable] = GroupRank(candidate.consumed, candidate.score, baseIndex + index)
            } else if (candidate.consumed > existing.consumed ||
                (candidate.consumed == existing.consumed && candidate.score > existing.score)
            ) {
                existing.consumed = candidate.consumed
                existing.score = candidate.score
            }
        }
        // Always include both the currently previewed next syllable and the literal leading syllable
        // of the unlocked tail so the syllable shown in the preview is never absent from the left rail.
        val previewNext = previewParts(lower).second.substringBefore('\'').takeIf { it in valid }
        if (previewNext != null && previewNext !in ranks) {
            if (topSyllable == null) topSyllable = previewNext
            ranks[previewNext] = GroupRank(previewNext.length, Double.NEGATIVE_INFINITY, baseIndex + tailRanked.size)
        }
        val literalNext = segmentFullPinyinDp(tail, valid).firstOrNull()?.takeIf { it in valid }
        if (literalNext != null && literalNext !in ranks) {
            ranks[literalNext] = GroupRank(literalNext.length, Double.NEGATIVE_INFINITY, baseIndex + tailRanked.size + 1)
        }
        // Keep the remaining stroke's syllables selectable even when they
        // didn't rank high enough to return a word.
        strokeReadings.forEachIndexed { index, syllable ->
            if (syllable in valid && syllable !in ranks) {
                ranks[syllable] = GroupRank(0, Double.NEGATIVE_INFINITY, baseIndex + tailRanked.size + 2 + index)
            }
        }
        if (ranks.isEmpty()) return emptyList()
        return ranks.entries
            .sortedWith(
                compareByDescending<Map.Entry<String, GroupRank>> { it.key == topSyllable }
                    .thenByDescending { it.value.consumed }
                    .thenByDescending { it.value.score }
                    .thenBy { it.value.firstIndex },
            )
            .map { it.key }
    }

    /** Warm only native queries. No speculative edit, lock change or ranking is published. */
    fun prepareReadingPick(buffer: String, reading: String, active: () -> Boolean) {
        if (!libimeDecoding || !CjkConfig.jianpin || !LibimePinyin.available || !fullPinyin) return
        val lower = buffer.lowercase()
        val offset = activeLockFor(lower).first
        val stroke = glideStrokes.singleOrNull { it.start == offset && it.end == lower.length && it.matches(lower) }
            ?: return
        if (!stroke.typed.startsWith(reading) || reading !in PinyinSyllables.valid) return
        val rest = stroke.typed.substring(reading.length).trimStart('\'')
        if (rest.isEmpty()) return
        val prefix = lower.take(offset) + reading + "'"
        val next = stroke.remaining(stroke.typed.length - rest.length, prefix.length, rest, PinyinSyllables.valid)
            ?: return
        val context = decodingContextWord()
        // The stroke covers the whole unlocked suffix. Neither the locked
        // prefix nor the covered span admits text-only spelling repairs.
        for ((text, evidence, limit) in listOf(
            Triple(prefix + rest, next, LOOKUP_LIMIT),
            Triple(rest, next.copy(start = 0), RAIL_TAIL_LIMIT),
        )) {
            if (!active()) return
            LibimePinyin.decode(text, context, listOf(evidence), emptyList(), limit,
                lockedPrefixEnd = evidence.start, warmNativeOnly = true, checkActive = {
                    if (!active()) throw java.util.concurrent.CancellationException("Panel closed")
                })
        }
    }

    /**
     * Locks [reading] as the next syllable in [buffer], advancing the syllable-lock cursor
     * independently of Hanzi commits so the left rail advances to the following syllable while
     * the right candidates re-decode from the next unconverted syllable under the locked prefix.
     */
    override fun pickReading(buffer: String, reading: String): String? {
        if (!fullPinyin || buffer.isEmpty() || reading.isEmpty()) return null
        val lower = buffer.lowercase()
        val target = reading.lowercase()
        if (target !in PinyinSyllables.valid) return null
        syncLockedState(lower)
        if (lockedPrefixEnd >= lower.length) return null
        val tail = lower.substring(lockedPrefixEnd).trimStart('\'')
        if (tail.isEmpty()) return null
        val tailOffset = lower.length - tail.length
        val shiftedStrokes = if (enhancedDecoding) {
            glideStrokes.filter { it.start >= tailOffset }.map { it.copy(start = it.start - tailOffset) }.filter { it.matches(tail) }
        } else emptyList()
        val shiftedTaps = tapEvidence?.takeIf { enhancedDecoding && it.buffer == lower }?.penalties
            ?.filterKeys { it >= tailOffset }?.mapKeys { (k, _) -> k - tailOffset }.orEmpty()
        val tailRepairs = if (enhancedDecoding && !tail.startsWith(target)) {
            EnhancedPinyinGraph.build(tail, PinyinSyllables.valid, jianpin(), shiftedTaps, shiftedStrokes.map { it.start until it.end }) { unit, to, kind ->
                arcsFor(unit, to, PinyinGraph.Kind.valueOf(kind.name))
            }?.let { it.spellingRepairs + it.boundaryRepairs }.orEmpty()
        } else emptyList()
        val (spanLen, remainder, spelling) = leadingSpanForSyllable(tail, target, shiftedStrokes, tailRepairs)
        lockHistory.addLast(LockSnapshot(lower, lockedCount, lockedPrefixEnd, glideStrokes))
        if (lockHistory.size > MAX_LATTICE_UNITS) lockHistory.removeFirst()
        val prefix = lower.substring(0, lockedPrefixEnd)
        val rest = (remainder ?: tail.substring(spanLen.coerceIn(0, tail.length))).trimStart('\'')
        val newLockedPrefix = if (rest.isEmpty()) prefix + target else "$prefix$target'"
        val newBuffer = newLockedPrefix + rest
        val consumedEnd = tailOffset + spanLen
        remapGlideStrokes(lower, consumedEnd, rest, newLockedPrefix.length) { originalOffset ->
            spelling?.remainderOffset(originalOffset - tailOffset, rest.length)
        }
        lockedCount += 1
        lockedPrefixEnd = newLockedPrefix.length
        clearRankCaches()
        return newBuffer
    }

    /** Leading syllables ordered by posterior probability over the buffer descending for the left rail. */
    fun candidateInitialGroups(buffer: String, limit: Int): List<String> {
        if (!fullPinyin) return emptyList()
        val singleCharacters = HashMap<String, Set<String>>()
        // Rank each leading syllable by the best (maxConsumed, bestScoreAtMaxConsumed)
        // among non-supplemented decoder candidates, while pinning the top-1 displayed
        // candidate's leading syllable first so collapsed strip and expanded rail always agree.
        class GroupRank(var consumed: Int, var score: Double, val firstIndex: Int)
        val ranks = LinkedHashMap<String, GroupRank>()
        val list = ranked(buffer.lowercase(), expanded = limit > GLIDE_STRIP_LIMIT).take(limit)
        var topSyllable: String? = null
        list.forEachIndexed { index, candidate ->
            val syllable = initialSyllableOf(candidate, singleCharacters) ?: return@forEachIndexed
            if (topSyllable == null && !candidate.special && !candidate.supplement) {
                topSyllable = syllable
            }
            val existing = ranks[syllable]
            if (candidate.supplement) {
                if (existing == null) ranks[syllable] = GroupRank(0, Double.NEGATIVE_INFINITY, index)
                return@forEachIndexed
            }
            if (existing == null) {
                ranks[syllable] = GroupRank(candidate.consumed, candidate.score, index)
            } else if (candidate.consumed > existing.consumed ||
                (candidate.consumed == existing.consumed && candidate.score > existing.score)
            ) {
                existing.consumed = candidate.consumed
                existing.score = candidate.score
            }
        }
        return ranks.entries
            .sortedWith(
                compareByDescending<Map.Entry<String, GroupRank>> { it.key == topSyllable }
                    .thenByDescending { it.value.consumed }
                    .thenByDescending { it.value.score }
                    .thenBy { it.value.firstIndex },
            )
            .map { it.key }
    }

    override fun consumedFor(buffer: String, chosen: String): Int {
        val b = buffer.lowercase()
        return (ranked(b).firstOrNull { it.text == chosen }
            ?: ranked(b, expanded = true).firstOrNull { it.text == chosen })?.consumed ?: b.length
    }

    override fun consumedForIndex(buffer: String, index: Int): Int {
        val b = buffer.lowercase()
        return candidateAt(b, index)?.consumed ?: b.length
    }

    /** A prefix chosen from a glide alternative may leave a different spelling behind. */
    fun remainderForChoice(buffer: String, index: Int, consumed: Int, chosen: String? = null): String {
        val b = buffer.lowercase()
        val candidate = candidateAt(b, index) ?: chosen?.let { word ->
            ranked(b).firstOrNull { it.text == word } ?: ranked(b, expanded = true).firstOrNull { it.text == word }
        }
        return remainderAfterCommit(candidate?.remainder ?: buffer.substring(consumed))
    }

    override fun nextReadingLetter(buffer: String, index: Int): Char? {
        val b = buffer.lowercase()
        val cand = candidateAt(b, index)?.takeIf { !it.special && it.consumed == b.length } ?: return null
        val typed = rowSlipsRead(b).replace("'", "")
        val reading = cand.reading.replace("'", "")
        doublePinyinTable()?.let { table ->
            return DoublePinyin.nextKey(typed, syllablesOf(reading), table, PinyinSyllables.valid, ::fuzzySpellings)
        }
        if (reading.length > typed.length && reading.startsWith(typed)) return reading[typed.length]
        val abbreviated = jianpin() != null
        if (CjkConfig.fuzzyPinyin) {
            return PinyinSyllables.nextFuzzyLetter(typed, syllablesOf(reading), ::fuzzySpellings, abbreviated)
        }
        return if (abbreviated) PinyinSyllables.nextInitial(typed, syllablesOf(reading)) else null
    }

    /** What [syllable] may be typed as under the Fuzzy Pinyin switch, itself first. */
    private fun fuzzySpellings(syllable: String): Set<String> =
        if (CjkConfig.fuzzyPinyin) {
            PinyinFuzzy.expand(syllable, PinyinSyllables.valid, CjkConfig.fuzzyPinyinPairs)
        } else {
            setOf(syllable)
        }

    private fun syllablesOf(reading: String): List<String> = PinyinSyllables.segment(reading).map { it.syllable }

    /** The dictionary the map was built from, and each character's commonest reading. */
    @Volatile
    private var characterReadings: Pair<ConversionDictionary, Map<Int, String>>? = null

    override fun primePredictionKeys() {
        val dict = CjkDictionaries.pinyin
        if (dict.isEmpty || characterReadings?.first === dict) return
        val readings = HashMap<Int, String>()
        val best = HashMap<Int, Int>()
        for (row in 0 until dict.size) {
            val word = dict.word(row)
            if (word.isEmpty() || word.codePointCount(0, word.length) != 1) continue
            val character = word.codePointAt(0)
            val frequency = dict.frequency(row)
            if (frequency > (best[character] ?: Int.MIN_VALUE)) {
                best[character] = frequency
                readings[character] = dict.reading(row)
            }
        }
        characterReadings = dict to readings
    }

    override fun predictionKey(word: String): Char? {
        if (word.isEmpty()) return null
        val built = characterReadings?.takeIf { it.first === CjkDictionaries.pinyin } ?: return null
        val reading = built.second[word.codePointAt(0)]?.takeIf { it.isNotEmpty() } ?: return null
        val table = doublePinyinTable() ?: return reading.first()
        return DoublePinyin.keysOf(table, PinyinSyllables.valid)[reading]?.first()
    }

    override fun learnChoice(buffer: String, index: Int) {
        val b = buffer.lowercase()
        val cand = candidateAt(b, index) ?: return
        if (cand.special) {
            PinyinLearning.interrupt()
            return
        }
        val cut = cand.consumed.coerceIn(0, b.length)
        // Learned as the decoder found it, not as Traditional output drew it:
        // the decoder looks picks up by its own words.
        val pick = PinyinLearning.Pick(
            buffer = b,
            keys = rowSlipsRead(b.substring(0, cut).substringBefore(STROKE_MARK)),
            rest = remainderForChoice(b, index, cut),
            reading = cand.reading,
            word = cand.source,
            written = cand.text,
        )
        PinyinLearning.picked(pick) { keys, history -> decode(keys, null, history, emptyList(), emptyMap())?.firstOrNull()?.text }
        clearRankCaches()
    }

    /**
     * A word the decoder did not offer goes in under its reading, which only full
     * pinyin spells: Jianpin and Double Pinyin keys are not a reading, and a word
     * whose length is not the syllable count could never be found under it.
     */
    override fun learnConversion(buffer: String, word: String) {
        val b = buffer.lowercase()
        val index = ranked(b).indexOfFirst { it.text == word && it.consumed == b.length }
        if (index >= 0) {
            learnChoice(b, index)
            return
        }
        if (doublePinyinTable() != null || CjkContext.hanTail(word) != word) return
        if (PinyinPersonalWords.holds(word)) {
            PinyinLearning.interrupt()
            return
        }
        val syllables = syllablesOf(b)
        val reading = syllables.joinToString("")
        if (reading != b.replace("'", "") || syllables.size != word.codePointCount(0, word.length)) return
        val previous = PinyinLearning.contextWord()
        CjkLearning.learn(NAMESPACE, reading, word)
        if (previous != null) CjkLearning.learnPair(NAMESPACE, previous, word)
        PinyinLearning.interrupt()
        clearRankCaches()
    }

    private fun doublePinyinTable(): DoublePinyin.Table? {
        val scheme = CjkConfig.doublePinyin
        return if (scheme == DoublePinyinScheme.OFF) null else DoublePinyin.tableFor(scheme)
    }

    /**
     * Jianpin's index while it applies: full pinyin with the switch on. Under
     * Double Pinyin a syllable is always two keys, so there is nothing to
     * abbreviate and the index is left out of the segmentation entirely. An
     * empty custom scheme types full pinyin, so it keeps Jianpin too.
     */
    private fun jianpin(): Jianpin.Index? =
        if (CjkConfig.jianpin && doublePinyinTable() == null) Jianpin.index else null

    /**
     * Syllables of [buffer] with per-syllable input spans, in the active input
     * mode. With Jianpin on the inventory also holds every initial, so `hd`
     * splits into `h` and `d`; a full syllable is always longer than its own
     * initial, so the longest-first walk keeps `nihao` as `ni` + `hao`.
     */
    private fun segments(buffer: String): List<Seg> {
        val table = doublePinyinTable()
        if (table != null) return DoublePinyin.segments(buffer, table, PinyinSyllables.valid)
        val jianpin = jianpin()
        return if (jianpin != null && jianpin.units.isNotEmpty()) PinyinSyllables.segment(buffer, jianpin.units)
        else PinyinSyllables.segment(buffer)
    }

    /**
     * The lattice input for [segs]: one unit per syllable, each offering the
     * syllable as typed, then — with Fuzzy Pinyin on — a couple of confusable
     * spellings behind a penalty, then — with Jianpin on — every syllable an
     * abbreviated unit could stand for. A bare initial has no as-typed reading,
     * so its options are abbreviations alone; `a`, `e` and `o` are both.
     *
     * The variants are *options*, not readings. Building the cartesian product
     * of readings was what forced a cap, and the cap dropped real candidates;
     * the decoder instead prunes each variant against the dictionary before
     * extending it, so an impossible spelling costs one binary search.
     */
    private fun latticeInput(segs: List<Seg>): Lattice.Input {
        val n = segs.size
        val boundaries = IntArray(n + 1)
        for (i in 0 until n) boundaries[i + 1] = boundaries[i] + segs[i].inputLen
        val fuzzy = CjkConfig.fuzzyPinyin
        val fuzzyPairs = CjkConfig.fuzzyPinyinPairs
        val valid = PinyinSyllables.valid
        val jianpin = jianpin()
        val units = List(n) { i -> unitOptions(segs[i].syllable, valid, fuzzy, fuzzyPairs, jianpin) }
        // A typed digraph reads both ways: `sh` is s + h (上海) by segmentation,
        // and the initial sh… (是) by merging the two units. An apostrophe
        // between them is the user's own boundary, so it blocks the merge.
        val merged = Array(n) { i ->
            val digraph = segs[i].syllable + segs.getOrNull(i + 1)?.syllable
            if (jianpin == null || i + 1 >= n || segs[i + 1].inputLen != 1 || digraph !in Jianpin.DIGRAPHS) emptyArray()
            else jianpin.expansions[digraph].orEmpty().toTypedArray()
        }
        return Lattice.Input(
            boundaries,
            Array(n) { units[it].readings },
            Array(n) { units[it].costs },
            IntArray(n) { units[it].partialFrom },
            merged,
            Array(n) { DoubleArray(merged[it].size) { PARTIAL_PENALTY } },
        )
    }

    /**
     * The arcs one span of the buffer contributes to the graph: [unit] as typed
     * with its fuzzy variants and abbreviations, the way [latticeInput] reads a
     * unit; a digraph's merged syllables; or a mistyped key's repair.
     */
    private fun arcsFor(unit: String, to: Int, kind: PinyinGraph.Kind): List<Lattice.Arc> = when (kind) {
        PinyinGraph.Kind.UNIT -> {
            val o = unitOptions(unit, PinyinSyllables.valid, CjkConfig.fuzzyPinyin, CjkConfig.fuzzyPinyinPairs, jianpin())
            o.readings.indices.map { i -> Lattice.Arc(to, o.readings[i], o.costs[i], guess = i > 0 && i < o.partialFrom) }
        }
        // Two letters typed, so two abbreviations' worth: charged as one, a
        // digraph syllable outscored every reading of the letters as two
        // initials, and `sh` buried 上海 under a hundred single characters.
        PinyinGraph.Kind.DIGRAPH -> jianpin()?.expansions?.get(unit).orEmpty().map { Lattice.Arc(to, it, 2 * PARTIAL_PENALTY) }
        PinyinGraph.Kind.TYPO -> listOf(Lattice.Arc(to, unit, TYPO_PENALTY, guess = true, correction = true))
        PinyinGraph.Kind.SWAP -> listOf(Lattice.Arc(to, unit, SWAP_PENALTY, guess = true, correction = true))
        PinyinGraph.Kind.EXTRA -> listOf(Lattice.Arc(to, unit, EXTRA_PENALTY, guess = true, correction = true))
        PinyinGraph.Kind.SLIP -> listOf(Lattice.Arc(to, unit, SLIP_PENALTY, guess = true, correction = true))
        // Another spelling of the syllable [unit], read with its fuzzy
        // variants the way the syllable itself would be.
        PinyinGraph.Kind.ALIAS -> {
            val o = unitOptions(unit, PinyinSyllables.valid, CjkConfig.fuzzyPinyin, CjkConfig.fuzzyPinyinPairs, null)
            o.readings.indices.map { i -> Lattice.Arc(to, o.readings[i], o.costs[i] + ALIAS_PENALTY, guess = i > 0) }
        }
        // The rest of a syllable not typed yet: an abbreviation, like an initial.
        PinyinGraph.Kind.PARTIAL -> listOf(Lattice.Arc(to, unit, PARTIAL_PENALTY))
    }

    /** One unit's readings, what each costs, and where the abbreviations begin. */
    private class UnitOptions(val readings: Array<String>, val costs: DoubleArray, val partialFrom: Int)

    private fun unitOptions(
        typed: String,
        valid: Set<String>,
        fuzzy: Boolean,
        fuzzyPairs: Set<String>,
        jianpin: Jianpin.Index?,
    ): UnitOptions {
        // Without Jianpin every unit came out of the syllable inventory.
        val exact = jianpin == null || typed in valid
        val readings = ArrayList<String>(4)
        val costs = ArrayList<Double>(4)
        if (exact) { readings.add(typed); costs.add(0.0) }
        if (exact && fuzzy) {
            for (v in PinyinFuzzy.expand(typed, valid, fuzzyPairs).filter { it != typed }.take(FUZZY_VARIANTS)) {
                readings.add(v); costs.add(FUZZY_PENALTY)
            }
        }
        val partialFrom = readings.size
        if (jianpin != null) {
            for (s in jianpin.expansions[typed].orEmpty()) {
                if (s == typed) continue
                readings.add(s); costs.add(PARTIAL_PENALTY)
            }
        }
        return UnitOptions(readings.toTypedArray(), costs.toDoubleArray(), partialFrom)
    }

    /**
     * Candidates for [buffer], best first, each tagged with its consumed input
     * length. Falls back to the dictionary's own prefix matching when the buffer
     * has no segmentable syllable yet (a still-typing first syllable).
     *
     * Cached on the buffer, because the service ranks the same one twice per
     * commit — once to fill the strip and once to ask how much to delete.
     */
    private fun candidateAt(buffer: String, index: Int): Cand? {
        if (index < 0) return null
        return ranked(buffer).getOrNull(index) ?: ranked(buffer, expanded = true).getOrNull(index)
    }

    /** Preceding Hanzi context for LibIME/Lattice scoring, falling back to recent Hanzi tail when ngrams pack is absent. */
    private fun decodingContextWord(): String? {
        PinyinLearning.contextWord()?.let { return it }
        if (!libimeDecoding || !LibimePinyin.available) return null
        val tail = CjkContext.hanTail(CjkContext.before)
        if (tail.isEmpty()) return null
        val cp = tail.codePointCount(0, tail.length)
        return if (cp <= 4) tail else tail.substring(tail.offsetByCodePoints(tail.length, -4))
    }

    private fun ranked(
        buffer: String,
        expanded: Boolean = false,
        pendingStroke: PinyinGlide.Stroke? = null,
        checkActive: (() -> Unit)? = null,
        includePendingTapEvidence: Boolean = true,
        finishingGlide: Boolean = false,
    ): List<Cand> {
        checkActive?.invoke()
        if (buffer.isEmpty()) return emptyList()
        if (CjkConfig.pinyinShortcuts && PinyinShortcuts.isNumber(buffer)) {
            return PinyinShortcuts.numbers(buffer).map { Cand(it, buffer.length, buffer, it, special = true) }
        }
        val cut = buffer.indexOf(STROKE_MARK)
        if (cut >= 0) return filtered(buffer, cut, expanded)
        val slips = rowSlipsRead(buffer)
        if (slips != buffer) return ranked(slips, expanded, pendingStroke, checkActive, includePendingTapEvidence, finishingGlide)
        val (curLockedEnd, lockedSyllables) = activeLockFor(buffer)
        val curLockedCount = lockedSyllables.size
        val context = decodingContextWord()
        val strokes = if (enhancedDecoding) {
            val previous = glideStrokes.filter {
                it.start >= curLockedEnd && (pendingStroke == null || it.end <= pendingStroke.start) && it.matches(buffer)
            }
            if (pendingStroke != null && pendingStroke.start >= curLockedEnd) previous + pendingStroke else previous
        } else emptyList()
        val taps = tapEvidence?.takeIf {
            enhancedDecoding && (it.buffer == buffer ||
                (includePendingTapEvidence && pendingStroke?.start == it.buffer.length && buffer.startsWith(it.buffer)))
        }
        val key = buffer + '\u0000' + context.orEmpty() + '\u0000' + CjkContext.before +
            "\u0000${taps?.version ?: 0}\u0000$curLockedCount:$curLockedEnd" +
            if (strokes.isEmpty()) "" else "\u0000$strokes"
        val (current, other) = if (pendingStroke == null) cache to glidePreviewCache else glidePreviewCache to cache
        val quick = current.get(key) {
            other.find(key) ?: rank(buffer, context, strokes, taps?.penalties.orEmpty(),
                if (strokes.isNotEmpty()) GLIDE_STRIP_LIMIT else LOOKUP_LIMIT, curLockedEnd, lockedSyllables, checkActive, finishingGlide)
        }
        // A small word cap makes the live strip cheap. The expanded panel is
        // computed only on demand, with the strip's existing indices kept, and
        // ensures the next unconverted syllable has a full single-character list.
        val base = if (expanded) {
            expandedCache.get(key) {
                val wide = if (strokes.isNotEmpty()) {
                    (quick + rank(buffer, context, strokes, taps?.penalties.orEmpty(), LOOKUP_LIMIT, curLockedEnd, lockedSyllables))
                        .distinctBy { it.text }.take(LOOKUP_LIMIT)
                } else quick
                if (fullPinyin) supplementGroupSingles(buffer, context, wide, strokes, taps?.penalties.orEmpty(), lockedSyllables) else wide
            }
        } else quick
        val extra = if (CjkConfig.pinyinShortcuts) PinyinShortcuts.expand(buffer) else emptyList()
        if (extra.isEmpty()) return base
        // Behind the reading's own best candidate: `sj` is also 时间 and 世界.
        val at = minOf(1, base.size)
        return base.take(at) + extra.map { Cand(it, buffer.length, buffer, it, special = true) } + base.drop(at)
    }

    /**
     * [buffer] with each digit read as the letter under it on the number row
     * (#1107): `zh9ng` is *zhong*, a thumb that caught the row above the
     * `o`. A digit only gets into a reading that way: the keyboard buffers one
     * typed inside a word for Fix number row slips, and the two places digits
     * belong in a pinyin buffer (a `v` number, a stroke filter) are answered
     * before this is asked. One letter for one digit, so what each candidate
     * consumed still counts keys of the buffer as typed.
     */
    private fun rowSlipsRead(buffer: String): String {
        if (buffer.none { it in '0'..'9' }) return buffer
        return buildString(buffer.length) {
            for (c in buffer) append(if (c in '0'..'9') NUMBER_ROW_LETTERS[c - '0'] else c)
        }
    }

    /**
     * [buffer]'s reading before the backtick at [cut], narrowed to the
     * candidates whose first character starts with the strokes after it. A
     * candidate covering the whole reading consumes the filter too; one that
     * covers less leaves the rest of the reading, and the filter goes with
     * the pick ([remainderAfterCommit]). Without the stroke table the filter
     * narrows nothing.
     */
    private fun filtered(buffer: String, cut: Int, expanded: Boolean): List<Cand> {
        val reading = buffer.substring(0, cut)
        if (reading.isEmpty()) return emptyList()
        val strokes = strokeDigits(buffer.substring(cut + 1))
        val table = CjkDictionaries.stroke
        val all = ranked(reading, expanded)
        val kept = if (strokes.isEmpty() || table.isEmpty) {
            all
        } else {
            all.filter { c ->
                // By the decoder's own text, which the stroke table is keyed
                // by, and then the form shown, for a table that has it too.
                fun first(t: String) = if (t.isEmpty()) t else t.substring(0, t.offsetByCodePoints(0, 1))
                (table.codeOf(first(c.source)) ?: table.codeOf(first(c.text)))?.startsWith(strokes) == true
            }
        }
        return kept.map { c -> if (c.consumed >= reading.length) c.copy(consumed = buffer.length) else c }
    }

    /** A stroke filter goes with the pick it narrowed the list for. */
    override fun remainderAfterCommit(rest: String): String {
        val cut = rest.indexOf(STROKE_MARK)
        return if (cut < 0) rest else rest.substring(0, cut)
    }

    /**
     * What the decoder makes of [buffer] after [context], going by [history].
     * Null when nothing in it segments yet, or it is longer than anyone types
     * before committing.
     */
    private fun decode(
        buffer: String,
        context: String?,
        history: Lattice.UserData?,
        strokes: List<PinyinGlide.Stroke>,
        taps: Map<Int, Map<Char, Double>>,
        limit: Int = LOOKUP_LIMIT,
        lockedEnd: Int = 0,
        lockedSyllables: List<String> = emptyList(),
        checkActive: (() -> Unit)? = null,
        finishingGlide: Boolean = false,
    ): List<Lattice.Cand>? {
        val graph: Lattice.Graph?
        val stitch: Int
        var libimeRepairs: List<PinyinGlide.Stroke> = emptyList()
        if (doublePinyinTable() != null) {
            // Every syllable is two keys, so there is exactly one way to split
            // the buffer and nothing for a graph to choose between.
            val segs = segments(buffer)
            graph = if (segs.isEmpty() || segs.size > MAX_LATTICE_UNITS) null else Lattice.graph(latticeInput(segs))
            stitch = 0
        } else {
            val valid = PinyinSyllables.valid
            val liveStrokes = if (limit <= GLIDE_STRIP_LIMIT) strokes.map { PinyinGlide.liveAlternatives(it, valid) } else strokes
            fun buildEnhancedGraph() = if (enhancedDecoding) {
                EnhancedPinyinGraph.build(buffer, valid, jianpin(), taps, liveStrokes.map { it.start until it.end }) { unit, to, kind ->
                    arcsFor(unit, to, PinyinGraph.Kind.valueOf(kind.name))
                }
            } else null
            val useLibime = libimeDecoding && CjkConfig.jianpin
            // Text repairs already exclude spans covered by the gesture. If it
            // covers the whole buffer, only the fallback needs the legacy graph.
            val fullyGlided = liveStrokes.singleOrNull()?.let {
                it.start == 0 && it.end == buffer.length && it.matches(buffer)
            } == true
            val deferGraph = useLibime && fullyGlided
            var built = if (deferGraph) null else buildEnhancedGraph()
            libimeRepairs = built?.let { it.spellingRepairs + it.boundaryRepairs }.orEmpty()
            val libime = if (useLibime) {
                LibimePinyin.decode(buffer, context, liveStrokes, libimeRepairs, limit, lockedEnd, lockedSyllables, checkActive, finishingGlide)
            } else null
            // When LibIME already produced candidates, merge user-learned phrases and personal
            // words in O(1) lookup, strictly preserving longer-consumed tiers first so a
            // 1-syllable learned word never jumps ahead of a full-buffer multi-syllable phrase.
            if (!libime.isNullOrEmpty()) {
                val learned = learnedCandidatesFor(buffer, lockedSyllables)
                if (learned.isEmpty()) return libime
                val merged = ArrayList<Lattice.Cand>(learned.size + libime.size)
                val seen = HashSet<String>(learned.size + libime.size)
                val tiers = (learned.map { it.consumed } + libime.map { it.consumed }).distinct().sortedDescending()
                for (tier in tiers) {
                    for (c in learned) if (c.consumed == tier && seen.add(c.text)) merged.add(c)
                    for (c in libime) if (c.consumed == tier && seen.add(c.text)) merged.add(c)
                }
                return merged.take(limit)
            }
            if (deferGraph) built = buildEnhancedGraph()
            val standard = if (!enhancedDecoding) PinyinGraph.build(buffer, valid, jianpin(), ::arcsFor) else null
            val literal = (built?.graph ?: standard?.graph)?.takeIf { (built?.units ?: standard!!.units) <= MAX_LATTICE_UNITS }
                ?: if (built == null && strokes.isNotEmpty() && buffer.length <= MAX_LATTICE_UNITS * 6) {
                    Lattice.Graph(intArrayOf(0, buffer.length), arrayOf(emptyList(), emptyList()))
                } else null
            graph = literal?.let {
                if (enhancedDecoding) EnhancedPinyinGraph.addGlidePaths(it, buffer, liveStrokes + built?.boundaryRepairs.orEmpty(), valid, jianpin()) { unit, to, kind ->
                    arcsFor(unit, to, PinyinGraph.Kind.valueOf(kind.name))
                } else it
            }
            // Stitching stands in for a word-pair model; with the pairs loaded
            // the decoder ranks those readings itself, and better.
            stitch = if ((built?.units ?: standard?.units ?: 0) >= MIN_STITCH_UNITS && (built?.abbreviated ?: standard?.abbreviated ?: false) &&
                CjkDictionaries.pinyinNgrams.isEmpty
            ) {
                STITCH_CANDIDATES
            } else {
                0
            }
        }
        val libime = if (libimeDecoding && CjkConfig.jianpin && doublePinyinTable() != null) {
            LibimePinyin.decode(buffer, context, strokes, libimeRepairs, limit, lockedEnd, lockedSyllables)
        } else null
        if (graph == null) return libime
        val opts = Lattice.Opts(
            maxWordUnits = PinyinPersonalWords.maxWordUnits,
            limit = limit,
            stitch = stitch,
            coverageOrder = true,
            hanLevels = true,
            beam = if (fullPinyin && strokes.isNotEmpty() && limit > GLIDE_STRIP_LIMIT) 16 else 8,
            // A credible stroke alternative should remain selectable from its
            // reading group even when it ranks below the clean interpretation.
            correctionMargin = if (fullPinyin && strokes.isNotEmpty()) PinyinGlide.MAX_SCORE_GAP else ln(10.0),
        )
        val rawLegacy = if (CjkDictionaries.pinyin.isEmpty) emptyList() else Lattice.decode(
            graph,
            CjkDictionaries.pinyin,
            CjkDictionaries.pinyinNgrams,
            opts,
            history ?: CjkLearning.userData(NAMESPACE),
            Lattice.UserScope.ALL,
            context,
        )
        val legacy = if (lockedSyllables.isEmpty()) rawLegacy else rawLegacy.filter { matchesLocked(it.reading, lockedSyllables) }
        return if (libime.isNullOrEmpty()) legacy else (libime + legacy).distinctBy { it.text }
    }

    /** True when every `'`-delimited chunk of [buffer] segments completely into valid Pinyin syllables. */
    internal fun isAllValidSyllables(buffer: String): Boolean {
        val trimmed = buffer.lowercase().trim('\'')
        if (trimmed.isEmpty()) return false
        val valid = PinyinSyllables.valid
        if (valid.isEmpty()) return false
        for (part in trimmed.split('\'')) {
            if (part.isEmpty()) return false
            val n = part.length
            val reachable = BooleanArray(n + 1)
            reachable[0] = true
            for (i in 0 until n) {
                if (!reachable[i]) continue
                for (len in 1..minOf(6, n - i)) {
                    if (part.substring(i, i + len) in valid) reachable[i + len] = true
                }
            }
            if (!reachable[n]) return false
        }
        return true
    }

    /**
     * Returns true when [query] (e.g. `xyc`, `zhg`, `xingyc`, `d`) matches all syllables of
     * [reading] (e.g. `xingyuci`, `zhongguo`, `dui`) via full syllable, 1-letter initial, or
     * `zh`/`ch`/`sh` digraph initial.
     */
    private fun matchesJianpinQuery(reading: String, query: String, valid: Set<String>): Boolean {
        if (reading.isEmpty() || query.isEmpty() || reading[0] != query[0] || reading.length < query.length) return false
        if (reading == query) return true
        val syls = segmentFullPinyinDp(reading, valid)
        if (syls.isEmpty() || query.length < syls.size) return false
        fun match(sIdx: Int, qPos: Int): Boolean {
            if (sIdx == syls.size) return qPos == query.length
            val remSyls = syls.size - sIdx
            val remChars = query.length - qPos
            if (remChars < remSyls) return false
            val syl = syls[sIdx]
            if (query[qPos] != syl[0]) return false
            if (qPos + syl.length <= query.length && query.regionMatches(qPos, syl, 0, syl.length)) {
                if (match(sIdx + 1, qPos + syl.length)) return true
            }
            if (syl.length >= 2 && (syl.startsWith("zh") || syl.startsWith("ch") || syl.startsWith("sh")) &&
                qPos + 2 <= query.length && query[qPos + 1] == 'h'
            ) {
                if (match(sIdx + 1, qPos + 2)) return true
            }
            return match(sIdx + 1, qPos + 1)
        }
        return match(0, 0)
    }

    /**
     * Fast O(1)/bounded lookup of user-learned phrases ([CjkLearning]) and personal dictionary
     * words ([PinyinPersonalWords]) covering the full [buffer], its leading syllable prefixes,
     * or single/multi-letter Jianpin initials (e.g. `d` -> `dui`, `xyc` -> `xingyuci`, `zhg` -> `zhongguo`),
     * so LibIME mode preserves full autonomous learning and user memory without running legacy [Lattice.decode].
     */
    private fun learnedCandidatesFor(buffer: String, lockedSyllables: List<String>): List<Lattice.Cand> {
        val store = CjkLearning.store
        val personal = PinyinPersonalWords.readings
        if (store == null && personal.isEmpty()) return emptyList()
        val hasLearned = store != null && !store.isEmptyFor(NAMESPACE)
        if (!hasLearned && personal.isEmpty()) return emptyList()
        val out = ArrayList<Lattice.Cand>()
        val seen = HashSet<String>()
        val valid = PinyinSyllables.valid
        val cleanFull = buffer.replace("'", "")
        // 1. Exact full-buffer and leading-prefix matches (highest priority).
        val spans = ArrayList<Pair<Int, String>>()
        if (cleanFull.isNotEmpty()) spans.add(buffer.length to cleanFull)
        val segs = segmentFullPinyinDp(cleanFull, valid)
        if (segs.size > 1) {
            var cleanAcc = ""
            var rawIdx = 0
            for (i in 0 until segs.size - 1) {
                val syl = segs[i]
                cleanAcc += syl
                var matched = 0
                while (rawIdx < buffer.length && matched < syl.length) {
                    if (buffer[rawIdx] != '\'') matched++
                    rawIdx++
                }
                if (rawIdx < buffer.length && buffer[rawIdx] == '\'') rawIdx++
                spans.add(rawIdx to cleanAcc)
            }
            spans.sortByDescending { it.first }
        }
        for ((consumed, reading) in spans) {
            if (!matchesLocked(reading, lockedSyllables)) continue
            if (hasLearned) {
                for ((word, count) in store.wordsFor(NAMESPACE, reading)) {
                    if (seen.add(word)) {
                        out.add(Lattice.Cand(word, consumed, count.toDouble(), reading))
                    }
                }
            }
            personal[reading]?.forEach { (word, count) ->
                if (seen.add(word)) {
                    out.add(Lattice.Cand(word, consumed, count.toDouble(), reading))
                }
            }
        }
        // 2. Single- and multi-letter Jianpin initial matches (e.g. d, zh, xyc, zhg, xingyc)
        //    covering the full buffer, so typing initials finds user-learned phrases.
        if (CjkConfig.jianpin && cleanFull.isNotEmpty() && cleanFull.length <= 12) {
            val hits = ArrayList<Triple<String, String, Int>>()
            if (hasLearned) {
                for ((reading, word, count) in store.allPicksFor(NAMESPACE)) {
                    if (reading != cleanFull && matchesLocked(reading, lockedSyllables) &&
                        matchesJianpinQuery(reading, cleanFull, valid)
                    ) {
                        hits.add(Triple(word, reading, count))
                    }
                }
            }
            for ((reading, words) in personal) {
                if (reading != cleanFull && matchesLocked(reading, lockedSyllables) &&
                    matchesJianpinQuery(reading, cleanFull, valid)
                ) {
                    for ((word, count) in words) hits.add(Triple(word, reading, count))
                }
            }
            if (hits.isNotEmpty()) {
                hits.sortByDescending { it.third }
                var added = 0
                for ((word, reading, count) in hits) {
                    if (seen.add(word)) {
                        out.add(Lattice.Cand(word, buffer.length, count.toDouble(), reading))
                        if (++added >= 24) break
                    }
                }
            }
        }
        return out
    }

    private fun matchesLocked(reading: String, lockedSyllables: List<String>): Boolean {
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

    private fun rank(
        buffer: String,
        context: String?,
        strokes: List<PinyinGlide.Stroke>,
        taps: Map<Int, Map<Char, Double>>,
        limit: Int,
        lockedEnd: Int = 0,
        lockedSyllables: List<String> = emptyList(),
        checkActive: (() -> Unit)? = null,
        finishingGlide: Boolean = false,
    ): List<Cand> {
        // Nothing to decode: fall back to plain prefix lookup, which cannot
        // offer a prefix commit but always answers.
        val found = decode(buffer, context, null, strokes, taps, limit, lockedEnd, lockedSyllables, checkActive, finishingGlide)
            ?: return CjkDictionaries.pinyin.candidates(buffer, limit)
                .flatMap { word -> HanVariant.traditionalForms(word).map { Cand(it, buffer.length, buffer, word) } }
                .distinctBy { it.text }
        checkActive?.invoke()
        val decoded = found.filter { it.consumed > 0 }
            .flatMap { c ->
                HanVariant.traditionalForms(c.text).map {
                    Cand(it, c.consumed, c.reading, c.text, remainder = c.remainder, score = c.score,
                        segmentedReading = c.segmentedReading)
                }
            }
            // Converting to Traditional can merge two Simplified words onto one
            // form, so de-duplicate after the conversion rather than before it.
            .distinctBy { it.text }
        // Grouped by how much of the buffer each covers: a single character
        // picked for `wo` last week moves up among the single characters, not
        // above every reading of the four letters typed (#580).
        // Counted by the decoder's own text, which is what a pick is learned as.
        val ranked = CjkLearning.rank(NAMESPACE, decoded, { it.source }, { it.reading }, { it.text }, { it.consumed })
        return shapeMultiSyllableCandidates(buffer, context, strokes, ranked, limit, lockedEnd, lockedSyllables)
    }

    /**
     * Enforces Gboard-style candidate composition uniformly across all decoding modes
     * (`LIBIME`, `ENHANCED`, and `ORIGINAL`):
     * - For 4+ char full sentences, keep strictly 1 full sentence (never a wall of 4–20 long sentences).
     * - Suppress 5+ char partial sentences and cap 4-char partial phrases to at most 1.
     * - Enrich long unlocked buffers (4+ syllables) with 2- and 3-syllable dictionary/LM prefix words
     *   so natural 2–3 char words appear immediately after the single top full sentence.
     */
    internal fun shapeMultiSyllableCandidates(
        buffer: String,
        context: String?,
        strokes: List<PinyinGlide.Stroke>,
        ranked: List<Cand>,
        limit: Int,
        lockedEnd: Int,
        lockedSyllables: List<String>,
    ): List<Cand> {
        if (ranked.isEmpty() || !fullPinyin) return ranked
        val trimmed = buffer.trim('\'')
        val isSingleValidSyllable = '\'' !in trimmed && trimmed in PinyinSyllables.valid
        if (isSingleValidSyllable && lockedSyllables.isEmpty()) return ranked

        val fullMultiAll = ArrayList<Cand>()
        val shortPrefix = ArrayList<Cand>()
        val fourCharPrefix = ArrayList<Cand>()
        val singles = ArrayList<Cand>()
        val seen = HashSet<String>(ranked.size * 2)

        for (c in ranked) {
            if (!seen.add(c.text)) continue
            val charLen = c.text.codePointCount(0, c.text.length)
            val isFull = c.remainder?.isEmpty() ?: (c.consumed >= buffer.length)
            when {
                charLen <= 1 -> singles.add(c)
                isFull -> fullMultiAll.add(c)
                charLen in 2..3 -> shortPrefix.add(c)
                charLen == 4 -> fourCharPrefix.add(c)
                // Suppress 5+ char partial sentences (keep the strip & panel focused on words).
            }
        }

        val topFullLen = fullMultiAll.firstOrNull()?.text?.let { it.codePointCount(0, it.length) } ?: 0
        val maxFull = when {
            topFullLen >= 4 -> 1
            topFullLen == 3 -> 2
            else -> 5
        }
        // In ENHANCED (built-in lattice) mode, the static CC-CEDICT unigram/small-bigram model can
        // rank unnatural splits (e.g. 不要改东 / 不要改懂) above the true phrase (不要改动).
        // When LibIME is loaded, consult it for 3+ char full sentences (keeping any user-learned
        // exact full-buffer picks first) so the kept top sentence reflects the Chinese LM.
        if (!libimeDecoding && enhancedDecoding && CjkConfig.jianpin && LibimePinyin.available && topFullLen >= 3) {
            val lmFull = LibimePinyin.decode(buffer, context, strokes, emptyList(), maxFull + 2, lockedEnd, lockedSyllables)
                .orEmpty()
                .filter {
                    (it.remainder?.isEmpty() ?: (it.consumed >= buffer.length)) &&
                        it.text.codePointCount(0, it.text.length) >= 2
                }
            if (lmFull.isNotEmpty()) {
                val cleanFull = buffer.replace("'", "")
                val learnedExact = CjkLearning.store?.wordsFor(NAMESPACE, cleanFull)?.mapTo(HashSet()) { it.first }.orEmpty()
                val promoted = ArrayList<Cand>(fullMultiAll.size + lmFull.size)
                val seenFull = HashSet<String>()
                for (c in fullMultiAll) {
                    if (c.source in learnedExact && seenFull.add(c.text)) promoted.add(c)
                }
                for (c in lmFull) {
                    for (form in HanVariant.traditionalForms(c.text)) {
                        if (seenFull.add(form)) {
                            promoted.add(Cand(form, c.consumed, c.reading, c.text, remainder = c.remainder, score = c.score,
                                segmentedReading = c.segmentedReading))
                        }
                    }
                }
                for (c in fullMultiAll) {
                    if (seenFull.add(c.text)) promoted.add(c)
                }
                fullMultiAll.clear()
                fullMultiAll.addAll(promoted)
            }
        }
        val fullMulti = fullMultiAll.take(maxFull)

        // When the unlocked tail has 4+ syllables and the full-buffer decode didn't surface enough
        // 2–3 char prefix words (e.g. NBest full sentences filled the top-N budget on a 10–17 syllable
        // swipe, or Lattice coverageOrder focused on long spans), query the leading 2- and 3-syllable
        // spans directly so real 2–3 char words always appear right after the single top full sentence.
        val tail = buffer.substring(lockedEnd.coerceIn(0, buffer.length)).trimStart('\'')
        val tailOffset = buffer.length - tail.length
        val valid = PinyinSyllables.valid
        val tailSegs = if (tail.isNotEmpty() && valid.isNotEmpty()) segmentFullPinyinDp(tail, valid) else emptyList()
        val totalSegCount = lockedSyllables.size + tailSegs.size
        if (lockedSyllables.size <= 2 && totalSegCount >= 4 && shortPrefix.size < 12) {
            val prefixSeen = HashSet<String>(fullMulti.size + shortPrefix.size + 16)
            for (c in fullMulti) prefixSeen.add(c.text)
            for (c in shortPrefix) prefixSeen.add(c.text)
            val extraShort = ArrayList<Cand>()

            fun collectPrefix(
                prefixReading: String,
                joinedReading: String,
                consumedLen: Int,
                maxWords: Int,
                altRemainder: String? = null,
            ) {
                if (prefixReading.isEmpty() || consumedLen <= 0 || consumedLen >= buffer.length) return
                val raw = ArrayList<Pair<String, Double>>(maxWords * 2)
                if ((libimeDecoding || enhancedDecoding) && CjkConfig.jianpin && LibimePinyin.available) {
                    val libHits = LibimePinyin.decode(joinedReading, context, emptyList(), emptyList(), maxWords * 2)
                        .orEmpty()
                        .filter { (it.remainder?.isEmpty() ?: (it.consumed >= joinedReading.length)) && it.text.codePointCount(0, it.text.length) in 2..3 }
                    for (h in libHits) raw.add(h.text to h.score)
                }
                if (raw.size < maxWords && !CjkDictionaries.pinyin.isEmpty) {
                    val dictHits = CjkDictionaries.pinyin.exact(prefixReading)
                        .filter { it.codePointCount(0, it.length) in 2..3 }
                    for ((idx, w) in dictHits.withIndex()) {
                        raw.add(w to (-100.0 - idx.toDouble()))
                    }
                }
                var added = 0
                for ((word, score) in raw) {
                    for (form in HanVariant.traditionalForms(word)) {
                        if (!prefixSeen.add(form)) continue
                        extraShort.add(
                            Cand(
                                text = form,
                                consumed = consumedLen,
                                reading = prefixReading,
                                source = word,
                                remainder = altRemainder,
                                score = score,
                            ),
                        )
                        added++
                        if (added >= maxWords) break
                    }
                    if (added >= maxWords) break
                }
            }

            fun consumedSpanInTail(sylCount: Int): Int {
                if (sylCount <= 0) return 0
                if (sylCount > tailSegs.size) return -1
                var pos = 0
                for (i in 0 until sylCount) {
                    while (pos < tail.length && tail[pos] == '\'') pos++
                    val s = tailSegs[i]
                    if (pos + s.length > tail.length) return -1
                    pos += s.length
                }
                while (pos < tail.length && tail[pos] == '\'') pos++
                return pos
            }

            val allSegs = lockedSyllables + tailSegs
            // 2-syllable words first (most useful in Gboard: e.g. 建议, 简易, 检验), then 3-syllable words (建议先).
            val p2TailCount = (2 - lockedSyllables.size).coerceAtLeast(0)
            val p2Span = consumedSpanInTail(p2TailCount)
            val p2End = if (p2Span >= 0) (if (p2TailCount == 0) lockedEnd else tailOffset + p2Span) else -1
            if (p2End in 1 until buffer.length) {
                val p2Segs = allSegs.take(2)
                collectPrefix(p2Segs.joinToString(""), p2Segs.joinToString("'"), p2End, maxWords = 10)
            }
            val p3TailCount = (3 - lockedSyllables.size).coerceAtLeast(0)
            val p3Span = consumedSpanInTail(p3TailCount)
            val p3End = if (p3Span >= 0) (if (p3TailCount == 0) lockedEnd else tailOffset + p3Span) else -1
            if (p3End in 1 until buffer.length) {
                val p3Segs = allSegs.take(3)
                collectPrefix(p3Segs.joinToString(""), p3Segs.joinToString("'"), p3End, maxWords = 4)
            }

            // Also enrich 2-syllable words for the top confusion-network slot alternative of syllable 0
            // when unlocked (e.g. jiang alongside jian -> 江油, 讲义).
            if (lockedSyllables.isEmpty()) {
                val leadSlot = strokes.firstOrNull { it.start == tailOffset }?.slots?.firstOrNull { it.start == 0 }
                val alt0 = leadSlot?.alternatives?.firstOrNull()?.spelling
                if (alt0 != null && alt0 != tailSegs[0] && alt0 in valid && p2End in 1 until buffer.length) {
                    val altP2 = alt0 + tailSegs[1]
                    val altJoined = "$alt0'${tailSegs[1]}"
                    val altRem = buffer.substring(p2End)
                    collectPrefix(altP2, altJoined, p2End, maxWords = 3, altRemainder = altRem)
                }
            }
            if (extraShort.isNotEmpty()) {
                shortPrefix.addAll(extraShort)
            }
        }

        val out = ArrayList<Cand>(minOf(limit, fullMulti.size + shortPrefix.size + 1 + singles.size))
        out.addAll(fullMulti)
        out.addAll(shortPrefix.take(20))
        out.addAll(fourCharPrefix.take(1))
        out.addAll(singles)
        return out.distinctBy { it.text }.take(limit)
    }

    override val adjustsChoices: Boolean get() = true

    override fun adjustChoice(buffer: String, index: Int, adjustment: CandidateAdjustment) {
        val cand = candidateAt(buffer.lowercase(), index) ?: return
        if (cand.special) return
        CjkLearning.adjust(NAMESPACE, cand.reading, cand.text, cand.source, adjustment)
        clearRankCaches()
    }

    /**
     * What usually follows [context] (#580 follow-up): the user's own habits
     * first, then the word pairs' commonest followers of its last word, and
     * the rest of a longer word it starts (无 → 聊, from 无聊). Looked up for
     * every ending of [context] up to four characters, longest first. Shorter
     * endings only fill slots left by longer ones: 官 → 方 must not outrank
     * 五官 → 端正. Within each ending, habits lead corpus probabilities.
     */
    override fun predictions(context: String, limit: Int): List<String> {
        if (!CjkConfig.pinyinPrediction || limit <= 0) return emptyList()
        val tail = CjkContext.hanTail(context)
        if (tail.isEmpty()) return emptyList()
        val ngrams = CjkDictionaries.pinyinNgrams
        val history = CjkLearning.store
        val blocked = CjkLearning.adjustFor(NAMESPACE)?.blocked.orEmpty()
        val ordered = LinkedHashSet<String>()
        val points = tail.codePointCount(0, tail.length)
        for (len in minOf(PREDICT_CONTEXT, points) downTo 1) {
            val ending = tail.substring(tail.offsetByCodePoints(tail.length, -len))
            val scores = HashMap<String, Double>()
            fun offer(word: String, score: Double) {
                if (word.isEmpty() || word in blocked) return
                if (score > (scores[word] ?: Double.NEGATIVE_INFINITY)) scores[word] = score
            }
            // A habit leads only inside its own context-length tier.
            history?.followersOf(NAMESPACE, ending)?.forEach { (word, n) -> offer(word, n.toDouble()) }
            val prior = ngrams.unigram(ending)
            if (prior > 0) {
                for ((word, n) in ngrams.successors(ending)) offer(word, ln(n.toDouble() / prior))
                for ((word, n) in ngrams.completions(ending, limit)) {
                    offer(word.substring(ending.length), ln(n.toDouble() / maxOf(prior, n)) + COMPLETION_COST)
                }
            }
            scores.entries.sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { it.key })
                .forEach { ordered.add(HanVariant.traditionalForms(it.key).first()) }
            if (ordered.size >= limit) break
        }
        return ordered.take(limit)
    }

    override fun learnPrediction(context: String, picked: String) {
        val tail = CjkContext.hanTail(context)
        val ngrams = CjkDictionaries.pinyinNgrams
        val pairs = CjkLearning.store?.pairsFor(NAMESPACE).orEmpty()
        val previous = CjkContext.previousWord(tail) { ngrams.unigram(it) > 0 || it in pairs }
            ?: tail.takeIf { it.isNotEmpty() }?.let { it.substring(it.offsetByCodePoints(it.length, -1)) }
            ?: return
        CjkLearning.learnPair(NAMESPACE, previous, picked)
    }


    /**
     * A candidate word, the input chars (keys) it covers, the reading behind it,
     * and the Simplified text the decoder found, which [text] may be the
     * Traditional form of. The candidate menu acts on [source]: that is what
     * the decoder can recognise next time.
     */
    private data class LeadingSpan(
        val consumed: Int,
        val remainder: String? = null,
        val spelling: LibimePinyin.Spelling? = null,
    )

    private fun leadingSpanForSyllable(
        buffer: String,
        syllable: String,
        strokes: List<PinyinGlide.Stroke>,
        repairs: List<PinyinGlide.Stroke>,
    ): LeadingSpan {
        val leadSlot = strokes.firstOrNull { it.start == 0 }?.slots?.firstOrNull { it.start == 0 }
        if (leadSlot != null && leadSlot.typed != syllable &&
            leadSlot.alternatives.any { it.spelling == syllable } &&
            buffer.startsWith(leadSlot.typed)
        ) {
            return LeadingSpan(leadSlot.end)
        }
        // If the decoder corrected a final -ng to -n, consume the whole
        // original glide slot instead of leaving the g on the next syllable.
        if (leadSlot != null && syllable.endsWith('n') && leadSlot.typed == syllable + "g" &&
            buffer.startsWith(leadSlot.typed)
        ) return LeadingSpan(leadSlot.end)
        if (buffer.startsWith(syllable)) {
            val end = if (buffer.getOrNull(syllable.length) == '\'') syllable.length + 1 else syllable.length
            return LeadingSpan(end)
        }
        val spelling = LibimePinyin.spellings(buffer, strokes, repairs)
            .filter { it.text.startsWith(syllable) && it.offsets.size > syllable.length }
            .maxByOrNull { it.penalty }
        if (spelling != null) {
            val consumed = spelling.offsets[syllable.length].coerceIn(1, buffer.length)
            if (spelling.text != buffer) return LeadingSpan(consumed, spelling.text.substring(syllable.length), spelling)
            return LeadingSpan(consumed)
        }
        val firstSegLen = segments(buffer).firstOrNull()?.inputLen ?: minOf(syllable.length, buffer.length)
        return LeadingSpan(firstSegLen.coerceIn(1, buffer.length))
    }

    private fun hanTier(source: String): Int {
        if (source.isEmpty()) return 1
        val cp = source.codePointAt(0)
        val table = HanLevels.table
        if (!table.isEmpty) {
            return when (table.levelOf(cp)) {
                1 -> 1
                2 -> 2
                3 -> 3
                else -> 4
            }
        }
        return if (cp in 0x4E00..0x9FFF) 1 else 4
    }

    /**
     * Ensures every leading syllable group in the expanded panel contains the full
     * single-character inventory for that syllable, ordered by frequency/LM score
     * and HanLevels tiering (computed on Simplified source before Traditional conversion),
     * with exact first-syllable buffer consumption so users can pick character by character.
     */
    private fun supplementGroupSingles(
        buffer: String,
        context: String?,
        base: List<Cand>,
        strokes: List<PinyinGlide.Stroke>,
        taps: Map<Int, Map<Char, Double>>,
        lockedSyllables: List<String> = emptyList(),
    ): List<Cand> {
        if (base.isEmpty() && lockedSyllables.isEmpty()) return base
        val singleCharacters = HashMap<String, Set<String>>()
        class GroupRank(var consumed: Int, var score: Double, val firstIndex: Int)
        val groupRanks = LinkedHashMap<String, GroupRank>()
        val groupSingleSpan = HashMap<String, LeadingSpan>()
        val existingSingles = HashMap<String, HashSet<String>>()
        var topSyllable: String? = lockedSyllables.firstOrNull()
        base.forEachIndexed { index, cand ->
            val syllable = initialSyllableOf(cand, singleCharacters) ?: return@forEachIndexed
            if (topSyllable == null && !cand.special) topSyllable = syllable
            val prev = groupRanks[syllable]
            if (prev == null) {
                groupRanks[syllable] = GroupRank(cand.consumed, cand.score, index)
            } else if (cand.consumed > prev.consumed || (cand.consumed == prev.consumed && cand.score > prev.score)) {
                prev.consumed = cand.consumed
                prev.score = cand.score
            }
            if (cand.text.codePointCount(0, cand.text.length) == 1) {
                existingSingles.getOrPut(syllable) { HashSet() }.add(cand.text)
                groupSingleSpan.putIfAbsent(syllable, LeadingSpan(cand.consumed, cand.remainder))
            }
        }
        val lockedFirst = lockedSyllables.firstOrNull()
        if (lockedFirst != null && lockedFirst !in groupRanks) {
            groupRanks[lockedFirst] = GroupRank(buffer.length, 0.0, 0)
        }
        if (groupRanks.isEmpty()) return base
        val repairs = if (enhancedDecoding && lockedSyllables.isEmpty()) {
            EnhancedPinyinGraph.build(buffer, PinyinSyllables.valid, jianpin(), taps, strokes.map { it.start until it.end }) { unit, to, kind ->
                arcsFor(unit, to, PinyinGraph.Kind.valueOf(kind.name))
            }?.let { it.spellingRepairs + it.boundaryRepairs }.orEmpty()
        } else emptyList()
        // When syllables are locked, only supplement the first unconverted syllable (the locked head);
        // otherwise supplement the top leading syllable groups.
        val orderedGroups = if (lockedFirst != null) {
            listOf(lockedFirst)
        } else {
            groupRanks.entries
                .sortedWith(
                    compareByDescending<Map.Entry<String, GroupRank>> { it.key == topSyllable }
                        .thenByDescending { it.value.consumed }
                        .thenByDescending { it.value.score }
                        .thenBy { it.value.firstIndex },
                )
                .take(MAX_EXPANDED_GROUPS)
                .map { it.key }
        }
        val extras = ArrayList<Cand>()
        for (syllable in orderedGroups) {
            val span = groupSingleSpan[syllable] ?: leadingSpanForSyllable(buffer, syllable, strokes, repairs)
            val seen = existingSingles.getOrPut(syllable) { HashSet() }
            val candidates = ArrayList<Cand>()
            if (libimeDecoding && LibimePinyin.available) {
                for (c in LibimePinyin.decodeSingleSyllable(syllable, context, MAX_GROUP_SINGLE_CHARS)) {
                    for (form in HanVariant.traditionalForms(c.text)) {
                        if (form.codePointCount(0, form.length) == 1 && seen.add(form)) {
                            candidates.add(Cand(form, span.consumed, syllable, c.text, remainder = span.remainder, score = c.score, initialReading = syllable, supplement = true))
                        }
                    }
                }
            }
            val dictSingles = CjkDictionaries.pinyin.exact(syllable)
                .filter { it.codePointCount(0, it.length) == 1 }
                .withIndex()
                .sortedWith(compareBy<IndexedValue<String>> { hanTier(it.value) }.thenBy { it.index })
            for ((_, word) in dictSingles) {
                for (form in HanVariant.traditionalForms(word)) {
                    if (form.codePointCount(0, form.length) == 1 && seen.add(form)) {
                        candidates.add(Cand(form, span.consumed, syllable, word, remainder = span.remainder, score = Double.NEGATIVE_INFINITY, initialReading = syllable, supplement = true))
                    }
                }
                if (candidates.size >= MAX_GROUP_SINGLE_CHARS) break
            }
            if (candidates.isNotEmpty()) {
                val tiered = candidates.withIndex()
                    .sortedWith(compareBy<IndexedValue<Cand>> { hanTier(it.value.source) }.thenBy { it.index })
                    .map { it.value }
                val rankedExtras = CjkLearning.rank(NAMESPACE, tiered, { it.source }, { it.reading }, { it.text }, { it.consumed })
                extras.addAll(rankedExtras.take(MAX_GROUP_SINGLE_CHARS))
            }
            if (base.size + extras.size >= EXPANDED_LIMIT) break
        }
        return if (extras.isEmpty()) base else (base + extras).take(EXPANDED_LIMIT)
    }

    internal data class Cand(
        val text: String,
        val consumed: Int,
        val reading: String,
        val source: String,
        /** A [PinyinShortcuts] answer rather than a conversion: never learned or adjusted. */
        val special: Boolean = false,
        val remainder: String? = null,
        val score: Double = Double.NEGATIVE_INFINITY,
        val initialReading: String? = null,
        val supplement: Boolean = false,
        val segmentedReading: String? = null,
    )

    private val cache = RankCache<List<Cand>>()
    private val glidePreviewCache = RankCache<List<Cand>>()
    private val expandedCache = RankCache<List<Cand>>()

    private fun clearRankCaches() {
        cache.clear()
        glidePreviewCache.clear()
        expandedCache.clear()
    }

    @Volatile
    private var glideStrokes: List<PinyinGlide.Stroke> = emptyList()

    fun appendGlideStroke(stroke: PinyinGlide.Stroke) {
        if (enhancedDecoding) glideStrokes = glideStrokes + stroke
    }

    /** Precompute the strip for a lifted stroke before it is added to the buffer. */
    fun prepareGlideCommit(buffer: String, stroke: PinyinGlide.Stroke, checkActive: () -> Unit) {
        ranked(
            buffer.lowercase(), pendingStroke = stroke, checkActive = checkActive,
            includePendingTapEvidence = false, finishingGlide = true,
        )
    }

    fun retainGlideStrokes(buffer: String) {
        glideStrokes = glideStrokes.filter { it.matches(buffer) }
    }

    fun consumeGlidePrefix(buffer: String, count: Int, rest: String) {
        if (glideStrokes.isEmpty()) return
        val spelling = if (rest.isNotEmpty() && rest != buffer.substring(count)) {
            LibimePinyin.spellings(buffer, glideStrokes, emptyList()).firstOrNull {
                val start = it.text.length - rest.length
                start >= 0 && it.offsets[start] == count && it.text.endsWith(rest)
            }
        } else null
        remapGlideStrokes(buffer, count, rest, 0) { originalOffset ->
            spelling?.remainderOffset(originalOffset, rest.length)
        }
    }

    private fun LibimePinyin.Spelling.remainderOffset(originalOffset: Int, remainderLength: Int): Int? {
        val offset = offsets.indexOfLast { it == originalOffset }
        return if (offset < 0) null else offset - (text.length - remainderLength)
    }

    /** Keep each following stroke attached to its own letters after a prefix is resolved. */
    private fun remapGlideStrokes(
        buffer: String,
        consumed: Int,
        rest: String,
        newStart: Int,
        mappedOffset: (Int) -> Int?,
    ) {
        val delta = rest.length - buffer.length
        glideStrokes = glideStrokes.mapNotNull { stroke ->
            if (stroke.end <= consumed || !stroke.matches(buffer)) return@mapNotNull null
            val cut = (consumed - stroke.start).coerceAtLeast(0)
            val mappedStart = mappedOffset(stroke.start)
            val from = if (cut > 0) 0 else (mappedStart ?: (stroke.start + delta)).coerceAtLeast(0)
            val to = (mappedOffset(stroke.end) ?: (stroke.end + delta)).coerceAtMost(rest.length)
            if (from >= to) return@mapNotNull null
            val typed = rest.substring(from, to)
            when {
                cut == 0 && typed == stroke.typed -> stroke.copy(start = newStart + from)
                cut == 0 && mappedStart == null -> null
                else -> stroke.remaining(cut, newStart + from, typed, PinyinSyllables.valid)
            }
        }
    }

    fun clearGlideStrokes() {
        glideStrokes = emptyList()
        tapEvidence = null
    }

    private data class LockSnapshot(
        val buffer: String,
        val lockedCount: Int,
        val lockedPrefixEnd: Int,
        val strokes: List<PinyinGlide.Stroke>,
    )

    @Volatile
    private var lockedCount: Int = 0

    @Volatile
    private var lockedPrefixEnd: Int = 0

    private val lockHistory = ArrayDeque<LockSnapshot>()

    val lockedSyllableCount: Int get() = lockedCount

    /**
     * Pure read-only check of whether the current lock cursor applies to [buffer].
     * Unlike [syncLockedState], this never mutates [lockedCount] or [lockedPrefixEnd],
     * so an in-flight background decode for an older buffer can never wipe out a newer lock.
     */
    private fun activeLockFor(buffer: String): Pair<Int, List<String>> {
        val count = lockedCount
        val end = lockedPrefixEnd
        if (count <= 0 || end <= 0 || end > buffer.length) return 0 to emptyList()
        val prefix = buffer.substring(0, end).trimEnd('\'')
        val parts = if (prefix.isEmpty()) emptyList() else prefix.split('\'')
        if (parts.size != count || parts.any { it.isEmpty() || it !in PinyinSyllables.valid }) {
            return 0 to emptyList()
        }
        return end to parts
    }

    private fun syncLockedState(buffer: String) {
        if (lockedCount <= 0) return
        if (activeLockFor(buffer).second.isEmpty()) {
            clearLockedSyllables()
        }
    }

    fun clearLockedSyllables() {
        if (lockedCount != 0 || lockedPrefixEnd != 0 || lockHistory.isNotEmpty()) {
            lockedCount = 0
            lockedPrefixEnd = 0
            lockHistory.clear()
            clearRankCaches()
        }
    }

    fun consumeLockedPrefix(consumed: Int, rest: String) {
        if (lockedCount <= 0) return
        if (consumed >= lockedPrefixEnd) {
            clearLockedSyllables()
            return
        }
        val remEnd = (lockedPrefixEnd - consumed).coerceIn(0, rest.length)
        val rawRem = rest.substring(0, remEnd)
        val trimmedStart = rawRem.trimStart('\'')
        val leadingApos = rawRem.length - trimmedStart.length
        val parts = trimmedStart.trimEnd('\'').split('\'').filter { it.isNotEmpty() }
        if (parts.isEmpty() || parts.any { it !in PinyinSyllables.valid }) {
            clearLockedSyllables()
            return
        }
        lockedCount = parts.size
        lockedPrefixEnd = (remEnd - leadingApos).coerceIn(0, rest.length)
        lockHistory.clear()
        clearRankCaches()
    }

    fun unlockLastSyllable(): String? {
        val snap = lockHistory.removeLastOrNull() ?: run {
            if (lockedCount > 0) clearLockedSyllables()
            return null
        }
        lockedCount = snap.lockedCount
        lockedPrefixEnd = snap.lockedPrefixEnd
        glideStrokes = snap.strokes
        clearRankCaches()
        return snap.buffer
    }

    /** Snapshot of lock cursor and glide strokes for undoing a staged partial Hanzi pick. */
    data class SessionSnapshot(
        val lockedCount: Int,
        val lockedPrefixEnd: Int,
        val strokes: List<PinyinGlide.Stroke>,
    )

    fun snapshotSession(): SessionSnapshot = SessionSnapshot(lockedCount, lockedPrefixEnd, glideStrokes)

    fun restoreSession(snapshot: SessionSnapshot) {
        lockedCount = snapshot.lockedCount
        lockedPrefixEnd = snapshot.lockedPrefixEnd
        glideStrokes = snapshot.strokes
        lockHistory.clear()
        clearRankCaches()
    }

    private data class TapEvidence(val buffer: String, val penalties: Map<Int, Map<Char, Double>>, val version: Long)

    @Volatile
    private var tapEvidence: TapEvidence? = null
    private var tapEvidenceVersion = 0L

    /** A snapshot of the live key-touch model's relative likelihoods. */
    fun setTapEvidence(buffer: String, penalties: Map<Int, Map<Char, Double>>) {
        val previous = tapEvidence
        if (previous?.buffer == buffer && previous.penalties == penalties) return
        tapEvidence = if (penalties.isEmpty()) null else {
            val version = previous?.takeIf { it.penalties == penalties }?.version ?: ++tapEvidenceVersion
            TapEvidence(buffer, penalties, version)
        }
    }
}
