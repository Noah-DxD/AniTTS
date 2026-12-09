#include <jni.h>

#include "tts_runner.h"
#include "llama.h"

#include <algorithm>
#include <atomic>
#include <cmath>
#include <memory>
#include <sched.h>
#include <stdexcept>
#include <string>
#include <vector>

using namespace codec_common;

namespace {
struct Engine {
    std::unique_ptr<tts_runner_session, decltype(&tts_runner_free)> session{nullptr, tts_runner_free};
    std::atomic_bool stop{false};
    bool qwen = false;
    bool buffered = false;
    bool qwen_causal = false;
};

std::string bytes(JNIEnv* env, jbyteArray value) {
    const auto length = env->GetArrayLength(value);
    std::string result(static_cast<size_t>(length), '\0');
    env->GetByteArrayRegion(value, 0, length, reinterpret_cast<jbyte*>(result.data()));
    if (result.find('\0') != std::string::npos) throw std::invalid_argument("Embedded NUL in Pocket input");
    return result;
}

void raise(JNIEnv* env, const char* type, const char* message) {
    if (!env->ExceptionCheck()) env->ThrowNew(env->FindClass(type), message);
}

struct Callback {
    JNIEnv* env;
    jobject sink;
    Engine* engine;
    jmethodID stopped;
    jmethodID receive;

    bool cancelled() const {
        return engine->stop.load() || env->ExceptionCheck() || env->CallBooleanMethod(sink, stopped) || env->ExceptionCheck();
    }

    bool emit(const float* samples, int count, int rate, int channels) const {
        if (rate != 24000 || channels != 1) throw std::runtime_error("Unexpected Pocket audio format");
        // A cancelled client never receives a later block. Bound JNI arrays even for a
        // long segment produced in one native decoder call.
        std::vector<jshort> block(4096);
        for (int base = 0; base < count; base += static_cast<int>(block.size())) {
            if (cancelled()) return false;
            const int n = std::min(count - base, static_cast<int>(block.size()));
            for (int i = 0; i < n; ++i) {
                const float v = samples[base + i];
                if (!std::isfinite(v)) throw std::runtime_error("Invalid PCM from Pocket decoder");
                block[i] = static_cast<jshort>(std::lround(std::clamp(v, -1.0f, 1.0f) * 32767.0f));
            }
            auto output = env->NewShortArray(n);
            if (!output) return false;
            env->SetShortArrayRegion(output, 0, n, block.data());
            if (!env->ExceptionCheck()) env->CallVoidMethod(sink, receive, output);
            env->DeleteLocalRef(output);
            if (env->ExceptionCheck()) return false;
        }
        return true;
    }
};

thread_local const Callback* current = nullptr;
struct ScopedCallback {
    explicit ScopedCallback(const Callback& c) { current = &c; }
    ~ScopedCallback() { current = nullptr; }
};
}

// Called from our build-local addition at the pinned runner's acoustic-frame loop.
extern "C" bool animetts_pocket_stopped() { return current && current->cancelled(); }
extern "C" bool animetts_qwen_causal_enabled() { return current && current->engine->qwen_causal; }

extern "C" JNIEXPORT jint JNICALL
Java_dev_animetts_engine_pocket_PocketEngine_nativeCpuThreads(JNIEnv*, jobject, jint requested) {
    // Android may assign the worker to a smaller CPU set than the device has.
    // Oversubscribing ggml's synchronized workers can stall a pass.
    cpu_set_t allowed;
    CPU_ZERO(&allowed);
    if (sched_getaffinity(0, sizeof(allowed), &allowed) != 0) return requested;
    const int count = CPU_COUNT(&allowed);
    return count > 0 ? std::min<int>(requested, count) : requested;
}

extern "C" JNIEXPORT jlong JNICALL
Java_dev_animetts_engine_pocket_PocketEngine_nativeOpenModel(JNIEnv* env, jobject, jbyteArray backbone,
                                                             jbyteArray codec, jint threads, jboolean qwen,
                                                             jboolean buffered, jboolean qwen_causal) {
    try {
        // The vendor informational logger includes raw prompts. Production
        // synthesis must never forward these to Android logcat or stderr.
        codec_log_set([](codec_log_level, const char*, void*) {}, nullptr);
        llama_log_set([](ggml_log_level, const char*, void*) {}, nullptr);
        tts_runner_params params;
        params.codec_path = bytes(env, codec);
        params.backbone_path = bytes(env, backbone);
        if (env->ExceptionCheck()) return 0;
        params.n_threads = threads;
        params.use_gpu = false;
        auto engine = std::make_unique<Engine>();
        engine->qwen = qwen != JNI_FALSE;
        engine->buffered = buffered != JNI_FALSE;
        engine->qwen_causal = engine->qwen && !engine->buffered && qwen_causal != JNI_FALSE;
        std::string error;
        engine->session.reset(tts_runner_load(params, &error));
        if (!engine->session) throw std::runtime_error(error);
        return reinterpret_cast<jlong>(engine.release());
    } catch (const std::exception& e) { raise(env, "java/lang/IllegalStateException", e.what()); return 0; }
}

extern "C" JNIEXPORT void JNICALL
Java_dev_animetts_engine_pocket_PocketEngine_nativeArm(JNIEnv*, jobject, jlong h) {
    reinterpret_cast<Engine*>(h)->stop.store(false);
}
extern "C" JNIEXPORT void JNICALL
Java_dev_animetts_engine_pocket_PocketEngine_nativeCancel(JNIEnv*, jobject, jlong h) {
    reinterpret_cast<Engine*>(h)->stop.store(true);
}
extern "C" JNIEXPORT void JNICALL
Java_dev_animetts_engine_pocket_PocketEngine_nativeClose(JNIEnv*, jobject, jlong h) { delete reinterpret_cast<Engine*>(h); }

extern "C" JNIEXPORT void JNICALL
Java_dev_animetts_engine_pocket_PocketEngine_nativePrepare(JNIEnv* env, jobject, jlong h, jfloatArray input, jint rate,
                                                          jbyteArray transcript, jbyteArray path) {
    auto* engine = reinterpret_cast<Engine*>(h);
    try {
        const auto text = bytes(env, transcript);
        const auto dest = bytes(env, path);
        std::vector<float> pcm(static_cast<size_t>(env->GetArrayLength(input)));
        env->GetFloatArrayRegion(input, 0, static_cast<jsize>(pcm.size()), pcm.data());
        if (env->ExceptionCheck()) return;
        std::string error;
        tts_runner_with_audio_lm(engine->session.get(), [&](codec_audio_lm* alm) {
            using Voice = std::unique_ptr<codec_speaker, decltype(&codec_speaker_free)>;
            Voice voice(codec_audio_lm_create_voice(alm, pcm.data(), static_cast<int>(pcm.size()), rate, text.c_str()), codec_speaker_free);
            if (engine->stop.load()) return;
            if (!voice || !codec_audio_lm_save_voice(alm, voice.get(), dest.c_str(), "saved")) error = codec_audio_lm_last_error(alm);
        });
        if (engine->stop.load()) raise(env, "java/util/concurrent/CancellationException", "Cancelled voice preparation");
        else if (!error.empty()) throw std::runtime_error(error);
    } catch (const std::exception& e) { raise(env, "java/lang/IllegalStateException", e.what()); }
}

extern "C" JNIEXPORT void JNICALL
Java_dev_animetts_engine_pocket_PocketEngine_nativeRun(JNIEnv* env, jobject, jlong h, jbyteArray text, jbyteArray path,
                                                       jlong seed, jobject sink) {
    auto* engine = reinterpret_cast<Engine*>(h);
    try {
        auto cls = env->GetObjectClass(sink);
        Callback callback{env, sink, engine, env->GetMethodID(cls, "stopped", "()Z"), env->GetMethodID(cls, "receive", "([S)V")};
        env->DeleteLocalRef(cls);
        if (env->ExceptionCheck()) return;
        ScopedCallback active(callback);
        tts_runner_params params;
        params.text = bytes(env, text);
        params.speaker_file = bytes(env, path);
        params.sampling.seed = static_cast<uint32_t>(seed);
        // On Galaxy S25 the larger Qwen chunk halves repeated decoder work.
        params.stream_chunk_ms = engine->qwen ? 600 : 160;
        params.segment_bytes = 320;
        if (!engine->buffered) {
            params.on_audio = [&](const float* pcm, int n, int rate, int channels) { return callback.emit(pcm, n, rate, channels); };
        }
        tts_runner_result result;
        const bool ok = !callback.cancelled() && tts_runner_run(engine->session.get(), params, &result);
        if (env->ExceptionCheck()) return;
        if (callback.cancelled()) raise(env, "java/util/concurrent/CancellationException", "Cancelled Pocket synthesis");
        else if (!ok) throw std::runtime_error(result.error);
        else if (result.n_frames <= 0) throw std::runtime_error("Model produced no acoustic frames");
        else if (engine->buffered) {
            if (result.pcm.empty() || result.n_channels != 1) throw std::runtime_error("Invalid buffered Pocket output");
            if (!callback.emit(result.pcm.data(), static_cast<int>(result.pcm.size()), result.sample_rate, result.n_channels) &&
                    !env->ExceptionCheck()) {
                raise(env, "java/util/concurrent/CancellationException", "Cancelled Pocket synthesis");
            }
        }
    } catch (const std::exception& e) { raise(env, "java/lang/IllegalStateException", e.what()); }
}
