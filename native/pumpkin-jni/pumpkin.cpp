#include <jni.h>
#include <onnxruntime_cxx_api.h>
#include <array>
#include <memory>
#include <mutex>
#include <vector>

namespace {
using Ids = std::vector<int64_t>;
Ids readIds(JNIEnv *env, jlongArray array) {
    Ids ids(env->GetArrayLength(array));
    env->GetLongArrayRegion(array, 0, ids.size(), ids.data());
    return ids;
}

// The model's word-choice branch shares a KV cache across pages of one context.
class Pumpkin {
    Ort::Env env{ORT_LOGGING_LEVEL_ERROR, "Pumpkin"};
    Ort::Session session{nullptr};
    Ort::MemoryInfo cpu = Ort::MemoryInfo::CreateCpu(OrtArenaAllocator, OrtMemTypeDefault);
    Ids last;
    std::vector<Ort::Value> cache;

    Ort::Value tensor(Ids &v) {
        const int64_t shape[] = {1, static_cast<int64_t>(v.size())};
        return Ort::Value::CreateTensor<int64_t>(cpu, v.data(), v.size(), shape, 2);
    }

public:
    explicit Pumpkin(const char *path) {
        Ort::SessionOptions options;
        options.SetIntraOpNumThreads(2);
        options.AddConfigEntry("session.intra_op.allow_spinning", "0");
        options.DisableCpuMemArena();
        options.DisableMemPattern();
        session = Ort::Session(env, path, options);
    }

    std::vector<float> score(Ids head, Ids ids, Ids units, Ids markers) {
        if (head.size() < 2 || ids.size() != units.size() || markers.empty())
            throw std::invalid_argument("Invalid Pumpkin input");
        Ids tail{head.size() < 3 ? -1 : head[head.size()-3], head[head.size()-2]};
        if (head != last) {
            Ids zeros(head.size());
            const char *names[] = {"input_ids", "unit_ids", "ctx_tail"};
            const char *outputs[] = {"present_0", "present_1", "present_2", "present_3"};
            Ort::Value context[] = {tensor(head), tensor(zeros), tensor(tail)};
            cache = session.Run(Ort::RunOptions{nullptr}, names, context, 3, outputs, 4);
            last = head;
        }
        const int64_t shape[] = {1, static_cast<int64_t>(head.size())};
        auto mask = std::make_unique<bool[]>(head.size());
        std::fill_n(mask.get(), head.size(), true);
        const char *names[] = {"input_ids", "unit_ids", "ctx_tail", "marker_pos", "past_mask",
                               "past_enc_k", "past_enc_v", "past_choice_k", "past_choice_v"};
        // Borrow cached values without moving ownership out of the session.
        auto input = tensor(ids), syllables = tensor(units), previous = tensor(tail), positions = tensor(markers);
        auto valid = Ort::Value::CreateTensor<bool>(cpu, mask.get(), head.size(), shape, 2);
        const OrtValue *values[] = {input, syllables, previous, positions, valid, cache[0], cache[1], cache[2], cache[3]};
        const char *output = "logits";
        OrtValue *raw = nullptr;
        Ort::ThrowOnError(Ort::GetApi().Run(session, nullptr, names, values, 9, &output, 1, &raw));
        Ort::Value logits{raw};
        if (logits.GetTensorTypeAndShapeInfo().GetElementCount() != markers.size())
            throw std::runtime_error("Unexpected Pumpkin output shape");
        const float *data = logits.GetTensorData<float>();
        return {data, data + markers.size()};
    }
};
std::mutex lock;
std::unique_ptr<Pumpkin> model;
}

#define JNI_METHOD(name) Java_com_wasimaster_wmkeyboard_core_input_composer_PumpkinNative_##name
extern "C" JNIEXPORT void JNICALL JNI_METHOD(open)(JNIEnv *env, jobject, jstring path) {
    const char *file = env->GetStringUTFChars(path, nullptr);
    if (!file) return;
    try {
        std::lock_guard guard(lock);
        model.reset();
        model = std::make_unique<Pumpkin>(file);
    } catch (const std::exception &e) {
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), e.what());
    }
    env->ReleaseStringUTFChars(path, file);
}

extern "C" JNIEXPORT void JNICALL JNI_METHOD(close)(JNIEnv *, jobject) {
    std::lock_guard guard(lock);
    model.reset();
}

extern "C" JNIEXPORT jfloatArray JNICALL JNI_METHOD(score)(
    JNIEnv *env, jobject, jlongArray head, jlongArray ids, jlongArray units, jlongArray markers) {
    try {
        std::lock_guard guard(lock);
        if (!model) throw std::logic_error("Pumpkin is not open");
        auto scores = model->score(readIds(env, head), readIds(env, ids), readIds(env, units), readIds(env, markers));
        auto result = env->NewFloatArray(scores.size());
        if (result) env->SetFloatArrayRegion(result, 0, scores.size(), scores.data());
        return result;
    } catch (const std::exception &e) {
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), e.what());
        return nullptr;
    }
}
