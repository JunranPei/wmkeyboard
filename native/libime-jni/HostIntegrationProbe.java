import com.wasimaster.wmkeyboard.core.input.composer.*;
import java.io.File;
import java.nio.file.*;
import java.util.*;
import java.util.stream.*;

/** Executes production composer/JNI/model without Android UI or the optional old dictionary. */
public class HostIntegrationProbe {
    private static int checks;
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
        checks++;
    }
    private static void first(String input, String expected) {
        long start = System.nanoTime();
        var choices = PinyinComposer.INSTANCE.candidates(input,128);
        double milliseconds = (System.nanoTime()-start)/1000000.0;
        check(!choices.isEmpty() && choices.get(0).equals(expected),input + " -> " + choices.stream().limit(5).toList());
        check(PinyinComposer.INSTANCE.consumedForIndex(input,0)==input.length(),"Consumed " + input);
        System.out.printf(Locale.ROOT,"%s\t%s\t%.3f ms%n",input,choices.get(0),milliseconds);
    }
    public static void main(String[] args) throws Exception {
        var syllables = Files.readAllLines(Path.of(args[0])).stream().filter(s -> s.matches("[a-z]+")).collect(Collectors.toSet());
        PinyinSyllables.INSTANCE.setValid(syllables);
        Jianpin.INSTANCE.setIndex(Jianpin.INSTANCE.build(syllables));
        CjkConfig.INSTANCE.setJianpin(true);
        CjkConfig.INSTANCE.setFuzzyPinyin(false);
        CjkConfig.INSTANCE.setPinyinEnhancedDecoding(true);
        CjkConfig.INSTANCE.setTraditionalOutput(false);
        CjkConfig.INSTANCE.setDoublePinyin(DoublePinyinScheme.OFF);
        CjkLearning.INSTANCE.setStore(null);
        CjkContext.INSTANCE.setBefore("");
        var model = new File(args[1]); var dict = new File(args[2]);
        check(LibimePinyin.INSTANCE.initialize(model,dict),LibimePinyin.INSTANCE.getLastError());
        for (String[] pair : new String[][] {{"lianbijiaoda","脸比较大"},{"liqnbijiaoda","脸比较大"},
            {"xunliqn","训练"},{"xunluan","训练"},{"lianqibazao","乱七八糟"},{"wojintain","我今天"},
            {"nihoa","你好"},{"wbxh","我不喜欢"},{"xi'an","西安"}}) first(pair[0],pair[1]);
        PinyinComposer.INSTANCE.appendGlideStroke(new PinyinGlide.Stroke(0,"liqn",List.of(new PinyinGlide.Alternative("lian",-0.5))));
        first("liqnbijiaoda","脸比较大");
        PinyinComposer.INSTANCE.clearGlideStrokes();
        var choices = PinyinComposer.INSTANCE.candidates("nihao",128);
        int index = choices.indexOf("你");
        check(index>=0,"Missing prefix: " + choices);
        int cut = PinyinComposer.INSTANCE.consumedForIndex("nihao",index);
        check(cut==2,"Prefix consumed " + cut);
        check(PinyinComposer.INSTANCE.remainderForChoice("nihao",index,cut,null).equals("hao"),"Prefix tail lost");
        // Verify expanded syllable groups are probability-ordered and every group has full single chars.
        int expLimit = PinyinComposer.INSTANCE.getExpandedCandidateLimit();
        var liqnCands = PinyinComposer.INSTANCE.candidates("liqnbijiaoda", expLimit);
        var liqnReads = PinyinComposer.INSTANCE.candidateInitialReadings("liqnbijiaoda", expLimit);
        var liqnGroups = PinyinComposer.INSTANCE.candidateInitialGroups("liqnbijiaoda", expLimit);
        check(!liqnGroups.isEmpty() && liqnGroups.get(0).equals("lian"), "Expected lian top group: " + liqnGroups);
        long lianSingles = IntStream.range(0, liqnCands.size())
            .filter(i -> "lian".equals(liqnReads.get(i)) && liqnCands.get(i).codePointCount(0, liqnCands.get(i).length()) == 1)
            .count();
        check(lianSingles >= 20, "Expected >=20 single chars in lian group, got " + lianSingles);
        int lianIdx = IntStream.range(0, liqnCands.size())
            .filter(i -> "lian".equals(liqnReads.get(i)) && "练".equals(liqnCands.get(i)))
            .findFirst().orElse(-1);
        check(lianIdx >= 0, "Missing 练 in lian group");
        int lianCut = PinyinComposer.INSTANCE.consumedForIndex("liqnbijiaoda", lianIdx);
        check(lianCut == 4, "Expected liqn consumed=4, got " + lianCut);
        check("bijiaoda".equals(PinyinComposer.INSTANCE.remainderForChoice("liqnbijiaoda", lianIdx, lianCut, null)), "Expected bijiaoda remainder");
        var xunCands = PinyinComposer.INSTANCE.candidates("xunluan", expLimit);
        var xunReads = PinyinComposer.INSTANCE.candidateInitialReadings("xunluan", expLimit);
        var xunGroups = PinyinComposer.INSTANCE.candidateInitialGroups("xunluan", expLimit);
        check(xunGroups.contains("xun") && xunGroups.contains("xin"), "Expected xun and xin groups: " + xunGroups);
        for (String g : List.of("xun", "xin")) {
            long count = IntStream.range(0, xunCands.size())
                .filter(i -> g.equals(xunReads.get(i)) && xunCands.get(i).codePointCount(0, xunCands.get(i).length()) == 1)
                .count();
            check(count >= 15, "Expected >=15 single chars in group " + g + ", got " + count);
        }
        int xinIdx = IntStream.range(0, xunCands.size())
            .filter(i -> "xin".equals(xunReads.get(i)) && "心".equals(xunCands.get(i)))
            .findFirst().orElse(-1);
        check(xinIdx >= 0, "Missing 心 in xin group");
        int xinCut = PinyinComposer.INSTANCE.consumedForIndex("xunluan", xinIdx);
        check(xinCut == 3 && "luan".equals(PinyinComposer.INSTANCE.remainderForChoice("xunluan", xinIdx, xinCut, null)),
            "Expected xin consumed=3 / remainder=luan, got " + xinCut);
        // Verify direct single-syllable ordering puts common characters first (no N-best vs non-N-best score inversion).
        var xinDirect = PinyinComposer.INSTANCE.candidates("xin", 40);
        check(xinDirect.size() >= 3 && xinDirect.get(0).equals("新") && xinDirect.get(1).equals("心") && xinDirect.get(2).equals("信"),
            "Unexpected xin direct order: " + xinDirect.stream().limit(8).toList());
        var lianDirect = PinyinComposer.INSTANCE.candidates("lian", 40);
        var lianDirectSingles = lianDirect.stream().filter(s -> s.codePointCount(0, s.length()) == 1).toList();
        check(lianDirectSingles.size() >= 3 && lianDirectSingles.get(0).equals("连") && lianDirectSingles.get(1).equals("脸") && lianDirectSingles.get(2).equals("练"),
            "Unexpected lian direct singles: " + lianDirectSingles.stream().limit(8).toList());
        var zhangDirect = PinyinComposer.INSTANCE.candidates("zhang", 40);
        check(zhangDirect.size() >= 3 && zhangDirect.get(0).equals("章") && zhangDirect.get(1).equals("张") && zhangDirect.get(2).equals("长"),
            "Unexpected zhang direct order: " + zhangDirect.stream().limit(8).toList());
        // Verify glide top-1 candidate's leading syllable always matches expanded top-1 left-rail group.
        PinyinComposer.INSTANCE.appendGlideStroke(new PinyinGlide.Stroke(0, "liqn", List.of(
            new PinyinGlide.Alternative("lin", -0.2),
            new PinyinGlide.Alternative("lian", -0.6))));
        var glideQuickReads = PinyinComposer.INSTANCE.candidateInitialReadings("liqnbijiaoda", 16);
        var glideExpGroups = PinyinComposer.INSTANCE.candidateInitialGroups("liqnbijiaoda", expLimit);
        check(!glideQuickReads.isEmpty() && !glideExpGroups.isEmpty() && glideQuickReads.get(0).equals(glideExpGroups.get(0)),
            "Glide top-1 reading " + glideQuickReads.get(0) + " != expanded top group " + glideExpGroups);
        PinyinComposer.INSTANCE.clearGlideStrokes();
        PinyinComposer.INSTANCE.appendGlideStroke(new PinyinGlide.Stroke(0,"nho",List.of(new PinyinGlide.Alternative("nihao",-0.5))));
        choices = PinyinComposer.INSTANCE.candidates("nho",128); index=choices.indexOf("你");
        check(index>=0,"Missing glide prefix: " + choices);
        cut=PinyinComposer.INSTANCE.consumedForIndex("nho",index);
        check(cut==3,"Glide prefix consumed " + cut);
        check(PinyinComposer.INSTANCE.remainderForChoice("nho",index,cut,null).equals("hao"),"Glide prefix tail lost");
        PinyinComposer.INSTANCE.clearGlideStrokes();
        // Verify two-cursor progressive syllable locking and composing preview parts.
        PinyinComposer.INSTANCE.clearLockedSyllables();
        var s1Reads = PinyinComposer.INSTANCE.readings("liqnbijiaoda");
        check(!s1Reads.isEmpty() && s1Reads.get(0).equals("lian"), "Expected syllable #1 lian: " + s1Reads);
        String afterLock1 = PinyinComposer.INSTANCE.pickReading("liqnbijiaoda", "lian");
        check("lian'bijiaoda".equals(afterLock1), "Expected lian'bijiaoda, got " + afterLock1);
        check(PinyinComposer.INSTANCE.getLockedSyllableCount() == 1, "Expected lockedCount=1");
        var parts1 = PinyinComposer.INSTANCE.previewParts(afterLock1);
        check("lian".equals(parts1.getFirst()) && !parts1.getSecond().isEmpty(), "Unexpected previewParts1: " + parts1);
        var s2Reads = PinyinComposer.INSTANCE.readings(afterLock1);
        check(!s2Reads.isEmpty() && s2Reads.get(0).equals("bi"), "Expected syllable #2 bi: " + s2Reads);
        String afterLock2 = PinyinComposer.INSTANCE.pickReading(afterLock1, "bi");
        check("lian'bi'jiaoda".equals(afterLock2), "Expected lian'bi'jiaoda, got " + afterLock2);
        check(PinyinComposer.INSTANCE.getLockedSyllableCount() == 2, "Expected lockedCount=2");
        var s3Reads = PinyinComposer.INSTANCE.readings(afterLock2);
        check(!s3Reads.isEmpty() && s3Reads.get(0).equals("jiao"), "Expected syllable #3 jiao: " + s3Reads);
        var lockedCands = PinyinComposer.INSTANCE.candidates(afterLock2, expLimit);
        check(!lockedCands.isEmpty() && "脸比较大".equals(lockedCands.get(0)), "Expected 脸比较大 under locked lian'bi: " + lockedCands.stream().limit(5).toList());
        check(lockedCands.contains("连") && lockedCands.contains("练"), "Expected unconverted syllable #1 single chars under locked lian'bi");
        String unlockedBack = PinyinComposer.INSTANCE.unlockLastSyllable();
        check("lian'bijiaoda".equals(unlockedBack) && PinyinComposer.INSTANCE.getLockedSyllableCount() == 1, "Unlock failed: " + unlockedBack);
        // Re-lock bi, then simulate committing 练 (consumes lian' = 5 chars) -> bi remains locked!
        String relocked = PinyinComposer.INSTANCE.pickReading(unlockedBack, "bi");
        int lianPickIdx = PinyinComposer.INSTANCE.candidates(relocked, expLimit).indexOf("练");
        check(lianPickIdx >= 0, "Missing 练 under relocked");
        int lianPickCut = PinyinComposer.INSTANCE.consumedForIndex(relocked, lianPickIdx);
        String restAfterPick = PinyinComposer.INSTANCE.remainderForChoice(relocked, lianPickIdx, lianPickCut, "练");
        PinyinComposer.INSTANCE.consumeLockedPrefix(lianPickCut, restAfterPick);
        check(PinyinComposer.INSTANCE.getLockedSyllableCount() == 1, "Expected bi still locked after committing 练, got " + PinyinComposer.INSTANCE.getLockedSyllableCount());
        var nextCands = PinyinComposer.INSTANCE.candidates(restAfterPick, expLimit);
        check(!nextCands.isEmpty() && nextCands.get(0).equals("比较大"), "Expected 比较大 after committing 练: " + nextCands.stream().limit(5).toList());
        PinyinComposer.INSTANCE.clearLockedSyllables();
        // Verify single valid tapped syllable is NOT rewritten by neighbor tap evidence (ni must stay ni, not bi),
        // while invalid single syllable (liqn) and 2+ syllable tap typo (nixu -> 必须) still repair.
        PinyinComposer.INSTANCE.setTapEvidence("ni", Map.of(0, Map.of('b', -0.5)));
        var niTapCands = PinyinComposer.INSTANCE.candidates("ni", 20);
        var niTapReads = PinyinComposer.INSTANCE.readings("ni");
        check(!niTapCands.isEmpty() && niTapCands.get(0).equals("你") && !niTapCands.contains("比"),
            "Single valid tap ni should not rewrite to bi: " + niTapCands.stream().limit(8).toList());
        check(niTapReads.equals(List.of("ni")), "Expected readings [ni] for valid single tap ni, got " + niTapReads);
        PinyinComposer.INSTANCE.setTapEvidence("liqn", Map.of(2, Map.of('a', -0.8)));
        var liqnTapCands = PinyinComposer.INSTANCE.candidates("liqn", 20);
        check(liqnTapCands.contains("连") || liqnTapCands.contains("脸"),
            "Invalid single tap liqn should still repair to lian: " + liqnTapCands.stream().limit(8).toList());
        PinyinComposer.INSTANCE.setTapEvidence("nihao", Map.of(0, Map.of('b', -0.5)));
        var nihaoTapCands = PinyinComposer.INSTANCE.candidates("nihao", 20);
        check(!nihaoTapCands.isEmpty() && nihaoTapCands.get(0).equals("你好"),
            "Valid 2-syllable tap nihao should keep 你好 first: " + nihaoTapCands.stream().limit(5).toList());
        PinyinComposer.INSTANCE.setTapEvidence("nixu", Map.of(0, Map.of('b', -0.5)));
        var nixuTapCands = PinyinComposer.INSTANCE.candidates("nixu", 20);
        check(nixuTapCands.contains("必须"),
            "2-syllable tap typo nixu with b tap evidence should offer 必须: " + nixuTapCands.stream().limit(8).toList());
        PinyinComposer.INSTANCE.setTapEvidence("", Map.of());
        check(PinyinComposer.INSTANCE.candidates("",20).isEmpty(),"Empty input");
        check(!PinyinComposer.INSTANCE.candidates("niha",20).isEmpty(),"Backspace");
        first("nihao","你好");
        check(!LibimePinyin.INSTANCE.initialize(new File("/work/missing-model"),new File("/work/missing-dict")),"Missing model accepted");
        check(LibimePinyin.INSTANCE.getAvailable(),"Failed replacement discarded model");
        CjkDictionaries.INSTANCE.invalidate(); first("liqnbijiaoda","脸比较大");
        CjkConfig.INSTANCE.setPinyinEnhancedDecoding(false);
        check(PinyinComposer.INSTANCE.candidates("nihao",20).isEmpty(),"Legacy switch bypassed");
        CjkConfig.INSTANCE.setPinyinEnhancedDecoding(true); first("nihao","你好");
        LibimePinyin.INSTANCE.close(); check(!LibimePinyin.INSTANCE.getAvailable(),"Close");
        check(LibimePinyin.INSTANCE.initialize(model,dict),"Reopen failed"); first("liqnbijiaoda","脸比较大");
        System.out.println("PASS " + checks + " assertions");
    }
}
