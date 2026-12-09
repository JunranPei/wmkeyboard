import com.wasimaster.wmkeyboard.core.input.composer.*;
import java.nio.file.*;
import java.util.*;
import java.util.stream.*;

/** Runs production compiled classes and real dictionary packs, with no user learning. */
public class WmProbe {
    public static void main(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException("CASES DATA_DIRECTORY");
        Path data = Path.of(args[1]);
        var syllables = Files.readAllLines(Path.of("app/src/main/assets/dictionaries/pinyin_syllables.txt"))
            .stream().filter(s -> s.matches("[a-z]+")).collect(Collectors.toSet());
        PinyinSyllables.INSTANCE.setValid(syllables);
        Jianpin.INSTANCE.setIndex(Jianpin.INSTANCE.build(syllables));
        CjkConfig.INSTANCE.setJianpin(true);
        CjkConfig.INSTANCE.setFuzzyPinyin(false);
        CjkConfig.INSTANCE.setPinyinEnhancedDecoding(true);
        CjkConfig.INSTANCE.setTraditionalOutput(false);
        CjkConfig.INSTANCE.setDoublePinyin(DoublePinyinScheme.OFF);
        CjkLearning.INSTANCE.setStore(null);
        CjkContext.INSTANCE.setBefore("");
        CjkDictionaries.INSTANCE.setPinyin(ConversionDictionary.Companion.open(data.resolve("pinyin_v2.tsv").toFile()));
        CjkDictionaries.INSTANCE.setPinyinNgrams(CjkNgrams.Companion.open(data.resolve("pinyin_ngrams.tsv").toFile()));
        PinyinComposer.INSTANCE.candidates("nihao", 20);
        for (String line : Files.readAllLines(Path.of(args[0]))) {
            String[] row = line.split("\t", -1);
            if (row.length != 5 && row.length != 9) throw new IllegalArgumentException(line);
            PinyinComposer.INSTANCE.clearGlideStrokes();
            CjkContext.INSTANCE.setBefore("");
            if (row.length == 9) {
                PinyinComposer.INSTANCE.appendGlideStroke(new PinyinGlide.Stroke(
                    Integer.parseInt(row[5]), row[6], List.of(new PinyinGlide.Alternative(row[7], Double.parseDouble(row[8])))));
            }
            long start = System.nanoTime();
            List<String> candidates = row[2].isEmpty() ? List.of() : PinyinComposer.INSTANCE.candidates(row[2], 20);
            double us = (System.nanoTime()-start)/1000.0;
            if (candidates.isEmpty()) System.out.printf(Locale.ROOT,"%s\twm\t%.3f\t0\t\t0\tNA%n",row[0],us);
            for (int i=0; i<candidates.size(); i++) {
                int consumed = PinyinComposer.INSTANCE.consumedForIndex(row[2], i);
                System.out.printf(Locale.ROOT,"%s\twm\t%.3f\t%d\t%s\t%d\tNA%n",row[0],us,i+1,candidates.get(i),consumed);
            }
        }
    }
}
