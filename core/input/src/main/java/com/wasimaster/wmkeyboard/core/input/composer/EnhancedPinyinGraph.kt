package com.wasimaster.wmkeyboard.core.input.composer

import com.wasimaster.wmkeyboard.core.input.composer.PinyinGlide.syllableAlignment

/**
 * Full pinyin as a [Lattice.Graph]: every way of splitting the buffer that is
 * worth decoding, instead of the one [PinyinSyllables.segment] picks (#580).
 *
 * A single segmentation decides too early. `xian` is 先 as one syllable and
 * 西安 as two; `nine` is 您饿 split `nin`+`e` and 你呢 split `ni`+`ne`. The
 * longest-first walk takes `xian` and `nin` and the other reading never reaches
 * the decoder, however common it is. Here both splits are arcs over shared
 * nodes, and the language model picks.
 *
 * "Worth decoding" is the hard part, because with Jianpin on every letter is
 * a unit and *every* buffer splits every way: `xian` is also `xia`+`n`, so
 * offering all splits would answer 先 with 下年. The rule is the one people
 * type by: **as few abbreviations as the buffer allows, then as few
 * syllables.** That drops 下年 (one initial), keeps `nin`+`e` beside `ni`+`ne`
 * (two syllables each), and keeps `nihao` from reading as `ni`+`ha`+`o` —
 * 哦 is a syllable, but three is more than two.
 *
 * Five kinds of arc are added on top of that:
 *  - the **apostrophe split**: a syllable that is also two, the second
 *    starting with a or e — `xian` as `xi`+`an` (西安), `fangan` as
 *    `fang`+`an` (方案). Pinyin marks that boundary with an apostrophe, which
 *    almost nobody types on a phone, and it is the one place the
 *    fewest-syllables rule is wrong;
 *  - a **digraph** over two kept single-letter units (`z`+`h` → zh…), which is
 *    how Jianpin has always read `zhg` as 中国 while `sh` stays 上海 as well;
 *  - a **mistyped key** (`xiqn` → `xian`): a stretch the cheapest split can
 *    only read with two or more bare initials, which one neighbouring key
 *    turns into a whole syllable — or two swapped keys (`qign`), one key
 *    too many (`zhonng`) or one too few (`zhng`). Those cost a penalty and
 *    compete with the initials rather than replacing them, since `xiqn` may
 *    really be initials. With sentence context, a valid but unlikely spelling
 *    can also compete with a nearby or transposed alternative;
 *  - another **spelling** of a syllable ([PinyinSpellings.aliases]): `lue`
 *    for `lüe`, `jv` for `ju`, the textbook `liou` for `liu`, and the slips
 *    every pinyin IME forgives, `bagn` for `bang` and `zhon` for `zhong`.
 *    These are units like any syllable, read as the syllable they spell;
 *  - the **unfinished last syllable** ([PinyinSpellings.completions]): `nia`
 *    at the end of the buffer also reads as nian, niang and niao, so the
 *    word is on the strip before its last letter is;
 *  - a **missed space bar** (#1107): one of the letters over the space bar,
 *    c v b n m, between two syllables, where the thumb meant space and caught
 *    the row above. `nihaobwoshi` is nihao and woshi with the `b` left out.
 *    Without Jianpin that letter has no reading at all and used to stop the
 *    buffer converting past it; with Jianpin it is also a bare initial (不 for
 *    `b`), and the two readings compete, as a mistyped key does.
 */
internal object EnhancedPinyinGraph {

    /** What a span of the buffer is, for the composer turning it into arcs. */
    enum class Kind {
        UNIT,
        DIGRAPH,

        /** One key replaced by its neighbour. */
        TYPO,

        /** Two keys typed the wrong way round. */
        SWAP,

        /** One key too many, or one too few. */
        EXTRA,

        /** Another spelling of a syllable; the unit is that syllable. */
        ALIAS,

        /** The start of a syllable at the end of the buffer; the unit is the syllable. */
        PARTIAL,

        /** A syllable after a letter typed for the space bar, which is left out; the unit is the syllable. */
        SLIP,
    }

    /**
     * The graph, how many units the cheapest split has, and whether that split
     * abbreviates anything — the composer's test for stitching.
     */
    class Built(
        val graph: Lattice.Graph,
        val units: Int,
        val abbreviated: Boolean,
        val boundaryRepairs: List<PinyinGlide.Stroke> = emptyList(),
        val spellingRepairs: List<PinyinGlide.Stroke> = emptyList(),
    )

    /** Longest real toneless pinyin syllable (`zhuang`). */
    private const val MAX_SYLLABLE = 6

    /** Shortest stretch a mistyped key is looked for in; see [Kind.TYPO]. */
    private const val MIN_TYPO = 3

    /** Bare initials a stretch must need before a mistyped key is suspected. */
    private const val TYPO_ABBREVIATIONS = 2

    private const val INF = Int.MAX_VALUE / 2

    /**
     * What a bare initial costs against a syllable in the split search: more
     * than any number of syllables can add up to, so initials are minimised
     * first and syllables only break ties.
     */
    private const val INITIAL = 1 shl 16

    /** How the second half of an apostrophe split starts; see the class notes. */
    private const val SPLIT_VOWELS = "ae"

    private class Span(
        val from: Int,
        val start: Int,
        val to: Int,
        val unit: String,
        val cost: Int,
        /** The letter at [from] is a missed space bar, left out; see [Kind.SLIP]. */
        val slip: Boolean = false,
    )

    private class Repair(val from: Int, val to: Int, val unit: String, val kind: Kind, val penalty: Double?)

    /** The letters over a QWERTY space bar, the ones a thumb aiming for it catches. */
    private const val SPACE_SLIP_KEYS = "cvbnm"

    /**
     * What a missed space bar costs in the split search: the same as reading
     * its letter as a bare initial with the syllable after it, so where
     * Jianpin can do that both readings are kept and the decoder chooses, and
     * where nothing else reads the letter this is the one way past it.
     */
    private const val SLIP = INITIAL + 2

    /**
     * Builds the graph for [buffer] over [valid] syllables, with [jianpin]'s
     * initials as units when it is on. [arcsFor] turns one span into the arcs
     * the decoder reads, landing on node `to`. Null when nothing segments.
     */
    fun build(
        buffer: String,
        valid: Set<String>,
        jianpin: Jianpin.Index?,
        taps: Map<Int, Map<Char, Double>> = emptyMap(),
        glideSpans: List<IntRange> = emptyList(),
        allowRepairs: Boolean = true,
        arcsFor: (unit: String, to: Int, kind: Kind) -> List<Lattice.Arc>,
    ): Built? {
        if (buffer.isEmpty() || valid.isEmpty()) return null
        val s = buffer.lowercase()
        val n = s.length
        val units = jianpin?.units?.takeIf { it.isNotEmpty() } ?: valid
        val spellings = PinyinSpellings.of(valid)
        val aliases = spellings.aliases

        // Every unit that starts at each position. An apostrophe is the user's
        // own boundary: skipped, and counted into the unit after it, so a
        // prefix commit deletes it with that unit.
        val from = Array(n + 1) { i ->
            var start = i
            while (start < n && s[start] == '\'') start++
            val out = ArrayList<Span>()
            for (len in minOf(MAX_SYLLABLE, n - start) downTo 1) {
                val unit = s.substring(start, start + len)
                if (unit in units) {
                    out.add(Span(i, start, start + len, unit, if (unit in valid) 1 else INITIAL + 1))
                } else if (unit in aliases) {
                    out.add(Span(i, start, start + len, unit, 1))
                }
            }
            // A missed space bar: never the buffer's first letter, and only
            // ahead of a whole syllable.
            if (i in 1 until n - 1 && start == i && s[i] in SPACE_SLIP_KEYS) {
                for (len in minOf(MAX_SYLLABLE, n - i - 1) downTo 1) {
                    val unit = s.substring(i + 1, i + 1 + len)
                    if (unit in valid) out.add(Span(i, i + 1, i + 1 + len, unit, SLIP, slip = true))
                }
            }
            out
        }

        // Fewest bare initials needed to reach each position…
        val best = IntArray(n + 1) { INF }
        best[0] = 0
        for (i in 0 until n) {
            if (best[i] == INF) continue
            for (sp in from[i]) best[sp.to] = minOf(best[sp.to], best[i] + sp.cost)
        }
        // …the furthest one any split reaches, where the convertible part ends…
        var end = n
        while (end > 0 && best[end] == INF) end--
        if (end == 0 && (!allowRepairs || n < MIN_TYPO)) return null
        // …and the fewest from each position on to there.
        val toEnd = IntArray(end + 1) { INF }
        toEnd[end] = 0
        for (i in end - 1 downTo 0) {
            for (sp in from[i]) {
                if (sp.to <= end && toEnd[sp.to] < INF) toEnd[i] = minOf(toEnd[i], sp.cost + toEnd[sp.to])
            }
        }
        val total = toEnd[0]
        val kept = ArrayList<Span>()
        for (i in 0 until end) {
            if (best[i] == INF) continue
            for (sp in from[i]) {
                if (sp.to <= end && toEnd[sp.to] < INF && best[i] + sp.cost + toEnd[sp.to] == total) kept.add(sp)
            }
        }
        if (kept.isEmpty() && end != 0) return null

        // A syllable that also reads as two, split where an apostrophe would go.
        val splits = ArrayList<Span>()
        for (sp in kept) {
            if (sp.cost != 1 || sp.to - sp.start < 2 || sp.unit !in valid) continue
            for (k in sp.start + 1 until sp.to) {
                val head = s.substring(sp.start, k)
                val tail = s.substring(k, sp.to)
                if (tail[0] in SPLIT_VOWELS && head in valid && tail in valid) {
                    splits.add(Span(sp.from, sp.start, k, head, 1))
                    splits.add(Span(k, k, sp.to, tail, 1))
                }
            }
        }
        kept.addAll(splits)

        // A typo can change where the most economical segmentation ends a
        // syllable. Collect repairs before fixing the graph's boundaries, and
        // keep the cheapest literal prefix and suffix around those repairs.
        val contextual = total % INITIAL >= 3
        val contextualRepair = contextual && total >= INITIAL
        val originalPositions = (kept.flatMap { listOf(it.from, it.to) } + listOf(0, end)).toSet()
        val repairs = ArrayList<Repair>()
        val repairedPrefixes = BooleanArray(end + 1)
        val repairedSuffixes = BooleanArray(end + 1)
        val incoming = if (contextual) Array(end + 1) { ArrayList<Span>() }.also { back ->
            for (spans in from) for (sp in spans) if (sp.to <= end) back[sp.to].add(sp)
        } else emptyArray()
        fun includePrefix(position: Int) {
            if (position <= 0 || repairedPrefixes[position]) return
            repairedPrefixes[position] = true
            for (sp in incoming[position]) {
                if (best[sp.from] + sp.cost != best[position]) continue
                kept.add(sp)
                includePrefix(sp.from)
            }
        }
        fun includeSuffix(position: Int) {
            if (position >= end || repairedSuffixes[position]) return
            repairedSuffixes[position] = true
            for (sp in from[position]) {
                if (sp.to > end || sp.cost + toEnd[sp.to] != toEnd[position]) continue
                kept.add(sp)
                includeSuffix(sp.to)
            }
        }
        val syllableCount = total % INITIAL
        // Do not rewrite a single valid tapped syllable (e.g. "ni" -> "bi");
        // tap typo repair only activates on invalid/abbreviated input or 2+ syllables.
        val singleValidSyllable = end == n && total < INITIAL && syllableCount == 1
        if (allowRepairs && !singleValidSyllable) for (i in 0 until end) {
            if (best[i] == INF || (!contextual && i !in originalPositions)) continue
            var start = i
            while (start < end && s[start] == '\'') start++
            for (j in start + (if (taps.isNotEmpty()) 2 else MIN_TYPO)..minOf(end, start + MAX_SYLLABLE + 1)) {
                // The stroke already carries a weighted set of spellings
                // from the touch trajectory. Text-only edits inside it would
                // search the same uncertainty a second time without its evidence.
                if (glideSpans.any { start <= it.last && j > it.first }) continue
                if (best[j] == INF || toEnd[j] == INF) continue
                val originalBoundary = i in originalPositions && j in originalPositions
                // Opening a new boundary is justified when the corrected
                // syllable removes an otherwise necessary abbreviation.
                if (!originalBoundary && (!contextual || best[i] + 1 + toEnd[j] >= total - INITIAL / 2)) continue
                val needsRepair = (best[j] - best[i]) / INITIAL >= TYPO_ABBREVIATIONS
                val window = s.substring(start, j)
                if ('\'' in window || window in aliases) continue
                val exact = window in valid
                val closeTap = (start until j).any { position ->
                    taps[position]?.values?.any { it >= -1.5 } == true
                }
                if (!contextualRepair && !closeTap && (!needsRepair || exact)) continue
                if (window.length < MIN_TYPO && !closeTap) continue
                val seen = HashSet<String>()
                fun offer(fixed: String, kind: Kind, penalty: Double? = null) {
                    if (fixed == window || fixed !in valid || !seen.add(fixed)) return
                    repairs.add(Repair(i, j, fixed, kind, penalty))
                    if (!originalBoundary) {
                        includePrefix(i)
                        includeSuffix(j)
                    }
                }
                val repairsAbbreviation = contextualRepair && best[i] + 1 + toEnd[j] < total - INITIAL / 2
                if ((originalBoundary && (needsRepair || exact || closeTap)) || repairsAbbreviation) {
                    val tapOnlyOnValid = exact && !needsRepair && !contextualRepair
                    for (p in window.indices) {
                        val evidence = taps[start + p]
                        val nearby = NEIGHBOURS[window[p]].orEmpty().toSet() +
                            evidence.orEmpty().filterValues { it >= -3.0 }.keys
                        for (c in nearby) {
                            val rawPenalty = evidence?.get(c)
                            if (tapOnlyOnValid && (rawPenalty ?: -9.0) < -0.7) continue
                            if (window.length < MIN_TYPO && (rawPenalty ?: -9.0) < -1.5) continue
                            val penalty = if (exact && rawPenalty != null) minOf(rawPenalty - 1.0, -1.8) else rawPenalty
                            offer(window.substring(0, p) + c + window.substring(p + 1), Kind.TYPO, penalty)
                        }
                    }
                }
                if (window.length >= MIN_TYPO && (!exact || contextualRepair)) for (p in 0 until window.length - 1) {
                    offer(window.substring(0, p) + window[p + 1] + window[p] + window.substring(p + 2), Kind.SWAP)
                }
                if (!originalBoundary || !needsRepair || exact || window.length < MIN_TYPO) continue
                for (p in window.indices) offer(window.removeRange(p, p + 1), Kind.EXTRA)
                if (window.length < MAX_SYLLABLE) {
                    for (p in 1..window.length) {
                        for (c in 'a'..'z') offer(window.substring(0, p) + c + window.substring(p), Kind.EXTRA)
                    }
                }
            }
        }

        // The last syllable, still being typed: from where the buffer's own
        // split leaves off, or from a boundary inside it, to the end.
        val partials = ArrayList<Span>()
        val partialFrom = (kept.map { it.from } + end).distinct()
        for (i in partialFrom) {
            if (best[i] == INF) continue
            var start = i
            while (start < n && s[start] == '\'') start++
            val tail = s.substring(start)
            if (tail.length >= 2 && '\'' !in tail && spellings.completions.containsKey(tail)) {
                partials.add(Span(i, start, n, tail, INITIAL + 1))
            }
        }

        val positions = sortedSetOf(0, end)
        for (sp in kept) { positions.add(sp.from); positions.add(sp.to) }
        for (repair in repairs) { positions.add(repair.from); positions.add(repair.to) }
        if (partials.isNotEmpty()) positions.add(n)
        val nodes = positions.toIntArray()
        val index = HashMap<Int, Int>(nodes.size * 2)
        for ((k, p) in nodes.withIndex()) index[p] = k
        val arcs = Array(nodes.size) { ArrayList<Lattice.Arc>() }

        for (sp in kept.distinctBy { Triple(it.from, it.to, it.unit) }) {
            val kind = when {
                sp.slip -> Kind.SLIP
                sp.unit in units -> Kind.UNIT
                else -> Kind.ALIAS
            }
            val unit = if (kind == Kind.ALIAS) aliases.getValue(sp.unit) else sp.unit
            arcs.getValue(sp.from, index).addAll(arcsFor(unit, index.getValue(sp.to), kind))
        }
        for (sp in partials) {
            for (syllable in spellings.completions.getValue(sp.unit)) {
                arcs.getValue(sp.from, index).addAll(arcsFor(syllable, index.getValue(n), Kind.PARTIAL))
            }
        }

        // `z` then `h`, both bare and back to back, also read as the one
        // initial zh… — unless an apostrophe sits between them.
        if (jianpin != null) {
            val single = kept.filter { it.to - it.start == 1 && it.cost > INITIAL && !it.slip }
            val startingAt = single.associateBy { it.start }
            for (a in single) {
                val b = startingAt[a.to] ?: continue
                if (b.from != b.start) continue
                val digraph = a.unit + b.unit
                if (digraph !in Jianpin.DIGRAPHS) continue
                arcs.getValue(a.from, index).addAll(arcsFor(digraph, index.getValue(b.to), Kind.DIGRAPH))
            }
        }

        for (repair in repairs) {
            val variants = arcsFor(repair.unit, index.getValue(repair.to), repair.kind)
            arcs.getValue(repair.from, index).addAll(variants.map { arc ->
                repair.penalty?.let { Lattice.Arc(arc.to, arc.reading, it, arc.guess, arc.correction) } ?: arc
            })
        }

        // Adjacent letters can also be reversed across a syllable boundary.
        // The two corrected syllables form one hypothesis and pay one swap
        // cost; neither half can be independently mixed with the literal
        // reading. Only open these paths where they eliminate abbreviations.
        val boundaryRepairs = ArrayList<PinyinGlide.Stroke>()
        if (allowRepairs && (end < n && (jianpin != null || end < n - 1) || contextual && total >= INITIAL)) {
            // If the swapped letter itself stopped literal segmentation,
            // the suffix may still be convertible from a repaired boundary.
            val suffix = if (end == n) toEnd else IntArray(n + 1) { INF }.also { costs ->
                costs[n] = 0
                for (i in n - 1 downTo 0) {
                    for (span in from[i]) {
                        if (costs[span.to] < INF) costs[i] = minOf(costs[i], span.cost + costs[span.to])
                    }
                }
            }
            for (start in originalPositions.sorted()) {
                if (end < n) {
                    // A missed, extra or neighbouring key can leave a
                    // letter that no literal syllable starts with. Test
                    // repairs spanning that point against the full suffix.
                    for (finish in maxOf(end + 1, start + 2)..minOf(n, start + MAX_SYLLABLE + 1)) {
                        if (suffix[finish] == INF || glideSpans.any { start <= it.last && finish > it.first }) continue
                        val window = s.substring(start, finish)
                        if ('\'' in window) continue
                        val alternatives = LinkedHashMap<String, Double>()
                        fun offer(fixed: String, kind: Kind, penalty: Double? = null) {
                            if (fixed == window || fixed !in valid) return
                            val cost = penalty ?: arcsFor(fixed, 0, kind).firstOrNull()?.penalty ?: return
                            alternatives[fixed] = maxOf(alternatives[fixed] ?: Double.NEGATIVE_INFINITY, cost)
                        }
                        for (p in window.indices) {
                            val evidence = taps[start + p]
                            val nearby = NEIGHBOURS[window[p]].orEmpty().toSet() +
                                evidence.orEmpty().filterValues { it >= -3.0 }.keys
                            for (c in nearby) {
                                offer(window.substring(0, p) + c + window.substring(p + 1), Kind.TYPO, evidence?.get(c))
                            }
                            offer(window.removeRange(p, p + 1), Kind.EXTRA)
                            if (p + 1 < window.length) {
                                offer(window.substring(0, p) + window[p + 1] + window[p] + window.substring(p + 2), Kind.SWAP)
                            }
                        }
                        if (window.length < MAX_SYLLABLE) {
                            for (p in 0..window.length) for (c in 'a'..'z') {
                                offer(window.substring(0, p) + c + window.substring(p), Kind.EXTRA)
                            }
                        }
                        if (alternatives.isNotEmpty()) {
                            boundaryRepairs.add(PinyinGlide.Stroke(start, window,
                                alternatives.entries.sortedByDescending { it.value }.take(PinyinGlide.READING_POOL)
                                    .map { PinyinGlide.Alternative(it.key, it.value) }))
                        }
                    }
                }
                for (boundary in start + 1..minOf(n - 1, start + MAX_SYLLABLE)) {
                    val left = s.substring(start, boundary - 1) + s[boundary]
                    if (left !in valid || s[boundary - 1] == s[boundary]) continue
                    for (finish in boundary + 1..minOf(n, boundary + MAX_SYLLABLE)) {
                        if (glideSpans.any { start <= it.last && finish > it.first }) continue
                        if (suffix[finish] == INF) continue
                        if (end < n) {
                            if (finish <= end) continue
                        } else if (finish !in originalPositions ||
                            best[start] + 2 + suffix[finish] >= total - INITIAL / 2) continue
                        val right = s[boundary - 1] + s.substring(boundary + 1, finish)
                        if (right !in valid) continue
                        val cost = arcsFor(left, 0, Kind.SWAP).firstOrNull()?.penalty ?: continue
                        boundaryRepairs.add(
                            PinyinGlide.Stroke(start, s.substring(start, finish),
                                listOf(PinyinGlide.Alternative(left + right, cost))),
                        )
                    }
                }
            }
        }

        if (end == 0 && boundaryRepairs.isEmpty()) return null
        // The cheapest split's unit count.
        val unitsOnPath = total % INITIAL
        val spellingRepairs = repairs.filter { it.kind == Kind.SWAP || it.kind == Kind.EXTRA || it.kind == Kind.TYPO }.mapNotNull { repair ->
            val penalty = repair.penalty ?: arcsFor(repair.unit, 0, repair.kind).firstOrNull()?.penalty ?: return@mapNotNull null
            PinyinGlide.Stroke(repair.from, s.substring(repair.from, repair.to), listOf(PinyinGlide.Alternative(repair.unit, penalty)))
        }
        return Built(Lattice.Graph(nodes, Array(nodes.size) { arcs[it] }), unitsOnPath, total >= INITIAL, boundaryRepairs, spellingRepairs)
    }

    private class GlideNode(
        val position: Double,
        val consumed: Int,
        val remainder: String? = null,
    ) {
        val arcs = mutableListOf<Pair<GlideNode, Lattice.Arc>>()
    }

    /**
     * Give the whole-sentence decoder alternate stroke paths without changing
     * the letters in the editor. A path uses its own internal nodes so two
     * different readings of one stroke cannot be spliced together.
     */
    fun addGlidePaths(
        graph: Lattice.Graph,
        buffer: String,
        strokes: List<PinyinGlide.Stroke>,
        valid: Set<String>,
        jianpin: Jianpin.Index?,
        arcsFor: (unit: String, to: Int, kind: Kind) -> List<Lattice.Arc>,
    ): Lattice.Graph {
        if (strokes.isEmpty()) return graph
        val nodes = graph.consumed.map { GlideNode(it.toDouble(), it) }.toMutableList()
        val original = nodes.associateBy { it.consumed }.toMutableMap()
        graph.arcs.forEachIndexed { index, arcs ->
            nodes[index].arcs.addAll(arcs.map { nodes[it.to] to it })
        }
        val active = strokes.filter { it.matches(buffer) && it.end <= buffer.length }
        val decodedEnd = graph.consumed.last()
        val end = if (active.any { it.end > decodedEnd }) buffer.length else decodedEnd
        if (active.any { it.start !in original || it.end !in original }) {
            // A global segmentation can run straight across a stroke
            // boundary. Also keep the literal readings between boundaries so
            // each alternative has a route into and out of the sentence.
            val boundaries = (listOf(0, end) + active.flatMap { listOf(it.start, it.end) })
                .distinct().sorted()
            val missing = active.filter { it.start !in original || it.end !in original }
            for (position in boundaries) {
                original.getOrPut(position) { GlideNode(position.toDouble(), position).also(nodes::add) }
            }
            val ranges = (boundaries.zipWithNext() + missing.flatMap { listOf(0 to it.start, it.end to end) })
                .filter { it.first < it.second }.distinct()
            for ((start, end) in ranges) {
                val segment = build(buffer.substring(start, end), valid, jianpin, allowRepairs = false, arcsFor = arcsFor)?.graph ?: continue
                if (segment.consumed.last() != end - start) continue
                val mapped = segment.consumed.map { offset ->
                    val position = start + offset
                    original.getOrPut(position) { GlideNode(position.toDouble(), position).also(nodes::add) }
                }
                segment.arcs.forEachIndexed { index, arcs ->
                    for (arc in arcs) {
                        val from = mapped[index]
                        val to = mapped[arc.to]
                        if (from.arcs.none { (target, present) ->
                                target === to && present.reading == arc.reading && present.penalty == arc.penalty &&
                                    present.guess == arc.guess && present.correction == arc.correction
                            }) from.arcs.add(to to arc)
                    }
                }
            }
        }
        for (stroke in active) {
            val first = original[stroke.start] ?: continue
            val last = original[stroke.end] ?: continue
            val literalUnits = PinyinSyllables.segment(stroke.typed, valid)
            val abbreviated = literalUnits.sumOf { it.inputLen } != stroke.typed.length
            var abbreviatedAlternatives = 0
            for (alternative in stroke.alternatives) {
                val spelling = alternative.spelling
                val fullUnits = PinyinSyllables.segment(spelling, valid)
                val full = fullUnits.sumOf { it.inputLen } == spelling.length && fullUnits.all { it.syllable in valid }
                // Abbreviations are a different input style. A fully spelled
                // stroke should not open tens of thousands of phrase readings
                // just because its shape also resembles a run of initials.
                if (!full && (!abbreviated || jianpin == null || abbreviatedAlternatives >= 2)) continue
                if (!full) abbreviatedAlternatives++
                val branch = build(spelling, valid, if (full) null else jianpin, allowRepairs = false) { unit, to, kind ->
                    if (kind == Kind.UNIT || kind == Kind.ALIAS || kind == Kind.DIGRAPH) {
                        arcsFor(unit, to, kind).filterNot {
                            it.guess || it.correction || full && kind == Kind.UNIT && it.reading != unit
                        }
                    } else emptyList()
                }?.graph ?: continue
                if (branch.consumed.last() != spelling.length) continue
                // Keep just the nodes that can reach the end through actual
                // readings, without the incomplete or mistype branches.
                val reachesEnd = BooleanArray(branch.consumed.size)
                reachesEnd[branch.end] = true
                for (index in branch.end - 1 downTo 0) {
                    reachesEnd[index] = branch.arcs[index].any { reachesEnd[it.to] }
                }
                if (!reachesEnd[0]) continue
                val mapped = arrayOfNulls<GlideNode>(branch.consumed.size)
                mapped[0] = first
                mapped[branch.end] = last
                val aligned = stroke.syllableAlignment(spelling, valid).associate { (raw, alt) -> alt to raw }
                for (index in 1 until branch.end) {
                    if (!reachesEnd[index]) continue
                    val offset = branch.consumed[index]
                    val fraction = offset.toDouble() / spelling.length
                    val position = stroke.start + stroke.typed.length * fraction
                    val tail = spelling.substring(offset)
                    val consumed = if (stroke.typed.length < 2) 0 else {
                        // Prefer an exact shared suffix. Otherwise preserve the
                        // corrected suffix explicitly when the user picks it.
                        val shared = stroke.typed.length - tail.length
                        stroke.start + if (offset in aligned) {
                            aligned.getValue(offset)
                        } else if (shared in 1 until stroke.typed.length && stroke.typed.endsWith(tail)) {
                            shared
                        } else {
                            (position.toInt() - stroke.start).coerceIn(1, stroke.typed.length - 1)
                        }
                    }
                    mapped[index] = GlideNode(position, consumed, tail + buffer.substring(stroke.end)).also(nodes::add)
                }
                branch.arcs.forEachIndexed { index, arcs ->
                    val from = mapped[index] ?: return@forEachIndexed
                    for (arc in arcs) {
                        val to = mapped[arc.to] ?: continue
                        val penalty = arc.penalty + if (index == 0) alternative.penalty else 0.0
                        // Entering an alternative is a guess. Its remaining
                        // syllables are one coherent reading, so the word
                        // search may traverse them past its ambiguity cap.
                        from.arcs.add(to to Lattice.Arc(0, arc.reading, penalty, guess = index == 0, correction = true))
                    }
                }
            }
        }
        val sorted = nodes.sortedBy { it.position }
        val indices = sorted.withIndex().associate { it.value to it.index }
        return Lattice.Graph(
            sorted.map { it.consumed }.toIntArray(),
            Array(sorted.size) { index ->
                sorted[index].arcs.map { (target, arc) ->
                    Lattice.Arc(indices.getValue(target), arc.reading, arc.penalty, arc.guess, arc.correction)
                }
            },
            sorted.map { it.remainder },
        )
    }

    private fun Array<ArrayList<Lattice.Arc>>.getValue(position: Int, index: Map<Int, Int>) = this[index.getValue(position)]

    /** Letters a finger lands on instead, on the QWERTY board every pinyin layout here uses. */
    private val NEIGHBOURS: Map<Char, String> = mapOf(
        'q' to "wa", 'w' to "qeas", 'e' to "wrsd", 'r' to "etdf", 't' to "ryfg", 'y' to "tugh",
        'u' to "yihj", 'i' to "uojk", 'o' to "ipkl", 'p' to "ol",
        'a' to "qwsz", 's' to "adwezx", 'd' to "sferxc", 'f' to "dgrtcv", 'g' to "fhtyvb",
        'h' to "gjyubn", 'j' to "hkuinm", 'k' to "jliom", 'l' to "kop",
        'z' to "asx", 'x' to "zcsd", 'c' to "xvdf", 'v' to "cbfg", 'b' to "vngh", 'n' to "bmhj", 'm' to "njk",
    )
}
