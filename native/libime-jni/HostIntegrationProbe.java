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
        PinyinComposer.INSTANCE.appendGlideStroke(new PinyinGlide.Stroke(0,"nho",List.of(new PinyinGlide.Alternative("nihao",-0.5))));
        choices = PinyinComposer.INSTANCE.candidates("nho",128); index=choices.indexOf("你");
        check(index>=0,"Missing glide prefix: " + choices);
        cut=PinyinComposer.INSTANCE.consumedForIndex("nho",index);
        check(cut==3,"Glide prefix consumed " + cut);
        check(PinyinComposer.INSTANCE.remainderForChoice("nho",index,cut,null).equals("hao"),"Glide prefix tail lost");
        PinyinComposer.INSTANCE.clearGlideStrokes();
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
