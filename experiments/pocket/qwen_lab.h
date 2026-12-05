#pragma once

#include "qwen_causal_stream.h"

#include <chrono>
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <vector>

namespace animetts {

// Instrumentation for the separate Qwen lab build, with no production hooks.
using QwenClock = std::chrono::steady_clock;

struct QwenStages {
    double backbone_ms = 0;
    double code_heads_ms = 0;
    double decoder_ms = 0;
    double delivery_ms = 0;
    double input_copy_ms = 0;
    int32_t generation_frames = 0;
    int32_t codebooks = 0;
    int32_t decode_windows = 0;
    int32_t reused_tails = 0;
    std::vector<int32_t> codes;
};

inline thread_local QwenStages qwen_stages;

class QwenTimer {
public:
    explicit QwenTimer(double & total) : total_(total), start_(QwenClock::now()) {}
    ~QwenTimer() {
        total_ += std::chrono::duration<double, std::milli>(QwenClock::now() - start_).count();
    }

    QwenTimer(const QwenTimer &) = delete;
    QwenTimer & operator=(const QwenTimer &) = delete;

private:
    double & total_;
    QwenClock::time_point start_;
};

inline int qwen_experimental_chunk() {
    const char * value = std::getenv("ANIMETTS_QWEN_CAUSAL_FRAMES");
    if (value == nullptr) return 0;
    char * end = nullptr;
    const long frames = std::strtol(value, &end, 10);
    return end != value && *end == '\0' && frames >= 4 && frames <= 96
        ? static_cast<int>(frames) : 0;
}

inline bool qwen_reuse_final() {
    const char * value = std::getenv("ANIMETTS_QWEN_REUSE_FINAL");
    return value != nullptr && std::strcmp(value, "1") == 0;
}

inline void qwen_capture(codec_audio_lm * model) {
    if (!is_qwen_codec(model) || std::getenv("ANIMETTS_QWEN_SAVE_CODES") == nullptr) return;
    codec_audio_lm_generation generation{};
    if (!codec_audio_lm_get_generation(model, &generation) || generation.kind != CODEC_AUDIO_LM_DATA_CODES ||
        generation.n_frames <= 0 || generation.width != 16) return;
    qwen_stages.codes.assign(generation.codes,
                            generation.codes + static_cast<size_t>(generation.n_frames) * generation.width);
    qwen_stages.generation_frames = generation.n_frames;
    qwen_stages.codebooks = generation.width;
}

class QwenLabStream {
public:
    QwenLabStream(codec_audio_lm * model, int chunk_ms)
        : model_(model), keep_cadence_(is_qwen_codec(model) && qwen_reuse_final()),
          chunk_(std::max(1, static_cast<int>(std::lround(chunk_ms * 24.0 / qwen_sample_hop)))),
          causal_(model, keep_cadence_ ? 0 : qwen_experimental_chunk()) {}

    bool enabled() const { return keep_cadence_ || causal_.enabled(); }

    bool step(bool final, codec_pcm_buffer * out) {
        if (causal_.enabled()) return causal_.step(final, out);
        const int32_t available = codec_audio_lm_decodable_frames(model_);
        const int32_t threshold = committed_ == 0 ? 8 : committed_ + chunk_ + right_frames;
        if (available == committed_ || (!final && available < threshold)) return true;
        if (available < committed_) return false;

        codec_audio_lm_generation generation{};
        if (!qwen_generation(model_, available, &generation)) return false;
        const auto code_count = static_cast<size_t>(available) * generation.width;
        if (final && code_count == decoded_codes_.size() &&
            std::equal(decoded_codes_.begin(), decoded_codes_.end(), generation.codes)) {
            const auto samples = static_cast<size_t>(available - committed_) * qwen_sample_hop;
            if (tail_.size() != samples) return false;
            out->data = static_cast<float *>(std::malloc(samples * sizeof(float)));
            if (out->data == nullptr) return false;
            std::memcpy(out->data, tail_.data(), samples * sizeof(float));
            blend(out->data, samples);
            out->sample_rate = qwen_sample_rate;
            out->n_channels = 1;
            out->n_samples = static_cast<int32_t>(samples);
            ++qwen_stages.reused_tails;
            committed_ = available;
            tail_.clear();
            return true;
        }

        if (!decode_qwen_prefix(model_, generation, out)) return false;
        const int32_t commit = final ? available : available - right_frames;
        const auto samples = static_cast<size_t>(commit - committed_) * qwen_sample_hop;
        float * pcm = out->data + committed_ * qwen_sample_hop;
        blend(pcm, samples);
        tail_.assign(pcm + samples, out->data + out->n_samples);
        if (!final) decoded_codes_.assign(generation.codes, generation.codes + code_count);
        out->n_samples = static_cast<int32_t>(samples);
        std::memmove(out->data, pcm, samples * sizeof(float));
        committed_ = commit;
        return true;
    }

private:
    void blend(float * pcm, size_t samples) const {
        const size_t count = std::min({samples, tail_.size(), size_t{crossfade_samples}});
        for (size_t i = 0; i < count; ++i) {
            const float g = static_cast<float>(i + 1) / static_cast<float>(count + 1);
            pcm[i] = g * pcm[i] + (1.0f - g) * tail_[i];
        }
    }

    static constexpr int right_frames = 4;
    static constexpr int crossfade_samples = 480;
    codec_audio_lm * model_;
    bool keep_cadence_;
    int32_t chunk_;
    QwenCausalStream causal_;
    int32_t committed_ = 0;
    std::vector<int32_t> decoded_codes_;
    std::vector<float> tail_;
};

}  // namespace animetts
