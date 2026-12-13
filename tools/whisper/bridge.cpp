#include <jni.h>
#include <whisper.h>
#include <algorithm>
#include <atomic>
#include <string>
#include <thread>
#include <vector>

namespace {
struct Engine {
    whisper_context *ctx;
    std::atomic<bool> cancelled{false};
    ~Engine() { whisper_free(ctx); }
};

// A token can end halfway through a UTF-8 character. Concatenate bytes before decoding in Kotlin.
std::string words(whisper_context *ctx) {
    std::string result;
    for (int s = 0; s < whisper_full_n_segments(ctx); ++s) {
        if (whisper_full_get_segment_no_speech_prob(ctx, s) > 0.80f) continue;
        std::string word;
        int64_t begin = 0, end = 0;
        auto emit = [&]() {
            if (word.empty()) return;
            result += std::to_string(begin * 10) + "\t" + std::to_string(end * 10) + "\t" + word + "\n";
            word.clear();
        };
        for (int t = 0; t < whisper_full_n_tokens(ctx, s); ++t) {
            const auto token = whisper_full_get_token_data(ctx, s, t);
            if (token.id >= whisper_token_eot(ctx)) continue;
            for (unsigned char c : std::string(whisper_full_get_token_text(ctx, s, t))) {
                if (c <= 32) {
                    emit();
                } else {
                    if (word.empty()) begin = token.t0;
                    word += static_cast<char>(c);
                    end = token.t1;
                }
            }
        }
        emit();
    }
    return result;
}
}

#define JNI_METHOD(name) Java_app_hikari_ui_shorts_WhisperNative_##name
extern "C" JNIEXPORT jlong JNICALL JNI_METHOD(open)(JNIEnv *env, jobject, jstring path) {
    const char *file = env->GetStringUTFChars(path, nullptr);
    if (!file) return 0;
    auto params = whisper_context_default_params();
    params.use_gpu = false;
    auto *ctx = whisper_init_from_file_with_params(file, params);
    env->ReleaseStringUTFChars(path, file);
    return ctx ? reinterpret_cast<jlong>(new Engine{ctx}) : 0;
}

extern "C" JNIEXPORT void JNICALL JNI_METHOD(close)(JNIEnv *, jobject, jlong id) {
    delete reinterpret_cast<Engine *>(id);
}

extern "C" JNIEXPORT void JNICALL JNI_METHOD(cancel)(JNIEnv *, jobject, jlong id) {
    reinterpret_cast<Engine *>(id)->cancelled.store(true);
}

// Only called by the serial worker after the previous whisper_full has returned.
extern "C" JNIEXPORT void JNICALL JNI_METHOD(resetCancellation)(JNIEnv *, jobject, jlong id) {
    reinterpret_cast<Engine *>(id)->cancelled.store(false);
}

extern "C" JNIEXPORT jbyteArray JNICALL JNI_METHOD(recognize)(JNIEnv *env, jobject, jlong id, jfloatArray pcm) {
    auto *engine = reinterpret_cast<Engine *>(id);
    const auto count = env->GetArrayLength(pcm);
    if (count <= 0 || count > 30 * WHISPER_SAMPLE_RATE) return nullptr;
    std::vector<float> samples(count);
    env->GetFloatArrayRegion(pcm, 0, count, samples.data());
    const bool tiny = whisper_model_n_audio_layer(engine->ctx) == 4;
    auto params = whisper_full_default_params(tiny ? WHISPER_SAMPLING_BEAM_SEARCH : WHISPER_SAMPLING_GREEDY);
    // 20 ms per encoder step. Keep silence after the last word without encoding a full 30 s.
    const int steps = (count + 319) / 320;
    params.audio_ctx = std::min(whisper_n_audio_ctx(engine->ctx), std::max(256, ((steps + 64 + 31) / 32) * 32));
    params.language = "ru";
    params.translate = false;
    params.no_context = true;
    params.token_timestamps = true;
    params.print_progress = params.print_realtime = params.print_timestamps = false;
    params.suppress_blank = true;
    params.suppress_nst = true;
    params.n_threads = std::clamp(static_cast<int>(std::thread::hardware_concurrency()) - 1, 1, 4);
    params.greedy.best_of = 1;
    if (tiny) params.beam_search.beam_size = 3;
    params.temperature_inc = 0;
    params.abort_callback = [](void *data) { return static_cast<Engine *>(data)->cancelled.load(); };
    params.abort_callback_user_data = engine;
    if (whisper_full(engine->ctx, params, samples.data(), count) != 0) return nullptr;
    const auto text = words(engine->ctx);
    auto result = env->NewByteArray(static_cast<jsize>(text.size()));
    if (result && !text.empty()) env->SetByteArrayRegion(result, 0, text.size(), reinterpret_cast<const jbyte *>(text.data()));
    return result;
}
