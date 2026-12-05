// Isolated ARM64 benchmark using codec.cpp's own persistent and streaming runner.
#include "tts_runner.h"
#include "runner_profile.h"

#ifdef ANIMETTS_QWEN_LAB
#include "qwen_lab.h"
#endif

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <memory>
#include <stdexcept>
#include <string>
#include <sys/resource.h>
#include <vector>

using Clock = std::chrono::steady_clock;

static double elapsed_ms(Clock::time_point start) {
    return std::chrono::duration<double, std::milli>(Clock::now() - start).count();
}

namespace animetts {
struct RunProfile {
    Clock::time_point stageStart{};
    double promptMs = 0, prefillMs = 0, generationWallMs = 0;
    int prefixFrames = 0;
    bool multipleChunks = false;
    bool reuseVoicePrefix = false;
};

static thread_local RunProfile profile;
static bool backboneGpu = true;
static int batchCap = 0;

void profile_phase(Phase phase) {
    const auto now = Clock::now();
    const double ms = std::chrono::duration<double, std::milli>(now - profile.stageStart).count();
    switch (phase) {
        case Phase::prompt: break;
        case Phase::prefill: profile.promptMs += ms; break;
        case Phase::generation: profile.prefillMs += ms; break;
        case Phase::finished: profile.generationWallMs += ms; break;
    }
    profile.stageStart = now;
}

int pocket_prefix_frames() { return profile.prefixFrames; }
bool pocket_multiple_chunks() { return profile.multipleChunks; }
bool pocket_reuse_voice_prefix() { return profile.reuseVoicePrefix; }
bool offload_backbone() { return backboneGpu; }
int prefill_batch_cap() { return batchCap; }
}

using File = std::unique_ptr<FILE, decltype(&std::fclose)>;

static File open_file(const std::string &path, const char *mode) {
    return File(std::fopen(path.c_str(), mode), &std::fclose);
}

static std::string read_line(FILE *in) {
    char buffer[16384];
    if (!in || !std::fgets(buffer, sizeof(buffer), in)) return {};
    std::string line = buffer;
    while (!line.empty() && (line.back() == '\n' || line.back() == '\r')) line.pop_back();
    return line;
}

static void write_le(FILE *out, uint32_t value, int bytes) {
    for (int i = 0; i < bytes; i++) {
        std::fputc((value >> (8 * i)) & 255, out);
    }
}

static void write_wave(const std::string &path, const std::vector<int16_t> &pcm, int rate) {
    const auto file = open_file(path, "wb");
    if (!file) throw std::runtime_error("Could not open " + path);
    FILE *out = file.get();
    const uint32_t bytes = static_cast<uint32_t>(pcm.size() * 2);
    std::fwrite("RIFF", 1, 4, out);
    write_le(out, 36 + bytes, 4);
    std::fwrite("WAVEfmt ", 1, 8, out);
    write_le(out, 16, 4);
    write_le(out, 1, 2);
    write_le(out, 1, 2);
    write_le(out, rate, 4);
    write_le(out, rate * 2, 4);
    write_le(out, 2, 2);
    write_le(out, 16, 2);
    std::fwrite("data", 1, 4, out);
    write_le(out, bytes, 4);
    for (const auto sample : pcm) write_le(out, static_cast<uint16_t>(sample), 2);
    if (std::fflush(out) != 0 || std::ferror(out)) throw std::runtime_error("Could not write " + path);
}

int main(int argc, char **argv) try {
    if (argc < 8 || argc > 14) throw std::runtime_error(
        "Usage: pocket-probe BACKBONE CODEC INPUT_DIR OUTPUT_DIR THREADS cpu|gpu|hybrid CHUNK_MS "
        "[FLOW_TEMP|- [SEED [PREFIX_FRAMES [single|multiple [reuse-voice|no-reuse [BATCH_CAP]]]]]]");
    const std::string input = argv[3], output = argv[4], provider = argv[6];
    codec_common::tts_runner_params load;
    load.backbone_path = argv[1];
    load.codec_path = argv[2];
    load.n_threads = std::stoi(argv[5]);
    load.use_gpu = provider != "cpu";
    animetts::backboneGpu = provider != "hybrid";
    animetts::batchCap = argc >= 14 ? std::stoi(argv[13]) : 0;
    const int chunk_ms = std::stoi(argv[7]);
    const auto seed = argc >= 10 ? static_cast<uint32_t>(std::stoul(argv[9])) : 42u;
    const int prefix_frames = argc >= 11 ? std::stoi(argv[10]) : 0;
    const std::string cadence = argc >= 12 ? argv[11] : "multiple";
    const std::string reuse = argc >= 13 ? argv[12] : "no-reuse";
    const bool reuse_voice_prefix = reuse == "reuse-voice";
    if (provider != "gpu" && provider != "cpu" && provider != "hybrid") throw std::runtime_error("Unknown provider");
    if (load.n_threads <= 0 || chunk_ms < 0 || prefix_frames < 0 || prefix_frames > 32 ||
        (cadence != "single" && cadence != "multiple") || (reuse != "no-reuse" && !reuse_voice_prefix) ||
        animetts::batchCap < 0 || animetts::batchCap > 4096) {
        throw std::runtime_error("Invalid benchmark settings");
    }
    if (argc >= 9 && std::strcmp(argv[8], "-") != 0) {
        const double temperature = std::stod(argv[8]);
        if (!std::isfinite(temperature) || temperature < 0 || temperature > 1.5) {
            throw std::runtime_error("Invalid Pocket flow temperature");
        }
        codec_model_kv_override override{};
        override.tag = CODEC_KV_OVERRIDE_TYPE_FLOAT;
        std::strcpy(override.key, "codec.lm.temperature");
        override.val_f64 = temperature;
        load.kv_overrides.push_back(override);
    }

    const auto plan = open_file(input + "/cases.tsv", "rb");
    if (!plan) throw std::runtime_error("Cannot open cases.tsv");
    std::string error;
    const auto loading = Clock::now();
    const std::unique_ptr<codec_common::tts_runner_session, decltype(&codec_common::tts_runner_free)> session(
        codec_common::tts_runner_load(load, &error), codec_common::tts_runner_free);
    if (!session) throw std::runtime_error(error);
    const double load_ms = elapsed_ms(loading);
    const auto table = open_file(output + "/timings.csv", "wb");
    if (!table) throw std::runtime_error("Cannot open timings.csv");
    std::fputs("case,threads,requested_provider,stream_chunk_ms,load_ms,conditioning_ms,first_pcm_ms,total_ms,pcm_seconds,rtf,"
               "peak_rss_kib,chunks,seed,prefix_frames,first_chunk_seconds,max_playback_gap_ms,prompt_ms,prefill_ms,"
               "generation_wall_ms,decoder_ms,reuse_voice,backbone_batch_cap\n", table.get());
#ifdef ANIMETTS_QWEN_LAB
    const auto stages = open_file(output + "/qwen-stages.csv", "wb");
    if (!stages) throw std::runtime_error("Cannot open qwen-stages.csv");
    std::fputs("case,causal_chunk_frames,backbone_decode_ms,codec_heads_ms,stream_decoder_ms,callback_ms,input_copy_ms,"
               "samples,frames,decode_windows,reused_tails\n", stages.get());
#endif
    std::string active_reference;
    std::unique_ptr<codec_common::tts_runner_voice> voice;
    for (std::string line = read_line(plan.get()); !line.empty(); line = read_line(plan.get())) {
        const auto a = line.find('\t');
        const auto b = line.find('\t', a + 1);
        if (a == std::string::npos || b == std::string::npos) throw std::runtime_error("Invalid case row");
        const std::string name = line.substr(0, a), reference = line.substr(a + 1, b - a - 1), target = line.substr(b + 1);
        if (name.find_first_not_of("abcdefghijklmnopqrstuvwxyz0123456789_-") != std::string::npos ||
            reference.find_first_not_of("abcdefghijklmnopqrstuvwxyz0123456789_-") != std::string::npos ||
            name.empty() || reference.empty() || target.empty()) throw std::runtime_error("Invalid case row");
        double conditioning_ms = 0;
        if (reference != active_reference) {
            voice.reset(new codec_common::tts_runner_voice);
            codec_common::tts_runner_params conditioning;
            const auto cache_path = output + "/" + reference + ".gguf";
            const auto cached = open_file(cache_path, "rb");
            if (cached) {
                conditioning.speaker_file = cache_path;
            } else {
                conditioning.ref_audio_path = input + "/" + reference + ".wav";
                const auto transcript = open_file(input + "/" + reference + ".txt", "rb");
                conditioning.ref_text = read_line(transcript.get());
                conditioning.save_speaker = cache_path;
            }
            const auto started = Clock::now();
            bool ok = false;
            codec_common::tts_runner_with_audio_lm(session.get(), [&](codec_audio_lm *codec) {
                ok = codec_common::tts_runner_make_voice(codec, conditioning, voice.get(), nullptr, &error);
            });
            if (!ok || !voice->use) throw std::runtime_error("Reference conditioning failed: " + error);
            conditioning_ms = elapsed_ms(started);
            active_reference = reference;
        }

        codec_common::tts_runner_params request;
        request.text = target;
        request.voice_spk = voice->use;
        request.stream_chunk_ms = chunk_ms;
        request.sampling.seed = seed;
        std::vector<int16_t> pcm;
        int rate = 0, chunks = 0;
        double first = -1, max_gap_ms = 0, first_chunk_seconds = 0;
        animetts::profile = {};
        animetts::profile.prefixFrames = prefix_frames;
        animetts::profile.multipleChunks = cadence == "multiple";
        animetts::profile.reuseVoicePrefix = reuse_voice_prefix;
#ifdef ANIMETTS_QWEN_LAB
        animetts::qwen_stages = {};
#endif
        const auto started = Clock::now();
        request.on_audio = [&](const float *samples, int frames, int sample_rate, int channels) {
            if (channels != 1 || frames <= 0 || (rate != 0 && rate != sample_rate)) return false;
            const double now = elapsed_ms(started);
            if (first < 0) {
                first = now;
                first_chunk_seconds = static_cast<double>(frames) / sample_rate;
            } else {
                // Estimate queue underflow if playback starts at the first callback.
                max_gap_ms = std::max(max_gap_ms, now - first - 1000.0 * pcm.size() / sample_rate);
            }
            rate = sample_rate;
            chunks++;
            for (int frame = 0; frame < frames; frame++) {
                if (!std::isfinite(samples[frame])) return false;
                pcm.push_back(static_cast<int16_t>(std::lround(std::clamp(samples[frame], -1.f, 1.f) * 32767.f)));
            }
            return true;
        };
        codec_common::tts_runner_result result;
        if (!codec_common::tts_runner_run(session.get(), request, &result) || first < 0 || rate <= 0 || pcm.empty()) {
            throw std::runtime_error("Synthesis failed: " + result.error);
        }
        const double total = elapsed_ms(started);
        const double seconds = static_cast<double>(pcm.size()) / rate;
        rusage usage {};
        getrusage(RUSAGE_SELF, &usage);
        write_wave(output + "/" + name + ".wav", pcm, rate);
        const auto &profile = animetts::profile;
        std::fprintf(table.get(), "%s,%d,%s,%d,%.3f,%.3f,%.3f,%.3f,%.6f,%.6f,%ld,%d,%u,%d,%.6f,%.3f,%.3f,%.3f,%.3f,%.3f,%d,%d\n", name.c_str(),
                     load.n_threads, provider.c_str(), chunk_ms, load_ms, conditioning_ms, first, total,
                     seconds, total / (1000 * seconds), usage.ru_maxrss, chunks, seed, prefix_frames,
                     first_chunk_seconds, max_gap_ms, profile.promptMs, profile.prefillMs, profile.generationWallMs, result.decode_ms,
                     reuse_voice_prefix ? 1 : 0, animetts::batchCap);
        std::fflush(table.get());
#ifdef ANIMETTS_QWEN_LAB
        const auto & lab = animetts::qwen_stages;
        std::fprintf(stages.get(), "%s,%d,%.3f,%.3f,%.3f,%.3f,%.3f,%zu,%d,%d,%d\n",
                     name.c_str(), animetts::qwen_experimental_chunk(), lab.backbone_ms, lab.code_heads_ms,
                     lab.decoder_ms, lab.delivery_ms, lab.input_copy_ms, pcm.size(), result.n_frames,
                     lab.decode_windows - lab.reused_tails, lab.reused_tails);
        std::fflush(stages.get());
        if (!lab.codes.empty()) {
            const auto fixture = open_file(output + "/" + name + ".codes", "wb");
            if (!fixture) throw std::runtime_error("Cannot write the Qwen decoder fixture");
            std::fwrite("QTTS", 1, 4, fixture.get());
            write_le(fixture.get(), static_cast<uint32_t>(lab.generation_frames), 4);
            write_le(fixture.get(), static_cast<uint32_t>(lab.codebooks), 4);
            for (const int32_t code : lab.codes) write_le(fixture.get(), static_cast<uint32_t>(code), 4);
            if (std::fflush(fixture.get()) != 0 || std::ferror(fixture.get())) {
                throw std::runtime_error("Could not write the Qwen decoder fixture");
            }
        }
#endif
        std::printf("pocket %s: TTFA %.1f ms; total %.1f ms\n", name.c_str(), first, total);
    }
    return 0;
} catch (const std::exception &error) {
    std::fprintf(stderr, "%s\n", error.what());
    return 1;
}
