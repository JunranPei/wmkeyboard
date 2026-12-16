package com.wasimaster.wmkeyboard.core.input.composer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PinyinSyllableGlideDecoderTest {

    private val keyWidth = 100f
    private val qwerty: Map<Char, Pair<Float, Float>> = buildMap {
        val rows = listOf(
            "qwertyuiop" to 0f,
            "asdfghjkl" to 0.5f,
            "zxcvbnm" to 1.5f,
        )
        rows.forEachIndexed { r, (letters, xOff) ->
            letters.forEachIndexed { c, ch ->
                put(ch, ((c + xOff + 0.5f) * keyWidth) to ((r + 0.5f) * keyWidth))
            }
        }
    }

    @Before
    fun setUp() {
        val valid = setOf(
            "a", "ai", "an", "ang", "ao", "ba", "bai", "ban", "bang", "bao", "bei", "ben", "beng", "bi", "bian", "biao", "bie", "bin", "bing", "bo", "bu",
            "ca", "cai", "can", "cang", "cao", "ce", "cen", "ceng", "cha", "chai", "chan", "chang", "chao", "che", "chen", "cheng", "chi", "chong", "chou", "chu", "chuai", "chuan", "chuang", "chui", "chun", "chuo", "ci", "cong", "cou", "cu", "cuan", "cui", "cun", "cuo",
            "da", "dai", "dan", "dang", "dao", "de", "dei", "den", "deng", "di", "dian", "diao", "die", "ding", "diu", "dong", "dou", "du", "duan", "dui", "dun", "duo",
            "e", "ei", "en", "eng", "er",
            "fa", "fan", "fang", "fei", "fen", "feng", "fo", "fou", "fu",
            "ga", "gai", "gan", "gang", "gao", "ge", "gei", "gen", "geng", "gong", "gou", "gu", "gua", "guai", "guan", "guang", "gui", "gun", "guo",
            "ha", "hai", "han", "hang", "hao", "he", "hei", "hen", "heng", "hong", "hou", "hu", "hua", "huai", "huan", "huang", "hui", "hun", "huo",
            "ji", "jia", "jian", "jiang", "jiao", "jie", "jin", "jing", "jiong", "jiu", "ju", "juan", "jue", "jun",
            "ka", "kai", "kan", "kang", "kao", "ke", "ken", "keng", "kong", "kou", "ku", "kua", "kuai", "kuan", "kuang", "kui", "kun", "kuo",
            "la", "lai", "lan", "lang", "lao", "le", "lei", "leng", "li", "lia", "lian", "liang", "liao", "lie", "lin", "ling", "liu", "long", "lou", "lu", "luan", "lue", "lun", "luo", "lv", "lve",
            "ma", "mai", "man", "mang", "mao", "me", "mei", "men", "meng", "mi", "mian", "miao", "mie", "min", "ming", "miu", "mo", "mou", "mu",
            "na", "nai", "nan", "nang", "nao", "ne", "nei", "nen", "neng", "ni", "nian", "niang", "niao", "nie", "nin", "ning", "niu", "nong", "nou", "nu", "nuan", "nue", "nuo", "nv", "nve",
            "o", "ou",
            "pa", "pai", "pan", "pang", "pao", "pei", "pen", "peng", "pi", "pian", "piao", "pie", "pin", "ping", "po", "pou", "pu",
            "qi", "qia", "qian", "qiang", "qiao", "qie", "qin", "qing", "qiong", "qiu", "qu", "quan", "que", "qun",
            "ran", "rang", "rao", "re", "ren", "reng", "ri", "rong", "rou", "ru", "ruan", "rui", "run", "ruo",
            "sa", "sai", "san", "sang", "sao", "se", "sen", "seng", "sha", "shai", "shan", "shang", "shao", "she", "shei", "shen", "sheng", "shi", "shou", "shu", "shua", "shuai", "shuan", "shuang", "shui", "shun", "shuo", "si", "song", "sou", "su", "suan", "sui", "sun", "suo",
            "ta", "tai", "tan", "tang", "tao", "te", "teng", "ti", "tian", "tiao", "tie", "ting", "tong", "tou", "tu", "tuan", "tui", "tun", "tuo",
            "wa", "wai", "wan", "wang", "wei", "wen", "weng", "wo", "wu",
            "xi", "xia", "xian", "xiang", "xiao", "xie", "xin", "xing", "xiong", "xiu", "xu", "xuan", "xue", "xun",
            "ya", "yan", "yang", "yao", "ye", "yi", "yin", "ying", "yo", "yong", "you", "yu", "yuan", "yue", "yun",
            "za", "zai", "zan", "zang", "zao", "ze", "zei", "zen", "zeng", "zha", "zhai", "zhan", "zhang", "zhao", "zhe", "zhei", "zhen", "zheng", "zhi", "zhong", "zhou", "zhu", "zhua", "zhuai", "zhuan", "zhuang", "zhui", "zhun", "zhuo", "zi", "zong", "zou", "zu", "zuan", "zui", "zun", "zuo",
        )
        PinyinSyllables.valid = valid
    }

    /** Generates a realistic swipe trajectory with optional corner-cutting (0f = crisp, 0.25f = fast thumb). */
    private fun swipePath(spelling: String, cornerCut: Float = 0f): Pair<FloatArray, FloatArray> {
        val rawPts = spelling.map { qwerty.getValue(it) }
        val waypoints = ArrayList<Pair<Float, Float>>()
        for (i in rawPts.indices) {
            if (i == 0 || i == rawPts.lastIndex || cornerCut <= 0f) {
                waypoints.add(rawPts[i])
            } else {
                val prev = rawPts[i - 1]
                val cur = rawPts[i]
                val next = rawPts[i + 1]
                // Pull interior corner inward toward the chord midpoint, capped at 0.75 key widths
                // to model realistic thumb corner-cutting without landing on a key 1.5 keys away.
                val dx = (prev.first + next.first) * 0.5f - cur.first
                val dy = (prev.second + next.second) * 0.5f - cur.second
                val prevLen = kotlin.math.hypot((cur.first - prev.first).toDouble(), (cur.second - prev.second).toDouble()).toFloat()
                val nextLen = kotlin.math.hypot((next.first - cur.first).toDouble(), (next.second - cur.second).toDouble()).toFloat()
                val rawShift = kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat() * cornerCut
                val maxShift = minOf(0.45f * keyWidth, 0.25f * minOf(prevLen, nextLen))
                val scale = if (rawShift > maxShift && rawShift > 1e-4f) cornerCut * (maxShift / rawShift) else cornerCut
                waypoints.add((cur.first + dx * scale) to (cur.second + dy * scale))
            }
        }
        val xs = ArrayList<Float>()
        val ys = ArrayList<Float>()
        val stepsPerSeg = 8
        for (i in 0 until waypoints.size - 1) {
            val (x0, y0) = waypoints[i]
            val (x1, y1) = waypoints[i + 1]
            for (s in 0 until stepsPerSeg) {
                val f = s.toFloat() / stepsPerSeg
                xs.add(x0 + (x1 - x0) * f)
                ys.add(y0 + (y1 - y0) * f)
            }
        }
        xs.add(waypoints.last().first)
        ys.add(waypoints.last().second)
        return xs.toFloatArray() to ys.toFloatArray()
    }

    private fun decodeSpelling(spelling: String, cornerCut: Float = 0f): List<PinyinSyllableGlideDecoder.Result> {
        val (xs, ys) = swipePath(spelling, cornerCut)
        return PinyinSyllableGlideDecoder.decode(
            xs = xs,
            ys = ys,
            keyCenters = qwerty,
            keyWidthPx = keyWidth,
            limit = 64,
            preview = false,
            rescoreWithLibime = false,
        )
    }

    @Test
    fun decodesOneToSixSyllableSwipesAccurately() {
        val cases = listOf(
            "ni" to 1,
            "lian" to 1,
            "nihao" to 2,
            "zhongguo" to 2,
            "jinnian" to 2,
            "nijuedene" to 4,
            "lianbijiaoda" to 4,
            "womenyiqiquchifan" to 7,
        )
        for ((spelling, expectedSyls) in cases) {
            val results = decodeSpelling(spelling, cornerCut = 0f)
            assertTrue("No results for $spelling", results.isNotEmpty())
            val top24 = results.take(24).map { it.spelling }
            assertTrue("Expected $spelling in top 24 (pure geometry, no LM), got ${top24.take(12)}", spelling in top24)
            val matched = results.first { it.spelling == spelling }
            assertEquals("Syllable count mismatch for $spelling: ${matched.syllables}", expectedSyls, matched.syllables.size)
        }
    }

    @Test
    fun decodesCornerCutMultiSyllableSwipes() {
        val cases = listOf("nihao", "nijuedene", "lianbijiaoda", "wojintian", "wojintianhenkaixin", "womenyiqiquchifan")
        for (spelling in cases) {
            val results = decodeSpelling(spelling, cornerCut = 0.10f)
            val top64 = results.take(64).map { it.spelling }
            assertTrue("Expected corner-cut $spelling in top 64 (pure geometry, no LM), got ${top64.take(12)}", spelling in top64)
        }
    }

    @Test
    fun fullPinyinBackspaceRemovesLastSyllable() {
        CjkConfig.doublePinyin = DoublePinyinScheme.OFF
        assertEquals("nijuede", PinyinComposer.backspaceBuffer("nijuedene"))
        assertEquals("nijue", PinyinComposer.backspaceBuffer("nijuede"))
        assertEquals("ni", PinyinComposer.backspaceBuffer("nijue"))
        assertEquals("", PinyinComposer.backspaceBuffer("ni"))
        assertEquals("nijue", PinyinComposer.backspaceBuffer("nijued"))
        assertEquals("ni", PinyinComposer.backspaceBuffer("ni'jue"))
        assertEquals("nihaosh", PinyinComposer.backspaceBuffer("nihaoshge"))
        assertEquals("sh", PinyinComposer.backspaceBuffer("shge"))
        assertEquals("wbx", PinyinComposer.backspaceBuffer("wbxh"))
        assertEquals("liqnbijiao", PinyinComposer.backspaceBuffer("liqnbijiaoda"))
    }

    @Test
    fun velocityProfilePenalizesHighSpeedPassThrough() {
        val (xs, ys) = swipePath("wang", cornerCut = 0f)
        // Build timestamps with deceleration at true corners (w, a, n, g) and fast cruise mid-segments.
        val ts = LongArray(xs.size)
        var tMs = 0L
        for (i in 1 until xs.size) {
            val segPos = i % 8
            val dt = if (segPos <= 1 || segPos >= 7) 26L else 8L
            tMs += dt
            ts[i] = tMs
        }
        val results = PinyinSyllableGlideDecoder.decode(
            xs = xs,
            ys = ys,
            keyCenters = qwerty,
            keyWidthPx = keyWidth,
            limit = 8,
            preview = false,
            rescoreWithLibime = false,
            ts = ts,
        )
        assertTrue("Expected wang #1 with velocity profile, got ${results.take(4).map { it.spelling }}",
            results.isNotEmpty() && results[0].spelling == "wang")
    }

    @Test
    fun erAndCurvedNianDoNotOverSplit() {
        val erResults = decodeSpelling("er", cornerCut = 0f)
        assertTrue("Expected er #1 (not e+er), got ${erResults.take(5).map { it.syllables }}",
            erResults.isNotEmpty() && erResults[0].syllables == listOf("er"))

        val cleanNian = decodeSpelling("nian", cornerCut = 0f)
        assertTrue("Expected clean nian #1 as single syllable, got ${cleanNian.take(4).map { it.syllables }}",
            cleanNian.isNotEmpty() && cleanNian[0].syllables == listOf("nian"))

        // Simulate a natural curved thumb swipe on n -> i -> a -> n where i -> a bows downward by 0.6 key-widths:
        // nian must NOT be evicted by the shorter prefix ni or split into ni + an.
        val (nX, nY) = qwerty.getValue('n')
        val (iX, iY) = qwerty.getValue('i')
        val (aX, aY) = qwerty.getValue('a')
        val xs = ArrayList<Float>()
        val ys = ArrayList<Float>()
        for (s in 0..8) {
            val f = s / 8f
            xs.add(nX + (iX - nX) * f)
            ys.add(nY + (iY - nY) * f)
        }
        for (s in 1..12) {
            val f = s / 12f
            val bow = kotlin.math.sin(f * Math.PI).toFloat() * 0.6f * keyWidth
            xs.add(iX + (aX - iX) * f)
            ys.add(iY + (aY - iY) * f + bow)
        }
        for (s in 1..10) {
            val f = s / 10f
            xs.add(aX + (nX - aX) * f)
            ys.add(aY + (nY - aY) * f)
        }
        val nianResults = PinyinSyllableGlideDecoder.decode(
            xs = xs.toFloatArray(),
            ys = ys.toFloatArray(),
            keyCenters = qwerty,
            keyWidthPx = keyWidth,
            limit = 8,
            preview = false,
            rescoreWithLibime = false,
        )
        val nianIdx = nianResults.indexOfFirst { it.syllables == listOf("nian") }
        val niAnIdx = nianResults.indexOfFirst { it.syllables == listOf("ni", "an") }
        assertTrue("Expected curved nian in top 4 ahead of ni+an, got ${nianResults.take(6).map { it.syllables }}",
            nianIdx in 0..3 && (niAnIdx < 0 || nianIdx < niAnIdx))

        // Swiping lou/shou/gou/kou/mou passes over 'i' on o->i->u and must NOT split into li+ou etc.
        // Swiping shu/zhu/chu ends on 'u' adjacent to 'y' and must NOT append phantom 'yu'.
        for (singleSyl in listOf("lou", "shou", "gou", "kou", "mou", "shu", "zhu", "chu")) {
            val res = decodeSpelling(singleSyl, cornerCut = 0f)
            assertTrue("Expected $singleSyl #1 as single syllable, got ${res.take(4).map { it.syllables }}",
                res.isNotEmpty() && res[0].syllables == listOf(singleSyl))
        }
        // z->h->o is geometrically collinear with z->o, so zhou ties zou in pure geometry but must outrank zhi+ou.
        val zhouRes = decodeSpelling("zhou", cornerCut = 0f)
        val zhouIdx = zhouRes.indexOfFirst { it.syllables == listOf("zhou") }
        val zhiOuIdx = zhouRes.indexOfFirst { it.syllables == listOf("zhi", "ou") }
        assertTrue("Expected zhou in top 2 ahead of zhi+ou, got ${zhouRes.take(4).map { it.syllables }}",
            zhouIdx in 0..1 && (zhiOuIdx < 0 || zhouIdx < zhiOuIdx))
    }

    @Test
    fun emptyBufferGetsCandidatesFromTheStrokeBeforeItIsCommitted() {
        val previousMode = CjkConfig.pinyinDecodingMode
        val previousDictionary = CjkDictionaries.pinyin
        val previousSession = PinyinComposer.snapshotSession()
        try {
            CjkConfig.pinyinDecodingMode = PinyinDecodingMode.ENHANCED
            CjkDictionaries.pinyin = ConversionDictionary.parse(sequenceOf("nihao\t你好\t100"))
            val stroke = PinyinGlide.Stroke(0, "niho", listOf(PinyinGlide.Alternative("nihao", -0.5)))
            val words = PinyinComposer.previewGlideCandidates("niho", stroke)
            assertTrue(words.toString(), "你好" in words)
            assertEquals(previousSession, PinyinComposer.snapshotSession())
        } finally {
            CjkDictionaries.pinyin = previousDictionary
            CjkConfig.pinyinDecodingMode = previousMode
        }
    }

    @Test
    fun choosingPrefixKeepsYuanAvailableWhenTheTailIsRespelt() {
        val previousMode = CjkConfig.pinyinDecodingMode
        CjkConfig.pinyinDecodingMode = PinyinDecodingMode.ENHANCED
        PinyinComposer.clearLockedSyllables()
        PinyinComposer.clearGlideStrokes()
        try {
            val slots = listOf(
                PinyinGlide.Slot(0, "bai", listOf(PinyinGlide.Alternative("bao", -0.6))),
                PinyinGlide.Slot(3, "he", emptyList()),
                PinyinGlide.Slot(5, "yuan", listOf(PinyinGlide.Alternative("yan", -0.5))),
            )
            PinyinComposer.appendGlideStroke(PinyinGlide.Stroke(0, "baiheyuan", emptyList(), slots))
            assertTrue("bao" in PinyinComposer.readings("baiheyuan"))
            assertEquals("bao'heyuan", PinyinComposer.pickReading("baiheyuan", "bao"))
            assertTrue("he" in PinyinComposer.readings("bao'heyuan"))
            assertEquals("baiheyuan", PinyinComposer.unlockLastSyllable())

            PinyinComposer.consumeGlidePrefix("baiheyuan", 5, "yuyan")
            assertTrue("yuan" in PinyinComposer.readings("yuyan"))
            assertEquals("yuan", PinyinComposer.pickReading("yuyan", "yuan"))
        } finally {
            PinyinComposer.clearGlideStrokes()
            PinyinComposer.clearLockedSyllables()
            CjkConfig.pinyinDecodingMode = previousMode
        }
    }

    @Test
    fun lockingAnAlternateSyllableKeepsLaterStrokesAtTheirOwnBoundaries() {
        val previousMode = CjkConfig.pinyinDecodingMode
        val previousSession = PinyinComposer.snapshotSession()
        CjkConfig.pinyinDecodingMode = PinyinDecodingMode.ENHANCED
        PinyinComposer.clearLockedSyllables()
        PinyinComposer.clearGlideStrokes()
        try {
            val first = PinyinGlide.Stroke(0, "baiheyuan", listOf(PinyinGlide.Alternative("daheyan", -1.0)))
            val second = PinyinGlide.Stroke(9, "ma", listOf(PinyinGlide.Alternative("na", -1.0)))
            PinyinComposer.appendGlideStroke(first)
            PinyinComposer.appendGlideStroke(second)

            val buffer = "baiheyuanma"
            val locked = PinyinComposer.pickReading(buffer, "da")
            assertEquals("da'heyanma", locked)
            val remaining = PinyinComposer.snapshotSession().strokes
            assertEquals(listOf("heyan", "ma"), remaining.map { it.typed })
            assertEquals(listOf(3, 8), remaining.map { it.start })
            assertEquals(second.alternatives, remaining.last().alternatives)
            assertEquals(buffer, PinyinComposer.unlockLastSyllable())
            assertEquals(listOf(first, second), PinyinComposer.snapshotSession().strokes)
        } finally {
            PinyinComposer.restoreSession(previousSession)
            CjkConfig.pinyinDecodingMode = previousMode
        }
    }

    @Test
    fun choosingHanziKeepsEvidenceWhenBothStrokesChangeLength() {
        val previousMode = CjkConfig.pinyinDecodingMode
        val previousSession = PinyinComposer.snapshotSession()
        CjkConfig.pinyinDecodingMode = PinyinDecodingMode.ENHANCED
        PinyinComposer.clearLockedSyllables()
        PinyinComposer.clearGlideStrokes()
        try {
            PinyinComposer.appendGlideStroke(PinyinGlide.Stroke(0, "baiheyuan", listOf(PinyinGlide.Alternative("baiheyan", -1.0))))
            PinyinComposer.appendGlideStroke(PinyinGlide.Stroke(9, "ma", listOf(PinyinGlide.Alternative("mang", -1.0))))

            PinyinComposer.consumeGlidePrefix("baiheyuanma", 5, "yanmang")

            val remaining = PinyinComposer.snapshotSession().strokes
            assertEquals(listOf("yan", "mang"), remaining.map { it.typed })
            assertEquals(listOf(0, 3), remaining.map { it.start })
            assertEquals(listOf("yuan", "ma"), remaining.map { it.alternatives.single().spelling })
            assertTrue("yuan" in PinyinComposer.readings("yanmang"))
        } finally {
            PinyinComposer.restoreSession(previousSession)
            CjkConfig.pinyinDecodingMode = previousMode
        }
    }

    @Test
    fun staleBackgroundBufferDoesNotWipeActiveLock() {
        val prevDouble = CjkConfig.doublePinyin
        CjkConfig.doublePinyin = DoublePinyinScheme.OFF
        PinyinComposer.clearLockedSyllables()
        PinyinComposer.clearGlideStrokes()
        try {
            val lockedBuf = PinyinComposer.pickReading("juedong", "jue")
            assertEquals("jue'dong", lockedBuf)
            assertEquals(1, PinyinComposer.lockedSyllableCount)
            // Simulate an in-flight background decode still reading the pre-lock buffer "juedong".
            PinyinComposer.previewParts("juedong")
            PinyinComposer.readings("juedong")
            // The active lock on "jue'dong" must remain intact and "dong" must be in readings.
            assertEquals(1, PinyinComposer.lockedSyllableCount)
            assertTrue("Expected dong in readings after stale call, got ${PinyinComposer.readings("jue'dong")}",
                "dong" in PinyinComposer.readings("jue'dong"))
        } finally {
            PinyinComposer.clearLockedSyllables()
            PinyinComposer.clearGlideStrokes()
            CjkConfig.doublePinyin = prevDouble
        }
    }

    @Test
    fun previewKeepsTappedInitialsLiteralWhenMixedWithGlide() {
        val prevDouble = CjkConfig.doublePinyin
        val prevMode = CjkConfig.pinyinDecodingMode
        CjkConfig.doublePinyin = DoublePinyinScheme.OFF
        CjkConfig.pinyinDecodingMode = PinyinDecodingMode.LIBIME
        PinyinComposer.clearLockedSyllables()
        PinyinComposer.clearGlideStrokes()
        try {
            // Glide "nihao" then tap "d": preview must stay "ni'hao'd", never auto-expanding "d".
            PinyinComposer.appendGlideStroke(PinyinGlide.Stroke(0, "nihao", emptyList()))
            assertEquals("ni'hao'd", PinyinComposer.previewParts("nihaod").second)
            PinyinComposer.clearGlideStrokes()
            // Tap "d" then glide "nihao": preview must stay "d'ni'hao", never auto-expanding "d".
            PinyinComposer.appendGlideStroke(PinyinGlide.Stroke(1, "nihao", emptyList()))
            assertEquals("d'ni'hao", PinyinComposer.previewParts("dnihao").second)
        } finally {
            PinyinComposer.clearGlideStrokes()
            PinyinComposer.clearLockedSyllables()
            CjkConfig.doublePinyin = prevDouble
            CjkConfig.pinyinDecodingMode = prevMode
        }
    }

    @Test
    fun shapeChannelAndEndpointAnchoringHandleShiftedScaledSwipes() {
        for (target in listOf("nihao", "zhongguo")) {
            val (rawX, rawY) = swipePath(target, cornerCut = 0.05f)
            val mx = rawX.average().toFloat()
            val my = rawY.average().toFloat()
            val xs = FloatArray(rawX.size) { mx + (rawX[it] - mx) * 0.90f + 0.22f * keyWidth }
            val ys = FloatArray(rawY.size) { my + (rawY[it] - my) * 0.90f + 0.15f * keyWidth }
            val res = PinyinSyllableGlideDecoder.decode(
                xs = xs,
                ys = ys,
                keyCenters = qwerty,
                keyWidthPx = keyWidth,
                limit = 16,
                preview = false,
                rescoreWithLibime = false,
            )
            assertTrue("Expected shifted/scaled $target in top 6, got ${res.take(6).map { it.spelling }}",
                target in res.take(6).map { it.spelling })
        }
    }

    @Test
    fun decodesLengChaoReFengWithinRescorePool() {
        for (cut in listOf(0f, 0.10f, 0.18f)) {
            val res = decodeSpelling("lengchaorefeng", cornerCut = cut)
            val idx = res.indexOfFirst { it.spelling == "lengchaorefeng" }
            assertTrue("Expected lengchaorefeng (cut=$cut) in top 40, idx=$idx, top16=${res.take(16).map { it.spelling }}",
                idx in 0..39)
        }
        // Verify on-the-fly LM beam pruning promotes "lengchaorefeng" to #1 even when 'f' drifts 0.45 kw toward 'g'.
        val driftedQwerty = qwerty.toMutableMap()
        val (fX, fY) = qwerty.getValue('f')
        val (gX, _) = qwerty.getValue('g')
        driftedQwerty['f'] = (fX + (gX - fX) * 0.45f) to fY
        val rawPts = "lengchaorefeng".map { driftedQwerty.getValue(it) }
        val xsList = ArrayList<Float>()
        val ysList = ArrayList<Float>()
        for (i in 0 until rawPts.size - 1) {
            for (s in 0 until 8) {
                val frac = s / 8f
                xsList.add(rawPts[i].first + (rawPts[i + 1].first - rawPts[i].first) * frac)
                ysList.add(rawPts[i].second + (rawPts[i + 1].second - rawPts[i].second) * frac)
            }
        }
        xsList.add(rawPts.last().first)
        ysList.add(rawPts.last().second)
        val mockLm: (String, String?) -> Double? = { py, _ ->
            when (py) {
                "leng'chao" -> -5.5
                "leng'chao're" -> -8.0
                "leng'chao're'feng" -> -9.5
                else -> -6.0 * (py.count { it == '\'' } + 1)
            }
        }
        val lmRes = PinyinSyllableGlideDecoder.decode(
            xs = xsList.toFloatArray(),
            ys = ysList.toFloatArray(),
            keyCenters = qwerty,
            keyWidthPx = keyWidth,
            limit = 16,
            preview = false,
            rescoreWithLibime = true,
            lmScorer = mockLm,
        )
        assertTrue("Expected lengchaorefeng #1 with inline LM beam pruning even with f->g drift, got ${lmRes.take(5).map { it.spelling }}",
            lmRes.isNotEmpty() && lmRes[0].spelling == "lengchaorefeng")
    }

    @Test
    fun decodesYouYuTaiELeOverPassThroughYiAndEr() {
        val rawPts = "youyutaiele".map { qwerty.getValue(it) }
        val xsList = ArrayList<Float>()
        val ysList = ArrayList<Float>()
        for (i in 0 until rawPts.size - 1) {
            for (s in 0 until 8) {
                val frac = s / 8f
                xsList.add(rawPts[i].first + (rawPts[i + 1].first - rawPts[i].first) * frac)
                ysList.add(rawPts[i].second + (rawPts[i + 1].second - rawPts[i].second) * frac)
            }
        }
        xsList.add(rawPts.last().first)
        ysList.add(rawPts.last().second)
        val mockLm: (String, String?) -> Double? = { py, _ ->
            when (py) {
                "you'yu" -> -5.0
                "you'yu'tai" -> -8.5
                "you'yu'tai'e" -> -11.5
                "you'yu'tai'e'le" -> -13.0
                "you'yi'tai'er'le" -> -24.0
                else -> -5.5 * (py.count { it == '\'' } + 1)
            }
        }
        val lmRes = PinyinSyllableGlideDecoder.decode(
            xs = xsList.toFloatArray(),
            ys = ysList.toFloatArray(),
            keyCenters = qwerty,
            keyWidthPx = keyWidth,
            limit = 16,
            preview = false,
            rescoreWithLibime = true,
            lmScorer = mockLm,
        )
        assertTrue(
            "Expected youyutaiele #1 over youyitaierle, got ${lmRes.take(8).map { it.syllables.joinToString("'") }}",
            lmRes.isNotEmpty() && lmRes[0].spelling == "youyutaiele",
        )
        // Verify per-syllable confusion-network slots are populated for every syllable in the winning 5-syllable path.
        val slots = lmRes[0].slots
        assertEquals("Expected 5 confusion-network slots for you'yu'tai'e'le", 5, slots.size)
        assertEquals(listOf("you", "yu", "tai", "e", "le"), slots.map { it.typed })
        assertTrue("Expected slot 1 (yu) to carry independent alternatives", slots[1].alternatives.isNotEmpty())
        assertTrue("Expected slot 3 (e) to carry independent alternatives", slots[3].alternatives.isNotEmpty())
    }

    @Test
    fun decodesWuQianWenZhuangTaiXiaWithoutSplittingXiYa() {
        val rawPts = "wuqianwenzhuangtaixia".map { qwerty.getValue(it) }
        val xsList = ArrayList<Float>()
        val ysList = ArrayList<Float>()
        for (i in 0 until rawPts.size - 1) {
            for (s in 0 until 8) {
                val frac = s / 8f
                xsList.add(rawPts[i].first + (rawPts[i + 1].first - rawPts[i].first) * frac)
                ysList.add(rawPts[i].second + (rawPts[i + 1].second - rawPts[i].second) * frac)
            }
        }
        xsList.add(rawPts.last().first)
        ysList.add(rawPts.last().second)
        val mockLm: (String, String?) -> Double? = { py, _ ->
            when (py) {
                "wu'qian" -> -6.0
                "wu'qian'wen" -> -9.0
                "wu'qian'wen'zhuang" -> -12.0
                "wu'qian'wen'zhuang'tai" -> -14.5
                "wu'qian'wen'zhuang'tai'xia" -> -16.5
                "wu'qian'wen'zhuang'tai'xi'ya" -> -19.5
                else -> -5.5 * (py.count { it == '\'' } + 1)
            }
        }
        val lmRes = PinyinSyllableGlideDecoder.decode(
            xs = xsList.toFloatArray(),
            ys = ysList.toFloatArray(),
            keyCenters = qwerty,
            keyWidthPx = keyWidth,
            limit = 16,
            preview = false,
            rescoreWithLibime = true,
            lmScorer = mockLm,
        )
        assertTrue(
            "Expected wuqianwenzhuangtaixia #1 over wuqianwenzhuangtaixiya, got ${lmRes.take(8).map { it.syllables.joinToString("'") }}",
            lmRes.isNotEmpty() && lmRes[0].spelling == "wuqianwenzhuangtaixia",
        )
    }

    @Test
    fun resumedStrokeKeepsTheSameCandidateRankingAsFreshDecode() {
        val (xs, ys) = swipePath("wojintianxiangqubeijingwanshangchihuoguoranhouhuijiakandianshiju", cornerCut = 0.10f)
        val ts = LongArray(xs.size) { it * 12L }
        val score: (String, String?) -> Double? = { reading, _ ->
            if (reading.startsWith("wo'jin'tian")) -4.0 else -10.0
        }
        fun decode(size: Int, session: PinyinSyllableGlideDecoder.StrokeSession) =
            PinyinSyllableGlideDecoder.decode(
                xs.copyOf(size), ys.copyOf(size), qwerty, keyWidth, limit = 16,
                ts = ts.copyOf(size), lmScorer = score, session = session,
            )
        val session = PinyinSyllableGlideDecoder.StrokeSession()
        for (size in listOf(xs.size / 3, xs.size / 2, xs.size * 3 / 4, xs.size)) {
            val resumed = decode(size, session)
            assertTrue(resumed.isNotEmpty())
            assertEquals(decode(size, PinyinSyllableGlideDecoder.StrokeSession()), resumed)
        }
        val checkpoints = session.beamCheckpoints
        assertEquals(3, checkpoints.size)
        val shorterSize = xs.size - 24
        val shorter = decode(shorterSize, session)
        assertEquals(decode(shorterSize, PinyinSyllableGlideDecoder.StrokeSession()), shorter)
        assertTrue(session.beamCheckpoints.any { it in checkpoints.dropLast(1) })
        assertTrue(checkpoints.last() !in session.beamCheckpoints)
    }

    @Test
    fun laterSamplesCanCorrectAnEarlierSyllable() {
        val (xs, ys) = swipePath("riguo")
        val score: (String, String?) -> Double? = { reading, _ ->
            when (reading) {
                "ri" -> -2.0
                "ru'guo" -> -5.8
                else -> -16.0
            }
        }
        val session = PinyinSyllableGlideDecoder.StrokeSession()
        val prefix = PinyinSyllableGlideDecoder.decode(
            xs.copyOf(9), ys.copyOf(9), qwerty, keyWidth, lmScorer = score, session = session,
        )
        assertEquals("ri", prefix.first().spelling)
        val corrected = PinyinSyllableGlideDecoder.decode(
            xs, ys, qwerty, keyWidth, lmScorer = score, session = session,
        )
        assertEquals("ruguo", corrected.first().spelling)
    }

    @Test
    fun previewRescoresAdjacentKeyDriftWithinItsBudget() {
        val (xs, ys) = swipePath("riguo")
        val geometric = PinyinSyllableGlideDecoder.decode(
            xs, ys, qwerty, keyWidth, limit = 8, preview = true, rescoreWithLibime = false,
        )
        assertEquals("ruiguo", geometric.first().spelling)

        val scored = mutableListOf<String>()
        val preview = PinyinSyllableGlideDecoder.decode(
            xs, ys, qwerty, keyWidth, limit = 8, preview = true, context = "今天",
            lmScorer = { pinyin, context ->
                assertEquals("今天", context)
                scored.add(pinyin)
                if (pinyin == "ri'guo") -5.8 else -16.0
            },
        )
        assertEquals("Rescored readings: $scored", "riguo", preview.first().spelling)
        assertTrue(scored.size in 2..24)
        assertTrue(preview.size <= 8 && preview.all { it.slots.isEmpty() })
    }

    @Test
    fun rescuesRuGuoAndYouYuTaiELeWhenFingerTouchesAdjacentI() {
        fun swipeLetters(letters: String): Pair<FloatArray, FloatArray> {
            val rawPts = letters.map { qwerty.getValue(it) }
            val xs = ArrayList<Float>()
            val ys = ArrayList<Float>()
            for (i in 0 until rawPts.size - 1) {
                for (s in 0 until 8) {
                    val frac = s / 8f
                    xs.add(rawPts[i].first + (rawPts[i + 1].first - rawPts[i].first) * frac)
                    ys.add(rawPts[i].second + (rawPts[i + 1].second - rawPts[i].second) * frac)
                }
            }
            xs.add(rawPts.last().first)
            ys.add(rawPts.last().second)
            return xs.toFloatArray() to ys.toFloatArray()
        }
        // 1. User swipes "ru guo" but overshoots the first 'u' all the way onto adjacent 'i' ("riguo").
        // Realistic LibIME nats: 如果 ~ -5.8, 日过 ~ -15.0 -> 如果 must win #1!
        val (rxs, rys) = swipeLetters("riguo")
        val ruGuoLm: (String, String?) -> Double? = { py, _ ->
            when (py) {
                "ru'guo" -> -5.8
                "ri'guo" -> -15.0
                "rui'guo" -> -16.0
                else -> -8.0 * (py.count { it == '\'' } + 1)
            }
        }
        val rgRes = PinyinSyllableGlideDecoder.decode(
            xs = rxs, ys = rys, keyCenters = qwerty, keyWidthPx = keyWidth,
            limit = 16, preview = false, rescoreWithLibime = true, lmScorer = ruGuoLm,
        )
        assertTrue(
            "Expected ru'guo #1 even when 1st u touches i dead-center, got ${rgRes.take(5).map { it.syllables.joinToString("'") }}",
            rgRes.isNotEmpty() && rgRes[0].spelling == "ruguo",
        )

        // 2. User swipes "you yu tai e le" with 'u' drifted 0.65 kw toward adjacent 'i' (closer to i than u).
        // Realistic LibIME nats: 由于太饿了 ~ -13.0, 有一太饿了 ~ -21.5 -> 由于太饿了 must win #1!
        val uDriftKeys = qwerty.toMutableMap().apply {
            val (ux, uy) = qwerty.getValue('u')
            val (ix, _) = qwerty.getValue('i')
            put('u', (ux + (ix - ux) * 0.65f) to uy)
        }
        val rawPtsY = "youyutaiele".map { uDriftKeys.getValue(it) }
        val yxsList = ArrayList<Float>()
        val yysList = ArrayList<Float>()
        for (i in 0 until rawPtsY.size - 1) {
            for (s in 0 until 8) {
                val frac = s / 8f
                yxsList.add(rawPtsY[i].first + (rawPtsY[i + 1].first - rawPtsY[i].first) * frac)
                yysList.add(rawPtsY[i].second + (rawPtsY[i + 1].second - rawPtsY[i].second) * frac)
            }
        }
        yxsList.add(rawPtsY.last().first)
        yysList.add(rawPtsY.last().second)
        val yxs = yxsList.toFloatArray()
        val yys = yysList.toFloatArray()
        val youYuLm: (String, String?) -> Double? = { py, _ ->
            when (py) {
                "you'yu" -> -5.0
                "you'yi" -> -9.5
                "you'yu'tai" -> -8.5
                "you'yu'tai'e" -> -11.5
                "you'yu'tai'e'le" -> -13.0
                "you'yi'tai'e'le" -> -21.5
                "you'yu'tai'ye'le" -> -22.0
                "you'yi'tai'er'le" -> -24.0
                else -> -6.0 * (py.count { it == '\'' } + 1)
            }
        }
        val yyRes = PinyinSyllableGlideDecoder.decode(
            xs = yxs, ys = yys, keyCenters = qwerty, keyWidthPx = keyWidth,
            limit = 16, preview = false, rescoreWithLibime = true, lmScorer = youYuLm,
        )
        assertTrue(
            "Expected you'yu'tai'e'le #1 even when yu touches i, got ${yyRes.take(6).map { it.syllables.joinToString("'") }}",
            yyRes.isNotEmpty() && yyRes[0].spelling == "youyutaiele",
        )
    }

    @Test
    fun longMultiSyllableBufferCapsFullSentencesAndShowsPrefixWords() {
        CjkConfig.doublePinyin = DoublePinyinScheme.OFF
        val buf = "jian'yi'xian'kan'kan'zui'ji'shou'bu'shui'lou'le'she'en'me'xin'xi"
        val raw = listOf(
            PinyinComposer.Cand("建议先看看最棘手不说漏了舍恩么信息", buf.length, buf.replace("'", ""), "建议先看看最棘手不说漏了舍恩么信息", remainder = ""),
            PinyinComposer.Cand("江油县看看最棘手不说漏了舍恩么信息", buf.length, buf.replace("'", ""), "江油县看看最棘手不说漏了舍恩么信息", remainder = ""),
            PinyinComposer.Cand("蒋攸铦看看最棘手不说漏了舍恩么信息", buf.length, buf.replace("'", ""), "蒋攸铦看看最棘手不说漏了舍恩么信息", remainder = ""),
            PinyinComposer.Cand("建议先看看最忌受不说漏了舍恩么信息", buf.length, buf.replace("'", ""), "建议先看看最忌受不说漏了舍恩么信息", remainder = ""),
            PinyinComposer.Cand("建议先看看最棘手", 27, "jianyixiankankanzuijishou", "建议先看看最棘手", remainder = "bu'shui'lou'le'she'en'me'xin'xi"),
            PinyinComposer.Cand("建议", 8, "jianyi", "建议", remainder = "xian'kan'kan'zui'ji'shou'bu'shui'lou'le'she'en'me'xin'xi"),
            PinyinComposer.Cand("建议先", 13, "jianyixian", "建议先", remainder = "kan'kan'zui'ji'shou'bu'shui'lou'le'she'en'me'xin'xi"),
            PinyinComposer.Cand("简易", 8, "jianyi", "简易", remainder = "xian'kan'kan'zui'ji'shou'bu'shui'lou'le'she'en'me'xin'xi"),
            PinyinComposer.Cand("建", 5, "jian", "建", remainder = "yi'xian'kan'kan'zui'ji'shou'bu'shui'lou'le'she'en'me'xin'xi"),
        )
        val shaped = PinyinComposer.shapeMultiSyllableCandidates(
            buffer = buf,
            context = null,
            strokes = emptyList(),
            ranked = raw,
            limit = 32,
            lockedEnd = 0,
            lockedSyllables = emptyList(),
        )
        val texts = shaped.map { it.text }
        val longCount = texts.count { it.length >= 5 }
        assertEquals("Long 4+ char buffers must keep strictly 1 full sentence and drop 5+ char partials: $texts", 1, longCount)
        assertEquals("建议先看看最棘手不说漏了舍恩么信息", texts[0])
        assertEquals("建议", texts[1])
        assertEquals("建议先", texts[2])
        assertEquals("简易", texts[3])
        assertEquals("建", texts[4])
    }
}
