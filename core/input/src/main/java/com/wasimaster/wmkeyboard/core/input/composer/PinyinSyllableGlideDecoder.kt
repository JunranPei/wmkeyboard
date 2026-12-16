package com.wasimaster.wmkeyboard.core.input.composer

import kotlin.math.ln
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Multi-syllable Chinese Pinyin glide-typing decoder using a looping Pinyin syllable lattice
 * (SHARK2 / WFST-inspired geometric alignment + time-synchronous beam search + LibIME rescoring).
 *
 * Unlike single-word English swipe decoders that require the entire swipe to match one pre-stored
 * entry in a static word trie, this decoder builds a sparse DAG of valid Pinyin syllables over
 * adaptively resampled stroke points so arbitrary 1..10+ syllable phrases (e.g. `nijuedene`,
 * `wojintianhenkaixin`, `womenyiqiquchifan`) decode with accurate syllable counts and boundaries.
 */
object PinyinSyllableGlideDecoder {

    /** One decoded multi-syllable Pinyin candidate with its segmented syllables and combined score. */
    data class Result(
        val spelling: String,
        val syllables: List<String>,
        val geoCost: Double,
        val score: Double,
        val slots: List<PinyinGlide.Slot> = emptyList(),
    )

    private const val STEP_ARC_KW = 0.48f
    private const val SESSION_STEP_ARC_KW = 0.64f
    private const val MAX_SESSION_SAMPLES = 640
    private const val MIN_SAMPLES = 24
    private const val MAX_SAMPLES = 136
    private const val EXTRA_LONG_STROKE_SAMPLES = 72
    private const val SIGMA = 0.58f
    private const val MAX_POINT_COST = 14.0f
    private const val START_LETTER_MAX_COST = 3.8f
    private const val INNER_LETTER_MAX_COST = 3.8f
    private const val MAX_EDGE_COST = 8.5f
    private const val OVER_TRAVEL_WEIGHT = 1.45f
    private const val UNDER_TRAVEL_WEIGHT = 0.05f
    private const val CHORD_DEV_WEIGHT = 2.40f
    private const val CHORD_DEV_TOLERANCE = 0.28f
    private const val SYLLABLE_PENALTY = 0.55f
    private const val SINGLE_LETTER_SYL_EXTRA = 0.25f
    private const val LETTER_MATCH_BONUS = 0.0f
    private const val BOUNDARY_REPEAT_COST = 0.20f
    private const val END_TAIL_WEIGHT = 1.20f
    private const val START_HEAD_WEIGHT = 0.90f
    private const val START_ANCHOR_WEIGHT = 0.40f
    private const val END_ANCHOR_WEIGHT = 0.40f
    private const val CORNER_BONUS = 0.22f
    private const val STRAIGHT_PASS_START_PENALTY = 0.25f
    private const val STRAIGHT_PASS_END_PENALTY = 0.0f
    private const val SHAPE_SAMPLES = 24
    private const val SHAPE_WEIGHT = 0.65
    private const val INLINE_LM_WEIGHT = 0.28
    private const val MAX_INLINE_LM_CALLS = 80
    private const val MAX_INLINE_LM_PER_BUCKET = 16
    private const val MAX_SYLLABLE_SPAN_KW = 28.0f
    private const val MAX_TRANSITION_SPAN_KW = 11.5f
    private const val MAX_EDGES_PER_START_SYLLABLE = 2
    private const val DEFAULT_BEAM_WIDTH = 52
    private const val PREVIEW_BEAM_WIDTH = 32
    private const val PREVIEW_RESCORE_POOL = 24
    internal const val MAX_STROKE_SYLLABLES = 32
    private const val INLINE_LM_WINDOW = 24
    private const val FINISH_WINDOW = 256

    internal class SylEdge(
        val tStart: Int,
        val tEnd: Int,
        val syllable: String,
        val syllableId: Int,
        val firstChar: Int,
        val lastChar: Int,
        val cost: Float,
    )

    // Refilled per sample. All referenced edges already live in the stroke lattice.
    private class Transitions {
        var sample = -1
            private set
        var size = 0
            private set
        var edges = arrayOfNulls<SylEdge>(32)
            private set
        var costs = FloatArray(32)
            private set

        fun reset(at: Int) {
            sample = at
            size = 0
        }

        fun add(edge: SylEdge, cost: Float) {
            if (size == edges.size) {
                edges = edges.copyOf(size * 2)
                costs = costs.copyOf(size * 2)
            }
            edges[size] = edge
            costs[size++] = cost
        }
    }

    /** Scratch state for one stroke. Call decode serially when sharing a session. */
    class StrokeSession {
        @Volatile var fingerLifted = false
            private set

        fun onFingerLift() { fingerLifted = true }

        internal var lattice: LatticePrefix? = null
        internal var beamCheckpoints: List<BeamPrefix> = emptyList()
    }

    internal class BeamState(
        val tStart: Int,
        val tEnd: Int,
        val lastChar: Int,
        val cost: Float,
        val syllable: String,
        val prev: BeamState?,
        val sylCount: Int,
        val fullSpelling: String = if (prev == null) syllable else prev.fullSpelling + syllable,
        val order: Int = 0,
    ) {
        private var joined: String? = null
        val joinedPinyin: String
            get() {
                joined?.let { return it }
                val reading = if (prev == null) syllable else prev.joinedPinyin + "'" + syllable
                joined = reading
                return reading
            }

        fun syllablesList(): List<String> {
            val out = ArrayList<String>(sylCount)
            var cur: BeamState? = this
            while (cur != null) {
                out.add(cur.syllable)
                cur = cur.prev
            }
            out.reverse()
            return out
        }

        fun spansList(): List<Triple<Int, Int, String>> {
            val out = ArrayList<Triple<Int, Int, String>>(sylCount)
            var cur: BeamState? = this
            while (cur != null) {
                out.add(Triple(cur.tStart, cur.tEnd, cur.syllable))
                cur = cur.prev
            }
            out.reverse()
            return out
        }
    }

    internal class BeamPrefix(
        val next: Int,
        val buckets: List<List<BeamState>>,
        val bestCosts: FloatArray,
        val nextOrder: Int,
        val lmScores: Map<String, Double>,
        val inlineCalls: Int,
        val lastInline: Int,
        val context: String?,
        val scorer: ((String, String?) -> Double?)?,
        val preview: Boolean,
    )

    internal class LatticePrefix(
        val x: FloatArray,
        val y: FloatArray,
        val keyX: FloatArray,
        val keyY: FloatArray,
        val valid: Set<String>,
        val edges: List<List<SylEdge>>,
        val velocityCosts: FloatArray?,
        val chordStride: Int,
        val chordLengths: FloatArray,
        val chordDeviations: FloatArray,
    )

    private class TrieNode(val prefix: String) {
        val children = IntArray(26) { -1 }
        var syllable: String? = null
        var priorCost: Float = 0f
    }

    private class SyllableTrie(val nodes: Array<TrieNode>, val sourceValid: Set<String>)

    @Volatile
    private var cachedTrie: SyllableTrie? = null

    private fun trieOf(valid: Set<String>): SyllableTrie {
        val existing = cachedTrie
        if (existing != null && existing.sourceValid === valid) return existing
        val nodes = ArrayList<TrieNode>(valid.size * 2 + 16)
        nodes.add(TrieNode(""))
        val dict = CjkDictionaries.pinyin
        val rawFreqs = HashMap<String, Int>(valid.size)
        var maxFreq = 1
        if (!dict.isEmpty) {
            for (syl in valid) {
                val freq = dict.exact(syl).size.coerceAtLeast(1)
                rawFreqs[syl] = freq
                if (freq > maxFreq) maxFreq = freq
            }
        }
        val maxLog = ln(1.0 + maxFreq).toFloat().coerceAtLeast(1f)
        for (syl in valid) {
            if (syl.isEmpty() || syl.any { it !in 'a'..'z' }) continue
            var u = 0
            for (ch in syl) {
                val idx = ch - 'a'
                var next = nodes[u].children[idx]
                if (next == -1) {
                    next = nodes.size
                    nodes[u].children[idx] = next
                    nodes.add(TrieNode(nodes[u].prefix + ch))
                }
                u = next
            }
            nodes[u].syllable = syl
            val f = rawFreqs[syl] ?: 1
            // Mild prior penalty (0.0 .. 0.65) favoring common syllables without overriding geometry.
            nodes[u].priorCost = if (rawFreqs.isEmpty()) 0f else {
                ((maxLog - ln(1.0 + f).toFloat()) / maxLog * 0.65f).coerceIn(0f, 0.65f)
            }
        }
        return SyllableTrie(nodes.toTypedArray(), valid).also { cachedTrie = it }
    }

    /**
     * Decodes a continuous touch trajectory into top-K multi-syllable Pinyin sequences.
     *
     * @param xs X coordinates of raw stroke samples (pixels).
     * @param ys Y coordinates of raw stroke samples (pixels).
     * @param keyCenters Map of lowercase `'a'..'z'` to `(x, y)` key centers in pixels.
     * @param keyWidthPx Width of one standard letter key in pixels.
     * @param limit Maximum number of distinct Pinyin sequences to return.
     * @param preview True while the finger is still moving (bounds search and omits slot expansion).
     * @param rescoreWithLibime When true and LibIME is available, rescores top geometric candidates
     * @param session Reuses the stable syllable edges as new samples arrive on the same stroke.
     *   using LibIME sentence log-probability so linguistically valid phrases outrank geometric ties.
     * @param context Optional preceding Hanzi word for LibIME bigram context.
     */
    @JvmOverloads
    fun decode(
        xs: FloatArray,
        ys: FloatArray,
        keyCenters: Map<Char, Pair<Float, Float>>,
        keyWidthPx: Float,
        limit: Int = PinyinGlide.READING_POOL,
        preview: Boolean = false,
        rescoreWithLibime: Boolean = true,
        context: String? = null,
        ts: LongArray? = null,
        lmScorer: ((String, String?) -> Double?)? = null,
        checkActive: (() -> Unit)? = null,
        session: StrokeSession? = null,
        onStage: ((String) -> Unit)? = null,
    ): List<Result> = decodeTrajectory(
        xs, ys, keyCenters, keyWidthPx, limit, preview, rescoreWithLibime, context, ts,
        lmScorer, checkActive, session, onStage, incompleteTail = false,
    )

    private fun decodeTrajectory(
        xs: FloatArray,
        ys: FloatArray,
        keyCenters: Map<Char, Pair<Float, Float>>,
        keyWidthPx: Float,
        limit: Int,
        preview: Boolean,
        rescoreWithLibime: Boolean,
        context: String?,
        ts: LongArray?,
        lmScorer: ((String, String?) -> Double?)?,
        checkActive: (() -> Unit)?,
        session: StrokeSession?,
        onStage: ((String) -> Unit)?,
        incompleteTail: Boolean,
    ): List<Result> {
        onStage?.invoke(if (incompleteTail) "incompleteTail" else "resample")
        val valid = PinyinSyllables.valid
        if (valid.isEmpty() || xs.size < 2 || xs.size != ys.size || keyWidthPx <= 0f || keyCenters.size < 20) {
            return emptyList()
        }
        val invKw = 1f / keyWidthPx
        val kx = FloatArray(26) { Float.NaN }
        val ky = FloatArray(26) { Float.NaN }
        for ((ch, pos) in keyCenters) {
            val idx = ch.lowercaseChar() - 'a'
            if (idx in 0..25) {
                kx[idx] = pos.first * invKw
                ky[idx] = pos.second * invKw
            }
        }
        val keyDist = Array(26) { a ->
            FloatArray(26) { b ->
                if (kx[a].isNaN() || kx[b].isNaN()) 99f
                else {
                    val dx = kx[a] - kx[b]
                    val dy = ky[a] - ky[b]
                    sqrt(dx * dx + dy * dy)
                }
            }
        }

        // 1. Adaptive arc-length resampling in key-width units.
        val rawN = xs.size
        val cumArc = FloatArray(rawN)
        for (i in 1 until rawN) {
            val dx = (xs[i] - xs[i - 1]) * invKw
            val dy = (ys[i] - ys[i - 1]) * invKw
            cumArc[i] = cumArc[i - 1] + sqrt(dx * dx + dy * dy)
        }
        val totalArc = cumArc[rawN - 1]
        if (!totalArc.isFinite() || totalArc < 0.35f) return emptyList()

        val sampleLimit = MAX_SAMPLES + (totalArc - 96f).toInt().coerceIn(0, EXTRA_LONG_STROKE_SAMPLES)
        val fixedSamples = kotlin.math.ceil(totalArc / SESSION_STEP_ARC_KW).toInt().coerceAtMost(MAX_SESSION_SAMPLES + 1) + 1
        val reuseLattice = session != null && fixedSamples in MIN_SAMPLES..MAX_SESSION_SAMPLES
        val numSamples = if (reuseLattice) fixedSamples else (totalArc / STEP_ARC_KW).toInt().coerceIn(MIN_SAMPLES, sampleLimit)
        val sx = FloatArray(numSamples)
        val sy = FloatArray(numSamples)
        val hasTimestamps = ts != null && ts.size == rawN && ts[rawN - 1] > ts[0]
        val st = if (hasTimestamps) FloatArray(numSamples) else null
        val stepArc = if (reuseLattice) SESSION_STEP_ARC_KW else totalArc / (numSamples - 1)
        var rawIdx = 0
        for (t in 0 until numSamples) {
            val target = (t * stepArc).coerceAtMost(totalArc)
            while (rawIdx < rawN - 2 && cumArc[rawIdx + 1] < target) rawIdx++
            val segLen = cumArc[rawIdx + 1] - cumArc[rawIdx]
            val frac = if (segLen > 1e-6f) ((target - cumArc[rawIdx]) / segLen).coerceIn(0f, 1f) else 0f
            sx[t] = (xs[rawIdx] + frac * (xs[rawIdx + 1] - xs[rawIdx])) * invKw
            sy[t] = (ys[rawIdx] + frac * (ys[rawIdx + 1] - ys[rawIdx])) * invKw
            if (st != null && ts != null) {
                st[t] = (ts[rawIdx] - ts[0]).toFloat() + frac * (ts[rawIdx + 1] - ts[rawIdx]).toFloat()
            }
        }
        // Compute smoothed local velocity profile (Quinn & Zhai 2016): users decelerate slightly
        // near intended via-points and cruise at peak speed over unrelated pass-through keys.
        val velCost: FloatArray? = if (st != null && numSamples >= 6) {
            val speeds = FloatArray(numSamples)
            for (t in 2 until numSamples - 2) {
                val dt = (st[t + 2] - st[t - 2]).coerceAtLeast(1f)
                speeds[t] = (4f * stepArc) / dt * 1000f
            }
            speeds[0] = speeds[2]
            speeds[1] = speeds[2]
            speeds[numSamples - 2] = speeds[numSamples - 3]
            speeds[numSamples - 1] = speeds[numSamples - 3]
            // Earlier costs must stay comparable as new motion arrives.
            val interior = speeds.copyOfRange(2, if (reuseLattice) 14 else numSamples - 2)
            interior.sort()
            val medianSpeed = interior[interior.size / 2].coerceAtLeast(0.5f)
            FloatArray(numSamples) { t ->
                val rel = speeds[t] / medianSpeed
                when {
                    rel < 0.72f -> -((0.72f - rel) / 0.72f * 0.22f).coerceIn(0f, 0.22f)
                    rel > 1.25f -> ((rel - 1.25f) * 0.45f).coerceIn(0f, 0.32f)
                    else -> 0f
                }
            }
        } else null
        // Preserve sharp macroscopic turning points (e.g. 180-degree reversals like q->i->q or i->q->u)
        // so uniform arc-length resampling does not clip the apex by up to stepArc/2.
        var prevAnchor = 0
        var nextAnchor = 0
        val cornerWindow = 0.22f
        for (i in 1 until rawN - 1) {
            val ci = cumArc[i]
            while (prevAnchor + 1 < i && ci - cumArc[prevAnchor + 1] >= cornerWindow) prevAnchor++
            if (nextAnchor <= i) nextAnchor = i + 1
            while (nextAnchor + 1 < rawN && cumArc[nextAnchor] - ci < cornerWindow) nextAnchor++
            val ax = (xs[i] - xs[prevAnchor]) * invKw
            val ay = (ys[i] - ys[prevAnchor]) * invKw
            val bx = (xs[nextAnchor] - xs[i]) * invKw
            val by = (ys[nextAnchor] - ys[i]) * invKw
            val la = sqrt(ax * ax + ay * ay)
            val lb = sqrt(bx * bx + by * by)
            if (la > 0.15f && lb > 0.15f) {
                val cosTheta = (ax * bx + ay * by) / (la * lb)
                if (cosTheta < 0.25f) {
                    val tSnap = ((ci / stepArc) + 0.5f).toInt().coerceIn(1, numSamples - 2)
                    sx[tSnap] = xs[i] * invKw
                    sy[tSnap] = ys[i] * invKw
                }
            }
        }

        // 2. Precompute corner sharpness (turning-angle anchor bonus) using both 1-step and 2-step
        //    windows so tight turns (e.g. u->y->u) and gentle rounded corners are both preserved.
        val cornerSharpness = FloatArray(numSamples)
        for (t in 1 until numSamples - 1) {
            var best = 0f
            for (w in 1..2) {
                if (t - w < 0 || t + w >= numSamples) continue
                val ax = sx[t] - sx[t - w]
                val ay = sy[t] - sy[t - w]
                val bx = sx[t + w] - sx[t]
                val by = sy[t + w] - sy[t]
                val la = sqrt(ax * ax + ay * ay)
                val lb = sqrt(bx * bx + by * by)
                if (la > 1e-4f && lb > 1e-4f) {
                    val cosTheta = (ax * bx + ay * by) / (la * lb)
                    val s = ((0.65f - cosTheta) / 0.65f).coerceIn(0f, 1f)
                    if (s > best) best = s
                }
            }
            cornerSharpness[t] = best
        }
        val invTwoSigma2 = 1f / (2f * SIGMA * SIGMA)
        val pointCost = Array(26) { c ->
            FloatArray(numSamples) { t ->
                if (kx[c].isNaN()) MAX_POINT_COST
                else {
                    val dx = sx[t] - kx[c]
                    val dy = sy[t] - ky[c]
                    min(MAX_POINT_COST, (dx * dx + dy * dy) * invTwoSigma2)
                }
            }
        }
        onStage?.invoke("lattice")
        // 3. Build sparse Syllable Lattice: edges (tStart -> tEnd, syllable, firstChar, lastChar, internalCost).
        val trie = trieOf(valid)
        val nodes = trie.nodes
        val rootChildren = nodes[0].children
        val maxSylSteps = (MAX_SYLLABLE_SPAN_KW / stepArc).toInt().coerceIn(8, numSamples - 1)
        val maxStepGap = (11.5f / stepArc).toInt().coerceIn(8, 44)
        val maxTransSteps = (MAX_TRANSITION_SPAN_KW / stepArc).toInt().coerceIn(6, numSamples - 1)
        val travelSlack = 0.55f * stepArc
        val transTravelSlack = maxOf(0.55f * stepArc, 0.80f)

        var unchanged = 0
        val previous = if (reuseLattice) session?.lattice else null
        if (previous != null && previous.valid === valid &&
            previous.keyX.contentEquals(kx) && previous.keyY.contentEquals(ky)
        ) {
            val common = min(numSamples, previous.x.size)
            while (unchanged < common && sx[unchanged] == previous.x[unchanged] &&
                sy[unchanged] == previous.y[unchanged]
            ) unchanged++
        }

        // Precompute chord-length and chord-deviation penalties once for all reachable (pt, t) pairs
        // so inner DP/beam loops do O(1) lookups instead of recomputing distances repeatedly.
        val maxChordSpan = maxOf(maxStepGap, maxTransSteps)
        val chordStride = maxChordSpan + 1
        val chordLenTable = FloatArray(numSamples * chordStride)
        val chordDevTable = FloatArray(numSamples * chordStride)
        // A row can be copied when every sample it spans is unchanged.
        val stableChordEnd = if (previous?.chordStride == chordStride) unchanged else 0
        val stableChordRows = (stableChordEnd - maxChordSpan).coerceAtLeast(0)
        if (stableChordRows > 0) {
            val cells = stableChordRows * chordStride
            previous!!.chordLengths.copyInto(chordLenTable, endIndex = cells)
            previous.chordDeviations.copyInto(chordDevTable, endIndex = cells)
        }
        for (pt in stableChordRows until numSamples - 1) {
            val x0 = sx[pt]
            val y0 = sy[pt]
            val rowOff = pt * chordStride - pt
            val tHi = min(numSamples - 1, pt + maxChordSpan)
            for (t in pt + 1..tHi) {
                val dx = sx[t] - x0
                val dy = sy[t] - y0
                val len2 = dx * dx + dy * dy
                chordLenTable[rowOff + t] = sqrt(len2)
                if (t < pt + 3) continue
                var maxD2 = 0f
                if (len2 < 1e-6f) {
                    for (k in pt + 1 until t) {
                        val ex = sx[k] - x0
                        val ey = sy[k] - y0
                        val d2 = ex * ex + ey * ey
                        if (d2 > maxD2) maxD2 = d2
                    }
                } else {
                    val invLen2 = 1f / len2
                    for (k in pt + 1 until t) {
                        val ex = sx[k] - x0
                        val ey = sy[k] - y0
                        val proj = ((ex * dx + ey * dy) * invLen2).coerceIn(0f, 1f)
                        val px = ex - proj * dx
                        val py = ey - proj * dy
                        val d2 = px * px + py * py
                        if (d2 > maxD2) maxD2 = d2
                    }
                }
                val dev = sqrt(maxD2) - CHORD_DEV_TOLERANCE
                if (dev > 0f) chordDevTable[rowOff + t] = CHORD_DEV_WEIGHT * dev
            }
        }

        // Only soften straight-line overshoot on short adjacent-key moves (ideal <= 2.2 kw, e.g. y->u
        // drifting toward i) where endpoint drift is already penalized by pointCost, without loosening
        // long-span geometric discrimination (e.g. w->o vs e->i, q->i vs q->u).
        fun travelCost(actual: Float, ideal: Float, chordLen: Float, slack: Float = travelSlack): Float {
            val overRef = if (ideal <= 2.2f && chordLen > ideal) {
                ideal + 0.55f * (chordLen - ideal)
            } else {
                ideal
            }
            return when {
                actual - overRef > slack -> OVER_TRAVEL_WEIGHT * (actual - overRef - slack)
                ideal - actual > slack -> UNDER_TRAVEL_WEIGHT * (ideal - actual - slack)
                else -> 0f
            }
        }

        // Each edge can inspect its full syllable span, plus the corner window at its end.
        val reusedStarts = minOf((unchanged - maxSylSteps - 2).coerceAtLeast(0), previous?.edges?.size ?: 0)
        val edgesFrom = Array<List<SylEdge>>(numSamples) { t ->
            if (t < reusedStarts) previous!!.edges[t] else emptyList()
        }
        val freshEdges = ArrayList<SylEdge>()
        val maxEdges = MAX_EDGES_PER_START_SYLLABLE

        // Reusable DP buffers for DFS over the 410-syllable trie from each t0.
        // Depth is at most 6 (longest Pinyin syllable is "zhuang").
        val dp = Array(7) { FloatArray(numSamples) }
        val dpMinT = IntArray(7)
        val dpMaxT = IntArray(7)

        fun dfs(t0: Int, firstChar: Int, depth: Int, nodeIdx: Int, prevChar: Int) {
            val node = nodes[nodeIdx]
            val prevMin = dpMinT[depth]
            val prevMax = dpMaxT[depth]
            val prevRow = dp[depth]
            val syl = node.syllable
            if (incompleteTail && syl == null && numSamples - 1 in prevMin..prevMax) {
                val last = numSamples - 1
                val cost = prevRow[last]
                if (cost <= MAX_EDGE_COST) {
                    freshEdges.add(SylEdge(t0, last, node.prefix, nodeIdx, firstChar, prevChar, cost))
                }
            }
            if (syl != null) {
                // Only penalize 1-letter vowel syllables (a, e, o) when they sit on a flat pass-through;
                // a sharp turning point on e/a/o (e.g. i -> e -> l in "太饿了") is an intentional vertex.
                val lenAdjust = if (syl.length == 1) {
                    SINGLE_LETTER_SYL_EXTRA * (1f - cornerSharpness[t0])
                } else {
                    -LETTER_MATCH_BONUS * (syl.length - 1)
                }
                // Keep up to `maxEdges` well-separated local-best end times for (t0, syl) so repeated
                // letters later in the stroke (e.g. e1 vs e2 in nijuedene) don't evict the earlier match.
                var bestT1 = -1
                var bestC1 = Float.POSITIVE_INFINITY
                for (t in prevMin..prevMax) {
                    val c = prevRow[t]
                    if (c >= 1e8f) continue
                    val endPassPen = if (t < numSamples - 3) STRAIGHT_PASS_END_PENALTY * (1f - cornerSharpness[t]) else 0f
                    val totalC = c + node.priorCost + lenAdjust + endPassPen
                    if (totalC < bestC1) {
                        bestC1 = totalC
                        bestT1 = t
                    }
                }
                val list = freshEdges
                val maxEdgeCost = MAX_EDGE_COST + 1.8f * (syl.length - 2).coerceAtLeast(0)
                if (bestT1 >= 0 && bestC1 <= maxEdgeCost) {
                    list.add(SylEdge(t0, bestT1, syl, nodeIdx, firstChar, prevChar, bestC1))
                    if (maxEdges > 1) {
                        var bestT2 = -1
                        var bestC2 = Float.POSITIVE_INFINITY
                        var bestCornerT = -1
                        var bestCornerC = Float.POSITIVE_INFINITY
                        for (t in prevMin..prevMax) {
                            val sep = kotlin.math.abs(t - bestT1)
                            if (sep < 2) continue
                            val c = prevRow[t]
                            if (c >= 1e8f) continue
                            val endPassPen = if (t < numSamples - 3) STRAIGHT_PASS_END_PENALTY * (1f - cornerSharpness[t]) else 0f
                            val totalC = c + node.priorCost + lenAdjust + endPassPen
                            if (cornerSharpness[t] >= 0.45f && totalC < bestCornerC) {
                                bestCornerC = totalC
                                bestCornerT = t
                            }
                            if (sep >= 3 && totalC < bestC2) {
                                bestC2 = totalC
                                bestT2 = t
                            }
                        }
                        val pickT2 = if (bestCornerT >= 0 && bestCornerC <= maxEdgeCost && bestCornerC <= bestC1 + 3.2f) {
                            bestCornerT
                        } else if (bestT2 >= 0 && bestC2 <= maxEdgeCost && bestC2 <= bestC1 + 3.2f) {
                            bestT2
                        } else {
                            -1
                        }
                        if (pickT2 >= 0) {
                            val pickC2 = if (pickT2 == bestCornerT) bestCornerC else bestC2
                            list.add(SylEdge(t0, pickT2, syl, nodeIdx, firstChar, prevChar, pickC2))
                        }
                    }
                }
            }
            if (depth >= 6) return
            val nextDepth = depth + 1
            val nextRow = dp[nextDepth]
            val children = node.children
            val tEndLimit = min(numSamples - 1, t0 + maxSylSteps)
            for (c in 0..25) {
                val child = children[c]
                if (child == -1) continue
                val ideal = keyDist[prevChar][c]
                val pCostC = pointCost[c]
                val minT = prevMin + 1
                val maxT = min(tEndLimit, prevMax + maxStepGap)
                if (minT > maxT) continue
                var newMin = Int.MAX_VALUE
                var newMax = -1
                for (t in minT..maxT) {
                    val loc = pCostC[t]
                    if (loc > INNER_LETTER_MAX_COST) {
                        nextRow[t] = 1e9f
                        continue
                    }
                    var best = 1e9f
                    val fromLo = maxOf(prevMin, t - maxStepGap)
                    val fromHi = minOf(prevMax, t - 1)
                    for (pt in fromLo..fromHi) {
                        val base = prevRow[pt]
                        if (base >= 1e8f) continue
                        val actual = (t - pt) * stepArc
                        val cell = pt * chordStride + (t - pt)
                        val travel = travelCost(actual, ideal, chordLenTable[cell]) + chordDevTable[cell]
                        val cand = base + travel
                        if (cand < best) best = cand
                    }
                    if (best < 1e8f) {
                        val total = (best + loc - CORNER_BONUS * cornerSharpness[t]).coerceAtLeast(0f)
                        nextRow[t] = total
                        if (t < newMin) newMin = t
                        if (t > newMax) newMax = t
                    } else {
                        nextRow[t] = 1e9f
                    }
                }
                if (newMax >= newMin) {
                    dpMinT[nextDepth] = newMin
                    dpMaxT[nextDepth] = newMax
                    dfs(t0, firstChar, nextDepth, child, c)
                }
            }
        }

        for (t0 in reusedStarts until numSamples) {
            checkActive?.invoke()
            freshEdges.clear()
            for (c in 0..25) {
                val child = rootChildren[c]
                if (child == -1) continue
                val loc = pointCost[c][t0]
                if (loc > START_LETTER_MAX_COST) continue
                dp[1][t0] = loc
                dpMinT[1] = t0
                dpMaxT[1] = t0
                dfs(t0, c, 1, child, c)
            }
            val list = freshEdges
            if (list.size > 1) {
                val baseCost = list.minOf { it.cost }
                // Allow longer syllables (e.g. nian, wang, zhuang) proportionally more cumulative
                // trajectory budget so a short 2-letter prefix (e.g. ni) cannot evict them.
                list.removeAll { it.cost > baseCost + 3.8f + 1.5f * (it.syllable.length - 2).coerceAtLeast(0) }
                if (list.size > 56) {
                    list.sortBy { it.cost - 0.6f * (it.syllable.length - 2).coerceAtLeast(0) }
                    list.subList(56, list.size).clear()
                }
            }
            edgesFrom[t0] = list.toList()
        }

        // 4. Time-synchronous Beam Search over the Syllable Lattice from t = 0 to numSamples - 1.
        val beamWidth = if (preview) PREVIEW_BEAM_WIDTH else DEFAULT_BEAM_WIDTH
        val minEndT = (numSamples - 4).coerceAtLeast(0)
        val bestCostAt = FloatArray(numSamples) { Float.POSITIVE_INFINITY }
        val beamMargin = 4.5f

        // On-the-fly LM beam pruning (WFST-inspired): when decoding multi-syllable strokes
        // with an active LM, cache prefix LM scores so beam pruning at overflowing buckets
        // retains linguistically valid prefixes (e.g. leng'chao -> leng'chao're -> leng'chao're'feng)
        // instead of relying purely on a fixed post-hoc geometric rescore pool.
        val activeLm: ((String, String?) -> Double?)? = when {
            lmScorer != null -> lmScorer
            rescoreWithLibime && LibimePinyin.available -> LibimePinyin::sentenceScore
            else -> null
        }
        val useInlineLm = !preview && activeLm != null && totalArc >= 10f
        val capacities = IntArray(numSamples) { t ->
            when {
                t >= minEndT -> FINISH_WINDOW
                useInlineLm -> beamWidth + INLINE_LM_WINDOW
                else -> beamWidth
            }
        }
        val byCostThenArrival = Comparator<BeamState> { a, b ->
            val byCost = java.lang.Float.compare(a.cost, b.cost)
            if (byCost == 0) a.order.compareTo(b.order) else byCost
        }
        val beams = Array(numSamples) { java.util.TreeSet(byCostThenArrival) }
        val fullBucketCutoff = FloatArray(numSamples) { Float.POSITIVE_INFINITY }
        val statesBySpelling = Array(numSamples) { HashMap<String, BeamState>() }
        // Multiple edges for a syllable can extend the same parent. Reuse the
        // resulting spelling and its string hash within that parent's expansion.
        val appendedSpellings = arrayOfNulls<String>(nodes.size)
        val spellingOwners = arrayOfNulls<BeamState>(nodes.size)
        var stateOrder = 0
        // Keep the same best distinct spellings and tie order as sorting the entire bucket.
        fun offer(edge: SylEdge, cost: Float, parent: BeamState?) {
            val end = edge.tEnd
            val best = bestCostAt[end]
            if (cost > best + beamMargin) return
            if (cost < best) bestCostAt[end] = cost
            if (cost >= fullBucketCutoff[end]) return
            val id = edge.syllableId
            val spelling = when {
                parent == null -> edge.syllable
                spellingOwners[id] === parent -> appendedSpellings[id]!!
                else -> (parent.fullSpelling + edge.syllable).also {
                    spellingOwners[id] = parent
                    appendedSpellings[id] = it
                }
            }
            val states = beams[end]
            val bySpelling = statesBySpelling[end]
            val existing = bySpelling[spelling]
            if (existing != null) {
                if (cost >= existing.cost) return
                states.remove(existing)
            } else if (states.size == capacities[end]) {
                bySpelling.remove(states.pollLast()!!.fullSpelling)
            }
            val state = BeamState(
                edge.tStart, end, edge.lastChar, cost, edge.syllable, parent,
                (parent?.sylCount ?: 0) + 1, spelling, order = stateOrder++,
            )
            states.add(state)
            bySpelling[spelling] = state
            if (states.size == capacities[end]) fullBucketCutoff[end] = states.last().cost
        }
        val stableBeamEnd = (reusedStarts - maxTransSteps).coerceAtLeast(0)
        val checkpoints = session?.beamCheckpoints.orEmpty()
        val checkpointIndex = checkpoints.indexOfLast {
            it.next <= stableBeamEnd && it.context == context && it.scorer == activeLm && it.preview == preview &&
                (0 until it.next + maxTransSteps).all { sample ->
                    previous?.velocityCosts?.get(sample) == velCost?.get(sample)
                }
        }
        val checkpoint = checkpoints.getOrNull(checkpointIndex)
        onStage?.invoke(if (checkpoint == null) "beam" else "beamResumed")
        if (checkpoint != null) {
            stateOrder = checkpoint.nextOrder
            checkpoint.bestCosts.copyInto(bestCostAt, destinationOffset = checkpoint.next)
            for ((index, states) in checkpoint.buckets.withIndex()) {
                val t = checkpoint.next + index
                beams[t].addAll(states)
                if (states.size == capacities[t]) fullBucketCutoff[t] = beams[t].last().cost
                for (state in states) statesBySpelling[t][state.fullSpelling] = state
            }
        }
        val lmCache = HashMap<String, Double>(256)
        if (checkpoint != null) lmCache.putAll(checkpoint.lmScores)
        var inlineLmCalls = checkpoint?.inlineCalls ?: 0
        fun cachedLmScore(joined: String, respectInlineBudget: Boolean): Double? {
            checkActive?.invoke()
            if (activeLm == null) return null
            lmCache[joined]?.let { return if (it.isNaN()) null else it }
            if (respectInlineBudget && inlineLmCalls >= MAX_INLINE_LM_CALLS) return null
            if (respectInlineBudget) inlineLmCalls++
            val score = activeLm.invoke(joined, context)
            val valid = score != null && score.isFinite()
            lmCache[joined] = if (valid) score else Double.NaN
            return if (valid) score else null
        }

        // Seed starting syllables near t = 0 (allow slight start jitter up to 3 samples,
        // with extra start-key anchoring at t = 0 since initial touch accuracy is highest).
        val maxStartT = min(3, numSamples - 1)
        if (checkpoint == null) for (t0 in 0..maxStartT) {
            val headCost = START_HEAD_WEIGHT * t0 * stepArc
            for (edge in edgesFrom[t0]) {
                val startAnchor = START_ANCHOR_WEIGHT * pointCost[edge.firstChar][0]
                val total = headCost + startAnchor + edge.cost + SYLLABLE_PENALTY
                offer(edge, total, null)
            }
        }

        val finished = ArrayList<BeamState>()
        val transitionCosts = FloatArray((maxTransSteps + 1) * 26 * 26)
        val transitionsByEnding = arrayOfNulls<Transitions>(52)
        var lastInlineLmT = checkpoint?.lastInline ?: -10
        val checkpointAt = if (reuseLattice) numSamples - maxSylSteps - maxTransSteps - 7 else -1
        val checkpointSpacing = 16
        val nextCheckpoints = checkpoints.take(checkpointIndex + 1).toMutableList()

        for (t in (checkpoint?.next ?: 0) until numSamples) {
            if (t > (checkpoint?.next ?: 3) &&
                (t == checkpointAt || t == checkpointAt - checkpointSpacing || t == checkpointAt - 2 * checkpointSpacing)
            ) {
                val end = min(numSamples, t + maxSylSteps + maxTransSteps)
                nextCheckpoints.add(BeamPrefix(
                    t, (t until end).map { beams[it].toList() }, bestCostAt.copyOfRange(t, end),
                    stateOrder, HashMap(lmCache), inlineLmCalls, lastInlineLmT, context, activeLm, preview,
                ))
            }
            val bucket = beams[t]
            checkActive?.invoke()
            if (bucket.isEmpty()) continue
            // Prune bucket keeping best state per spelling up to beamWidth for expansion,
            // while preserving an extra LM rerank window on crowded mid-stroke buckets and
            // up to 256 distinct spellings at the finish line (t >= minEndT).
            val allowBucketLm = useInlineLm && t < minEndT &&
                bucket.size > beamWidth &&
                t - lastInlineLmT >= 3 &&
                inlineLmCalls < MAX_INLINE_LM_CALLS
            val keepLimit = when {
                t >= minEndT -> FINISH_WINDOW
                allowBucketLm -> beamWidth + INLINE_LM_WINDOW
                else -> beamWidth
            }
            val deduped = bucket.take(keepLimit).toMutableList()
            bucket.clear()
            statesBySpelling[t].clear()
            // On-the-fly LM pruning when a mid-stroke bucket overflows beamWidth:
            // re-rank the top geometric window with cached prefix LM scores so valid
            // multi-syllable phrases (e.g. you'yu'tai'e'le, leng'chao're'feng) survive
            // beam pruning through combinatorial ambiguity.
            if (allowBucketLm && deduped.size > beamWidth) {
                lastInlineLmT = t
                var bucketCalls = 0
                val rerankCount = min(deduped.size, beamWidth + INLINE_LM_WINDOW)
                val rankScores = DoubleArray(rerankCount)
                for (i in 0 until rerankCount) {
                    val st = deduped[i]
                    if (st.sylCount < 2) {
                        rankScores[i] = st.cost.toDouble()
                    } else {
                        val cached = lmCache[st.joinedPinyin]
                        val lm = when {
                            cached != null -> if (cached.isNaN()) null else cached
                            bucketCalls < MAX_INLINE_LM_PER_BUCKET && inlineLmCalls < MAX_INLINE_LM_CALLS -> {
                                bucketCalls++
                                cachedLmScore(st.joinedPinyin, respectInlineBudget = true)
                            }
                            else -> null
                        }
                        rankScores[i] = if (lm != null) {
                            st.cost.toDouble() - INLINE_LM_WEIGHT * (lm + 2.2 * st.sylCount)
                        } else {
                            st.cost.toDouble()
                        }
                    }
                }
                val order = Array(rerankCount) { it }
                order.sortBy { rankScores[it] }
                val reordered = ArrayList<BeamState>(rerankCount)
                for (idx in order) reordered.add(deduped[idx])
                for (i in 0 until rerankCount) deduped[i] = reordered[i]
            }
            val pruned = ArrayList<BeamState>(min(deduped.size, beamWidth))
            val tailCost = if (t >= minEndT) END_TAIL_WEIGHT * (numSamples - 1 - t) * stepArc else 0f
            for (st in deduped) {
                if (pruned.size < beamWidth) pruned.add(st)
                if (t >= minEndT) {
                    val endAnchor = END_ANCHOR_WEIGHT * pointCost[st.lastChar][numSamples - 1]
                    finished.add(BeamState(st.tStart, st.tEnd, st.lastChar, st.cost + tailCost + endAnchor, st.syllable, st.prev, st.sylCount, st.fullSpelling))
                }
            }

            // Expand each surviving state to next syllable starting at tNext >= t.
            val maxNextT = min(numSamples - 1, t + maxTransSteps)
            transitionCosts.fill(Float.NaN, toIndex = (maxNextT - t + 1) * 26 * 26)
            fun fillTransitions(lastChar: Int, singleLetter: Boolean, options: Transitions) {
                options.reset(t)
                for (tNext in t..maxNextT) {
                    val nextEdges = edgesFrom[tNext]
                    if (nextEdges.isEmpty()) continue
                    val chordCell = t * chordStride + (tNext - t)
                    val chordPen = chordDevTable[chordCell]
                    if (chordPen > 6.5f) continue
                    val actual = (tNext - t) * stepArc
                    for (edge in nextEdges) {
                        // A consecutive syllable ending on the same key (e.g. shu + yu on 'u') cannot
                        // be hallucinated at the stroke endpoint without actually leaving and returning.
                        if (edge.lastChar == lastChar && (edge.tEnd - t) * stepArc < 0.85f) continue
                        val isVowelStart = edge.firstChar == ('a' - 'a') || edge.firstChar == ('e' - 'a') || edge.firstChar == ('o' - 'a')
                        val sameKey = !isVowelStart && edge.firstChar == lastChar
                        val adjKey = !isVowelStart && !sameKey && keyDist[lastChar][edge.firstChar] <= 1.25f
                        if (tNext == t && !sameKey && !adjKey) continue
                        // Short vowel repeats depend on the previous spelling. The remaining
                        // transition cost depends only on the samples and the two keys.
                        if (tNext > t && isVowelStart && edge.firstChar == lastChar &&
                            singleLetter && actual < 0.65f
                        ) continue
                        val costIndex = ((tNext - t) * 26 + lastChar) * 26 + edge.firstChar
                        var transCost = transitionCosts[costIndex]
                        if (transCost.isNaN()) {
                            transCost = if (tNext == t) {
                            if (sameKey) {
                                // Avoid double-counting the shared key's pointCost when consecutive
                                // syllables share a boundary letter (e.g. zhong + guo, jin + nian).
                                BOUNDARY_REPEAT_COST - pointCost[edge.firstChar][tNext]
                            } else {
                                // Adjacent boundary keys (e.g. n->b in lian'bi, i->j in bi'jiao) can
                                // share a single resampled point under fast corner-cutting.
                                BOUNDARY_REPEAT_COST + 0.15f
                            }
                        } else {
                            val ideal = keyDist[lastChar][edge.firstChar]
                            val vPen = if (velCost != null) velCost[tNext] else 0f
                            val vowelRepeatPen = if (isVowelStart && edge.firstChar == lastChar && actual < 0.65f) 1.8f else 0f
                            // For vowel-start transitions (e.g. li -> ou on an o->i->u swipe for "lou"),
                            // penalize teleporting without traveling to the vowel key or moving opposite
                            // to the ideal key-to-key vector.
                            var vowelDirPen = 0f
                            if (isVowelStart && edge.firstChar != lastChar && ideal >= 0.8f) {
                                if (actual < 0.5f * ideal) {
                                    vowelDirPen += 1.6f * (0.5f * ideal - actual)
                                }
                                val moveDx = sx[tNext] - sx[t]
                                val moveDy = sy[tNext] - sy[t]
                                val idealDx = kx[edge.firstChar] - kx[lastChar]
                                val idealDy = ky[edge.firstChar] - ky[lastChar]
                                if (moveDx * idealDx + moveDy * idealDy < 0f) {
                                    vowelDirPen += 2.0f
                                }
                            }
                            val straightPassPen = STRAIGHT_PASS_START_PENALTY * (1f - cornerSharpness[tNext])
                            val transChordLen = chordLenTable[chordCell]
                            (travelCost(actual, ideal, transChordLen, transTravelSlack) + chordPen + vPen + vowelRepeatPen + vowelDirPen + straightPassPen).coerceAtLeast(0f)
                        }
                            transitionCosts[costIndex] = transCost
                        }
                        if (transCost > 8.5f) continue
                        if (edge.tEnd > t) options.add(edge, transCost)
                    }
                }
            }
            for (st in pruned) {
                if (st.sylCount >= MAX_STROKE_SYLLABLES) continue
                val singleLetter = st.syllable.length == 1
                val ending = st.lastChar + if (singleLetter) 26 else 0
                val options = transitionsByEnding[ending] ?: Transitions().also {
                    transitionsByEnding[ending] = it
                }
                if (options.sample != t) fillTransitions(st.lastChar, singleLetter, options)
                for (i in 0 until options.size) {
                    val edge = options.edges[i]!!
                    val transCost = options.costs[i]
                    val newCost = st.cost + transCost + edge.cost + SYLLABLE_PENALTY
                    offer(edge, newCost, st)
                }
            }
        }

        if (session != null && !incompleteTail) {
            session.lattice = if (reuseLattice) {
                LatticePrefix(sx, sy, kx, ky, valid, edgesFrom.asList(), velCost, chordStride, chordLenTable, chordDevTable)
            } else null
            session.beamCheckpoints = nextCheckpoints.takeLast(3)
        }
        // An open syllable (e.g. the x of xiang) can only terminate this trajectory.
        // Keep all complete readings ahead of this fallback, and keep endpoint-only
        // edges out of the session reused when the finger continues.
        if (finished.isEmpty()) {
            if (incompleteTail) return emptyList()
            return decodeTrajectory(
                xs, ys, keyCenters, keyWidthPx, limit, preview, rescoreWithLibime, context, ts,
                lmScorer, checkActive, session, onStage, incompleteTail = true,
            )
        }
        onStage?.invoke("rescore")
        finished.sortBy { it.cost }

        // On multi-syllable strokes with an active LM, score the top distinct parent prefixes
        // (e.g. "leng'chao're" vs "leng'chao'ye") before capping `geoBest`, so a 1-key drift on
        // the final syllable (e.g. f -> g in "冷嘲热讽") still enters the final LM rescore pool.
        if (useInlineLm && finished.size > 16) {
            val topParents = LinkedHashSet<String>(32)
            for (st in finished) {
                val parent = st.prev
                if (parent != null && parent.sylCount >= 2 && topParents.add(parent.joinedPinyin)) {
                    cachedLmScore(parent.joinedPinyin, respectInlineBudget = true)
                    if (topParents.size >= 22 || inlineLmCalls >= MAX_INLINE_LM_CALLS) break
                }
            }
            if (topParents.isNotEmpty()) {
                finished.sortBy { st ->
                    val parent = st.prev
                    val parentLm = if (parent != null && parent.sylCount >= 2) {
                        lmCache[parent.joinedPinyin]?.takeIf { !it.isNaN() }
                    } else null
                    if (parentLm != null) {
                        st.cost.toDouble() - INLINE_LM_WEIGHT * (parentLm + 2.2 * (st.sylCount - 1))
                    } else {
                        st.cost.toDouble()
                    }
                }
            }
        }

        // Deduplicate by full spelling; keep the top geometric/LM-guided matches unconditionally,
        // then cap trivial tail variants of the same prefix so diverse hypotheses reach LibIME.
        val geoBest = ArrayList<Result>(limit * 2)
        val bestBeamBySpelling = HashMap<String, BeamState>(limit * 4)
        val seenSpellings = HashSet<String>(limit * 4)
        val finalPrefixCounts = HashMap<String, Int>(64)
        val rescorePool = when {
            activeLm == null -> limit
            preview -> PREVIEW_RESCORE_POOL
            totalArc >= 14f -> minOf(36, maxOf(limit, 32))
            else -> minOf(32, maxOf(limit, 28))
        }
        val bestGeoCost = finished.minOf { it.cost }
        for (st in finished) {
            if (geoBest.size >= 8 && st.cost > bestGeoCost + 6.5f) break
            val sp = st.fullSpelling
            if (!seenSpellings.add(sp)) continue
            if (st.sylCount >= 2) {
                val parentKey = st.prev?.fullSpelling.orEmpty()
                val pCount = finalPrefixCounts[parentKey] ?: 0
                val maxPerParent = if (st.sylCount >= 4) 4 else 3
                if (geoBest.size >= 6 && pCount >= maxPerParent) continue
                finalPrefixCounts[parentKey] = pCount + 1
            }
            bestBeamBySpelling[sp] = st
            geoBest.add(Result(sp, st.syllablesList(), st.cost.toDouble(), -st.cost.toDouble()))
            if (geoBest.size >= rescorePool) break
        }

        // 5. SHARK2 scale- & translation-invariant Shape Channel on top-K geometric candidates,
        //    combined with LibIME full-sentence LM score (with arc-length attenuated multi-syllable bonus).
        val drawnShape = normalizeShape(sx, sy, SHAPE_SAMPLES)
        fun shapeDistance(spelling: String): Double {
            if (drawnShape == null || spelling.length < 2) return 0.0
            val idealX = FloatArray(spelling.length)
            val idealY = FloatArray(spelling.length)
            var count = 0
            for (ch in spelling) {
                val idx = ch - 'a'
                if (idx !in 0..25 || kx[idx].isNaN()) return 0.0
                if (count == 0 || idealX[count - 1] != kx[idx] || idealY[count - 1] != ky[idx]) {
                    idealX[count] = kx[idx]
                    idealY[count] = ky[idx]
                    count++
                }
            }
            if (count < 2) return 0.0
            val idealShape = normalizeShape(idealX.copyOf(count), idealY.copyOf(count), SHAPE_SAMPLES) ?: return 0.0
            var sum = 0.0
            for (i in 0 until SHAPE_SAMPLES) {
                val dx = drawnShape.first[i] - idealShape.first[i]
                val dy = drawnShape.second[i] - idealShape.second[i]
                sum += sqrt((dx * dx + dy * dy).toDouble())
            }
            return sum / SHAPE_SAMPLES
        }

        fun buildSlots(winner: Result): List<PinyinGlide.Slot> {
            if (preview) return emptyList()
            val beam = bestBeamBySpelling[winner.spelling] ?: return emptyList()
            val spans = beam.spansList()
            if (spans.isEmpty()) return emptyList()
            val out = ArrayList<PinyinGlide.Slot>(spans.size)
            var charOffset = 0
            for ((slotTStart, slotTEnd, slotSyl) in spans) {
                val bestCostBySyl = HashMap<String, Float>(32)
                val tLo = (slotTStart - 3).coerceAtLeast(0)
                val tHi = (slotTStart + 3).coerceAtMost(numSamples - 1)
                for (t0 in tLo..tHi) {
                    for (edge in edgesFrom[t0]) {
                        if (kotlin.math.abs(edge.tEnd - slotTEnd) <= 3) {
                            val prev = bestCostBySyl[edge.syllable]
                            if (prev == null || edge.cost < prev) {
                                bestCostBySyl[edge.syllable] = edge.cost
                            }
                        }
                    }
                }
                val baseCost = bestCostBySyl[slotSyl] ?: bestCostBySyl.values.minOrNull() ?: 0f
                val alts = bestCostBySyl.entries.asSequence()
                    .filter { (syl, cost) -> syl != slotSyl && cost <= baseCost + 4.5f }
                    .sortedBy { it.value }
                    .take(6)
                    .map { (syl, cost) ->
                        PinyinGlide.Alternative(syl, -((cost - baseCost).coerceAtLeast(0.35f)).toDouble())
                    }
                    .toList()
                out.add(PinyinGlide.Slot(charOffset, slotSyl, alts))
                charOffset += slotSyl.length
            }
            return out
        }

        fun attachSlots(ranked: List<Result>): List<Result> {
            if (preview || ranked.isEmpty()) return ranked
            val slots = buildSlots(ranked[0])
            if (slots.isEmpty()) return ranked
            val out = ArrayList<Result>(ranked.size)
            out.add(ranked[0].copy(slots = slots))
            for (i in 1 until ranked.size) out.add(ranked[i])
            return out
        }

        if (activeLm == null || geoBest.size <= 1) {
            if (drawnShape == null || geoBest.size <= 1) return attachSlots(geoBest.take(limit))
            return attachSlots(
                geoBest.map { cand ->
                    cand.copy(score = -cand.geoCost - SHAPE_WEIGHT * shapeDistance(cand.spelling))
                }.sortedByDescending { it.score }.take(limit),
            )
        }

        // Attenuate multi-syllable LM bonus on short strokes (totalArc < 7 key-widths) so high-frequency
        // 2-char words (e.g. 属于, 里欧) do not override true 1-syllable swipes (shu, lou, er).
        val arcScale = ((totalArc - 2.5f) / 4.5f).coerceIn(0.25f, 1.0f).toDouble()
        val readings = geoBest.map { it.syllables.joinToString("'") }
        if (lmScorer == null) {
            // LibIME reuses the shared prefix between consecutive readings.
            // Keep the original candidate order for the ranking's tie break.
            val missing = readings.filterNot(lmCache::containsKey).sorted()
            var next = 0
            if (geoBest.first().syllables.size >= 10) {
                // Keep the conversion handle free for live candidates. A lift can
                // arrive mid-batch, so hand only the remaining readings to both workers.
                while (next < missing.size && session?.fingerLifted == false) {
                    cachedLmScore(missing[next++], respectInlineBudget = false)
                }
                if (next < missing.size) {
                    lmCache.putAll(LibimePinyin.sentenceScoresForGlide(missing.subList(next, missing.size), context, checkActive))
                }
            }
            for (index in next until missing.size) cachedLmScore(missing[index], respectInlineBudget = false)
        }
        val rescored = geoBest.mapIndexed { index, cand ->
            val joined = readings[index]
            val lmScore = cachedLmScore(joined, respectInlineBudget = false)
            val shapePen = SHAPE_WEIGHT * shapeDistance(cand.spelling)
            // Balance geometry (-1.85) and LibIME LM (+0.78) so a 1-key touch drift (e.g. touching 'i'
            // when swiping "ru guo" or "you yu tai e le") is rescued by strong sentence probability,
            // while keeping per-syllable bonus gentle (1.65) so 1-syllable words (xia) aren't split (xi'ya).
            val combined = if (lmScore != null && lmScore.isFinite()) {
                val sylBonus = 2.2 + 1.65 * arcScale * (cand.syllables.size - 1)
                val balancedLm = lmScore + sylBonus
                -1.85 * cand.geoCost - shapePen + 0.78 * balancedLm
            } else {
                -1.85 * cand.geoCost - shapePen - 18.0
            }
            cand.copy(score = combined)
        }.sortedByDescending { it.score }

        return attachSlots(rescored.take(limit))
    }

    /** Resamples a polyline to [n] arc-uniform points, centered at (0,0) with unit RMS radius (SHARK2). */
    private fun normalizeShape(xs: FloatArray, ys: FloatArray, n: Int): Pair<FloatArray, FloatArray>? {
        val m = xs.size
        if (m < 2 || n < 2) return null
        val cum = FloatArray(m)
        for (i in 1 until m) {
            val dx = xs[i] - xs[i - 1]
            val dy = ys[i] - ys[i - 1]
            cum[i] = cum[i - 1] + sqrt(dx * dx + dy * dy)
        }
        val total = cum[m - 1]
        if (total < 1e-4f) return null
        val rx = FloatArray(n)
        val ry = FloatArray(n)
        val step = total / (n - 1)
        var raw = 0
        var sumX = 0f
        var sumY = 0f
        for (i in 0 until n) {
            val target = i * step
            while (raw < m - 2 && cum[raw + 1] < target) raw++
            val seg = cum[raw + 1] - cum[raw]
            val frac = if (seg > 1e-6f) ((target - cum[raw]) / seg).coerceIn(0f, 1f) else 0f
            val px = xs[raw] + frac * (xs[raw + 1] - xs[raw])
            val py = ys[raw] + frac * (ys[raw + 1] - ys[raw])
            rx[i] = px
            ry[i] = py
            sumX += px
            sumY += py
        }
        val mx = sumX / n
        val my = sumY / n
        var sumR2 = 0f
        for (i in 0 until n) {
            rx[i] -= mx
            ry[i] -= my
            sumR2 += rx[i] * rx[i] + ry[i] * ry[i]
        }
        val rms = sqrt(sumR2 / n)
        if (rms < 1e-4f) return null
        val inv = 1f / rms
        for (i in 0 until n) {
            rx[i] *= inv
            ry[i] *= inv
        }
        return rx to ry
    }
}
