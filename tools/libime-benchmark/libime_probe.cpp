#include <libime/core/lattice.h>
#include <libime/core/userlanguagemodel.h>
#include <libime/pinyin/pinyincontext.h>
#include <libime/pinyin/pinyindictionary.h>
#include <libime/pinyin/pinyinime.h>
#include <libime/pinyin/pinyincorrectionprofile.h>
#include <chrono>
#include <fstream>
#include <iomanip>
#include <iostream>
#include <memory>
#include <sstream>
#include <string>
#include <unordered_map>
#include <vector>

using namespace libime;
using Clock = std::chrono::steady_clock;

std::vector<std::string> fields(const std::string &line) {
    std::vector<std::string> out;
    size_t start = 0;
    for (;;) {
        auto pos = line.find('\t', start);
        out.push_back(line.substr(start, pos == std::string::npos ? pos : pos - start));
        if (pos == std::string::npos) break;
        start = pos + 1;
    }
    return out;
}

std::unordered_map<char, std::vector<char>> correctionMap() {
    const std::string letters = "qwertyuiopasdfghjklzxcvbnm";
    const std::vector<std::string> adjacent = {
        "wa", "qeas", "wrsd", "etdf", "ryfg", "tugh", "yihj", "uojk", "ipkl", "ol",
        "qwsz", "adwezx", "sferxc", "dgrtcv", "fhtyvb", "gjyubn", "hkuinm", "jliom", "kop",
        "asx", "zcsd", "xvdf", "cbfg", "vngh", "bmhj", "njk"};
    std::unordered_map<char, std::vector<char>> result;
    for (size_t i = 0; i < letters.size(); ++i)
        result[letters[i]] = {adjacent[i].begin(), adjacent[i].end()};
    return result;
}

int main(int argc, char **argv) {
    if (argc != 6 && argc != 7) {
        std::cerr << "usage: probe MODEL DICT CASES PROFILE NBEST [incremental]\n";
        return 2;
    }
    const std::string profile = argv[4];
    PinyinIME ime(std::make_unique<PinyinDictionary>(), std::make_unique<UserLanguageModel>(argv[1]));
    ime.dict()->load(PinyinDictionary::SystemDict, argv[2], PinyinDictFormat::Binary);
    ime.setNBest(std::stoul(argv[5]));
    PinyinFuzzyFlags flags{PinyinFuzzyFlag::Inner, PinyinFuzzyFlag::CommonTypo, PinyinFuzzyFlag::AdvancedTypo};
    if (profile == "qwerty" || profile == "shared") {
        flags |= PinyinFuzzyFlag::Correction;
        if (profile == "qwerty")
            ime.setCorrectionProfile(std::make_shared<PinyinCorrectionProfile>(BuiltinPinyinCorrectionProfile::Qwerty));
        else ime.setCorrectionProfile(std::make_shared<PinyinCorrectionProfile>(correctionMap()));
    } else if (profile != "off") return 3;
    ime.setFuzzyFlags(flags);
    std::cerr << "profile=" << profile << " nbest=" << ime.nbest()
              << " beam=" << ime.beamSize() << " frame=" << ime.frameSize()
              << " maxDistance=" << ime.maxDistance() << " minPath=" << ime.minPath() << '\n';
    // Warm the model independently of the measured cases, without user learning.
    { PinyinContext warm(&ime); warm.type("nihao"); }
    std::ifstream input(argv[3]);
    std::string line;
    std::cout << std::setprecision(10);
    while (std::getline(input, line)) {
        auto row = fields(line);
        if (row.size() != 5) return 4;
        PinyinContext context(&ime);
        if (argc == 7) {
            if (row[1] != "diagnostic") continue;
            for (size_t j = 0; j < row[2].size(); ++j) {
                auto start = Clock::now();
                context.type(row[2].substr(j, 1));
                auto elapsed = std::chrono::duration<double, std::micro>(Clock::now() - start).count();
                size_t count = 0;
                for (const auto &c : context.candidates()) {
                    if (count == 20) break;
                    size_t consumed = c.sentence().empty() ? 0 : c.sentence().back()->to()->index();
                    std::cout << row[0] << '#' << j+1 << '\t' << profile << '\t' << elapsed << '\t'
                              << ++count << '\t' << c.toString() << '\t' << consumed << '\t' << c.score() << '\n';
                }
                if (!count) std::cout << row[0] << '#' << j+1 << '\t' << profile << '\t' << elapsed << "\t0\t\t0\t0\n";
            }
            continue;
        }
        auto start = Clock::now();
        context.type(row[2]);
        auto elapsed = std::chrono::duration<double, std::micro>(Clock::now() - start).count();
        const auto &candidates = context.candidates();
        size_t limit = std::min(size_t(20), candidates.size());
        if (limit == 0) std::cout << row[0] << '\t' << profile << '\t' << elapsed << "\t0\t\t0\t0\n";
        for (size_t i = 0; i < limit; ++i) {
            const auto &c = candidates[i];
            size_t consumed = c.sentence().empty() ? 0 : c.sentence().back()->to()->index();
            std::cout << row[0] << '\t' << profile << '\t' << elapsed << '\t' << i+1 << '\t'
                      << c.toString() << '\t' << consumed << '\t' << c.score() << '\n';
        }
    }
}
