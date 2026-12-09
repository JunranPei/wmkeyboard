package com.wasimaster.wmkeyboard.core.input.composer;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.*;

public class PinyinPredictionContextTest {
    private CjkNgrams oldNgrams;
    private CjkUserHistory oldHistory;
    private boolean oldPrediction;
    private boolean oldTraditional;

    @Before public void setUp() throws Exception {
        oldNgrams = CjkDictionaries.INSTANCE.getPinyinNgrams();
        oldHistory = CjkLearning.INSTANCE.getStore();
        oldPrediction = CjkConfig.INSTANCE.getPinyinPrediction();
        oldTraditional = CjkConfig.INSTANCE.getTraditionalOutput();
        Path file = Files.createTempFile("pinyin-prediction-context", ".tsv");
        Files.writeString(file, String.join("\n",
            "五官\t74", "五官端正\t4", "官\t16334", "官方\t3744",
            "官员\t2719", "员\t3000", "们\t1000", "学校\t1000", "大人\t3000", "阁下\t500",
            "军官\t2064", "军官\t们\t65", "军官\t学校\t36",
            "法官\t8583", "法官\t大人\t2519", "法官\t阁下\t345",
            "考官\t100", "五官\t员\t1"), StandardCharsets.UTF_8);
        try {
            CjkDictionaries.INSTANCE.setPinyinNgrams(CjkNgrams.Companion.open(file.toFile()));
        } finally {
            Files.deleteIfExists(file);
            Files.deleteIfExists(Path.of(file + ".wmcd"));
        }
        CjkLearning.INSTANCE.setStore(new CjkUserHistory(null));
        CjkConfig.INSTANCE.setPinyinPrediction(true);
        CjkConfig.INSTANCE.setTraditionalOutput(false);
    }

    @After public void tearDown() {
        CjkDictionaries.INSTANCE.setPinyinNgrams(oldNgrams);
        CjkLearning.INSTANCE.setStore(oldHistory);
        CjkConfig.INSTANCE.setPinyinPrediction(oldPrediction);
        CjkConfig.INSTANCE.setTraditionalOutput(oldTraditional);
    }

    private List<String> predictions(String context, int limit) {
        return PinyinComposer.INSTANCE.predictions(context, limit);
    }

    @Test public void fullWordCompletionPrecedesLastCharacter() {
        assertEquals("端正", predictions("五官", 8).get(0));
        assertEquals("端正", predictions("他的五官", 1).get(0));
        assertTrue(predictions("五官", 8).contains("方"));
    }

    @Test public void differentWordsWithSameEndingKeepTheirOwnFollowers() {
        assertEquals("们", predictions("军官", 8).get(0));
        assertEquals("学校", predictions("军官", 8).get(1));
        assertEquals("大人", predictions("法官", 8).get(0));
        assertEquals("阁下", predictions("法官", 8).get(1));
    }

    @Test public void singleCharacterCompletionStillWorks() {
        assertEquals("方", predictions("官", 8).get(0));
    }

    @Test public void contextWithoutFollowersFallsBack() {
        assertEquals("方", predictions("考官", 8).get(0));
        assertEquals("方", predictions("陌官", 8).get(0));
    }

    @Test public void shortContextHabitCannotOverrideFullWord() {
        for (int i = 0; i < 20; i++) CjkLearning.INSTANCE.getStore().learnPair("pinyin", "官", "方");
        assertEquals("端正", predictions("五官", 8).get(0));
        PinyinComposer.INSTANCE.learnPrediction("五官", "精致");
        assertEquals("精致", predictions("五官", 8).get(0));
    }

    @Test public void learnedContextWorksWithoutCorpusEntry() {
        CjkLearning.INSTANCE.getStore().learnPair("pinyin", "新官", "上任");
        assertEquals("上任", predictions("新官", 8).get(0));
    }

    @Test public void duplicateCandidatesKeepTheirLongerContextPosition() {
        List<String> result = predictions("五官", 8);
        assertEquals(1, result.stream().filter("员"::equals).count());
        assertTrue(result.indexOf("员") < result.indexOf("方"));
    }

    @Test public void limitsAndContextBoundariesAreRespected() {
        assertTrue(predictions("五官", 0).isEmpty());
        assertTrue(predictions("五官", -1).isEmpty());
        assertTrue(predictions("五官。", 8).isEmpty());
        assertTrue(predictions("hello", 8).isEmpty());
        CjkConfig.INSTANCE.setPinyinPrediction(false);
        assertTrue(predictions("五官", 8).isEmpty());
    }
}
