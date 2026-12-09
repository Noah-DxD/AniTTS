#pragma once

#include "codec_audio_lm.h"

#include <cstddef>
#include <cstdint>
#include <cstring>

namespace animetts {

inline constexpr int qwen_sample_rate = 24000;
inline constexpr int qwen_sample_hop = 1920;

inline bool is_qwen_codec(const codec_audio_lm * model) {
    const char * value = codec_audio_lm_meta_str(model, "general.architecture");
    return value != nullptr && std::strcmp(value, "qwen3_tts_tokenizer") == 0;
}

inline bool qwen_generation(codec_audio_lm * model, int frames, codec_audio_lm_generation * generation) {
    return codec_audio_lm_get_generation(model, generation)
        && generation->kind == CODEC_AUDIO_LM_DATA_CODES
        && generation->n_frames == frames && generation->width == 16 && generation->codes != nullptr;
}

inline bool decode_qwen_prefix(codec_audio_lm * model, const codec_audio_lm_generation & generation,
                               codec_pcm_buffer * out) {
    if (!codec_audio_lm_decode_generation(model, &generation, nullptr, out)) return false;
    if (out->sample_rate != qwen_sample_rate || out->n_channels != 1 ||
        static_cast<int64_t>(out->n_samples) != static_cast<int64_t>(generation.n_frames) * qwen_sample_hop) {
        codec_pcm_buffer_free(out);
        return false;
    }
    return true;
}

// The pinned Qwen tokenizer uses causal temporal operators. This schedules
// full-prefix decode and delivers only the new suffix for each decoder call.
class QwenCausalStream {
public:
    QwenCausalStream(codec_audio_lm * model, int continuation_frames)
        : model_(model), chunk_(continuation_frames > 0 && is_qwen_codec(model) ? continuation_frames : 0) {}

    bool enabled() const { return chunk_ > 0; }

    bool step(bool final, codec_pcm_buffer * out) {
        const int32_t available = codec_audio_lm_decodable_frames(model_);
        const int32_t threshold = committed_ == 0 ? 4 : committed_ + chunk_;
        if (available < committed_) return false;
        if (available == committed_ || (!final && available < threshold)) return true;

        codec_audio_lm_generation generation{};
        if (!qwen_generation(model_, available, &generation) || !decode_qwen_prefix(model_, generation, out)) return false;
        const int32_t samples = (available - committed_) * qwen_sample_hop;
        const float * pcm = out->data + committed_ * qwen_sample_hop;
        std::memmove(out->data, pcm, static_cast<size_t>(samples) * sizeof(float));
        out->n_samples = samples;
        committed_ = available;
        return true;
    }

private:
    codec_audio_lm * model_;
    const int chunk_;
    int32_t committed_ = 0;
};

}  // namespace animetts
