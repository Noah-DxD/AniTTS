#pragma once

#include "tts_runner.h"

#include <algorithm>
#include <chrono>
#include <cstring>
#include <limits>

namespace animetts {

// The pinned Pocket Mimi graph is causal but its library has no stateful
// decoder. Decode prefixes as they become available and emit only new PCM.
// Single-segment only because the normal multi-segment join may trim audio
// and reshape the edges after decoding.
class PocketPrefixStream {
public:
    PocketPrefixStream(codec_audio_lm* lm, const codec_common::tts_runner_params& request,
                       codec_common::tts_runner_result& result, int firstFrames, bool moreChunks)
        : lm_(lm), request_(request), result_(result), nextFrame_(firstFrames), moreChunks_(moreChunks) {}

    static bool supports(const codec_audio_lm* lm) {
        const char* architecture = codec_audio_lm_meta_str(lm, "general.architecture");
        const char* family = codec_audio_lm_meta_str(lm, "codec.lm.kind");
        return architecture && std::strcmp(architecture, "pocket_mimi") == 0 &&
               family && std::strcmp(family, "flow_lm") == 0;
    }

    bool poll(int frames) {
        if (nextFrame_ <= 0 || frames < nextFrame_) return true;
        // Increase the block size over time to limit repeated decoding of
        // the earlier frames. Target 4, 12, 20, 30, 45, 67, ... by default.
        nextFrame_ = moreChunks_ ? frames + std::max(8, frames / 2) : 0;
        return emit(frames);
    }

    bool used() const { return emitted_ != 0; }
    bool finish(int frames) { return emitted_ == samples(frames) || emit(frames); }

private:
    static constexpr int sampleRate = 24000;
    static constexpr int samplesPerFrame = 1920;

    static int64_t samples(int frames) { return static_cast<int64_t>(frames) * samplesPerFrame; }

    bool emit(int frames) {
        codec_audio_lm_generation generation{};
        if (!codec_audio_lm_get_generation(lm_, &generation)) return failDecoder();
        if (generation.kind != CODEC_AUDIO_LM_DATA_LATENTS || generation.width != 32 ||
            generation.n_frames != frames || frames <= 0 || samples(frames) > std::numeric_limits<int>::max()) {
            result_.error = "Unexpected Pocket decoder latent shape";
            return false;
        }

        // Free library-owned memory even if the consumer throws or cancels.
        struct Buffer {
            codec_pcm_buffer pcm{};
            ~Buffer() { codec_pcm_buffer_free(&pcm); }
        } output;
        const auto started = std::chrono::steady_clock::now();
        const bool ok = codec_audio_lm_decode_generation(lm_, &generation, nullptr, &output.pcm);
        result_.decode_ms += std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - started).count();
        if (!ok) return failDecoder();
        const auto& pcm = output.pcm;
        if (!pcm.data || pcm.sample_rate != sampleRate || pcm.n_channels != 1 ||
            pcm.n_samples != samples(frames) || pcm.n_samples <= emitted_) {
            result_.error = "Unexpected Pocket decoder PCM shape";
            return false;
        }
        if (!request_.on_audio(pcm.data + emitted_, pcm.n_samples - emitted_, pcm.sample_rate, pcm.n_channels)) {
            result_.error = "stopped by the caller";
            return false;
        }
        emitted_ = pcm.n_samples;
        result_.sample_rate = pcm.sample_rate;
        result_.n_channels = pcm.n_channels;
        return true;
    }

    bool failDecoder() {
        result_.error = std::string("Pocket prefix decoder: ") + codec_audio_lm_last_error(lm_);
        return false;
    }

    codec_audio_lm* const lm_;
    const codec_common::tts_runner_params& request_;
    codec_common::tts_runner_result& result_;
    int nextFrame_;
    const bool moreChunks_;
    int emitted_ = 0;
};

}  // namespace animetts
