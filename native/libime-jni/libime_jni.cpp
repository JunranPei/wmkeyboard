#include <jni.h>
#include <fcitx-utils/utf8.h>
#include <libime/core/lattice.h>
#include <libime/core/userlanguagemodel.h>
#include <libime/pinyin/pinyincontext.h>
#include <libime/pinyin/pinyincorrectionprofile.h>
#include <libime/pinyin/pinyindictionary.h>
#include <libime/pinyin/pinyinime.h>
#include <algorithm>
#include <cmath>
#include <memory>
#include <string>
#include <unordered_map>
#include <vector>

namespace {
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
        return reinterpret_cast<jlong>(ime.release());
    } catch (const std::exception &e) { fail(env,e); return 0; }
}

extern "C" JNIEXPORT void JNICALL
Java_com_wasimaster_wmkeyboard_core_input_composer_LibimeNative_close(JNIEnv *, jobject, jlong handle) {
    delete reinterpret_cast<libime::PinyinIME *>(handle);
}

extern "C" JNIEXPORT void JNICALL
Java_com_wasimaster_wmkeyboard_core_input_composer_LibimeNative_addUserWord(JNIEnv *env, jobject, jlong handle,
    jstring fullPinyin, jstring word, jint count) {
    try {
        if (!handle) return;
        auto *ime = reinterpret_cast<libime::PinyinIME *>(handle);
        auto py = utf(env, fullPinyin);
        auto hz = utf(env, word);
        if (py.empty() || hz.empty()) return;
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
        auto *ime = reinterpret_cast<libime::PinyinIME *>(handle);
        auto prev = utf(env, prevWord);
        auto hz = utf(env, word);
        if (prev.empty() || hz.empty()) return;
        ime->model()->history().add(std::vector<std::string>{prev, hz});
    } catch (const std::exception &e) { fail(env, e); }
}

extern "C" JNIEXPORT void JNICALL
Java_com_wasimaster_wmkeyboard_core_input_composer_LibimeNative_clearUserHistory(JNIEnv *env, jobject, jlong handle) {
    try {
        if (!handle) return;
        auto *ime = reinterpret_cast<libime::PinyinIME *>(handle);
        ime->dict()->clear(libime::PinyinDictionary::UserDict);
        ime->model()->history().clear();
    } catch (const std::exception &e) { fail(env, e); }
}

// Four fields per candidate: text, consumed spelling bytes, full reading, log10 score.
// The Kotlin owner serializes all access, including close/replacement.
extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_wasimaster_wmkeyboard_core_input_composer_LibimeNative_decode(JNIEnv *env, jobject, jlong handle,
    jstring spelling, jobjectArray contextWords, jint limit, jint flags) {
    try {
        if (!handle) throw std::runtime_error("LibIME is not initialized");
        auto *ime = reinterpret_cast<libime::PinyinIME *>(handle);
        ime->setFuzzyFlags(libime::PinyinFuzzyFlags(static_cast<libime::PinyinFuzzyFlag>(flags)));
        libime::PinyinContext context(ime);
        std::vector<std::string> words;
        for (jsize i=0;i<env->GetArrayLength(contextWords);++i) {
            auto word = static_cast<jstring>(env->GetObjectArrayElement(contextWords,i));
            words.push_back(utf(env,word)); env->DeleteLocalRef(word);
        }
        context.setContextWords(words);
        context.type(utf(env,spelling));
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
    } catch (const std::exception &e) { fail(env,e); return nullptr; }
}
