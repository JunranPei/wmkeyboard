package com.wasimaster.wmkeyboard.cjk

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.wasimaster.wmkeyboard.core.input.composer.*
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.ln
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Uses installed model files and the packaged Android JNI library, with no user history. */
@RunWith(AndroidJUnit4::class)
class LibimeIntegrationTest {
    @Before fun prepare() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        PinyinSyllables.install(context.assets.open("dictionaries/pinyin_syllables.txt").bufferedReader().useLines { PinyinSyllables.parse(it) })
        CjkConfig.doublePinyin = DoublePinyinScheme.OFF
        CjkConfig.pinyinEnhancedDecoding = true
        CjkConfig.jianpin = true
        CjkConfig.fuzzyPinyin = false
        CjkConfig.traditionalOutput = false
        CjkLearning.store = null
        CjkContext.before = ""
        PinyinComposer.clearGlideStrokes()
        assertTrue(LibimePinyin.lastError, LibimeAssets.initialize(context))
    }

    @After fun reset() {
        PinyinComposer.clearGlideStrokes()
        CjkContext.before = ""
        CjkConfig.traditionalOutput = false
    }

    @Test fun pumpkinW8ChangesTheWinnerWithContext() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val kind = PumpkinModelStore.ModelKind.PUMPKIN
        org.junit.Assume.assumeTrue("Install Pumpkin before running this model test", PumpkinModelStore.modelFile(context.filesDir, kind) != null)
        CjkConfig.pinyinDecodingMode = PinyinDecodingMode.PUMPKIN
        LibimeAssets.initializePumpkin(context)
        val type = Class.forName("com.wasimaster.wmkeyboard.core.input.composer.PumpkinReranker")
        val rank = type.getMethod("rerank", List::class.java, String::class.java, PumpkinModelStore.ModelKind::class.java)
        val candidates = listOf("散布", "散步", "三部").mapIndexed { index, text ->
            Lattice.Cand(text, 5, -index * 0.05, "sanbu", segmentedReading = "san'bu")
        }
        fun winner(context: String): String {
            val page = rank.invoke(type.getField("INSTANCE").get(null), candidates, context, kind) as List<*>
            return (page.first() as Lattice.Cand).text
        }
        assertEquals("散步", winner("我们去公园"))
        assertEquals("散布", winner("禁止在网上"))
        assertEquals("散步", winner("我们去公园"))
    }

    @Test fun sentenceContextAndNeighbourCorrection() {
        for ((input, expected) in listOf("lianbijiaoda" to "脸比较大", "liqnbijiaoda" to "脸比较大",
            "xunliqn" to "训练", "xunluan" to "训练", "lianqibazao" to "乱七八糟")) {
            assertEquals(input, expected, PinyinComposer.candidates(input, 20).first())
            assertEquals(input.length, PinyinComposer.consumedForIndex(input, 0))
        }
    }

    @Test fun incrementalSentenceScoreMatchesFullDecode() {
        val nativeClass = Class.forName("com.wasimaster.wmkeyboard.core.input.composer.LibimeNative")
        val native = nativeClass.getField("INSTANCE").get(null)
        val handle = LibimePinyin::class.java.getDeclaredField("handle").apply { isAccessible = true }.getLong(null)
        val sentenceHandle = LibimePinyin::class.java.getDeclaredField("sentenceHandle").apply { isAccessible = true }.getLong(null)
        assertTrue(sentenceHandle != 0L && sentenceHandle != handle)
        val full = nativeClass.getMethod(
            "decode", Long::class.javaPrimitiveType, String::class.java,
            Array<String>::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
        )
        val score = nativeClass.getMethod(
            "scoreSentence", Long::class.javaPrimitiveType, String::class.java, String::class.java,
        )
        val longest = "wo'jin'tian'xiang'qu'bei'jing'wan'shang'chi'huo'guo'ran'hou'hui'jia'kan'dian'shi'ju'ming'tian'zao'shang'zai'gen'peng'you'yi'qi"
        val longPrefix = longest.substringBeforeLast("'")
        val inputs = listOf(
            "ni'hao", "ru'guo", "ri'guo", "wo'jin'tian", "wo'jin'tian'xiang'qu'bei'jing",
            longPrefix, longest, longPrefix + "'ji", "wo'jin'tian'xiang", "ru'guo", "x",
            "nihao", "ni''hao", "ni'hao'", "'ni'hao", "ni'ng", "xian'xin", "din'hao", "i'hao",
            longest, longest.replaceFirst("wo'jin", "wo'jing"), longest.replaceFirst("wo'jin", "wo'ji"),
            longPrefix + "'ji", longPrefix.replaceFirst("wo'jin", "wo'jing") + "'ji",
            longPrefix.replaceFirst("wo'jin", "wo'ji") + "'ji", longest,
        )
        for (context in listOf(null, "今天", null)) {
            val words = if (context == null) emptyArray<String>() else arrayOf(context)
            for (reading in inputs) {
                val fields = full.invoke(native, handle, reading, words, 1, 0) as Array<*>
                val expected = if (fields.size >= 4 && fields[1] == reading.length.toString()) {
                    (fields[3] as String).toDouble()
                } else Double.NaN
                full.invoke(native, handle, "nihao", words, 1, 16385)
                assertEquals(reading, expected, score.invoke(native, sentenceHandle, reading, context) as Double, 1e-6)
            }
        }
    }

    @Test fun changingTheTailOfAnAmbiguousLongReading() {
        val nativeClass = Class.forName("com.wasimaster.wmkeyboard.core.input.composer.LibimeNative")
        val native = nativeClass.getField("INSTANCE").get(null)
        val handle = LibimePinyin::class.java.getDeclaredField("handle").apply { isAccessible = true }.getLong(null)
        val decode = nativeClass.getMethod(
            "decode", Long::class.javaPrimitiveType, String::class.java,
            Array<String>::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
        )
        fun best(reading: String, flags: Int): List<*> {
            val fields = decode.invoke(native, handle, reading, emptyArray<String>(), 16, flags) as Array<*>
            assertTrue(fields.size >= 4)
            assertEquals(reading.length.toString(), fields[1])
            return fields.take(4)
        }

        // Each xian has several possible splits. Appending one letter must
        // compare the shared graph prefix without enumerating every split.
        val prefix = "xian".repeat(14) + "niha"
        val complete = prefix + "o"
        val start = android.os.SystemClock.elapsedRealtime()
        val expected = best(complete, 16385)
        best("nihao", 0)  // Changing flags drops the retained candidate context.
        best(prefix, 16385)
        assertEquals(expected, best(complete, 16385))
        val elapsed = android.os.SystemClock.elapsedRealtime() - start
        assertTrue("Four native queries took $elapsed ms", elapsed < 15_000)
    }

    @Test fun sentenceScorerTracksLearnedWordsAndInvalidatesCachedScores() {
        val score = LibimePinyin::class.java.methods.single { it.name.substringBefore('$') == "sentenceScore" }
        val reading = "xing'yu'ci"
        fun sentenceScore(): Double = score.invoke(LibimePinyin, reading, null) as Double
        fun checkAgainstConversion(expectedWord: String? = null): Double {
            val nativeClass = Class.forName("com.wasimaster.wmkeyboard.core.input.composer.LibimeNative")
            val native = nativeClass.getField("INSTANCE").get(null)
            val handle = LibimePinyin::class.java.getDeclaredField("handle").apply { isAccessible = true }.getLong(null)
            val decode = nativeClass.getMethod(
                "decode", Long::class.javaPrimitiveType, String::class.java,
                Array<String>::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
            )
            val fields = decode.invoke(native, handle, reading, emptyArray<String>(), 1, 0) as Array<*>
            assertEquals(reading.length.toString(), fields[1])
            if (expectedWord != null) assertEquals(expectedWord, fields[0])
            val actual = sentenceScore()
            assertEquals((fields[3] as String).toDouble() * ln(10.0), actual, 1e-6)
            return actual
        }
        val history = CjkUserHistory(null)
        CjkLearning.store = history
        try {
            val baseline = checkAgainstConversion()
            repeat(8) { history.learn(PinyinLearning.NAMESPACE, "xingyuci", "星语词") }
            CjkDictionaries.invalidate()
            assertEquals("星语词", PinyinComposer.candidates("xingyuci", 20).first())
            assertTrue(checkAgainstConversion("星语词") > baseline)
            history.clear()
            CjkDictionaries.invalidate()
            PinyinComposer.candidates("xingyuci", 20)
            assertEquals(baseline, checkAgainstConversion(), 1e-6)
        } finally {
            CjkLearning.store = null
            CjkDictionaries.invalidate()
            PinyinComposer.candidates("xingyuci", 20)
        }
    }

    @Test fun parallelSentenceScoresMatchSerialAfterCancellation() {
        val scorer = LibimePinyin::class.java.methods.single { it.name.substringBefore('$') == "sentenceScore" }
        val batch = LibimePinyin::class.java.methods.single { it.name.substringBefore('$') == "sentenceScoresForGlide" }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefix = "wo'jin'tian'xiang'qu'bei'jing'wan'shang'chi'huo'guo'ran'hou'hui'jia'kan'dian'shi'ju'ming'tian'zao'shang'zai'gen'peng'you"
        val readings = listOf("yi'qi", "yi'qu", "yi'ji", "yi'ge", "yi'qu'wan", "yi'qi'qu", "qu'wan", "qu'chi")
            .flatMap { ending -> listOf(prefix, prefix.replaceFirst("wo'jin", "wo'jing")).map { "$it'$ending" } }
            .sorted()
        fun reopen() {
            LibimePinyin.close()
            assertTrue(LibimePinyin.lastError, LibimeAssets.initialize(context))
        }

        for (preceding in listOf(null, "今天")) {
            reopen()
            val serial = readings.associateWith {
                scorer.invoke(LibimePinyin, it, preceding) as? Double ?: Double.NaN
            }
            assertTrue(serial.values.any(Double::isFinite))
            reopen()
            fun parallel(checkActive: () -> Unit): Map<*, *> =
                batch.invoke(LibimePinyin, readings, preceding, checkActive) as Map<*, *>

            val failure = runCatching {
                parallel {
                    if (Thread.currentThread().name == "wmkb-pinyin-final") throw CancellationException("Glide cancelled")
                }
            }.exceptionOrNull()
            assertTrue(failure?.cause is CancellationException)
            val ranInParallel = AtomicBoolean()
            assertEquals(serial, parallel {
                if (Thread.currentThread().name == "wmkb-pinyin-final") ranInParallel.set(true)
            })
            assertTrue(ranInParallel.get())
        }
    }

    @Test fun parallelFinalGlideMatchesSerialCandidatesAndRecoversAfterCancellation() {
        val decode = LibimePinyin::class.java.methods.single {
            it.name.substringBefore('$') == "decode" && it.parameterCount == 10
        }
        val prefix = "wojintianxiangqubeijingwanshangchihuoguoranhouhuijia"
        val input = prefix + "kandianshiju"
        val alternatives = listOf("kantianshiju", "kandianshiji", "kandiansiju", "kandianshijueming")
            .mapIndexed { index, ending -> PinyinGlide.Alternative(prefix + ending, -1.0 - index) }
        val strokes = listOf(PinyinGlide.Stroke(0, input, alternatives))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        fun run(parallel: Boolean, checkActive: () -> Unit): List<*> = decode.invoke(
            LibimePinyin, input, "今天", strokes, emptyList<PinyinGlide.Stroke>(), 16,
            0, emptyList<String>(), checkActive, parallel, false,
        ) as List<*>
        fun reopen() {
            LibimePinyin.close()
            assertTrue(LibimePinyin.lastError, LibimeAssets.initialize(context))
        }

        reopen()
        val serial = run(false) {}
        assertTrue(serial.isNotEmpty())
        reopen()
        val ranInParallel = AtomicBoolean()
        val parallel = run(true) {
            if (Thread.currentThread().name == "wmkb-pinyin-final") ranInParallel.set(true)
        }
        assertTrue(ranInParallel.get())
        assertEquals(serial, parallel)

        reopen()
        val failure = runCatching {
            run(true) {
                if (Thread.currentThread().name == "wmkb-pinyin-final") throw CancellationException("Glide cancelled")
            }
        }.exceptionOrNull()
        assertTrue(failure?.cause is CancellationException)
        assertEquals(serial, run(true) {})
    }

    @Test fun preparingReadingPicksPreservesCandidatesAndUndo() {
        val input = "wojintianxiangqubeijingwanshangchihuoguoranhouhuijia"
        val stroke = PinyinGlide.Stroke(0, input, listOf(
            PinyinGlide.Alternative(input.replace("jin", "jing"), -1.0),
            PinyinGlide.Alternative(input.replace("tian", "tiao"), -2.0),
        ))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        fun run(warm: Boolean): List<List<List<String>>> {
            LibimePinyin.close()
            assertTrue(LibimeAssets.initialize(context))
            PinyinComposer.clearLockedSyllables()
            PinyinComposer.clearGlideStrokes()
            PinyinComposer.appendGlideStroke(stroke)
            val start = PinyinComposer.snapshotSession()
            var buffer = input
            val results = listOf("wo", "jin", "tian").map { reading ->
                val prior = PinyinComposer.snapshotSession()
                if (warm) {
                    PinyinComposer.prepareReadingPick(buffer, reading) { false }
                    PinyinComposer.prepareReadingPick(buffer, reading) { true }
                    assertEquals(prior, PinyinComposer.snapshotSession())
                }
                buffer = requireNotNull(PinyinComposer.pickReading(buffer, reading))
                listOf(PinyinComposer.candidates(buffer, 16), PinyinComposer.readings(buffer),
                    PinyinComposer.candidates(buffer, 512))
            }
            repeat(3) { buffer = requireNotNull(PinyinComposer.unlockLastSyllable()) }
            assertEquals(input, buffer)
            assertEquals(start, PinyinComposer.snapshotSession())
            return results
        }
        val cold = run(false)
        assertEquals("我今天想去北京晚上吃火锅然后回家", cold.first().first().first())
        assertEquals(cold, run(true))
    }

    @Test fun readingRailFollowsDecodedBoundariesAndCorrectedGlideSlots() {
        fun checkPath(raw: String, expected: String, path: String) {
            PinyinComposer.clearGlideStrokes()
            PinyinComposer.clearLockedSyllables()
            var buffer = raw.replace(" ", "")
            var at = 0
            val slots = raw.split(' ').map {
                PinyinGlide.Slot(at, it, emptyList()).also { at += it.typed.length }
            }
            PinyinComposer.appendGlideStroke(PinyinGlide.Stroke(0, buffer, emptyList(), slots))
            for (syl in path.split(' ')) {
                assertEquals(buffer, expected, PinyinComposer.candidates(buffer, 512).first())
                assertEquals(buffer, syl, PinyinComposer.readings(buffer).first())
                assertEquals(buffer, syl, PinyinComposer.candidateInitialReadings(buffer, 512).first())
                buffer = requireNotNull(PinyinComposer.pickReading(buffer, syl))
            }
            assertEquals(path.replace(' ', '\''), buffer)
        }
        try {
            val path = "wo shi shuo xin jia po xian fa"
            checkPath("wo shi shuo xin jia po xiang fa", "我是说新加坡宪法", path)
            checkPath("wo shi shuo xin jia pu xian fa", "我是说新加坡宪法", path)
            checkPath("wo ai xi an jiao tong da xue", "我爱西安交通大学", "wo ai xi an jiao tong da xue")
            checkPath("wo ai xian cheng", "我爱县城", "wo ai xian cheng")
            checkPath("wo de xiang fa", "我的想法", "wo de xiang fa")
            val search = "wo sou de shi mei guo xian fa"
            checkPath(search, "我搜的是美国宪法", search)
        } finally {
            PinyinComposer.clearLockedSyllables()
            PinyinComposer.clearGlideStrokes()
        }
        assertEquals("新加坡想法", PinyinComposer.candidates("xinjiapoxiangfa", 16).first())
    }

    @Test fun homophoneRankingUsesTheFollowingCharacter() {
        for ((input, expected) in listOf(
            "wosoudeshimeiguoxianfa" to "我搜的是美国宪法",
            "wo'sou'de'shi'mei'guo'xian'fa" to "我搜的是美国宪法",
            "wosoudeshiziliao" to "我搜的是资料",
            "woshuodeshimeiguoxianfa" to "我说的是美国宪法",
            "tasoudepaolechuqu" to "他嗖地跑了出去",
            "tapaodehenkuai" to "他跑得很快",
            "wodemudidishibeijing" to "我的目的地是北京",
        )) {
            assertEquals(input, expected, PinyinComposer.candidates(input, 16).first())
            assertEquals(input, expected, PinyinComposer.candidates(input, 512).first())
        }
    }

    @Test fun transpositionsAndAbbreviations() {
        for ((input, expected) in listOf("wojintain" to "我今天", "nihoa" to "你好", "wbxh" to "我不喜欢", "xi'an" to "西安")) {
            assertEquals(input, expected, PinyinComposer.candidates(input, 20).first())
        }
    }

    @Test fun longSentencePrefersAWordOverSeparateHomophones() {
        for (input in listOf("tongyigerenwu", "tong'yi'ge'ren'wu")) {
            assertLongSentenceRanking(input)
        }
        PinyinComposer.appendGlideStroke(PinyinGlide.Stroke(0, "tongyige", emptyList()))
        PinyinComposer.appendGlideStroke(PinyinGlide.Stroke(8, "renwu", listOf(PinyinGlide.Alternative("renu", -1.0))))
        assertLongSentenceRanking("tongyigerenwu")
    }

    private fun assertLongSentenceRanking(input: String) {
        for (limit in listOf(PinyinComposer.quickCandidateLimit, PinyinComposer.expandedCandidateLimit)) {
            val candidates = PinyinComposer.candidates(input, limit)
            // The bundled model can tie 人物 and 任务.
            val preferred = candidates.indexOfFirst { it == "同一个人物" || it == "同一个任务" }
            val split = candidates.indexOfFirst { it == "同一个人无" || it == "同一个人五" }
            assertEquals("$input -> $candidates", 0, preferred)
            assertTrue("$input -> $candidates", split == -1 || preferred < split)
        }
    }

    @Test fun glideAlternativeParticipatesInSentenceScoring() {
        PinyinComposer.appendGlideStroke(PinyinGlide.Stroke(0,"liqn",listOf(PinyinGlide.Alternative("lian",-0.5))))
        assertEquals("脸比较大", PinyinComposer.candidates("liqnbijiaoda",20).first())
        PinyinComposer.clearGlideStrokes()
        PinyinComposer.appendGlideStroke(PinyinGlide.Stroke(3,"luan",listOf(PinyinGlide.Alternative("lian",-0.5))))
        assertEquals("训练", PinyinComposer.candidates("xunluan",20).first())
    }

    @Test fun prefixCommitLeavesTailAndSurvivesEditing() {
        val input = "nihao"
        val choices = PinyinComposer.candidates(input,128)
        val index = choices.indexOf("你")
        assertTrue(choices.toString(),index>=0)
        val consumed = PinyinComposer.consumedForIndex(input,index)
        assertEquals(2,consumed)
        assertEquals("hao",PinyinComposer.remainderForChoice(input,index,consumed))
        assertTrue(PinyinComposer.candidates("niha",20).isNotEmpty())
        assertEquals("你好",PinyinComposer.candidates(input,20).first())
        assertTrue(PinyinComposer.candidates("",20).isEmpty())
    }

    @Test fun failedModelReplacementPreservesWorkingDecoder() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertFalse(LibimePinyin.initialize(File(context.cacheDir,"missing-libime-model"),File(context.cacheDir,"missing-libime-dict")))
        assertTrue(LibimePinyin.available)
        CjkDictionaries.invalidate()
        assertEquals("脸比较大",PinyinComposer.candidates("liqnbijiaoda",20).first())
    }

    @Test fun missingModelFallsBackAndCanRecover() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dictionary = CjkDictionaries.pinyin
        try {
            LibimePinyin.close()
            assertFalse(LibimePinyin.initialize(File(context.cacheDir,"missing-libime-model"),File(context.cacheDir,"missing-libime-dict")))
            assertFalse(LibimePinyin.available)
            CjkDictionaries.pinyin = ConversionDictionary.parse(sequenceOf("ni\t你\t100", "hao\t好\t100", "nihao\t你好\t500"))
            assertEquals("你好",PinyinComposer.candidates("nihao",20).first())
            assertTrue(LibimeAssets.initialize(context))
            assertEquals("脸比较大",PinyinComposer.candidates("liqnbijiaoda",20).first())
        } finally {
            CjkDictionaries.pinyin = dictionary
            LibimeAssets.initialize(context)
        }
    }

    @Test fun prefixFromLongerGlideSpellingRestoresItsRemainingLetters() {
        PinyinComposer.appendGlideStroke(PinyinGlide.Stroke(0,"nho",listOf(PinyinGlide.Alternative("nihao",-0.5))))
        val choices = PinyinComposer.candidates("nho",128)
        val index = choices.indexOf("你")
        assertTrue(choices.toString(),index>=0)
        val consumed = PinyinComposer.consumedForIndex("nho",index)
        assertEquals(3,consumed)
        assertEquals("hao",PinyinComposer.remainderForChoice("nho",index,consumed))
    }
}
