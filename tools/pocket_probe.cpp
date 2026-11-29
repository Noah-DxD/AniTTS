// Isolated ARM64 benchmark using codec.cpp's own persistent and streaming runner.
#include "tts_runner.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <memory>
#include <stdexcept>
#include <string>
#include <sys/resource.h>
#include <vector>

using Clock = std::chrono::steady_clock;

static double elapsed_ms(Clock::time_point start) {
    return std::chrono::duration<double, std::milli>(Clock::now() - start).count();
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
    if (argc != 8) throw std::runtime_error("Usage: pocket-probe BACKBONE CODEC INPUT_DIR OUTPUT_DIR THREADS cpu|gpu CHUNK_MS");
    const std::string input = argv[3], output = argv[4], provider = argv[6];
    codec_common::tts_runner_params load;
    load.backbone_path = argv[1];
    load.codec_path = argv[2];
    load.n_threads = std::stoi(argv[5]);
    load.use_gpu = provider == "gpu";
    const int chunk_ms = std::stoi(argv[7]);
    if (provider != "gpu" && provider != "cpu") throw std::runtime_error("Unknown provider");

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
    std::fputs("case,threads,requested_provider,stream_chunk_ms,load_ms,conditioning_ms,first_pcm_ms,total_ms,pcm_seconds,rtf,peak_rss_kib,chunks\n", table.get());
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
        request.sampling.seed = 42;
        std::vector<int16_t> pcm;
        int rate = 0, chunks = 0;
        double first = -1;
        const auto started = Clock::now();
        request.on_audio = [&](const float *samples, int frames, int sample_rate, int channels) {
            if (channels != 1 || frames <= 0 || (rate != 0 && rate != sample_rate)) return false;
            if (first < 0) first = elapsed_ms(started);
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
        std::fprintf(table.get(), "%s,%d,%s,%d,%.3f,%.3f,%.3f,%.3f,%.6f,%.6f,%ld,%d\n", name.c_str(),
                     load.n_threads, provider.c_str(), chunk_ms, load_ms, conditioning_ms, first, total,
                     seconds, total / (1000 * seconds), usage.ru_maxrss, chunks);
        std::fflush(table.get());
        std::printf("pocket %s: TTFA %.1f ms; total %.1f ms\n", name.c_str(), first, total);
    }
    return 0;
} catch (const std::exception &error) {
    std::fprintf(stderr, "%s\n", error.what());
    return 1;
}
