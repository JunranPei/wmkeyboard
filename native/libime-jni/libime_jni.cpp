#include <jni.h>
#include <fcitx-utils/utf8.h>
#include <libime/core/lattice.h>
#include <libime/core/userlanguagemodel.h>
#include <libime/pinyin/pinyincontext.h>
#include <libime/pinyin/pinyincorrectionprofile.h>
#include <libime/pinyin/pinyindecoder.h>
#include <libime/pinyin/pinyindictionary.h>
#include <libime/pinyin/pinyinime.h>
#include <libime/pinyin/pinyinmatchstate.h>
#include <algorithm>
#include <cmath>
#include <limits>
#include <list>
#include <memory>
#include <string>
#include <unordered_map>
#include <vector>

namespace {
struct SentenceSearch {
    explicit SentenceSearch(libime::PinyinIME *ime, std::string previous)
        : previousWord(std::move(previous)), context(ime), matchState(&context) {
        if (!previousWord.empty()) context.setContextWords({previousWord});
    }

    std::string previousWord;
    libime::PinyinContext context;
    libime::PinyinMatchState matchState;
    libime::SegmentGraph graph;
    libime::Lattice lattice;
};

struct CandidateSearch {
    CandidateSearch(libime::PinyinIME *ime, std::vector<std::string> words)
        : words(std::move(words)), context(ime) {
        context.setContextWords(this->words);
    }

    void setSpelling(const std::string &input) {
        const auto &old = context.userInput();
        const size_t common = std::mismatch(old.begin(), old.end(), input.begin(), input.end()).first - old.begin();
        if (common == input.size()) {
            context.erase(common, old.size());
            return;
        }
        // This context holds no selections. Replace the suffix before type()
        // updates the lattice, so the discarded intermediate prefix is never decoded.
        context.libime::InputBuffer::erase(common, old.size());
        context.type(std::string_view(input).substr(common));
    }

    std::vector<std::string> words;
    libime::PinyinContext context;
};

struct DecoderHandle {
    std::unique_ptr<libime::PinyinIME> ime;
    std::unique_ptr<SentenceSearch> sentenceSearch;
    std::list<CandidateSearch> candidateSearches;

    CandidateSearch &searchFor(const std::string &input, const std::vector<std::string> &words, bool glide) {
        // One long frame can change the first syllable on several paths. Each
        // path then shares a long prefix with its own reading in the next frame.
        const size_t capacity = glide && input.size() >= 64 ? 8 : 1;
        if (!candidateSearches.empty() && candidateSearches.front().words != words) candidateSearches.clear();
        while (candidateSearches.size() > capacity) candidateSearches.pop_back();
        auto best = candidateSearches.end();
        size_t longest = 0;
        for (auto it = candidateSearches.begin(); it != candidateSearches.end(); ++it) {
            const auto &old = it->context.userInput();
            const size_t common = std::mismatch(old.begin(), old.end(), input.begin(), input.end()).first - old.begin();
            if (common > longest) {
                longest = common;
                best = it;
            }
        }
        if (longest < 12) {
            if (candidateSearches.size() < capacity) {
                candidateSearches.emplace_front(ime.get(), words);
                return candidateSearches.front();
            }
            best = std::prev(candidateSearches.end());
        }
        candidateSearches.splice(candidateSearches.begin(), candidateSearches, best);
        return candidateSearches.front();
    }

    void setFlags(libime::PinyinFuzzyFlags flags) {
        if (ime->fuzzyFlags() == flags) return;
        candidateSearches.clear();
        ime->setFuzzyFlags(flags);
    }

    void invalidateHistory() {
        sentenceSearch.reset();
        candidateSearches.clear();
    }
};

std::string utf(JNIEnv *env, jstring value) {
    if (!value) return {};
    const jchar *s = env->GetStringChars(value, nullptr);
    if (!s) throw std::runtime_error("Cannot access Java string");
    std::string result;
    const auto length = env->GetStringLength(value);
    for (jsize i=0;i<length;++i) {
        uint32_t point = s[i];
        if (point>=0xd800 && point<=0xdbff && i+1<length && s[i+1]>=0xdc00 && s[i+1]<=0xdfff) {
            point = 0x10000 + ((point-0xd800)<<10) + (s[++i]-0xdc00);
        } else if (point>=0xd800 && point<=0xdfff) point=0xfffd;
        result += fcitx::utf8::UCS4ToUTF8(point);
    }
    env->ReleaseStringChars(value, s);
    return result;
}
jstring javaString(JNIEnv *env, const std::string &s) {
    std::u16string result;
    for (size_t i=0;i<s.size();) {
        auto point = fcitx::utf8::getChar(s.begin()+i,s.end());
        const unsigned char lead = s[i];
        i += lead<0x80?1:lead<0xe0?2:lead<0xf0?3:4;
        if (point>0x10ffff) point=0xfffd;
        if (point<0x10000) result.push_back(static_cast<char16_t>(point));
        else { point-=0x10000; result.push_back(0xd800+(point>>10)); result.push_back(0xdc00+(point&1023)); }
    }
    return env->NewString(reinterpret_cast<const jchar *>(result.data()),result.size());
}
void fail(JNIEnv *env, const std::exception &error) {
    if (!env->ExceptionCheck()) env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), error.what());
}
std::unordered_map<char, std::vector<char>> neighbours() {
    const std::string letters = "qwertyuiopasdfghjklzxcvbnm";
    const std::vector<std::string> adjacent = {
        "wa","qeas","wrsd","etdf","ryfg","tugh","yihj","uojk","ipkl","ol",
        "qwsz","adwezx","sferxc","dgrtcv","fhtyvb","gjyubn","hkuinm","jliom","kop",
        "asx","zcsd","xvdf","cbfg","vngh","bmhj","njk"};
    std::unordered_map<char, std::vector<char>> result;
    for (size_t i=0;i<letters.size();++i) result[letters[i]] = {adjacent[i].begin(),adjacent[i].end()};
    return result;
}
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_wasimaster_wmkeyboard_core_input_composer_LibimeNative_open(JNIEnv *env, jobject, jstring model, jstring dict) {
    try {
        auto ime = std::make_unique<libime::PinyinIME>(std::make_unique<libime::PinyinDictionary>(),
            std::make_unique<libime::UserLanguageModel>(utf(env,model).c_str()));
        ime->dict()->load(libime::PinyinDictionary::SystemDict,utf(env,dict).c_str(),libime::PinyinDictFormat::Binary);
        ime->setCorrectionProfile(std::make_shared<libime::PinyinCorrectionProfile>(neighbours()));
        ime->setNBest(20);
        return reinterpret_cast<jlong>(new DecoderHandle{std::move(ime), nullptr, {}});
    } catch (const std::exception &e) { fail(env,e); return 0; }
}

extern "C" JNIEXPORT void JNICALL
Java_com_wasimaster_wmkeyboard_core_input_composer_LibimeNative_close(JNIEnv *, jobject, jlong handle) {
    delete reinterpret_cast<DecoderHandle *>(handle);
}

extern "C" JNIEXPORT void JNICALL
Java_com_wasimaster_wmkeyboard_core_input_composer_LibimeNative_addUserWord(JNIEnv *env, jobject, jlong handle,
    jstring fullPinyin, jstring word, jint count) {
    try {
        if (!handle) return;
        auto *owner = reinterpret_cast<DecoderHandle *>(handle);
        auto *ime = owner->ime.get();
        auto py = utf(env, fullPinyin);
        auto hz = utf(env, word);
        if (py.empty() || hz.empty()) return;
        owner->invalidateHistory();
        ime->dict()->addWord(libime::PinyinDictionary::UserDict, py, hz);
        int times = std::clamp(static_cast<int>(count), 1, 8);
        std::vector<std::string> sentence = {hz};
        for (int i = 0; i < times; ++i) {
            ime->model()->history().add(sentence);
        }
    } catch (const std::exception &e) { fail(env, e); }
}

extern "C" JNIEXPORT void JNICALL
Java_com_wasimaster_wmkeyboard_core_input_composer_LibimeNative_addUserPair(JNIEnv *env, jobject, jlong handle,
    jstring prevWord, jstring word) {
    try {
        if (!handle) return;
        auto *owner = reinterpret_cast<DecoderHandle *>(handle);
        auto *ime = owner->ime.get();
        auto prev = utf(env, prevWord);
        auto hz = utf(env, word);
        if (prev.empty() || hz.empty()) return;
        owner->invalidateHistory();
        ime->model()->history().add(std::vector<std::string>{prev, hz});
    } catch (const std::exception &e) { fail(env, e); }
}

extern "C" JNIEXPORT void JNICALL
Java_com_wasimaster_wmkeyboard_core_input_composer_LibimeNative_clearUserHistory(JNIEnv *env, jobject, jlong handle) {
    try {
        if (!handle) return;
        auto *owner = reinterpret_cast<DecoderHandle *>(handle);
        auto *ime = owner->ime.get();
        owner->invalidateHistory();
        ime->dict()->clear(libime::PinyinDictionary::UserDict);
        ime->model()->history().clear();
    } catch (const std::exception &e) { fail(env, e); }
}

// Score the same best full sentence as decode() without collecting N-best
// sentences or constructing prefix candidates. The owner serializes access.
extern "C" JNIEXPORT jdouble JNICALL
Java_com_wasimaster_wmkeyboard_core_input_composer_LibimeNative_scoreSentence(JNIEnv *env, jobject, jlong handle,
    jstring spelling, jstring previousWord) {
    const auto missing = std::numeric_limits<double>::quiet_NaN();
    try {
        if (!handle) return missing;
        const auto input = utf(env, spelling);
        if (input.empty()) return missing;
        auto *owner = reinterpret_cast<DecoderHandle *>(handle);
        auto *ime = owner->ime.get();
        owner->setFlags(libime::PinyinFuzzyFlags{});
        auto previous = utf(env, previousWord);
        if (!owner->sentenceSearch || owner->sentenceSearch->previousWord != previous) {
            owner->sentenceSearch = std::make_unique<SentenceSearch>(ime, std::move(previous));
        }
        auto &search = *owner->sentenceSearch;
        auto graph = libime::PinyinEncoder::parseUserPinyin(input, ime->correctionProfile().get(), ime->fuzzyFlags());
        // The upstream merge preserves matching nodes and drops the changed suffix.
        search.graph.merge(graph, [&search](const auto &nodes) {
            search.lattice.discardNode(nodes);
            search.matchState.discardNode(nodes);
        });
        if (!ime->decoder()->decode(search.lattice, search.graph, 1, search.context.state(), ime->maxDistance(),
                                    ime->minPath(), ime->beamSize(), ime->frameSize(), &search.matchState) ||
            search.lattice.sentenceSize() == 0) {
            owner->sentenceSearch.reset();
            return missing;
        }
        const auto &result = search.lattice.sentence(0);
        const auto &nodes = result.sentence();
        if (nodes.empty() || nodes.back()->to()->index() != input.size()) return missing;
        // Match the precision of the original JNI string representation.
        return std::stod(std::to_string(result.score()));
    } catch (const std::exception &e) {
        if (handle) reinterpret_cast<DecoderHandle *>(handle)->sentenceSearch.reset();
        fail(env,e);
        return missing;
    }
}

// Four fields per candidate: text, consumed spelling bytes, full reading, log10 score.
// The Kotlin owner serializes all access, including close/replacement.
static jobjectArray decodeCandidates(JNIEnv *env, jlong handle, jstring spelling, jobjectArray contextWords,
                                    jint limit, jint flags, bool glide) {
    try {
        if (!handle) throw std::runtime_error("LibIME is not initialized");
        auto *owner = reinterpret_cast<DecoderHandle *>(handle);
        owner->setFlags(libime::PinyinFuzzyFlags(static_cast<libime::PinyinFuzzyFlag>(flags)));
        const auto input = utf(env, spelling);
        std::vector<std::string> words;
        for (jsize i=0;i<env->GetArrayLength(contextWords);++i) {
            auto word = static_cast<jstring>(env->GetObjectArrayElement(contextWords,i));
            words.push_back(utf(env,word)); env->DeleteLocalRef(word);
        }
        // InputBuffer indexes characters. Byte offsets match only for ASCII spellings.
        const bool reuse = input.size() > 20 && input.find_first_not_of("abcdefghijklmnopqrstuvwxyz'") == std::string::npos;
        std::unique_ptr<CandidateSearch> temporary;
        if (!reuse) temporary = std::make_unique<CandidateSearch>(owner->ime.get(), std::move(words));
        auto &search = reuse ? owner->searchFor(input, words, glide) : *temporary;
        auto &context = search.context;
        search.setSpelling(input);
        auto count = std::min(context.candidates().size(),static_cast<size_t>(std::clamp(limit,0,128)));
        auto result = env->NewObjectArray(count*4,env->FindClass("java/lang/String"),nullptr);
        for (size_t i=0;i<count;++i) {
            const auto &c = context.candidates()[i];
            size_t consumed = c.sentence().empty()?0:c.sentence().back()->to()->index();
            std::string fields[] = {c.toString(),std::to_string(consumed),context.candidateFullPinyin(i),std::to_string(c.score())};
            for (size_t j=0;j<4;++j) {
                auto value = javaString(env,fields[j]);
                env->SetObjectArrayElement(result,i*4+j,value); env->DeleteLocalRef(value);
            }
        }
        return result;
    } catch (const std::exception &e) {
        if (handle) reinterpret_cast<DecoderHandle *>(handle)->candidateSearches.clear();
        fail(env,e);
        return nullptr;
    }
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_wasimaster_wmkeyboard_core_input_composer_LibimeNative_decode(JNIEnv *env, jobject, jlong handle,
    jstring spelling, jobjectArray contextWords, jint limit, jint flags) {
    return decodeCandidates(env, handle, spelling, contextWords, limit, flags, false);
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_wasimaster_wmkeyboard_core_input_composer_LibimeNative_decodeGlide(JNIEnv *env, jobject, jlong handle,
    jstring spelling, jobjectArray contextWords, jint limit, jint flags) {
    return decodeCandidates(env, handle, spelling, contextWords, limit, flags, true);
}
