package com.wasimaster.wmkeyboard.cjk

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.wasimaster.wmkeyboard.core.input.composer.*
import java.io.File
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Uses bundled model files and the packaged Android JNI library, with no user history. */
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

    @Test fun sentenceContextAndNeighbourCorrection() {
        for ((input, expected) in listOf("lianbijiaoda" to "脸比较大", "liqnbijiaoda" to "脸比较大",
            "xunliqn" to "训练", "xunluan" to "训练", "lianqibazao" to "乱七八糟")) {
            assertEquals(input, expected, PinyinComposer.candidates(input, 20).first())
            assertEquals(input.length, PinyinComposer.consumedForIndex(input, 0))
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
