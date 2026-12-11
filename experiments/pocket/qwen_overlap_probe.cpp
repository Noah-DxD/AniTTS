#include "codec.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <memory>
#include <string>
#include <vector>

enum codec_status codec_qwen_overlap_decode(codec_context *, const codec_token_buffer *,
                                            codec_pcm_buffer *, codec_decode_params, int32_t);
namespace {
constexpr int hop = 1920;
const int threads = 6;
using Clock = std::chrono::steady_clock;

struct Pcm {
    codec_pcm_buffer result{};
    ~Pcm() { codec_pcm_buffer_free(&result); }
};

struct Error {
    int peak = 0;
    int changed = 0;
    double max_float = 0.0;
    double signal = 0.0;
    double residual = 0.0;

    void add(float left, float right) {
        const auto pcm = [](float x) {
            return static_cast<int>(std::lround(32767.0f * std::clamp(x, -1.0f, 1.0f)));
        };
        const int expected = pcm(left);
        const int actual = pcm(right);
        const int delta = actual - expected;
        if (delta != 0) ++changed;
        peak = std::max(peak, std::abs(delta));
        max_float = std::max(max_float, std::abs(static_cast<double>(right) - left));
        signal += static_cast<double>(expected) * expected;
        residual += static_cast<double>(delta) * delta;
    }

    void print() const {
        std::printf(" pcm_peak=%d pcm_changed=%d float_peak=%.9g snr=%.3f",
                    peak, changed, max_float, residual > 0 ? 10.0 * std::log10(signal / residual) : INFINITY);
    }
};

bool read_codes(const char * path, int32_t & frames, int32_t & width, std::vector<int32_t> & codes) {
    std::ifstream input(path, std::ios::binary);
    char magic[4] = {};
    input.read(magic, 4);
    input.read(reinterpret_cast<char *>(&frames), sizeof(frames));
    input.read(reinterpret_cast<char *>(&width), sizeof(width));
    if (std::string(magic, 4) != "QTTS" || frames <= 4 || frames > 400 || width != 16) return false;
    codes.resize(static_cast<size_t>(frames) * width);
    input.read(reinterpret_cast<char *>(codes.data()), codes.size() * sizeof(int32_t));
    return input.good() && input.peek() == EOF;
}

bool measure(codec_context * context, codec_token_buffer & tokens, int skip, Pcm & pcm, double & elapsed) {
    auto params = codec_decode_default_params();
    params.n_threads = threads;
    const auto start = Clock::now();
    auto status = skip < 0 ? codec_decode(context, &tokens, &pcm.result, params)
                          : codec_qwen_overlap_decode(context, &tokens, &pcm.result, params, skip);
    elapsed += std::chrono::duration<double, std::milli>(Clock::now() - start).count();
    if (status != CODEC_STATUS_SUCCESS) {
        std::fprintf(stderr, "decoder error %d: %s\n", status, codec_get_last_error(context));
        return false;
    }
    return pcm.result.sample_rate == 24000 && pcm.result.n_channels == 1
        && pcm.result.n_samples == (tokens.n_frames - std::max(skip, 0)) * hop;
}
}  // namespace

int main(int argc, char ** argv) {
    if (argc != 5) {
        std::fputs("Usage: qwen-overlap-probe CODEC.gguf FIXTURE.codes REPETITIONS HISTORY_FRAMES\n", stderr);
        return 2;
    }
    const int repetitions = std::atoi(argv[3]);
    const int retained = std::atoi(argv[4]);
    if (repetitions < 1 || repetitions > 4 || retained < 0 || retained > 20) return 2;
    int32_t frames = 0;
    int32_t width = 0;
    std::vector<int32_t> codes;
    if (!read_codes(argv[2], frames, width, codes)) return 3;
    auto mparams = codec_model_default_params();
    mparams.use_gpu = false;
    mparams.n_threads = threads;
    const std::unique_ptr<codec_model, decltype(&codec_model_free)> model(
        codec_model_load_from_file(argv[1], mparams), codec_model_free);
    if (!model || codec_model_arch(model.get()) != CODEC_ARCH_QWEN3_TTS_TOKENIZER ||
        codec_model_hop_size(model.get()) != hop || codec_model_sample_rate(model.get()) != 24000 ||
        codec_model_n_q(model.get()) != width || codec_model_latent_dim(model.get()) != 1024) return 4;
    const std::unique_ptr<codec_context, decltype(&codec_free)> base(
        codec_init_from_model(model.get(), codec_context_default_params()), codec_free);
    const std::unique_ptr<codec_context, decltype(&codec_free)> overlap(
        codec_init_from_model(model.get(), codec_context_default_params()), codec_free);
    if (!base || !overlap) return 5;

    for (int rep = 0; rep < repetitions; ++rep) {
        int committed = 0;
        int base_frames = 0, overlap_frames = 0, windows = 0;
        double base_ms = 0, overlap_ms = 0;
        double base_first = 0, overlap_first = 0;
        Error error;
        while (committed < frames) {
            const int available = std::min(frames, committed == 0 ? 4 : committed + 16);
            const int left = std::max(0, committed - retained);
            codec_token_buffer tokens{};
            tokens.data = codes.data();
            tokens.n_frames = available;
            tokens.n_tokens = available * width;
            tokens.n_q = width;
            Pcm expected, actual;
            const auto baseline = [&] { return measure(base.get(), tokens, -1, expected, base_ms); };
            const auto candidate = [&] { return measure(overlap.get(), tokens, left, actual, overlap_ms); };
            if (rep % 2 == 0 ? (!baseline() || !candidate()) : (!candidate() || !baseline())) return 6;
            if (committed == 0) {
                base_first = base_ms;
                overlap_first = overlap_ms;
            }
            for (int i = 0; i < (available - committed) * hop; ++i) {
                error.add(expected.result.data[committed * hop + i],
                          actual.result.data[(committed - left) * hop + i]);
            }
            base_frames += available;
            overlap_frames += available - left;
            ++windows;
            committed = available;
        }
        std::printf("rep=%d frames=%d windows=%d retain=%d base_vocoder_frames=%d candidate_vocoder_frames=%d"
                    " base_ms=%.3f candidate_ms=%.3f base_first_ms=%.3f candidate_first_ms=%.3f",
                    rep + 1, frames, windows, retained, base_frames, overlap_frames,
                    base_ms, overlap_ms, base_first, overlap_first);
        error.print();
        std::puts("");
        std::fflush(stdout);
    }
}
